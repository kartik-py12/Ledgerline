package app.ledgerline.core.store

import app.ledgerline.core.Account
import app.ledgerline.core.Category
import app.ledgerline.core.Evidence
import app.ledgerline.core.LedgerChanges
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnEdit
import app.ledgerline.core.TxnIdentity
import app.ledgerline.core.category.CategoryRule
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneySettings

/**
 * Persistence for the ledger and everything around it. Calls are blocking; run them off the main
 * thread. Evidence, edits and separations are the source of truth; the transaction table is derived
 * (written from [app.ledgerline.core.Ledger.drainChanges]) and can always be rebuilt.
 */
interface LedgerStore {
    /** Runs [block] atomically where the backend supports it. */
    fun <T> inTransaction(block: () -> T): T

    // evidence
    /** Inserts unless the id or (source, sourceRef) exists; returns whether it was inserted. */
    fun insertEvidence(e: Evidence): Boolean
    /** Replaces the stored copy that has the same (source, sourceRef) with [e]. */
    fun replaceEvidence(e: Evidence)
    /** Only for evidence the owner typed in and took back ([LedgerBook.removeManual]); captured evidence is never deleted. */
    fun deleteEvidence(id: String)
    fun evidence(): List<Evidence>
    fun evidenceByKey(source: Source, sourceRef: String): Evidence?

    // derived transactions
    /** Writes changed rows and persists the stable ids in [LedgerChanges.identities] (source of truth). */
    fun applyChanges(changes: LedgerChanges)
    fun replaceTransactions(all: List<Transaction>)
    /** Newest first. */
    fun transactions(): List<Transaction>
    fun transaction(id: String): Transaction?
    /** Transactions with occurredAt in [fromMillis, untilMillis), newest first. */
    fun transactionsBetween(fromMillis: Long, untilMillis: Long): List<Transaction>

    // user intent
    fun insertEdit(edit: TxnEdit)
    fun edits(): List<TxnEdit>
    fun setSeparated(evidenceId: String, separated: Boolean)
    fun separated(): Set<String>
    /** Stable transaction ids handed out so far, in [TxnIdentity.seq] order. */
    fun txnIdentities(): List<TxnIdentity>

    // reference data
    fun upsertAccount(a: Account)
    fun deleteAccount(id: String)
    fun accounts(): List<Account>
    fun upsertCategory(c: Category)
    fun categories(): List<Category>
    fun upsertRule(r: CategoryRule)
    fun deleteRule(id: String)
    fun rules(): List<CategoryRule>

    // goals and wishes
    fun upsertGoal(g: Goal)
    fun deleteGoal(id: String)
    fun goals(): List<Goal>
    fun upsertWish(w: Wish)
    fun deleteWish(id: String)
    fun wishes(): List<Wish>
    /** Inserts unless the id exists; returns whether it was inserted. */
    fun insertContribution(c: GoalContribution): Boolean
    fun contributions(): List<GoalContribution>

    // schedule
    fun upsertBill(b: Bill)
    fun deleteBill(id: String)
    fun bills(): List<Bill>
    fun upsertIncome(i: Income)
    fun deleteIncome(id: String)
    fun incomes(): List<Income>

    // settings (the capture switch lives in the capture module, not in the ledger)
    fun moneySettings(): MoneySettings
    fun setMoneySettings(s: MoneySettings)

    // what each account was last seen to hold
    fun balanceChecks(): List<BalanceCheck>
    fun setBalanceChecks(all: List<BalanceCheck>)

    // categories the assistant chose: txn id -> category id
    fun suggestedCategories(): Map<String, String>
    fun setSuggestedCategories(all: Map<String, String>)
}

/** A plain in-memory store for tests, previews and the desktop app. Not thread-safe. */
class InMemoryLedgerStore : LedgerStore {
    private val evidenceById = LinkedHashMap<String, Evidence>()
    private val txns = HashMap<String, Transaction>()
    private val edits = ArrayList<TxnEdit>()
    private val separated = LinkedHashSet<String>()
    private val identities = LinkedHashMap<String, TxnIdentity>()
    private val accounts = LinkedHashMap<String, Account>()
    private val categories = LinkedHashMap<String, Category>()
    private val rules = LinkedHashMap<String, CategoryRule>()
    private val goals = LinkedHashMap<String, Goal>()
    private val wishes = LinkedHashMap<String, Wish>()
    private val contributions = LinkedHashMap<String, GoalContribution>()
    private val bills = LinkedHashMap<String, Bill>()
    private val incomes = LinkedHashMap<String, Income>()
    private var settings = MoneySettings()

    override fun <T> inTransaction(block: () -> T): T = block()

