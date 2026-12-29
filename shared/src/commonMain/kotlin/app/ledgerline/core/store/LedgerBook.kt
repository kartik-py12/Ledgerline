package app.ledgerline.core.store

import app.ledgerline.core.CaptureState
import app.ledgerline.core.Evidence
import app.ledgerline.core.IngestResult
import app.ledgerline.core.Ledger
import app.ledgerline.core.LedgerChanges
import app.ledgerline.core.MatchConfig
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
import app.ledgerline.core.goals.WishPlan
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.TodayView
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
    val ledger: Ledger = Ledger.rebuild(store.evidence(), store.accounts(), store.edits(), store.separated(), config, rules, store.txnIdentities())

    init {
        if (store.categories().isEmpty()) store.inTransaction { Categories.defaults.forEach { store.upsertCategory(it) } }
        store.inTransaction {
            store.replaceTransactions(ledger.transactions())
            // The table now equals the ledger; keep any ids the rebuild had to hand out (first open of an older book).
            val drained = ledger.drainChanges()
            store.applyChanges(LedgerChanges(emptyList(), emptyList(), drained.identities, drained.removedIdentities))
        }
    }

    /** Whether capture should read [app] right now (pause, off and the quiet list). */
    fun shouldCapture(app: String?, now: Long): Boolean = store.captureState().isCapturing(app, now)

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

    fun upsertAccount(a: app.ledgerline.core.Account) = store.inTransaction {
        store.upsertAccount(a)
        ledger.updateAccounts(store.accounts())
        store.applyChanges(ledger.drainChanges())
    }

    /** Records a contribution and updates its goal's saved amount; a repeated id is ignored. */
    fun contribute(c: GoalContribution): Goal = store.inTransaction {
        val goal = store.goals().firstOrNull { it.id == c.goalId } ?: throw NoSuchElementException("no goal ${c.goalId}")
        if (!store.insertContribution(c)) return@inTransaction goal
        val updated = Goals.apply(goal, c)
        store.upsertGoal(updated)
        updated
    }

    fun setCaptureState(s: CaptureState) = store.setCaptureState(s)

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

    fun wishlistPlan(now: Long): List<WishPlan> {
        val inputs = moneyInputs()
        return Planner.planWishlist(store.wishes(), inputs.goals, model.today(inputs, now), model.savingsPace(inputs, now))
    }
}
