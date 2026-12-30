package app.ledgerline.android.logic

import app.ledgerline.core.Account
import app.ledgerline.core.Category
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnFields
import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Planner
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.goals.WishPlan
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.TodayView
import app.ledgerline.core.store.AccountDraft
import app.ledgerline.core.store.BalanceCheck
import app.ledgerline.core.store.BillDraft
import app.ledgerline.core.store.GoalDraft
import app.ledgerline.core.store.IncomeDraft
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.store.Problem
import app.ledgerline.core.store.SaveResult
import app.ledgerline.core.store.WishDraft
import app.ledgerline.ui.data.DataState
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.AskMode
import app.ledgerline.hub.ForgetReceipt
import app.ledgerline.parse.health.HealthState
import app.ledgerline.ui.data.AppSettings
import app.ledgerline.ui.data.AskOutcome
import app.ledgerline.ui.data.AskStage
import app.ledgerline.ui.data.CaptureStatus
import app.ledgerline.ui.data.GroupData
import app.ledgerline.ui.data.HubStatus
import app.ledgerline.ui.data.InsightCard
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.PermissionStatus
import app.ledgerline.ui.data.QuickAdd
import app.ledgerline.ui.data.RuleAlert
import app.ledgerline.ui.data.SourceHealth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import app.ledgerline.ui.data.HubState as UiHubState

/** What the phone's screens need from Android itself. The app implements it over Settings, SharedPreferences and the Data Layer. */
interface PhoneEnv {
    fun permissions(): List<PermissionStatus>
    fun prefs(): PhonePrefs
    fun savePrefs(p: PhonePrefs)
    fun watchConnected(): Boolean
    fun macName(): String
    fun setMacAiOff(off: Boolean)
}

/** The owner's app switches that live on the phone (not in the ledger). */
data class PhonePrefs(val reducedMotion: Boolean = false, val speakAnswers: Boolean = true, val relayAllowed: Boolean = false, val appLock: Boolean = false,
    val balanceCheck: Boolean = true, val balanceCheckMinute: Int = NightlyCheck.DEFAULT_MINUTE)

/** Hub operations the repository needs beyond the controller's ask/sync (one method, so tests fake it). */
fun interface MacAiSwitch {
    /**
     * Asks the Mac to delete its copy and returns its receipt. Null when it couldn't be reached: the
     * hub client keeps the forget pending and sends it first on the next connection to that Mac.
     */
    suspend fun turnOff(): ForgetReceipt?
}

/**
 * The phone UI's [LedgerRepository] over the real app: the single-writer ledger ([LedgerWriter]),
 * the hub and watch glue ([AppController]), the capture switch and its health ([CaptureControl]),
 * and the sharing server ([SharingBridge]).
 *
 * The UI reads synchronously, but the ledger lives on its writer thread, so this keeps an immutable
 * [Snapshot] that is re-read after every burst of writes (and when the hub, capture or sharing
 * change), then bumps [version] so the presenters rebuild. Writes are queued on the writer and show
 * up with the next snapshot, usually within a frame or two.
 */