    override fun insertEvidence(e: Evidence): Boolean {
        if (e.id in evidenceById || evidenceByKey(e.source, e.sourceRef) != null) return false
        evidenceById[e.id] = e
        return true
    }

    override fun replaceEvidence(e: Evidence) {
        evidenceByKey(e.source, e.sourceRef)?.let { evidenceById.remove(it.id) }
        evidenceById[e.id] = e
    }

    override fun deleteEvidence(id: String) { evidenceById.remove(id) }
    override fun evidence(): List<Evidence> = evidenceById.values.toList()
    override fun evidenceByKey(source: Source, sourceRef: String): Evidence? =
        evidenceById.values.firstOrNull { it.source == source && it.sourceRef == sourceRef }

    override fun applyChanges(changes: LedgerChanges) {
        changes.removedIds.forEach { txns.remove(it) }
        changes.upserted.forEach { txns[it.id] = it }
        changes.removedIdentities.forEach { identities.remove(it) }
        changes.identities.forEach { identities[it.evidenceId] = it }
    }

    override fun replaceTransactions(all: List<Transaction>) { txns.clear(); all.forEach { txns[it.id] = it } }
    override fun transactions(): List<Transaction> = txns.values.sortedWith(NEWEST_FIRST)
    override fun transaction(id: String): Transaction? = txns[id]
    override fun transactionsBetween(fromMillis: Long, untilMillis: Long): List<Transaction> =
        txns.values.filter { it.occurredAt in fromMillis until untilMillis }.sortedWith(NEWEST_FIRST)

    override fun insertEdit(edit: TxnEdit) { edits.removeAll { it.seq == edit.seq }; edits.add(edit); edits.sortBy { it.seq } }
    override fun edits(): List<TxnEdit> = edits.toList()
    override fun setSeparated(evidenceId: String, separated: Boolean) { if (separated) this.separated.add(evidenceId) else this.separated.remove(evidenceId) }
    override fun separated(): Set<String> = separated.toSet()
    override fun txnIdentities(): List<TxnIdentity> = identities.values.sortedWith(compareBy<TxnIdentity>({ it.seq }, { it.evidenceId }))

    override fun upsertAccount(a: Account) { accounts[a.id] = a }
    override fun deleteAccount(id: String) { accounts.remove(id) }
    override fun accounts(): List<Account> = accounts.values.sortedBy { it.id }
    override fun upsertCategory(c: Category) { categories[c.id] = c }
    override fun categories(): List<Category> = categories.values.sortedBy { it.id }
    override fun upsertRule(r: CategoryRule) { rules[r.id] = r }
    override fun deleteRule(id: String) { rules.remove(id) }
    override fun rules(): List<CategoryRule> = rules.values.sortedBy { it.id }

    override fun upsertGoal(g: Goal) { goals[g.id] = g }
    override fun deleteGoal(id: String) { goals.remove(id); contributions.values.removeAll { it.goalId == id } }
    override fun goals(): List<Goal> = goals.values.sortedWith(compareBy<Goal>({ it.priority }, { it.id }))
    override fun upsertWish(w: Wish) { wishes[w.id] = w }
    override fun deleteWish(id: String) { wishes.remove(id) }
    override fun wishes(): List<Wish> = wishes.values.sortedBy { it.id }
    override fun insertContribution(c: GoalContribution): Boolean {
        if (c.id in contributions) return false
        contributions[c.id] = c
        return true
    }
    override fun contributions(): List<GoalContribution> = contributions.values.sortedWith(compareBy<GoalContribution>({ it.at }, { it.id }))

    override fun upsertBill(b: Bill) { bills[b.id] = b }
    override fun deleteBill(id: String) { bills.remove(id) }
    override fun bills(): List<Bill> = bills.values.sortedBy { it.id }
    override fun upsertIncome(i: Income) { incomes[i.id] = i }
    override fun deleteIncome(id: String) { incomes.remove(id) }
    override fun incomes(): List<Income> = incomes.values.sortedBy { it.id }

    override fun moneySettings(): MoneySettings = settings
    override fun setMoneySettings(s: MoneySettings) { settings = s }

    private var checks: List<BalanceCheck> = emptyList()
    override fun balanceChecks(): List<BalanceCheck> = checks
    override fun setBalanceChecks(all: List<BalanceCheck>) { checks = all.toList() }
    private var suggested = emptyMap<String, String>()
    override fun suggestedCategories(): Map<String, String> = suggested
    override fun setSuggestedCategories(all: Map<String, String>) { suggested = all.toMap() }

    companion object {
        val NEWEST_FIRST: Comparator<Transaction> = compareByDescending<Transaction> { it.occurredAt }.thenBy { it.id }
    }
}
