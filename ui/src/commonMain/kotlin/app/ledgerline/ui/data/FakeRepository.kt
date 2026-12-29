package app.ledgerline.ui.data

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.CaptureState
import app.ledgerline.core.Category
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.MoneyFormat
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnFields
import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.goals.WishPlan
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.TodayView
import app.ledgerline.core.sample.SampleData
import app.ledgerline.core.sample.SampleMonth
import app.ledgerline.core.split.Expense
import app.ledgerline.core.split.Settlement
import app.ledgerline.core.split.SplitGroup
import app.ledgerline.core.split.SplitMember
import app.ledgerline.core.split.Splits
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.Schedule
import app.ledgerline.ui.Fmt
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import app.ledgerline.core.time.plusDays
import app.ledgerline.parse.health.HealthState
import app.ledgerline.parse.health.RuleStats
import app.ledgerline.parse.health.SourceStats
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * A [LedgerRepository] on the synthetic month ([SampleData.month]): a real [LedgerBook] (matcher,
 * money model, planner) under fake hub, insight and capture-health data. Used by previews,
 * screenshots and tests. Every name, VPA and number here is made up.
 */
class FakeRepository(
    private val sample: SampleMonth = SampleData.month(),
    /** Simulated Mac latency per stage, 0 in tests and screenshots. */
    private val stageDelayMillis: Long = 0,
    hub: HubStatus? = null,
    private var clock: Long = sample.now,
    /** Start with an empty ledger (first-run previews). */
    empty: Boolean = false,
) : LedgerRepository {
    private val _version = MutableStateFlow(0L)
    override val version: StateFlow<Long> = _version.asStateFlow()

    /**
     * The Mac's price check for a wish (the same record feeds the wishlist price, Ask and the Insights
     * card), so every screen shows one price. Null on the empty ledger.
     */
    val priceCheck: PriceCheck? = if (empty) null else PriceCheck("wish_glasses", 41_600_00, 44_300_00, sample.now - 3 * 60 * MIN)

    private var book: LedgerBook = if (empty) emptyBook() else seededMonth().book()
    override val model: MoneyModel get() = book.model

    private var hubStatus = hub ?: HubStatus(HubState.CONNECTED_LAN, lastInsightAt = sample.now - 50 * MIN)
    private var appSettings = AppSettings()
    private var manualSeq = 0
    private var settlementSeq = 0
    private val extraSettlements = ArrayList<Settlement>()
    private var health: HealthState = sampleHealth()
    private var perms = Permission.entries.map { PermissionStatus(it, granted = true) }

    /** A first run: nothing entered yet (no accounts, income, bills, goals or wishes). */
    private fun emptyBook(): LedgerBook {
        val s = sample.copy(accounts = emptyList(), evidence = emptyList(), edits = emptyList(), contributions = emptyList(), goals = emptyList(), wishes = emptyList(), incomes = emptyList(), bills = emptyList())
        return s.book()
    }

    /**
     * The sample month as the phone knows it at [SampleMonth.now]: no evidence from the future (a bank
     * statement line dated tomorrow can't have been seen yet), the credit card as a real account, and
     * the wishlist price updated by the Mac's price check.
     */
    private fun seededMonth(): SampleMonth = sample.copy(
        evidence = sample.evidence.filter { it.seenAt <= sample.now },
        accounts = sample.accounts + Account("acc_card", "SBI Card", AccountKind.CARD, "9012", listOf("sbi card"), openingBalancePaise = -3_240_00, spendable = false),
        wishes = sample.wishes.map { w -> if (w.id == priceCheck?.wishId) w.copy(pricePaise = priceCheck.pricePaise) else w },
    )

    private fun bump() { _version.value = _version.value + 1 }

    fun setNow(millis: Long) { clock = millis; bump() }
    fun setPermissions(list: List<PermissionStatus>) { perms = list; bump() }
    fun setHealth(h: HealthState) { health = h; bump() }

    /** Simulates a payment arriving from capture (for the new-payment toast). */
    fun simulateIncoming(e: Evidence) { book.ingest(e); bump() }

    override fun now(): Long = clock
    override fun inputs(): MoneyInputs = book.moneyInputs()
    override fun today(): TodayView = book.today(clock)
    override fun transactions(): List<Transaction> = book.ledger.transactions().sortedByDescending { it.occurredAt }
    override fun transaction(id: String): Transaction? = book.ledger.transaction(id)
    override fun evidenceOf(txnId: String): List<Evidence> = book.ledger.evidenceOf(txnId).sortedBy { it.seenAt }
    /** Archived (deleted) accounts are kept so old payments still name them; pickers filter them out. */
    override fun accounts(): List<Account> = book.store.accounts()
    override fun balances(): Map<String, Long> = book.model.balances(inputs(), clock + 1)
    override fun categories(): List<Category> = book.store.categories().ifEmpty { Categories.defaults }
    override fun goals(): List<Goal> = book.store.goals().filterNot { it.archived }.sortedWith(compareBy({ it.priority }, { it.id }))
    override fun wishPlans(): List<WishPlan> = book.wishlistPlan(clock)
    override fun canIAfford(name: String, pricePaise: Long): AffordAnswer = book.canIAfford(name, pricePaise, clock)

    override fun groups(): List<GroupData> {
        if (sample.evidence.isEmpty() || book.ledger.transactions().isEmpty()) return emptyList()
        val flat = sample.group
        val flatSettlements = sample.settlements + extraSettlements.filter { it.groupId == flat.id }
        val goa = SplitGroup("group_goa", "Goa trip", listOf(
            SplitMember("me", "Me", true), SplitMember("ravi", "Ravi Nair"), SplitMember("neha", "Neha Joshi"),
        ), sample.now - 20 * DAY)
        val goaExpenses = listOf(
            Expense.paidByOne("exp_stay", goa.id, "Homestay advance", 4_500_00, "ravi", goa.memberIds, at = sample.now - 6 * DAY),
            Expense.paidByOne("exp_train", goa.id, "Train tickets", 2_250_00, "me", goa.memberIds, at = sample.now - 4 * DAY),
            Expense.paidByOne("exp_snacks", goa.id, "Snacks for the ride", 600_00, "neha", goa.memberIds, at = sample.now - 2 * DAY),
        )
        val goaSettlements = extraSettlements.filter { it.groupId == goa.id }
        val vpas = mapOf("asha" to "asha.verma@okicici", "ravi" to "ravi.nair@okaxis", "neha" to "neha.joshi@ybl")
        return listOf(
            GroupData(flat, sample.expenses, flatSettlements, Splits.settleUp(flat, sample.expenses, flatSettlements), vpas),
            GroupData(goa, goaExpenses, goaSettlements, Splits.settleUp(goa, goaExpenses, goaSettlements), vpas),
        )
    }

    override fun capture(): CaptureStatus {
        val report = health.report(clock)
        val dayStart = book.model.days.startOf(book.model.days.dateOf(clock))
        val todayEvidence = book.ledger.evidence().filter { it.seenAt >= dayStart }
        val sources = listOf(Source.ACCESSIBILITY, Source.NOTIFICATION, Source.GMAIL).map { src ->
            val granted = perms.firstOrNull { it.permission == permissionFor(src) }?.granted ?: true
            SourceHealth(src.name, report.lastSeen[src.name], todayEvidence.count { it.source == src }, src.name in report.staleSources || !granted, granted)
        } + statementsHealth(todayEvidence.count { it.source == Source.ACCOUNT_AGGREGATOR })
        val alerts = report.layoutChanged.map { id ->
            val r = health.rules.getValue(id)
            RuleAlert(id, appOfRule(id), r.recent.count { it != 'M' }, r.recent.length)
        }
        val captured = book.ledger.transactions().count { it.occurredAt >= dayStart }
        return CaptureStatus(book.store.captureState(), sources, alerts, report, captured)
    }

    /**
     * Bank statements (account aggregator): connected exactly when statement lines exist, so Capture
     * and the Accounts coverage grid read the same fact.
     */
    private fun statementsHealth(today: Int): SourceHealth {
        val last = book.ledger.evidence().filter { it.source == Source.ACCOUNT_AGGREGATOR && it.seenAt <= clock }.maxOfOrNull { it.seenAt }
        return SourceHealth(Source.ACCOUNT_AGGREGATOR.name, last, today, stale = false, permissionGranted = last != null)
    }

    private fun permissionFor(s: Source) = when (s) {
        Source.ACCESSIBILITY -> Permission.ACCESSIBILITY
        Source.NOTIFICATION -> Permission.NOTIFICATIONS
        else -> Permission.GMAIL
    }

    private fun appOfRule(id: String) = when {
        id.contains("phonepe") -> "PhonePe"
        id.contains("gpay") -> "Google Pay"
        id.contains("paytm") -> "Paytm"
        id.contains("slice") -> "Slice"
        id.contains("yono") || id.contains("sbi") -> "YONO SBI"
        else -> id
    }

    private fun sampleHealth(): HealthState = HealthState(
        sources = mapOf(
            Source.ACCESSIBILITY.name to SourceStats(lastSeenAt = clock - 2 * MIN, lastEvidenceAt = clock - 51 * MIN, events = 412, evidence = 96),
            Source.NOTIFICATION.name to SourceStats(lastSeenAt = clock - 6 * MIN, lastEvidenceAt = clock - 51 * MIN, events = 1_204, evidence = 131),
            Source.GMAIL.name to SourceStats(lastSeenAt = clock - 35 * MIN, lastEvidenceAt = clock - 4 * 60 * MIN, events = 88, evidence = 41),
        ),
        rules = mapOf(
            "screen.slice.paid" to RuleStats(matched = 58, recent = "MMMMMMMMMM", lastMatchAt = clock - 51 * MIN),
            "screen.phonepe.success" to RuleStats(matched = 21, rescued = 2, failed = 2, recent = "MMMMMMMRFR", lastMatchAt = clock - 3 * DAY, lastFailAt = clock - 4 * 60 * MIN),
            "notif.sbi.debit" to RuleStats(matched = 77, recent = "MMMMMMMMMM", lastMatchAt = clock - 6 * MIN),
        ),
    )

    override fun hub(): HubStatus = hubStatus
    override fun setHubState(status: HubStatus) { hubStatus = status; bump() }

    override fun insights(): List<InsightCard> {
        if (book.ledger.transactions().isEmpty() || hubStatus.state == HubState.NOT_SET_UP || hubStatus.state == HubState.OFF) return emptyList()
        val today = today()
        val food = book.model.spendByCategory(inputs(), today.date.plusDays(-6), today.date.plusDays(1))[Categories.FOOD] ?: 0L
        val morning = book.model.days.at(today.date, 8, 0)
        return listOf(
            InsightCard("ins_digest", InsightKind.DIGEST, "No spending yesterday",
                "Saturday stayed at zero, your second no-spend day this month. Today you can spend ${MoneyFormat.wholeRupees(today.safeToSpendTodayPaise)} and keep every plan on track.",
                listOf(InsightNumber("Safe to spend today", today.safeToSpendTodayPaise)), morning, morning),
            InsightCard("ins_food", InsightKind.TREND, "Food is running warm this week",
                "Seven days of food and drinks came to ${MoneyFormat.wholeRupees(food)}, mostly small canteen and chai payments. Two home-cooked days would bring it back to your usual week.",
                listOf(InsightNumber("Food, last 7 days", food), InsightNumber("Usual week", 1_150_00)), clock - 50 * MIN, clock - 50 * MIN, Confidence.MEDIUM),
        ) + listOfNotNull(priceCheck?.let { pc ->
            val wish = book.store.wishes().firstOrNull { it.id == pc.wishId }
            val drop = Fmt.percent(pc.wasPaise - pc.pricePaise, pc.wasPaise)
            InsightCard("ins_wish", InsightKind.WISH, "${wish?.name ?: "Your wish"} dropped $drop%",
                "Three big stores list them at about ${MoneyFormat.wholeRupees(pc.pricePaise)} now, down from ${MoneyFormat.wholeRupees(pc.wasPaise)}. Your wishlist uses the new price.",
                listOf(InsightNumber("New price", pc.pricePaise), InsightNumber("Was", pc.wasPaise)), pc.at, pc.at, Confidence.MEDIUM)
        }) + listOf(
            InsightCard("ins_goa", InsightKind.GOAL, "Goa trip is on track",
                "${today.streakDays} days in a row you set aside the daily amount. Keep it up and the trip is fully funded by ${goals().firstOrNull { it.id == "goal_goa" }?.targetDate?.let { Fmt.shortDate(it) } ?: "its date"}.",
                listOf(InsightNumber("Saved", goals().firstOrNull { it.id == "goal_goa" }?.savedPaise ?: 0)), morning, morning),
            InsightCard("ins_old", InsightKind.TIP, "Netflix renews on the 15th",
                "Your Slice balance covered it last month. Nothing to do.", emptyList(), clock - 26 * 60 * MIN, clock - 26 * 60 * MIN, stale = true),
        )
    }

    override fun permissions(): List<PermissionStatus> = perms
    override fun settings(): AppSettings = appSettings
    override fun updateSettings(s: AppSettings) { appSettings = s; bump() }

    override fun confirm(txnId: String) { book.confirm(txnId, clock); bump() }
    override fun separate(evidenceId: String) { book.separate(evidenceId); bump() }
    override fun edit(txnId: String, changes: Map<String, String?>) { book.edit(txnId, changes, clock); bump() }

    override fun addToGoal(txnId: String, goalId: String) {
        val t = transaction(txnId) ?: return
        book.edit(txnId, mapOf(TxnFields.GOAL to goalId), clock)
        book.contribute(GoalContribution("contrib_txn_$txnId", goalId, t.amountPaise, clock, txnId, "From a payment"))
        bump()
    }

    override fun contribute(goalId: String, amountPaise: Long) {
        book.contribute(GoalContribution("contrib_manual_${++manualSeq}_$clock", goalId, amountPaise, clock, null, "Put aside"))
        bump()
    }

    override fun pauseCapture(durationMillis: Long) { book.setCaptureState(book.store.captureState().pause(clock, durationMillis)); bump() }
    override fun resumeCapture() { book.setCaptureState(book.store.captureState().resume()); bump() }
    override fun setQuiet(app: String, quiet: Boolean) {
        val s: CaptureState = book.store.captureState()
        book.setCaptureState(if (quiet) s.quiet(app) else s.unquiet(app)); bump()
    }

    override fun recordSettlement(groupId: String, from: String, to: String, amountPaise: Long) {
        extraSettlements += Settlement("settle_${++settlementSeq}", groupId, from, to, amountPaise, clock)
        bump()
    }

    // ---- money facts (forms) ----

    private var seq = 0
    private fun newId(prefix: String, name: String) = "${prefix}_${name.lowercase().filter { it.isLetterOrDigit() }.take(16)}_${++seq}"

    override fun addAccount(name: String, kind: String, openingPaise: Long, last4: String?) {
        val k = accountKind(kind)
        book.upsertAccount(Account(newId("acc", name), name.trim(), k, last4, listOf(name.trim().lowercase()), openingPaise, openingAt = clock, spendable = k != AccountKind.CARD))
        bump()
    }

    override fun updateAccount(id: String, name: String, kind: String, openingPaise: Long, last4: String?) {
        val a = book.store.accounts().firstOrNull { it.id == id } ?: throw NoSuchElementException("no account $id")
        val k = accountKind(kind)
        book.upsertAccount(a.copy(name = name.trim(), kind = k, last4 = last4, openingBalancePaise = openingPaise, spendable = k != AccountKind.CARD,
            aliases = (a.aliases + name.trim().lowercase()).distinct()))
        bump()
    }

    override fun deleteAccount(id: String) {
        val a = book.store.accounts().firstOrNull { it.id == id } ?: return
        book.upsertAccount(a.copy(archived = true)); bump()
    }

    override fun setIncome(amountPaise: Long, schedule: String, nextDateIso: String) {
        val next = LocalDate.parse(nextDateIso)
        val old = book.store.incomes()
        val main = old.firstOrNull()
        book.store.inTransaction {
            old.forEach { book.store.deleteIncome(it.id) }
            // Schedule has no "every two weeks" yet (asked of shared/core): until then a biweekly income is a
            // run of one-off dates, a year ahead, which the money model reads the same way.
            if (schedule == "biweekly") (0 until 26).forEach { i ->
                book.store.upsertIncome(Income("inc_main_$i", main?.name ?: "Income", amountPaise, Schedule.Once(next.plusDays(14 * i)), main?.accountId, main?.payerName))
            } else book.store.upsertIncome(Income("inc_main", main?.name ?: "Income", amountPaise, scheduleOf(schedule, next), main?.accountId, main?.payerName))
        }
        bump()
    }

    override fun addBill(name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?) {
        book.store.upsertBill(Bill(newId("bill", name), name.trim(), amountPaise, scheduleOf(schedule, LocalDate.parse(nextDateIso)), accountId)); bump()
    }

    override fun updateBill(id: String, name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?) {
        val b = book.store.bills().firstOrNull { it.id == id } ?: throw NoSuchElementException("no bill $id")
        book.store.upsertBill(b.copy(name = name.trim(), amountPaise = amountPaise, schedule = scheduleOf(schedule, LocalDate.parse(nextDateIso)), accountId = accountId)); bump()
    }

    override fun removeBill(id: String) { book.store.deleteBill(id); bump() }

    override fun addGoal(name: String, targetPaise: Long, dateIso: String?, reason: String?) {
        val priority = (book.store.goals().filterNot { it.archived }.maxOfOrNull { it.priority } ?: 0) + 1
        book.store.upsertGoal(Goal(newId("goal", name), name.trim(), targetPaise, 0, dateIso?.let(LocalDate::parse), priority, reason?.trim()?.ifEmpty { null }, createdAt = clock)); bump()
    }

    override fun updateGoal(id: String, name: String, targetPaise: Long, dateIso: String?, reason: String?) {
        val g = book.store.goals().firstOrNull { it.id == id } ?: throw NoSuchElementException("no goal $id")
        book.store.upsertGoal(g.copy(name = name.trim(), targetPaise = targetPaise, targetDate = dateIso?.let(LocalDate::parse), reason = reason?.trim()?.ifEmpty { null })); bump()
    }

    override fun addWish(name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?) {
        book.store.upsertWish(Wish(newId("wish", name), name.trim(), pricePaise, link, wantLevel, goalId, clock)); bump()
    }

    override fun updateWish(id: String, name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?) {
        val w = book.store.wishes().firstOrNull { it.id == id } ?: throw NoSuchElementException("no wish $id")
        book.store.upsertWish(w.copy(name = name.trim(), pricePaise = pricePaise, wantLevel = wantLevel, goalId = goalId, link = link)); bump()
    }

    override fun markWishBought(id: String) {
        val w = book.store.wishes().firstOrNull { it.id == id } ?: return
        book.store.upsertWish(w.copy(boughtTxnId = "bought_by_hand_$clock")); bump()
    }

    /** Every wish, bought ones included (the forms edit them). */
    fun wishes(): List<Wish> = book.store.wishes()

    override fun unseparate(evidenceId: String) { book.unseparate(evidenceId); bump() }

    override val quickAddUndoable: Boolean get() = true

    override fun removeQuickAdd(txnId: String) {
        val manual = book.ledger.evidenceOf(txnId).filter { it.source == Source.MANUAL }.map { it.id }.toSet()
        if (manual.isEmpty()) return
        // LedgerBook has no evidence delete (evidence is the source of truth); a preview rebuilds the book without it.
        val old = book.store
        val fresh = InMemoryLedgerStore()
        fresh.inTransaction {
            old.accounts().forEach(fresh::upsertAccount); old.categories().forEach(fresh::upsertCategory); old.rules().forEach(fresh::upsertRule)
            old.goals().forEach(fresh::upsertGoal); old.wishes().forEach(fresh::upsertWish); old.contributions().forEach { fresh.insertContribution(it) }
            old.bills().forEach(fresh::upsertBill); old.incomes().forEach(fresh::upsertIncome)
            old.evidence().filterNot { it.id in manual }.forEach { fresh.insertEvidence(it) }
            old.edits().forEach(fresh::insertEdit); old.separated().forEach { fresh.setSeparated(it, true) }
            fresh.setCaptureState(old.captureState()); fresh.setMoneySettings(old.moneySettings())
        }
        book = LedgerBook(fresh, book.config)
        bump()
    }

    private fun accountKind(kind: String): AccountKind = AccountKind.entries.firstOrNull { it.name.equals(kind, true) } ?: throw IllegalArgumentException("unknown account kind $kind")

    private fun scheduleOf(schedule: String, next: LocalDate): Schedule = when (schedule) {
        "monthly" -> Schedule.Monthly(next.day)
        "weekly" -> Schedule.Weekly(next.dayOfWeek.isoDayNumber)
        "biweekly" -> Schedule.Weekly(next.dayOfWeek.isoDayNumber) // bills: no fortnightly Schedule yet; see setIncome
        "once" -> Schedule.Once(next)
        else -> throw IllegalArgumentException("unknown schedule $schedule")
    }

    override suspend fun ask(question: String, onStage: (AskStage) -> Unit): AskOutcome {
        QuickAdd.parse(question)?.let { p ->
            val acc = accounts().firstOrNull { a -> p.account != null && (a.name.contains(p.account, true) || a.aliases.any { it.equals(p.account, true) }) }
            val id = "manual_${++manualSeq}_$clock"
            book.ingest(Evidence(id, Source.MANUAL, "manual:$id", Direction.DEBIT, p.amountPaise, "INR", acc?.name, p.what, null, null, clock, clock, app = "ledgerline", parserVersion = "quickadd-1"))
            bump()
            val txnId = book.ledger.transactionForEvidence(id)?.id ?: id
            return AskOutcome.QuickAdded(question, p.amountPaise, p.what, acc?.name ?: p.account, txnId)
        }
        val state = hubStatus.state
        if (!state.canAnswer) {
            return if (state.queuesAsks) AskOutcome.Held(question, state)
            else AskOutcome.Failed(question, "The Mac assistant can't answer right now.")
        }
        onStage(AskStage.READING_LEDGER); delay(stageDelayMillis)
        val q = question.lowercase()
        val wish = wishPlans().firstOrNull { q.contains(it.wish.name.lowercase().substringBefore(' ')) }
        val web = state != HubState.DEGRADED_WEB
        if (wish != null || q.contains("afford") || q.contains("buy")) {
            if (web) { onStage(AskStage.SEARCHING_WEB); delay(stageDelayMillis) }
            val name = wish?.wish?.name ?: "Smart glasses"
            // One price everywhere: the wishlist already carries the Mac's price check, so Ask, Goals and
            // the watch quote the same plan. Without web, the answer says it used the list price.
            val price = wish?.wish?.pricePaise ?: priceCheck?.pricePaise ?: 44_300_00
            val a = wish?.answer ?: canIAfford(name, price)
            onStage(AskStage.WRITING); delay(stageDelayMillis)
            val speech = when (a.lane) {
                Lane.BUY_NOW -> "Yes. You can buy the ${name.lowercase()} now and still cover rent and your buffer."
                Lane.PLAN -> "Not today. Put aside about ${spoken(a.dailySetAsidePaise ?: 0)} a day and they're yours by ${a.readyBy?.let { MoneyModel.shortDate(it) }}."
                Lane.SOMEDAY -> "Not yet. At your current pace that's more than six months away."
            }
            val daily = a.dailySetAsidePaise?.let { InsightNumber("Set aside a day", it, " a day") }
            val nums = buildList {
                add(InsightNumber(if (web && wish?.wish?.id == priceCheck?.wishId) "Best price found" else "Price on your list", price))
                add(InsightNumber("Free cash now", today().freeCashNowPaise.coerceAtLeast(0)))
                daily?.let(::add)
            }
            // The card's words come from the same AffordCopy as Goals, so both quote one plan against Today's number.
            val plans = wishPlans()
            val ahead = plans.firstOrNull { it.answer.lane == Lane.PLAN && it.wish.name != name }
            val t0 = today()
            val display = app.ledgerline.ui.state.AffordCopy.reason(a, t0.safeToSpendTodayPaise, t0.date, if (a.lane == Lane.SOMEDAY) canIAfford(name, price) else a, ahead?.answer, ahead?.wish?.name)
            return AskOutcome.Answer(question, speech, display, nums, true, clock, web, app.ledgerline.ui.state.AffordCopy.verdict(a.lane), daily ?: nums.first(),
                WishRef(name, price, wish != null, a.dailySetAsidePaise, a.readyBy?.toString()))
        }
        onStage(AskStage.WRITING); delay(stageDelayMillis)
        val t = today()
        val food = book.model.spendByCategory(inputs(), t.date.plusDays(-6), t.date.plusDays(1))[Categories.FOOD] ?: 0L
        return if (q.contains("food") || q.contains("eat")) {
            AskOutcome.Answer(question, "About ${spoken(food)} on food this week, a little above your usual.",
                "Food and drinks came to ${MoneyFormat.wholeRupees(food)} over the last seven days, most of it chai and canteen.",
                listOf(InsightNumber("Food, last 7 days", food)), true, clock)
        } else {
            AskOutcome.Answer(question, "You can spend about ${spoken(t.leftTodayPaise.coerceAtLeast(0))} more today.",
                "Safe to spend today is ${MoneyFormat.wholeRupees(t.safeToSpendTodayPaise)}; you've spent ${MoneyFormat.wholeRupees(t.spentTodayPaise)} so far.",
                listOf(InsightNumber("Left today", t.leftTodayPaise)), true, clock)
        }
    }

    private fun spoken(paise: Long): String {
        val r = paise / 100
        val rounded = when { r >= 10_000 -> (r + 500) / 1000 * 1000; r >= 1_000 -> (r + 50) / 100 * 100; r >= 100 -> (r + 5) / 10 * 10; else -> r }
        return "${MoneyFormat.group(rounded.toString())} rupees"
    }

    companion object {
        const val MIN = 60_000L
        const val DAY = 86_400_000L
    }
}

/** The Mac's latest price check for one wish: [pricePaise] now, [wasPaise] before, seen at [at]. */
data class PriceCheck(val wishId: String, val pricePaise: Long, val wasPaise: Long, val at: Long)