@OptIn(FlowPreview::class)
class AppLedgerRepository(
    private val scope: CoroutineScope,
    private val writer: LedgerWriter,
    private val controller: AppController,
    private val capture: CaptureControl,
    private val sharing: SharingBridge,
    private val env: PhoneEnv,
    private val macAi: MacAiSwitch,
    private val clock: () -> Long = System::currentTimeMillis,
    /** Mac AI is off but the Mac hasn't confirmed deleting its copy (the hub client's pending forget). */
    private val forgetPending: () -> Boolean = { false },
    /** Texts waiting for the reader on the Mac, or given up on ([CaptureReader.note]). */
    private val readerNote: () -> String? = { null },
    private val log: (String) -> Unit = {},
) : LedgerRepository {

    /** Everything a read needs, captured on the writer thread in one go. */
    data class Snapshot(
        val inputs: MoneyInputs,
        val txnById: Map<String, Transaction>,
        val evidenceByTxn: Map<String, List<Evidence>>,
        val wishes: List<Wish>,
        val loaded: Boolean,
        /** Kept ids (contributions, bought wishes) whose payment merged into another: old id to the id now. */
        val kept: Map<String, String> = emptyMap(),
        val balanceChecks: Map<String, BalanceCheck> = emptyMap(),
        val balanceGaps: Map<String, Long> = emptyMap(),
        /** Both halves of each own-account transfer, each pointing at the other. */
        val transferPeers: Map<String, String> = emptyMap(),
    ) {
        companion object {
            val EMPTY = Snapshot(MoneyInputs(emptyList(), emptyList()), emptyMap(), emptyMap(), emptyList(), loaded = false)
        }
    }

    private val _version = MutableStateFlow(0L)
    override val version: StateFlow<Long> = _version.asStateFlow()

    @Volatile private var snap: Snapshot = Snapshot.EMPTY
    @Volatile private var lastReceipt: ForgetReceipt? = null
    @Volatile private var manualSeq = 0
    @Volatile private var _model: MoneyModel = MoneyModel()
    override val model: MoneyModel get() = _model

    private fun bump() { _version.value = _version.value + 1 }

    /** Something outside the ledger changed (permissions after a settings screen, the watch, sharing sign-in): rebuild the screens. */
    fun invalidate() = bump()

    /** Starts following the ledger, the hub, capture and sharing. */
    fun start() {
        scope.launch { writer.version.collect { reload() } }
        scope.launch { writer.state.collect { if (it == LedgerWriter.State.Ready) reload() else bump() } }
        scope.launch { controller.snapshot.map { it.hub to it.insights }.distinctUntilChanged().debounce(100).collect { bump() } }
        capture.onChange { bump() }
        scope.launch { sharing.refresh() }
    }

    /** Re-reads the ledger on the writer thread. */
    suspend fun reload() {
        try {
            val s = writer.read { b ->
                _model = b.model
                val txns = b.ledger.transactions()
                val ids = txns.mapTo(HashSet()) { it.id }
                val outside = b.store.contributions().mapNotNull { it.txnId } + b.store.wishes().mapNotNull { it.boughtTxnId }
                val kept = outside.filter { it !in ids }.distinct().mapNotNull { old -> b.ledger.resolve(old)?.let { old to it.id } }.toMap()
                Snapshot(
                    inputs = b.moneyInputs(),
                    txnById = txns.associateBy { it.id },
                    evidenceByTxn = txns.associate { t -> t.id to b.ledger.evidenceOf(t.id).sortedBy { it.seenAt } },
                    transferPeers = txns.mapNotNull { t -> b.ledger.transferPeer(t.id)?.let { t.id to it } }.toMap(),
                    wishes = b.store.wishes(),
                    loaded = true,
                    kept = kept,
                    balanceChecks = b.balanceChecks(),
                    balanceGaps = b.balanceGaps(),
                )
            }
            snap = s
            bump()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("repository reload failed: ${e::class.simpleName}")
        }
    }

    // ---- reads -----------------------------------------------------------------------------------

    override fun now(): Long = clock()
    override fun inputs(): MoneyInputs = snap.inputs
    override fun today(): TodayView = model.today(snap.inputs, now())
    override fun transactions(): List<Transaction> = snap.inputs.transactions.sortedByDescending { it.occurredAt }
    /** Resolves a kept id (from a notification, a contribution, a bought wish) to the payment that holds it now. */
    override fun transaction(id: String): Transaction? = snap.txnById[id] ?: snap.kept[id]?.let { snap.txnById[it] }
    override fun evidenceOf(txnId: String): List<Evidence> = snap.evidenceByTxn[txnId] ?: emptyList()
    override fun transferPeer(txnId: String): String? = snap.transferPeers[txnId]
    override fun accounts(): List<Account> = snap.inputs.accounts
    override fun balances(): Map<String, Long> = model.balances(snap.inputs, now() + 1)
    override fun balanceChecks(): Map<String, BalanceCheck> = snap.balanceChecks
    override fun balanceGaps(): Map<String, Long> = snap.balanceGaps
    override fun categories(): List<Category> = snap.inputs.categories.ifEmpty { Categories.defaults }
    override fun goals(): List<Goal> = snap.inputs.goals.filterNot { it.archived }.sortedWith(compareBy({ it.priority }, { it.id }))

    override fun wishPlans(): List<WishPlan> {
        val n = now()
        return Planner.planWishlist(snap.wishes, snap.inputs.goals, model.today(snap.inputs, n), model.savingsPace(snap.inputs, n))
    }

    override fun canIAfford(name: String, pricePaise: Long): AffordAnswer {
        val n = now()
        return Planner.canIAfford(name, pricePaise, model.today(snap.inputs, n), model.savingsPace(snap.inputs, n))
    }

    override fun groups(): List<GroupData> = sharing.groups

    override fun capture(): CaptureStatus {
        val n = now()
        return captureStatus(capture.state(n), capture.health(), permissions(), snap, model, n).copy(note = readerNote(), bankMode = capture.bankMode())
    }

    override fun hub(): HubStatus {
        val s = controller.snapshot.value
        return HubBridge.uiStatus(s.hub, env.macName(), s.insights.maxOfOrNull { it.createdAt }, controller.held.size(), receipt = lastReceipt)
            .copy(forgetPending = forgetPending())
    }

    override fun insights(): List<InsightCard> {
        val n = now()
        return controller.snapshot.value.insights.map { HubBridge.uiInsight(it, n) }
    }

    override fun permissions(): List<PermissionStatus> = env.permissions()

    override fun settings(): AppSettings {
        val p = env.prefs()
        return AppSettings(
            reducedMotion = p.reducedMotion, safetyBufferPaise = snap.inputs.settings.safetyBufferPaise, speakAnswers = p.speakAnswers,
            relayAllowed = p.relayAllowed, watchConnected = env.watchConnected(), appLock = p.appLock,
            balanceCheck = p.balanceCheck, balanceCheckMinute = p.balanceCheckMinute,
        )
    }

    // ---- writes ----------------------------------------------------------------------------------

    /**
     * Queues a ledger write on the writer thread now (so writes apply in the order the owner made
     * them); the next snapshot shows it. Failures are logged by type only (no personal data).
     */
    private fun write(what: String, block: (app.ledgerline.core.store.LedgerBook) -> Unit) {
        val done = writer.enqueueWrite(block)
        scope.launch {
            try { done.await() } catch (e: CancellationException) { throw e } catch (e: Exception) { log("$what failed: ${e::class.simpleName}") }
        }
    }

    override fun confirm(txnId: String) = write("confirm") { it.confirm(txnId, now()) }
    override fun separate(evidenceId: String) = write("separate") { it.separate(evidenceId) }
    override fun edit(txnId: String, changes: Map<String, String?>) = write("edit") { it.edit(txnId, changes, now()) }

    /** Idempotent, and a move between goals (LedgerBook.addToGoal); a refusal is logged by reason only. */
    override fun addToGoal(txnId: String, goalId: String) = write("addToGoal") { b ->
        (b.addToGoal(txnId, goalId, now()) as? SaveResult.Invalid)?.let { log("addToGoal refused: ${it.problems.joinToString { p -> p.field }}") }
    }

    override fun removeFromGoal(txnId: String) = write("removeFromGoal") { b ->
        (b.removeFromGoal(txnId, now()) as? SaveResult.Invalid)?.let { log("removeFromGoal refused: ${it.problems.joinToString { p -> p.field }}") }
    }

    override fun contribute(goalId: String, amountPaise: Long) = write("contribute") { b ->
        val n = now()
        b.contribute(GoalContribution("contrib_manual_${n}_${++manualSeq}", goalId, amountPaise, n, null, "Put aside"))
    }

    override fun pauseCapture(durationMillis: Long) { capture.pause((durationMillis / 60_000L).toInt().coerceIn(1, 24 * 60)); bump() }
    override fun resumeCapture() { capture.resume(); bump() }
    override fun setQuiet(app: String, quiet: Boolean) { capture.setQuiet(app, quiet); bump() }

    override fun recordSettlement(groupId: String, from: String, to: String, amountPaise: Long) {
        scope.launch {
            val r = sharing.settle(groupId, from, to, amountPaise)
            if (r is SharingBridge.ShareResult.Refused) log("settle-up not recorded: ${r.reason}")
            bump()
        }
    }

    override fun shareToGroup(txnId: String, groupId: String) {
        val t = transaction(txnId) ?: return
        if (t.splitId != null) { log("split not shared: already shared"); return }
        val category = categories().firstOrNull { it.id == t.categoryId }?.name
        scope.launch {
            when (val r = sharing.share(t, groupId, category)) {
                // The link from payment to shared expense stays on the phone (the server never learns the payment).
                is SharingBridge.ShareResult.Queued -> r.expenseId?.let { id ->
                    // markSplit is idempotent for the same id (a retry reuses it: SplitIds.clientExpenseId).
                    (writer.write { it.markSplit(txnId, id, now()) } as? SaveResult.Invalid)?.let { log("split not linked: ${it.problems.joinToString { p -> p.field }}") }
                }
                is SharingBridge.ShareResult.Refused -> log("split not shared: ${r.reason}")
            }
            bump()
        }
    }

    override fun updateSettings(s: AppSettings) {
        env.savePrefs(PhonePrefs(reducedMotion = s.reducedMotion, speakAnswers = s.speakAnswers, relayAllowed = s.relayAllowed, appLock = s.appLock,
            balanceCheck = s.balanceCheck, balanceCheckMinute = s.balanceCheckMinute))
        if (s.safetyBufferPaise != snap.inputs.settings.safetyBufferPaise && s.safetyBufferPaise >= 0) {
            write("buffer") { b -> b.store.setMoneySettings(b.store.moneySettings().copy(safetyBufferPaise = s.safetyBufferPaise)) }
        }
        bump()
    }

    /** The UI only ever sets OFF here (turn off Mac AI); other states come from the hub. */
    override fun setHubState(status: HubStatus) { if (status.state == UiHubState.OFF) turnOffMacAi() }

    /** The owner's choice in Settings: Mac AI on again; the Mac gets a fresh copy on the next sync. */
    override fun turnOnMacAi() {
        env.setMacAiOff(false)
        lastReceipt = null
        bump()
        scope.launch {
            try { controller.syncNow() } catch (e: CancellationException) { throw e } catch (e: Exception) { log("sync after turning Mac AI on failed: ${e::class.simpleName}") }
            bump()
        }
    }

    override fun turnOffMacAi() {
        // Off first: from here nothing syncs to the Mac, even if the forget below can't be delivered yet
        // (it stays pending in the hub client and goes first on the next connection; review finding 6).
        env.setMacAiOff(true)
        bump()
        scope.launch {
            lastReceipt = try { macAi.turnOff() } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
            bump()
        }
    }

    // ---- money facts the owner enters ------------------------------------------------------------
    // Core's validated LedgerBook writes, run on the single writer in the order they were made. A
    // refusal comes back as SaveResult.Invalid with the problem under its field and nothing written;
    // a ledger that can't open answers the same way (never a crash, never a silent drop).

    private suspend fun <T> save(what: String, block: (LedgerBook) -> SaveResult<T>): SaveResult<T> {
        val done = writer.enqueueWrite(block)
        return try {
            done.await()
        } catch (e: CancellationException) {
            throw e
        } catch (e: LedgerWriter.LedgerUnavailableException) {
            SaveResult.Invalid(listOf(Problem("form", "Ledgerline can't open your data right now. Nothing was saved.")))
        } catch (e: Exception) {
            log("$what failed: ${e::class.simpleName}")
            SaveResult.Invalid(listOf(Problem("form", "That couldn't be saved. Try again.")))
        }
    }

    override suspend fun addAccount(d: AccountDraft): SaveResult<Account> = save("addAccount") { it.addAccount(d, now()) }
    override suspend fun updateAccount(id: String, d: AccountDraft): SaveResult<Account> = save("updateAccount") { it.updateAccount(id, d, now()) }
    override suspend fun deleteAccount(id: String): SaveResult<Unit> = save("deleteAccount") { it.deleteAccount(id) }

    /** One main income: the one there (whatever its id) is replaced and any others removed, in one write. */
    override suspend fun setIncome(d: IncomeDraft): SaveResult<Income> = save("setIncome") { b ->
        b.store.inTransaction {
            val old = b.store.incomes()
            val r = b.setIncome(d, now(), id = old.firstOrNull()?.id ?: LedgerBook.MAIN_INCOME_ID)
            if (r is SaveResult.Ok) old.drop(1).forEach { b.removeIncome(it.id) }
            r
        }
    }

    override suspend fun addBill(d: BillDraft): SaveResult<Bill> = save("addBill") { it.addBill(d, now()) }
    override suspend fun updateBill(id: String, d: BillDraft): SaveResult<Bill> = save("updateBill") { it.updateBill(id, d, now()) }
    override suspend fun removeBill(id: String): SaveResult<Unit> = save("removeBill") { it.removeBill(id) }
    override suspend fun addGoal(d: GoalDraft): SaveResult<Goal> = save("addGoal") { it.addGoal(d, now()) }
    override suspend fun updateGoal(id: String, d: GoalDraft): SaveResult<Goal> = save("updateGoal") { it.updateGoal(id, d, now()) }
    override suspend fun addWish(d: WishDraft): SaveResult<Wish> = save("addWish") { it.addWish(d, now()) }
    override suspend fun updateWish(id: String, d: WishDraft): SaveResult<Wish> = save("updateWish") { it.updateWish(id, d) }
    override suspend fun markWishBought(id: String, txnId: String?): SaveResult<Wish> = save("markWishBought") { it.markWishBought(id, txnId, now()) }

    /** Undoes [separate]: the evidence may match its payment again. */
    override fun unseparate(evidenceId: String) = write("unseparate") { it.unseparate(evidenceId) }

    /** Quick-add Undo: takes back the typed-in evidence (a captured twin keeps its id and stays). */
    override val quickAddUndoable: Boolean get() = true
    override suspend fun removeQuickAdd(txnId: String): SaveResult<Unit> = save("removeQuickAdd") { it.removeManual(txnId) }

    // ---- the ledger's own state ------------------------------------------------------------------

    override fun dataState(): DataState = when (val s = writer.state.value) {
        LedgerWriter.State.Opening -> DataState.OPENING
        LedgerWriter.State.Ready -> DataState.READY
        is LedgerWriter.State.Failed -> if (s.keyUnreadable) DataState.KEY_UNREADABLE else DataState.CANT_OPEN
    }

    override fun retryOpenData() { writer.retryOpen() }

    // ---- ask -------------------------------------------------------------------------------------

    override suspend fun ask(question: String, onStage: (AskStage) -> Unit): AskOutcome {
        QuickAdd.parse(question)?.let { p -> return quickAdd(question, p) }
        val state = controller.snapshot.value.hub.state
        if (!state.canAsk && HubBridge.uiState(state).queuesAsks && controller.holdAsk(question, AskFrom.PHONE, null)) {
            return AskOutcome.Held(question, HubBridge.uiState(state))
        }
        var final: AskEvent? = null
        try {
            controller.ask(question, AskMode.TEXT).collect { ev ->
                when (ev) {
                    is AskEvent.Progress -> onStage(HubBridge.stage(ev.stage))
                    is AskEvent.Answered, is AskEvent.Failed -> final = ev
                    is AskEvent.Queued -> {}
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return AskOutcome.Failed(question, "Couldn't reach the assistant.")
        }
        val ev = final ?: return AskOutcome.Failed(question, "No answer came back.")
        val held = ev is AskEvent.Failed && HubBridge.holdable(ev.code) && controller.holdAsk(question, AskFrom.PHONE, null)
        if (held) bump()
        return HubBridge.outcome(question, ev, now(), held)
    }

    /** "250 chai from Slice": a manual payment, no AI. */
    private suspend fun quickAdd(question: String, p: QuickAdd.Parsed): AskOutcome {
        val n = now()
        val said = p.account
        val acc = if (said == null) null else accounts().firstOrNull { a -> a.name.contains(said, true) || a.aliases.any { it.equals(said, true) } }
        val id = "manual_${n}_${++manualSeq}"
        val e = Evidence(id, Source.MANUAL, "manual:$id", Direction.DEBIT, p.amountPaise, "INR", acc?.name, p.what, null, null, n, n, app = "ledgerline", parserVersion = "quickadd-1")
        val txnId = writer.write { b -> b.ingest(e); b.ledger.transactionForEvidence(id)?.id } ?: id
        return AskOutcome.QuickAdded(question, p.amountPaise, p.what, acc?.name ?: said, txnId)
    }

    companion object {
        /** The capture status screen's model from the switch, the health stats and the permissions. Pure. */
        fun captureStatus(state: app.ledgerline.core.CaptureState, health: HealthState, perms: List<PermissionStatus>, snap: Snapshot, model: MoneyModel, now: Long): CaptureStatus {
            val report = health.report(now)
            val dayStart = model.days.startOf(model.days.dateOf(now))
            val todayEvidence = snap.evidenceByTxn.values.flatten().filter { it.seenAt >= dayStart }
            fun permissionFor(s: Source) = when (s) {
                Source.ACCESSIBILITY -> Permission.ACCESSIBILITY
                Source.NOTIFICATION -> Permission.NOTIFICATIONS
                else -> Permission.GMAIL
            }
            val sources = listOf(Source.ACCESSIBILITY, Source.NOTIFICATION, Source.GMAIL).map { src ->
                val granted = perms.firstOrNull { it.permission == permissionFor(src) }?.granted ?: false
                SourceHealth(src.name, report.lastSeen[src.name], todayEvidence.count { it.source == src }, src.name in report.staleSources || !granted, granted)
            }
            val alerts = report.layoutChanged.mapNotNull { id ->
                val r = health.rules[id] ?: return@mapNotNull null
                RuleAlert(id, appOfRule(id), r.recent.count { it != 'M' }, r.recent.length)
            }
            val captured = snap.inputs.transactions.count { it.occurredAt >= dayStart }
            return CaptureStatus(state, sources, alerts, report, captured)
        }

        fun appOfRule(id: String): String = when {
            id.contains("phonepe") -> "PhonePe"
            id.contains("gpay") -> "Google Pay"
            id.contains("paytm") -> "Paytm"
            id.contains("slice") -> "Slice"
            id.contains("bhim") -> "BHIM"
            id.contains("yono") || id.contains("sbi") -> "YONO SBI"
            else -> id.substringAfter('.').substringBefore('.').replaceFirstChar { it.uppercase() }
        }
    }
}
