package app.ledgerline.core.store

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.Category
import app.ledgerline.core.CategoryKind
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.LedgerChanges
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnEdit
import app.ledgerline.core.TxnIdentity
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.category.CategoryRule
import app.ledgerline.core.category.RuleKind
import app.ledgerline.core.category.RuleOrigin
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneySettings
import app.ledgerline.db.LedgerDb
import kotlinx.datetime.LocalDate
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import app.ledgerline.db.Account as AccountRow
import app.ledgerline.db.Category as CategoryRow
import app.ledgerline.db.Category_rule as RuleRow
import app.ledgerline.db.Contribution as ContributionRow
import app.ledgerline.db.Evidence as EvidenceRow
import app.ledgerline.db.Goal as GoalRow
import app.ledgerline.db.Txn as TxnRow
import app.ledgerline.db.Txn_edit as EditRow
import app.ledgerline.db.Wish as WishRow

/** [LedgerStore] on the SQLDelight [LedgerDb] (SQLite on Android and desktop). */
class SqlLedgerStore(private val db: LedgerDb) : LedgerStore {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val strings = ListSerializer(String.serializer())
    private val changesSer = MapSerializer(String.serializer(), String.serializer().nullable)

    override fun <T> inTransaction(block: () -> T): T = db.transactionWithResult { block() }

    // ---- evidence ----------------------------------------------------------------------------

    override fun insertEvidence(e: Evidence): Boolean {
        val q = db.evidenceQueries
        if (q.evidenceById(e.id).executeAsOneOrNull() != null) return false
        if (q.evidenceByKey(e.source.name, e.sourceRef).executeAsOneOrNull() != null) return false
        q.insertEvidence(e.id, e.source.name, e.sourceRef, e.direction.name, e.amountPaise, e.currency, e.accountHint,
            e.counterpartyRaw, e.vpa, e.utr, e.occurredAt, e.seenAt, e.status.name, e.app, e.rawExcerpt, e.parserVersion)
        return true
    }

    override fun replaceEvidence(e: Evidence) = db.transaction {
        db.evidenceQueries.evidenceByKey(e.source.name, e.sourceRef).executeAsOneOrNull()?.let { db.evidenceQueries.deleteEvidence(it.id) }
        db.evidenceQueries.deleteEvidence(e.id)
        insertEvidence(e)
    }

    override fun deleteEvidence(id: String) { db.evidenceQueries.deleteEvidence(id) }

    override fun evidence(): List<Evidence> = db.evidenceQueries.allEvidence().executeAsList().map { it.toDomain() }

    override fun evidenceByKey(source: Source, sourceRef: String): Evidence? =
        db.evidenceQueries.evidenceByKey(source.name, sourceRef).executeAsOneOrNull()?.toDomain()

    private fun EvidenceRow.toDomain() = Evidence(
        id, Source.valueOf(source), source_ref, Direction.valueOf(direction), amount_paise, currency, account_hint,
        counterparty_raw, vpa, utr, occurred_at, seen_at, TxnStatus.valueOf(status), app, raw_excerpt, parser_version,
    )

    // ---- transactions ------------------------------------------------------------------------

    override fun applyChanges(changes: LedgerChanges) {
        if (changes.isEmpty) return
        db.transaction {
            changes.removedIds.forEach { db.txnQueries.deleteTxn(it) }
            changes.upserted.forEach { upsertTxn(it) }
            changes.removedIdentities.forEach { db.txnIdentityQueries.deleteIdentity(it) }
            changes.identities.forEach { db.txnIdentityQueries.upsertIdentity(it.evidenceId, it.txnId, it.seq) }
        }
    }

    override fun txnIdentities(): List<TxnIdentity> =
        db.txnIdentityQueries.allIdentities().executeAsList().map { TxnIdentity(it.evidence_id, it.txn_id, it.seq) }

    override fun replaceTransactions(all: List<Transaction>) = db.transaction {
        db.txnQueries.deleteAllTxns()
        all.forEach { upsertTxn(it) }
    }

