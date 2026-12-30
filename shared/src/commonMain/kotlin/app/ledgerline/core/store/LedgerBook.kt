package app.ledgerline.core.store

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.Evidence
import app.ledgerline.core.IngestResult
import app.ledgerline.core.Ledger
import app.ledgerline.core.LedgerChanges
import app.ledgerline.core.MatchConfig
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnFields
import app.ledgerline.core.category.Categories
import app.ledgerline.core.category.CategoryRules
import app.ledgerline.core.category.RuleOrigin
import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Goals
import app.ledgerline.core.goals.Planner
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.goals.WishPlan
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.TodayView
import app.ledgerline.parse.reader.BalanceReading
import kotlinx.datetime.TimeZone

/**
 * The app-facing facade: a [Ledger] kept in step with a [LedgerStore]. Opening a book rebuilds the
 * ledger from stored evidence and user intent and rewrites the derived transaction table, so the
 * table can never drift from the evidence. Every write persists evidence or intent first, then the
 * ledger's changed rows, inside one store transaction.
 */
class LedgerBook(
    val store: LedgerStore,
    val config: MatchConfig = MatchConfig(),
    zone: TimeZone = TimeZone.of(app.ledgerline.core.time.Days.DEFAULT_ZONE),
) {
    val model = MoneyModel(zone)
    var rules: CategoryRules = CategoryRules.withLearned(store.rules().filter { it.origin == RuleOrigin.LEARNED })
        private set
    val ledger: Ledger = Ledger.rebuild(store.evidence(), store.accounts(), store.edits(), store.separated(), config, rules, store.txnIdentities(), store.suggestedCategories())

    init {
        if (store.categories().isEmpty()) store.inTransaction { Categories.defaults.forEach { store.upsertCategory(it) } }
        store.inTransaction {
            store.replaceTransactions(ledger.transactions())
            // The table now equals the ledger; keep any ids the rebuild had to hand out (first open of an older book).
            val drained = ledger.drainChanges()
            store.applyChanges(LedgerChanges(emptyList(), emptyList(), drained.identities, drained.removedIdentities))
        }
    }

    fun ingest(e: Evidence): IngestResult = store.inTransaction {
        val r = ledger.ingest(e)
        if (r is IngestResult.Duplicate) {
            // The ledger keeps the earliest-seen copy of a (source, sourceRef); mirror a replacement.
            val kept = ledger.canonicalEvidence(e.source, e.sourceRef)
            if (kept != null && kept.id == e.id && store.evidenceByKey(e.source, e.sourceRef)?.id != e.id) store.replaceEvidence(e)
        } else {
            store.insertEvidence(e)
        }
        store.applyChanges(ledger.drainChanges())
        r
    }

    fun ingestAll(evidence: Iterable<Evidence>): List<IngestResult> = evidence.map { ingest(it) }

    /**
     * Takes back what the owner typed in for a payment (Undo on a quick add): its [Source.MANUAL]
     * evidence is deleted. A payment only typed in goes; one that capture has also seen stays, under
     * the same id, with just the captured evidence. Captured evidence is never removed, so a payment
     * with no manual evidence is refused.
     */
    fun removeManual(txnId: String): SaveResult<Unit> = store.inTransaction {
        val t = ledger.resolve(txnId) ?: return@inTransaction SaveResult.Invalid(listOf(Problem("txnId", "That payment no longer exists.")))
        val manual = ledger.evidenceOf(t.id).filter { it.source == Source.MANUAL }
        if (manual.isEmpty()) return@inTransaction SaveResult.Invalid(listOf(Problem("txnId", "Only a payment you added yourself can be removed.")))
        for (e in manual) {
            ledger.retract(e.id)
            store.deleteEvidence(e.id)
            store.setSeparated(e.id, false)
        }
        store.applyChanges(ledger.drainChanges())
        SaveResult.Ok(Unit)
    }

    /** Applies a user edit; a category change also teaches the category rules. */
    fun edit(txnId: String, changes: Map<String, String?>, at: Long = 0): Transaction = store.inTransaction {
        val before = ledger.transaction(txnId) ?: throw NoSuchElementException("no transaction $txnId")
        ledger.edit(txnId, changes, at)
        store.insertEdit(ledger.edits().last())
        if (TxnFields.CATEGORY in changes) {
            val cat = changes[TxnFields.CATEGORY]
            if (cat != null) {
                val learned = rules.learnFrom(before, cat, at)
                val old = rules.rules.associateBy { it.id }
                for (r in learned.learned()) if (old[r.id] != r) store.upsertRule(r)
                rules = learned
                ledger.recategorize(rules)
            }
        }
        store.applyChanges(ledger.drainChanges())
        ledger.transaction(txnId)!!
    }

    /**
     * Keeps the categories the assistant chose ([chosen]: txn id to category id). They only fill blanks and
     * teach no rule, so a wrong one is undone by one edit. Returns how many payments changed.
     */
    fun suggestCategories(chosen: Map<String, String>): Int = store.inTransaction {
        val known = store.categories().mapTo(HashSet()) { it.id }
        val all = store.suggestedCategories().filterKeys { ledger.transaction(it) != null } +
            chosen.filter { (id, cat) -> cat in known && ledger.transaction(id) != null }
        store.setSuggestedCategories(all)
        ledger.suggest(all)
        val changes = ledger.drainChanges()
        store.applyChanges(changes)
        changes.upserted.size
    }

    fun confirm(txnId: String, at: Long = 0): Transaction = store.inTransaction {
        val t = ledger.confirm(txnId, at)
        store.insertEdit(ledger.edits().last())
        store.applyChanges(ledger.drainChanges())
        t
    }

    fun separate(evidenceId: String): Transaction = store.inTransaction {
        val t = ledger.separate(evidenceId)
        store.setSeparated(evidenceId, true)
        store.applyChanges(ledger.drainChanges())
        t
    }

    fun unseparate(evidenceId: String) = store.inTransaction {
        ledger.unseparate(evidenceId)
        store.setSeparated(evidenceId, false)
        store.applyChanges(ledger.drainChanges())
    }

    /** Low-level: writes an account as given (no checks). Prefer [addAccount] and [updateAccount]. */
    fun upsertAccount(a: Account) = store.inTransaction {
        store.upsertAccount(a)
        ledger.updateAccounts(store.accounts())
        store.applyChanges(ledger.drainChanges())
    }

    /** Low-level: records a contribution and updates its goal's saved amount; a repeated id is ignored. */
    fun contribute(c: GoalContribution): Goal = store.inTransaction {
        val goal = store.goals().firstOrNull { it.id == c.goalId } ?: throw NoSuchElementException("no goal ${c.goalId}")
        if (!store.insertContribution(c)) return@inTransaction goal
        val updated = Goals.apply(goal, c)
        store.upsertGoal(updated)
        updated
    }

    // ---- accounts ----------------------------------------------------------------------------

    /**
     * Adds an account with its balance as of [now] (earlier payments are already in that balance).
     * The first spendable account becomes the default for payments whose account is unknown.
     */
    fun addAccount(d: AccountDraft, now: Long): SaveResult<Account> = store.inTransaction {
        val live = store.accounts().filterNot { it.archived }
        val problems = Validate.account(d, live, editingId = null)
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val a = Account(
            id = Ids.unique("acct", d.name, store.accounts().map { it.id }.toSet()),
            name = d.name.trim(), kind = d.kind, last4 = d.last4?.trim()?.ifEmpty { null }, aliases = Validate.cleanAliases(d.aliases),
            openingBalancePaise = Validate.storedBalance(d), openingAt = now, spendable = d.spendable ?: (d.kind != AccountKind.CARD),
        )
        writeAccount(a)
        val settings = store.moneySettings()
        if (a.spendable && (settings.defaultAccountId == null || live.none { it.id == settings.defaultAccountId })) {
            store.setMoneySettings(settings.copy(defaultAccountId = a.id))
        }
        SaveResult.Ok(a)
    }

    /**
     * Updates an account. A changed balance means "this is the balance now": it becomes the opening
     * balance as of [now], and earlier payments stop moving it.
     */
    fun updateAccount(id: String, d: AccountDraft, now: Long): SaveResult<Account> = store.inTransaction {
        val old = store.accounts().firstOrNull { it.id == id && !it.archived }
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That account no longer exists.")))
        val problems = Validate.account(d, store.accounts().filterNot { it.archived }, editingId = id)
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val balance = Validate.storedBalance(d)
        val current = model.balances(moneyInputs(), now + 1)[id] ?: old.openingBalancePaise
        val a = old.copy(
            name = d.name.trim(), kind = d.kind, last4 = d.last4?.trim()?.ifEmpty { null }, aliases = Validate.cleanAliases(d.aliases),
            spendable = d.spendable ?: (d.kind != AccountKind.CARD),
        ).let { if (d.balanceStated || balance != current) it.copy(openingBalancePaise = balance, openingAt = now) else it }
        writeAccount(a)
        // The owner looked at this account and saved it: a gap found before is settled.
        dropCheck(id)
        // A payment from an unknown account never lands on money set aside.
        val settings = store.moneySettings()
        if (!a.spendable && settings.defaultAccountId == id) store.setMoneySettings(settings.copy(defaultAccountId = firstSpendable()))
        SaveResult.Ok(a)
    }

    /**
     * Removes an account. One that payments, bills or income still point at is archived instead (its
     * history stays); the default account moves to another spendable account.
     */
    fun deleteAccount(id: String): SaveResult<Unit> = store.inTransaction {
        val old = store.accounts().firstOrNull { it.id == id }
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That account no longer exists.")))
        dropCheck(id)
        val used = ledger.transactions().any { it.accountId == id } || store.bills().any { it.accountId == id } || store.incomes().any { it.accountId == id }
        if (used) {
            store.upsertAccount(old.copy(archived = true))
        } else {
            store.deleteAccount(id)
        }
        ledger.updateAccounts(store.accounts())
        store.applyChanges(ledger.drainChanges())
        val settings = store.moneySettings()
        if (settings.defaultAccountId == id) {
            store.setMoneySettings(settings.copy(defaultAccountId = firstSpendable()))
        }
        SaveResult.Ok(Unit)
    }

    // ---- balances read from the bank's own app -----------------------------------------------

    /**
     * Takes a balance the bank's app showed. It is right about how much is there, so the account is
     * set to it, except that a rounded reading (whole rupees) which agrees with the balance worked out
     * here leaves the more exact one alone. False when it says nothing new: an older reading than one
     * already taken, an unsure one that doesn't agree, or an account that isn't there or is a card.
     */
    fun applyBalanceReading(r: BalanceReading): Boolean = store.inTransaction {
        val a = store.accounts().firstOrNull { it.id == r.accountId && !it.archived && it.kind != AccountKind.CARD } ?: return@inTransaction false
        val last = store.balanceChecks().firstOrNull { it.accountId == a.id }
        if (r.at < a.openingAt || (last != null && r.at <= last.at)) return@inTransaction false
        val inputs = moneyInputs()
        val expected = model.balances(inputs, r.at)[a.id] ?: return@inTransaction false
        if (!r.sure) {
            // The same figure from two sides is right, however unclear the picture was. Any other figure proves nothing.
            if (isGap(r.paise - expected)) return@inTransaction false
            return@inTransaction confirmBalance(a, last, expected, r.at, inputs)
        }
        val next = BalanceCheck(a.id, last?.basePaise ?: a.openingBalancePaise, last?.baseAt ?: a.openingAt, r.paise, r.at, r.exact)
        val agrees = !isGap(r.paise - expected)
        if (r.exact || !agrees) writeAccount(a.copy(openingBalancePaise = r.paise, openingAt = r.at))
        val settled = !isGap(gapOf(next, inputs))
        val holds = if (r.exact || !agrees) r.paise else expected
        saveCheck(if (settled) next.copy(basePaise = holds, baseAt = r.at) else next)
        true
    }

    private fun confirmBalance(a: Account, last: BalanceCheck?, expected: Long, at: Long, inputs: MoneyInputs): Boolean {
        val next = BalanceCheck(a.id, last?.basePaise ?: a.openingBalancePaise, last?.baseAt ?: a.openingAt, expected, at, exact = false)
        saveCheck(if (isGap(gapOf(next, inputs))) next else next.copy(basePaise = expected, baseAt = at))
        return true
    }

    private fun saveCheck(c: BalanceCheck) = store.setBalanceChecks(store.balanceChecks().filterNot { it.accountId == c.accountId } + c)

    /** The latest reading of each account that has one. */
    fun balanceChecks(): Map<String, BalanceCheck> = store.balanceChecks().associateBy { it.accountId }

    /**
     * Accounts whose bank showed a different balance than the payments seen add up to: reading minus
     * expected, so negative means money left that no payment here explains. Worked out from the
     * payments known now, so a late one closes its gap.
     */
    fun balanceGaps(): Map<String, Long> {
        val checks = store.balanceChecks()
        if (checks.isEmpty()) return emptyMap()
        val inputs = moneyInputs()
        return checks.associate { it.accountId to gapOf(it, inputs) }.filterValues(::isGap)
    }

    private fun isGap(paise: Long) = kotlin.math.abs(paise) >= BalanceCheck.SLACK_PAISE

    private fun gapOf(c: BalanceCheck, inputs: MoneyInputs): Long {
        val fromBase = inputs.copy(accounts = inputs.accounts.map { if (it.id == c.accountId) it.copy(openingBalancePaise = c.basePaise, openingAt = c.baseAt) else it })
        return c.paise - (model.balances(fromBase, c.at)[c.accountId] ?: c.paise)
    }

    private fun dropCheck(id: String) = store.balanceChecks().let { all -> if (all.any { it.accountId == id }) store.setBalanceChecks(all.filterNot { it.accountId == id }) }

    private fun firstSpendable(): String? = store.accounts().firstOrNull { !it.archived && it.spendable }?.id

    private fun writeAccount(a: Account) {
        store.upsertAccount(a)
        ledger.updateAccounts(store.accounts())
        store.applyChanges(ledger.drainChanges())
    }

    // ---- income and bills --------------------------------------------------------------------

    /** Sets (adds or replaces) an expected income. [now] dates the check that [IncomeDraft.nextDate] is not past. */
    fun setIncome(d: IncomeDraft, now: Long, id: String = MAIN_INCOME_ID): SaveResult<Income> = store.inTransaction {
        val problems = Validate.income(d, model.days.dateOf(now), store.accounts())
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val i = Income(id, d.name.trim().ifEmpty { "Income" }, d.amountPaise, Validate.schedule(d.cadence, d.nextDate), d.accountId,
            d.payerName?.trim()?.ifEmpty { null })
        store.upsertIncome(i)
        SaveResult.Ok(i)
    }

    fun removeIncome(id: String = MAIN_INCOME_ID): SaveResult<Unit> = store.inTransaction {
        if (store.incomes().none { it.id == id }) return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That income no longer exists.")))
        store.deleteIncome(id)
        SaveResult.Ok(Unit)
    }

    fun addBill(d: BillDraft, now: Long): SaveResult<Bill> = store.inTransaction {
        val problems = Validate.bill(d, model.days.dateOf(now), store.accounts(), store.categories().ifEmpty { Categories.defaults })
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val b = billOf(Ids.unique("bill", d.name, store.bills().map { it.id }.toSet()), d)
        store.upsertBill(b)
        SaveResult.Ok(b)
    }

    fun updateBill(id: String, d: BillDraft, now: Long): SaveResult<Bill> = store.inTransaction {
        val old = store.bills().firstOrNull { it.id == id }
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That bill no longer exists.")))
        val problems = Validate.bill(d, model.days.dateOf(now), store.accounts(), store.categories().ifEmpty { Categories.defaults })
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val b = billOf(old.id, d).copy(active = old.active)
        store.upsertBill(b)
        SaveResult.Ok(b)
    }

    fun removeBill(id: String): SaveResult<Unit> = store.inTransaction {
        if (store.bills().none { it.id == id }) return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That bill no longer exists.")))
        store.deleteBill(id)
        SaveResult.Ok(Unit)
    }

    private fun billOf(id: String, d: BillDraft) = Bill(
        id = id, name = d.name.trim(), amountPaise = d.amountPaise, schedule = Validate.schedule(d.cadence, d.nextDueDate),
        accountId = d.accountId, categoryId = d.categoryId ?: Categories.BILLS, payeeName = d.payeeName?.trim()?.ifEmpty { null },
        payeeVpa = d.payeeVpa?.trim()?.lowercase()?.ifEmpty { null }, autopay = d.autopay, amountTolerance = d.amountTolerance,
    )

    // ---- goals and wishes --------------------------------------------------------------------

    fun addGoal(d: GoalDraft, now: Long): SaveResult<Goal> = store.inTransaction {
        val problems = Validate.goal(d, model.days.dateOf(now))
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val g = Goal(Ids.unique("goal", d.name, store.goals().map { it.id }.toSet()), d.name.trim(), d.targetPaise, 0, d.targetDate,
            d.priority, d.reason?.trim()?.ifEmpty { null }, d.emoji?.trim()?.ifEmpty { null }, createdAt = now)
        store.upsertGoal(g)
        SaveResult.Ok(g)
    }

    /** Updates what a goal is; what has been saved toward it is kept. */
    fun updateGoal(id: String, d: GoalDraft, now: Long): SaveResult<Goal> = store.inTransaction {
        val old = store.goals().firstOrNull { it.id == id && !it.archived }
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That goal no longer exists.")))
        val problems = Validate.goal(d, model.days.dateOf(now), keepDate = old.targetDate)
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val g = old.copy(name = d.name.trim(), targetPaise = d.targetPaise, targetDate = d.targetDate, priority = d.priority,
            reason = d.reason?.trim()?.ifEmpty { null }, emoji = d.emoji?.trim()?.ifEmpty { null })
        store.upsertGoal(g)
        SaveResult.Ok(g)
    }

    /** Archives a goal (it leaves planning; its history stays). Its wishes are unlinked. */
    fun archiveGoal(id: String): SaveResult<Goal> = store.inTransaction {
        val old = store.goals().firstOrNull { it.id == id }
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That goal no longer exists.")))
        val g = old.copy(archived = true)
        store.upsertGoal(g)
        for (w in store.wishes().filter { it.goalId == id }) store.upsertWish(w.copy(goalId = null))
        SaveResult.Ok(g)
    }

    fun addWish(d: WishDraft, now: Long): SaveResult<Wish> = store.inTransaction {
        val problems = Validate.wish(d, store.goals())
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val w = Wish(Ids.unique("wish", d.name, store.wishes().map { it.id }.toSet()), d.name.trim(), d.pricePaise,
            d.link?.trim()?.ifEmpty { null }, d.wantLevel, d.goalId, addedAt = now)
        store.upsertWish(w)
        SaveResult.Ok(w)
    }

    fun updateWish(id: String, d: WishDraft): SaveResult<Wish> = store.inTransaction {
        val old = store.wishes().firstOrNull { it.id == id }
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That wish no longer exists.")))
        val problems = Validate.wish(d, store.goals())
        if (problems.isNotEmpty()) return@inTransaction SaveResult.Invalid(problems)
        val w = old.copy(name = d.name.trim(), pricePaise = d.pricePaise, link = d.link?.trim()?.ifEmpty { null }, wantLevel = d.wantLevel, goalId = d.goalId)
        store.upsertWish(w)
        SaveResult.Ok(w)
    }

    /**
     * Marks a wish bought, by the payment that bought it when known (stored by its stable id), else
     * as bought at [now]. Bought wishes leave planning. Marking it again with the same payment is a no-op.
     */
    fun markWishBought(id: String, txnId: String?, now: Long): SaveResult<Wish> = store.inTransaction {
        val old = store.wishes().firstOrNull { it.id == id }
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That wish no longer exists.")))
        val ref = if (txnId == null) BOUGHT_WITHOUT_PAYMENT + now else ledger.resolve(txnId)?.id
            ?: return@inTransaction SaveResult.Invalid(listOf(Problem("txnId", "That payment no longer exists.")))
        if (old.boughtTxnId != null && (txnId == null || old.boughtTxnId == ref)) return@inTransaction SaveResult.Ok(old)
        val w = old.copy(boughtTxnId = ref)
        store.upsertWish(w)
        SaveResult.Ok(w)
    }

    fun removeWish(id: String): SaveResult<Unit> = store.inTransaction {
        if (store.wishes().none { it.id == id }) return@inTransaction SaveResult.Invalid(listOf(Problem("id", "That wish no longer exists.")))
        store.deleteWish(id)
        SaveResult.Ok(Unit)
    }

    // ---- payments toward goals and splits ----------------------------------------------------

    /**
     * Puts a payment toward [goalId]. Idempotent, and a move: the payment's amount ends up on
     * [goalId] once, whatever was there before (tapping twice adds nothing; choosing another goal
     * takes it off the old one).
     */
    fun addToGoal(txnId: String, goalId: String, at: Long): SaveResult<Transaction> = store.inTransaction {
        val t = ledger.resolve(txnId) ?: return@inTransaction SaveResult.Invalid(listOf(Problem("txnId", "That payment no longer exists.")))
        if (!t.countsInTotals) return@inTransaction SaveResult.Invalid(listOf(Problem("txnId", "That payment didn't go through.")))
        if (store.goals().none { it.id == goalId && !it.archived }) return@inTransaction SaveResult.Invalid(listOf(Problem("goalId", "That goal no longer exists.")))
        settleGoalContributions(t, mapOf(goalId to t.amountPaise), at)
        if (t.goalId != goalId) ledger.edit(t.id, mapOf(TxnFields.GOAL to goalId), at).also { store.insertEdit(ledger.edits().last()) }
        store.applyChanges(ledger.drainChanges())
        SaveResult.Ok(ledger.transaction(t.id)!!)
    }

    /** Takes a payment off whatever goal it was put toward. Idempotent. */
    fun removeFromGoal(txnId: String, at: Long): SaveResult<Transaction> = store.inTransaction {
        val t = ledger.resolve(txnId) ?: return@inTransaction SaveResult.Invalid(listOf(Problem("txnId", "That payment no longer exists.")))
        settleGoalContributions(t, emptyMap(), at)
        if (t.goalId != null) ledger.edit(t.id, mapOf(TxnFields.GOAL to null), at).also { store.insertEdit(ledger.edits().last()) }
        store.applyChanges(ledger.drainChanges())
        SaveResult.Ok(ledger.transaction(t.id)!!)
    }

    /** Writes the contributions that bring this payment's per-goal totals to [want]. */
    private fun settleGoalContributions(t: Transaction, want: Map<String, Long>, at: Long) {
        val mine = store.contributions().filter { c -> c.txnId != null && (c.txnId == t.id || ledger.resolve(c.txnId)?.id == t.id) }
        val have = mine.groupBy { it.goalId }.mapValues { (_, v) -> v.sumOf { it.amountPaise } }
        val goals = store.goals().map { it.id }.toSet()
        for (g in (have.keys + want.keys).sorted()) {
            val delta = (want[g] ?: 0L) - (have[g] ?: 0L)
            if (delta == 0L || g !in goals) continue
            val n = mine.count { it.goalId == g }
            val note = if (delta > 0) "From a payment" else "Moved off this goal"
            contribute(GoalContribution("contrib_txn_${t.id}_${g}_$n", g, delta, at, t.id, note))
        }
    }

    /**
     * Links a payment to a shared expense. Idempotent for the same [splitId]; a payment already
     * shared as another expense is refused unless [replace] (so a double tap or a retry after a slow
     * network can never share it twice). Use [app.ledgerline.core.split.SplitIds.clientExpenseId] for
     * the expense id so a retry reuses it.
     */
    fun markSplit(txnId: String, splitId: String, at: Long, replace: Boolean = false): SaveResult<Transaction> = store.inTransaction {
        val t = ledger.resolve(txnId) ?: return@inTransaction SaveResult.Invalid(listOf(Problem("txnId", "That payment no longer exists.")))
        if (t.splitId == splitId) return@inTransaction SaveResult.Ok(t)
        if (t.splitId != null && !replace) return@inTransaction SaveResult.Invalid(listOf(Problem("splitId", "This payment is already shared.")))
        ledger.edit(t.id, mapOf(TxnFields.SPLIT to splitId), at)
        store.insertEdit(ledger.edits().last())
        store.applyChanges(ledger.drainChanges())
        SaveResult.Ok(ledger.transaction(t.id)!!)
    }

    fun moneyInputs(): MoneyInputs = MoneyInputs(
        accounts = store.accounts(), transactions = ledger.transactions(), bills = store.bills(),
        incomes = store.incomes(), goals = store.goals(), contributions = store.contributions(),
        categories = store.categories().ifEmpty { Categories.defaults }, settings = store.moneySettings(),
    )

    fun today(now: Long): TodayView = model.today(moneyInputs(), now)

    fun canIAfford(itemName: String, pricePaise: Long, now: Long): AffordAnswer {
        val inputs = moneyInputs()
        return Planner.canIAfford(itemName, pricePaise, model.today(inputs, now), model.savingsPace(inputs, now))
    }

    companion object {
        /** The id [setIncome] uses when none is given: most owners have one income. */
        const val MAIN_INCOME_ID = "inc_main"
        /** [Wish.boughtTxnId] prefix for a wish bought without a captured payment. */
        const val BOUGHT_WITHOUT_PAYMENT = "bought:"
    }

    fun wishlistPlan(now: Long): List<WishPlan> {
        val inputs = moneyInputs()
        return Planner.planWishlist(store.wishes(), inputs.goals, model.today(inputs, now), model.savingsPace(inputs, now))
    }
}
