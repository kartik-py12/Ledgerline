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
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.TodayView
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
data class PhonePrefs(val reducedMotion: Boolean = false, val speakAnswers: Boolean = true, val relayAllowed: Boolean = false, val appLock: Boolean = false)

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
    private val log: (String) -> Unit = {},
    private val newId: (prefix: String, name: String) -> String = { prefix, name -> "${prefix}_${MoneyFactsAdapters.slug(name)}_${java.util.UUID.randomUUID().toString().take(8)}" },
) : LedgerRepository, MoneyFacts {

    /** Everything a read needs, captured on the writer thread in one go. */
    data class Snapshot(
        val inputs: MoneyInputs,
        val txnById: Map<String, Transaction>,
        val evidenceByTxn: Map<String, List<Evidence>>,
        val wishes: List<Wish>,
        val loaded: Boolean,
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
                Snapshot(
                    inputs = b.moneyInputs(),
                    txnById = txns.associateBy { it.id },
                    evidenceByTxn = txns.associate { t -> t.id to b.ledger.evidenceOf(t.id).sortedBy { it.seenAt } },
                    wishes = b.store.wishes(),
                    loaded = true,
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
    override fun transaction(id: String): Transaction? = snap.txnById[id]
    override fun evidenceOf(txnId: String): List<Evidence> = snap.evidenceByTxn[txnId] ?: emptyList()
    override fun accounts(): List<Account> = snap.inputs.accounts
    override fun balances(): Map<String, Long> = model.balances(snap.inputs, now() + 1)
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
        return captureStatus(capture.state(n), capture.health(), permissions(), snap, model, n)
    }

    override fun hub(): HubStatus {
        val s = controller.snapshot.value
        return HubBridge.uiStatus(s.hub, env.macName(), s.insights.maxOfOrNull { it.createdAt }, controller.held.size(), receipt = lastReceipt)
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

    override fun addToGoal(txnId: String, goalId: String) = write("addToGoal") { b ->
        val t = b.ledger.transaction(txnId) ?: return@write
        b.edit(txnId, mapOf(TxnFields.GOAL to goalId), now())
        b.contribute(GoalContribution("contrib_txn_$txnId", goalId, t.amountPaise, now(), txnId, "From a payment"))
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
        val category = categories().firstOrNull { it.id == t.categoryId }?.name
        scope.launch {
            when (val r = sharing.share(t, groupId, category)) {
                // The link from payment to shared expense stays on the phone (the server never learns the payment).
                is SharingBridge.ShareResult.Queued -> r.expenseId?.let { id -> writer.write { it.edit(txnId, mapOf(TxnFields.SPLIT to id), now()) } }
                is SharingBridge.ShareResult.Refused -> log("split not shared: ${r.reason}")
            }
            bump()
        }
    }

    override fun updateSettings(s: AppSettings) {
        env.savePrefs(PhonePrefs(reducedMotion = s.reducedMotion, speakAnswers = s.speakAnswers, relayAllowed = s.relayAllowed, appLock = s.appLock))
        if (s.safetyBufferPaise != snap.inputs.settings.safetyBufferPaise && s.safetyBufferPaise >= 0) {
            write("buffer") { b -> b.store.setMoneySettings(b.store.moneySettings().copy(safetyBufferPaise = s.safetyBufferPaise)) }
        }
        bump()
    }

    /** The UI only ever sets OFF here (turn off Mac AI); other states come from the hub. */
    override fun setHubState(status: HubStatus) { if (status.state == UiHubState.OFF) turnOffMacAi() }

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
    // Validated here (bad input throws IllegalArgumentException before anything is queued), written
    // through the single writer to the LedgerBook, and shown with the next snapshot.

    override fun addAccount(name: String, kind: String, openingPaise: Long, last4: String?) {
        val a = MoneyFactsAdapters.account(newId("acc", name), name, MoneyFactsAdapters.kind(kind), openingPaise, last4, openingAt = now(), aliases = emptyList())
        write("addAccount") { it.upsertAccount(a) }
    }

    override fun updateAccount(id: String, name: String, kind: String, openingPaise: Long, last4: String?) {
        val k = MoneyFactsAdapters.kind(kind)
        MoneyFactsAdapters.account(id, name, k, openingPaise, last4, 0, emptyList()) // validate now
        write("updateAccount") { b ->
            val old = b.store.accounts().firstOrNull { it.id == id } ?: throw NoSuchElementException("no account $id")
            // openingAt stays: the opening balance still means "money there before this instant".
            b.upsertAccount(MoneyFactsAdapters.account(id, name, k, openingPaise, last4, old.openingAt, old.aliases).copy(archived = old.archived))
        }
    }

    /** Archives: past payments keep naming it; it leaves balances and pickers. */
    override fun deleteAccount(id: String) = write("deleteAccount") { b ->
        val old = b.store.accounts().firstOrNull { it.id == id } ?: return@write
        b.upsertAccount(old.copy(archived = true))
    }

    /** Replaces every income before it with this one (the app keeps one main income). */
    override fun setIncome(amountPaise: Long, schedule: String, nextDateIso: String) {
        require(amountPaise > 0) { "income must be more than zero" }
        val next = MoneyFactsAdapters.date(nextDateIso)
        val biweekly = schedule.trim().equals("biweekly", ignoreCase = true)
        val sched = if (biweekly) null else MoneyFactsAdapters.schedule(schedule, next)
        write("setIncome") { b ->
            b.store.inTransaction {
                val old = b.store.incomes()
                val main = old.firstOrNull()
                old.forEach { b.store.deleteIncome(it.id) }
                fun income(id: String, s: Schedule) = Income(id, main?.name ?: "Income", amountPaise, s, main?.accountId, main?.payerName)
                if (sched != null) b.store.upsertIncome(income(MAIN_INCOME, sched))
                else MoneyFactsAdapters.biweeklyDates(next).forEachIndexed { i, d -> b.store.upsertIncome(income("${MAIN_INCOME}_$i", Schedule.Once(d))) }
            }
        }
    }

    override fun addBill(name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?) {
        val bill = bill(newId("bill", name), name, amountPaise, schedule, nextDateIso, accountId)
        write("addBill") { it.store.upsertBill(bill) }
    }

    override fun updateBill(id: String, name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?) {
        val fresh = bill(id, name, amountPaise, schedule, nextDateIso, accountId)
        write("updateBill") { b ->
            val old = b.store.bills().firstOrNull { it.id == id } ?: throw NoSuchElementException("no bill $id")
            b.store.upsertBill(old.copy(name = fresh.name, amountPaise = fresh.amountPaise, schedule = fresh.schedule, accountId = fresh.accountId))
        }
    }

    override fun removeBill(id: String) = write("removeBill") { it.store.deleteBill(id) }

    private fun bill(id: String, name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?): Bill {
        require(name.isNotBlank()) { "a bill needs a name" }
        require(amountPaise > 0) { "a bill must be more than zero" }
        return Bill(id, name.trim(), amountPaise, MoneyFactsAdapters.schedule(schedule, MoneyFactsAdapters.date(nextDateIso)), accountId?.takeIf { it.isNotBlank() })
    }

    override fun addGoal(name: String, targetPaise: Long, dateIso: String?, reason: String?) {
        require(name.isNotBlank()) { "a goal needs a name" }
        require(targetPaise > 0) { "a goal needs an amount" }
        val date = dateIso?.takeIf { it.isNotBlank() }?.let(MoneyFactsAdapters::date)
        val id = newId("goal", name)
        val n = now()
        write("addGoal") { b ->
            val priority = (b.store.goals().filterNot { it.archived }.maxOfOrNull { it.priority } ?: 0) + 1
            b.store.upsertGoal(Goal(id, name.trim(), targetPaise, 0, date, priority, reason?.trim()?.ifEmpty { null }, createdAt = n))
        }
    }

    /** Keeps what is already saved, the priority and the emoji. */
    override fun updateGoal(id: String, name: String, targetPaise: Long, dateIso: String?, reason: String?) {
        require(name.isNotBlank()) { "a goal needs a name" }
        require(targetPaise > 0) { "a goal needs an amount" }
        val date = dateIso?.takeIf { it.isNotBlank() }?.let(MoneyFactsAdapters::date)
        write("updateGoal") { b ->
            val g = b.store.goals().firstOrNull { it.id == id } ?: throw NoSuchElementException("no goal $id")
            b.store.upsertGoal(g.copy(name = name.trim(), targetPaise = targetPaise, targetDate = date, reason = reason?.trim()?.ifEmpty { null }))
        }
    }

    override fun addWish(name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?) {
        val w = Wish(newId("wish", name), wishName(name), wishPrice(pricePaise), link?.trim()?.ifEmpty { null }, wantLevel, goalId?.takeIf { it.isNotBlank() }, now())
        write("addWish") { it.store.upsertWish(w) }
    }

    override fun updateWish(id: String, name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?) {
        require(wantLevel in 1..5) { "wantLevel must be 1..5" }
        val n = wishName(name); val p = wishPrice(pricePaise)
        write("updateWish") { b ->
            val w = b.store.wishes().firstOrNull { it.id == id } ?: throw NoSuchElementException("no wish $id")
            b.store.upsertWish(w.copy(name = n, pricePaise = p, wantLevel = wantLevel, goalId = goalId?.takeIf { it.isNotBlank() }, link = link?.trim()?.ifEmpty { null }))
        }
    }

    override fun markWishBought(id: String) {
        val marker = MoneyFactsAdapters.boughtMarker(now())
        write("markWishBought") { b ->
            val w = b.store.wishes().firstOrNull { it.id == id } ?: return@write
            if (w.boughtTxnId == null) b.store.upsertWish(w.copy(boughtTxnId = marker))
        }
    }

    private fun wishName(name: String) = name.trim().also { require(it.isNotEmpty()) { "a wish needs a name" } }
    private fun wishPrice(p: Long) = p.also { require(it > 0) { "a wish needs a price" } }

    /** Undoes [separate]: the evidence may match its payment again. */
    override fun unseparate(evidenceId: String) = write("unseparate") { it.unseparate(evidenceId) }

    /**
     * Not supported yet: LedgerBook can't retract evidence (it is the source of truth, and the SQL
     * store has no delete). Logged, never thrown, so an Undo tap can't crash the app; asked of core.
     */
    override fun removeQuickAdd(txnId: String) { log("removeQuickAdd: not supported until LedgerBook can retract manual evidence") }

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
        /** Id of the one main income ([setIncome]); a biweekly one is MAIN_INCOME_0..25. */
        const val MAIN_INCOME = "inc_main"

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