    private fun upsertTxn(t: Transaction) = db.txnQueries.upsertTxn(
        t.id, t.direction.name, t.amountPaise, t.accountId, t.counterparty, t.vpa, t.categoryId, t.occurredAt, t.utr,
        t.status.name, t.confidence, json.encodeToString(strings, t.evidenceIds), if (t.needsReview) 1 else 0,
        t.splitId, t.goalId, t.note, json.encodeToString(strings, t.userEditedFields.sorted()),
    )

    override fun transactions(): List<Transaction> = db.txnQueries.allTxns().executeAsList().map { it.toDomain() }
    override fun transaction(id: String): Transaction? = db.txnQueries.txnById(id).executeAsOneOrNull()?.toDomain()
    override fun transactionsBetween(fromMillis: Long, untilMillis: Long): List<Transaction> =
        db.txnQueries.txnsBetween(fromMillis, untilMillis).executeAsList().map { it.toDomain() }

    private fun TxnRow.toDomain() = Transaction(
        id, Direction.valueOf(direction), amount_paise, account_id, counterparty, vpa, category_id, occurred_at, utr,
        TxnStatus.valueOf(status), confidence, json.decodeFromString(strings, evidence_ids), needs_review != 0L,
        split_id, goal_id, note, json.decodeFromString(strings, user_edited_fields).toSet(),
    )

    // ---- user intent -------------------------------------------------------------------------

    override fun insertEdit(edit: TxnEdit) {
        db.txnEditQueries.insertEdit(edit.seq, edit.anchorEvidenceId, json.encodeToString(changesSer, edit.changes),
            json.encodeToString(strings, edit.reviewedEvidenceIds.sorted()), edit.at)
    }

    override fun edits(): List<TxnEdit> = db.txnEditQueries.allEdits().executeAsList().map { it.toDomain() }

    private fun EditRow.toDomain() = TxnEdit(anchor_evidence_id, seq, json.decodeFromString(changesSer, changes),
        json.decodeFromString(strings, reviewed_evidence_ids).toSet(), at)

    override fun setSeparated(evidenceId: String, separated: Boolean) {
        if (separated) db.txnEditQueries.addSeparated(evidenceId) else db.txnEditQueries.removeSeparated(evidenceId)
    }

    override fun separated(): Set<String> = db.txnEditQueries.allSeparated().executeAsList().toSet()

    // ---- reference data ----------------------------------------------------------------------

    override fun upsertAccount(a: Account) {
        db.accountQueries.upsertAccount(a.id, a.name, a.kind.name, a.last4, json.encodeToString(strings, a.aliases),
            a.openingBalancePaise, a.openingAt, if (a.spendable) 1 else 0, if (a.archived) 1 else 0)
    }

    override fun deleteAccount(id: String) { db.accountQueries.deleteAccount(id) }

    override fun accounts(): List<Account> = db.accountQueries.allAccounts().executeAsList().map { it.toDomain() }

    private fun AccountRow.toDomain() = Account(id, name, AccountKind.valueOf(kind), last4, json.decodeFromString(strings, aliases),
        opening_balance_paise, opening_at, spendable != 0L, archived != 0L)

    override fun upsertCategory(c: Category) {
        db.categoryQueries.upsertCategory(c.id, c.name, c.kind.name, c.emoji, c.monthlyBudgetPaise)
    }

    override fun categories(): List<Category> = db.categoryQueries.allCategories().executeAsList().map { it.toDomain() }

    private fun CategoryRow.toDomain() = Category(id, name, CategoryKind.valueOf(kind), emoji, monthly_budget_paise)

    override fun upsertRule(r: CategoryRule) {
        db.categoryQueries.upsertRule(r.id, r.kind.name, r.key, r.categoryId, r.direction?.name, r.origin.name, r.hits.toLong(), r.updatedAt)
    }

    override fun deleteRule(id: String) { db.categoryQueries.deleteRule(id) }
    override fun rules(): List<CategoryRule> = db.categoryQueries.allRules().executeAsList().map { it.toDomain() }

    private fun RuleRow.toDomain() = CategoryRule(id, RuleKind.valueOf(kind), rule_key, category_id, direction?.let { Direction.valueOf(it) },
        RuleOrigin.valueOf(origin), hits.toInt(), updated_at)

    // ---- goals -------------------------------------------------------------------------------

    override fun upsertGoal(g: Goal) {
        db.goalQueries.upsertGoal(g.id, g.name, g.targetPaise, g.savedPaise, g.targetDate?.toString(), g.priority.toLong(),
            g.reason, g.emoji, g.createdAt, if (g.archived) 1 else 0)
    }

    override fun deleteGoal(id: String) = db.transaction {
        db.goalQueries.deleteGoal(id)
        db.goalQueries.deleteContributionsForGoal(id)
    }

    override fun goals(): List<Goal> = db.goalQueries.allGoals().executeAsList().map { it.toDomain() }

    private fun GoalRow.toDomain() = Goal(id, name, target_paise, saved_paise, target_date?.let { LocalDate.parse(it) }, priority.toInt(),
        reason, emoji, created_at, archived != 0L)

    override fun upsertWish(w: Wish) {
        db.goalQueries.upsertWish(w.id, w.name, w.pricePaise, w.link, w.wantLevel.toLong(), w.goalId, w.addedAt, w.boughtTxnId)
    }

    override fun deleteWish(id: String) { db.goalQueries.deleteWish(id) }
    override fun wishes(): List<Wish> = db.goalQueries.allWishes().executeAsList().map { it.toDomain() }

    private fun WishRow.toDomain() = Wish(id, name, price_paise, link, want_level.toInt(), goal_id, added_at, bought_txn_id)

    override fun insertContribution(c: GoalContribution): Boolean {
        if (db.goalQueries.contributionById(c.id).executeAsOneOrNull() != null) return false
        db.goalQueries.insertContribution(c.id, c.goalId, c.amountPaise, c.at, c.txnId, c.note)
        return true
    }

    override fun contributions(): List<GoalContribution> = db.goalQueries.allContributions().executeAsList().map { it.toDomain() }

    private fun ContributionRow.toDomain() = GoalContribution(id, goal_id, amount_paise, at, txn_id, note)

    // ---- schedule ----------------------------------------------------------------------------

    override fun upsertBill(b: Bill) { db.scheduleQueries.upsertBill(b.id, json.encodeToString(Bill.serializer(), b)) }
    override fun deleteBill(id: String) { db.scheduleQueries.deleteBill(id) }
    override fun bills(): List<Bill> = db.scheduleQueries.allBills().executeAsList().map { json.decodeFromString(Bill.serializer(), it) }
    override fun upsertIncome(i: Income) { db.scheduleQueries.upsertIncome(i.id, json.encodeToString(Income.serializer(), i)) }
    override fun deleteIncome(id: String) { db.scheduleQueries.deleteIncome(id) }
    override fun incomes(): List<Income> = db.scheduleQueries.allIncomes().executeAsList().map { json.decodeFromString(Income.serializer(), it) }

    // ---- settings ----------------------------------------------------------------------------

    override fun moneySettings(): MoneySettings =
        db.settingQueries.getSetting(KEY_MONEY).executeAsOneOrNull()?.let { json.decodeFromString(MoneySettings.serializer(), it) } ?: MoneySettings()

    override fun setMoneySettings(s: MoneySettings) {
        db.settingQueries.putSetting(KEY_MONEY, json.encodeToString(MoneySettings.serializer(), s))
    }

    override fun balanceChecks(): List<BalanceCheck> =
        db.settingQueries.getSetting(KEY_CHECKS).executeAsOneOrNull()?.let { json.decodeFromString(ListSerializer(BalanceCheck.serializer()), it) } ?: emptyList()

    override fun setBalanceChecks(all: List<BalanceCheck>) {
        db.settingQueries.putSetting(KEY_CHECKS, json.encodeToString(ListSerializer(BalanceCheck.serializer()), all))
    }

    override fun suggestedCategories(): Map<String, String> =
        db.settingQueries.getSetting(KEY_SUGGESTED).executeAsOneOrNull()?.let { json.decodeFromString(MapSerializer(String.serializer(), String.serializer()), it) } ?: emptyMap()

    override fun setSuggestedCategories(all: Map<String, String>) {
        db.settingQueries.putSetting(KEY_SUGGESTED, json.encodeToString(MapSerializer(String.serializer(), String.serializer()), all))
    }

    companion object {
        const val KEY_MONEY = "money_settings"
        const val KEY_CHECKS = "balance_checks"
        const val KEY_SUGGESTED = "suggested_categories"
    }
}
