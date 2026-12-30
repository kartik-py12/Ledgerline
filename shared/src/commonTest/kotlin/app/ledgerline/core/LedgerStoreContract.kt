package app.ledgerline.core

import app.ledgerline.core.category.Categories
import app.ledgerline.core.category.CategoryRule
import app.ledgerline.core.category.RuleKind
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneySettings
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.store.LedgerStore
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Behaviour every [LedgerStore] must have. Subclass per backend: the in-memory store runs it in
 * commonTest; a SQLDelight subclass runs it on the JVM with an in-memory SQLite driver.
 */
abstract class LedgerStoreContract {
    abstract fun newStore(): LedgerStore

    @Test
    fun evidenceRoundTripsAndDedupes() {
        val s = newStore()
        val e = ev("e1", Source.GMAIL, utr = "412345678901", cp = "Kirana", vpa = "kirana@paytm", acct = "XX1234", app = "gmail")
            .copy(rawExcerpt = "Rs.200 debited", currency = "INR")
        assertTrue(s.insertEvidence(e))
        assertFalse(s.insertEvidence(e))
        assertFalse(s.insertEvidence(e.copy(id = "other")))       // same (source, sourceRef)
        assertFalse(s.insertEvidence(e.copy(sourceRef = "x")))    // same id
        assertEquals(listOf(e), s.evidence())
        assertEquals(e, s.evidenceByKey(Source.GMAIL, "e1"))
        assertNull(s.evidenceByKey(Source.NOTIFICATION, "e1"))
        val earlier = e.copy(id = "e1-early", seenAt = e.seenAt - 1)
        s.replaceEvidence(earlier)
        assertEquals(listOf(earlier), s.evidence())
    }

    @Test
    fun transactionsApplyChangesAndQuery() {
        val s = newStore()
        val t1 = Transaction("txn_a", Direction.DEBIT, 100, "acc", "Shop", "shop@ybl", Categories.FOOD, T0, "4111", TxnStatus.CONFIRMED, 0.9,
            listOf("a", "b"), true, "split1", "goal1", "note", setOf(TxnFields.NOTE, TxnFields.CATEGORY))
        val t2 = t1.copy(id = "txn_b", occurredAt = T0 + DAY, needsReview = false, splitId = null, goalId = null, note = null, userEditedFields = emptySet())
        s.applyChanges(LedgerChanges(listOf(t1, t2), emptyList()))
        assertEquals(listOf(t2, t1), s.transactions())
        assertEquals(t1, s.transaction("txn_a"))
        assertEquals(listOf(t1), s.transactionsBetween(T0, T0 + DAY))
        s.applyChanges(LedgerChanges(listOf(t1.copy(note = "changed")), listOf("txn_b")))
        assertEquals(listOf("changed"), s.transactions().map { it.note })
        s.replaceTransactions(listOf(t2))
        assertEquals(listOf(t2), s.transactions())
    }

    @Test
    fun stableIdsPersistMoveAndDelete() {
        val s = newStore()
        s.applyChanges(LedgerChanges(emptyList(), emptyList(), listOf(TxnIdentity("e2", "txn_e2", 2), TxnIdentity("e1", "txn_e1", 1))))
        assertEquals(listOf(TxnIdentity("e1", "txn_e1", 1), TxnIdentity("e2", "txn_e2", 2)), s.txnIdentities())
        // A dedup swap moves an id to the replacement evidence.
        s.applyChanges(LedgerChanges(emptyList(), emptyList(), listOf(TxnIdentity("e1b", "txn_e1", 1)), listOf("e1")))
        assertEquals(listOf(TxnIdentity("e1b", "txn_e1", 1), TxnIdentity("e2", "txn_e2", 2)), s.txnIdentities())
    }

    @Test
    fun accountsCanBeDeleted() {
        val s = newStore()
        s.upsertAccount(Account("a1", "SBI")); s.upsertAccount(Account("a2", "Cash", AccountKind.CASH))
        s.deleteAccount("a1")
        assertEquals(listOf("a2"), s.accounts().map { it.id })
    }

    @Test
    fun editsAndSeparations() {
        val s = newStore()
        val e1 = TxnEdit("ev1", 1, mapOf(TxnFields.CATEGORY to "cat_food", TxnFields.NOTE to null), emptySet(), 5)
        val e2 = TxnEdit("ev2", 2, emptyMap(), setOf("ev2", "ev3"), 6)
        s.insertEdit(e2); s.insertEdit(e1)
        assertEquals(listOf(e1, e2), s.edits())
        s.setSeparated("ev9", true); s.setSeparated("ev8", true); s.setSeparated("ev9", false)
        assertEquals(setOf("ev8"), s.separated())
    }

    @Test
    fun referenceDataRoundTrips() {
        val s = newStore()
        testAccounts.forEach { s.upsertAccount(it) }
        assertEquals(testAccounts.sortedBy { it.id }, s.accounts())
        Categories.defaults.forEach { s.upsertCategory(it) }
        s.upsertCategory(Categories.defaults[0].copy(monthlyBudgetPaise = 6_000_00))
        assertEquals(6_000_00, s.categories().first { it.id == Categories.defaults[0].id }.monthlyBudgetPaise)
        val r = CategoryRule("r1", RuleKind.VPA, "a@b", "cat_food", Direction.DEBIT, hits = 3, updatedAt = 9)
        val r2 = CategoryRule("r2", RuleKind.NAME, "asha verma", "cat_people", null)
        s.upsertRule(r); s.upsertRule(r2)
        assertEquals(listOf(r, r2), s.rules())
        s.deleteRule("r1")
        assertEquals(listOf(r2), s.rules())
    }

    @Test
    fun goalsWishesContributions() {
        val s = newStore()
        val g = Goal("g1", "Laptop", 60_000_00, 1_000_00, LocalDate(2027, 3, 1), 1, "for college", "💻", 7, false)
        val g2 = Goal("g2", "Trip", 20_000_00, priority = 2)
        s.upsertGoal(g2); s.upsertGoal(g)
        assertEquals(listOf(g, g2), s.goals())
        val w = Wish("w1", "Glasses", 44_300_00, null, 5, "g1", 3, null)
        s.upsertWish(w)
        assertEquals(listOf(w), s.wishes())
        val c = GoalContribution("c1", "g1", 500_00, T0, "txn_x", "first")
        assertTrue(s.insertContribution(c))
        assertFalse(s.insertContribution(c))
        s.insertContribution(GoalContribution("c0", "g2", 100, T0 - 1))
        assertEquals(listOf("c0", "c1"), s.contributions().map { it.id })
        s.deleteGoal("g1")
        assertEquals(listOf("g2"), s.goals().map { it.id })
        assertEquals(listOf("c0"), s.contributions().map { it.id })
        s.deleteWish("w1")
        assertTrue(s.wishes().isEmpty())
    }

    @Test
    fun billsIncomesSettingsAndCapture() {
        val s = newStore()
        val b = Bill("b1", "Netflix", 199_00, Schedule.Monthly(15), autopay = true, payeeVpa = "netflix@hdfc")
        val b2 = Bill("b2", "Gym", 1_500_00, Schedule.Once(LocalDate(2027, 1, 5)))
        val i = Income("i1", "Stipend", 25_000_00, Schedule.Monthly(1), "acc_sbi")
        s.upsertBill(b); s.upsertBill(b2); s.upsertIncome(i)
        assertEquals(listOf(b, b2), s.bills())
        assertEquals(listOf(i), s.incomes())
        s.deleteBill("b1"); s.deleteIncome("i1")
        assertEquals(listOf(b2), s.bills())
        assertTrue(s.incomes().isEmpty())

        assertEquals(MoneySettings(), s.moneySettings())
        s.setMoneySettings(MoneySettings(safetyBufferPaise = 5_000_00, defaultAccountId = "acc_sbi"))
        assertEquals(5_000_00, s.moneySettings().safetyBufferPaise)
    }

    @Test
    fun bookPersistsAndReopensToTheSameLedger() {
        val s = newStore()
        testAccounts.forEach { s.upsertAccount(it) }
        val book = LedgerBook(s)
        book.ingest(ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala", vpa = "chai.wala@okaxis"))
        book.ingest(ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 4 * MIN, cp = "Chai Wala"))
        book.ingest(ev("sw", Source.NOTIFICATION, app = "gpay", at = T0 + HOUR, amount = 35_000, cp = "Swiggy"))
        assertEquals(Categories.FOOD, book.ledger.transactionForEvidence("sw")!!.categoryId)
        val tid = book.ledger.transactionForEvidence("a1")!!.id
        book.edit(tid, mapOf(TxnFields.CATEGORY to Categories.GROCERIES, TxnFields.NOTE to "milk"))
        book.ingest(ev("g1", Source.GMAIL, at = T0 + 10 * SEC, utr = "400000000001", cp = "chai.wala@okaxis"))
        assertIs<IngestResult.Split>(book.ingest(ev("g2", Source.GMAIL, at = T0 + 4 * MIN + 10 * SEC, utr = "400000000002", cp = "chai.wala@okaxis")))
        assertIs<IngestResult.Duplicate>(book.ingest(ev("g2", Source.GMAIL, at = T0 + 4 * MIN + 10 * SEC, utr = "400000000002")))
        // The stored table always mirrors the ledger.
        assertEquals(book.ledger.transactions(), s.transactions())
        // The category edit taught a rule (VPA + name).
        assertTrue(s.rules().any { it.key == "chai.wala@okaxis" && it.categoryId == Categories.GROCERIES })

        val reopened = LedgerBook(s)
        assertEquals(book.ledger.fingerprint(), reopened.ledger.fingerprint())
        assertEquals("milk", reopened.ledger.transactionForEvidence("a1")!!.note)
        assertEquals(Categories.GROCERIES, reopened.ledger.transactionForEvidence("a1")!!.categoryId)
        // The learned rule now categorises the split-out second payment too.
        assertEquals(Categories.GROCERIES, reopened.ledger.transactionForEvidence("n2")!!.categoryId)
        assertEquals(reopened.ledger.transactions(), s.transactions())
    }

    @Test
    fun bookConfirmSeparateAndContribute() {
        val s = newStore()
        testAccounts.forEach { s.upsertAccount(it) }
        s.upsertGoal(Goal("g", "Bike", 10_000_00))
        val book = LedgerBook(s)
        book.ingest(ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Chai Wala"))
        book.ingest(ev("b", Source.NOTIFICATION, app = "bank", at = T0 + 8 * MIN))
        val t = s.transactions().single()
        assertTrue(t.needsReview)
        assertFalse(book.confirm(t.id).needsReview)
        assertFalse(s.transactions().single().needsReview)
        book.separate("b")
        assertEquals(2, s.transactions().size)
        assertEquals(2, LedgerBook(s).ledger.transactions().size)
        book.unseparate("b")
        assertEquals(1, s.transactions().size)

        val g = book.contribute(GoalContribution("c1", "g", 500_00, T0))
        assertEquals(500_00, g.savedPaise)
        assertEquals(500_00, book.contribute(GoalContribution("c1", "g", 500_00, T0)).savedPaise) // repeat ignored
        assertEquals(500_00, s.goals().single().savedPaise)
    }

    @Test
    fun bookRewritesADriftedTableOnOpen() {
        val s = newStore()
        val book = LedgerBook(s)
        book.ingest(ev("a", cp = "Kirana"))
        s.applyChanges(LedgerChanges(listOf(s.transactions().single().copy(id = "txn_stale")), emptyList()))
        val reopened = LedgerBook(s)
        assertEquals(listOf("txn_a"), s.transactions().map { it.id })
        assertEquals(1, reopened.ledger.transactions().size)
    }

    @Test
    fun bookSetupWritesSurviveReopening() {
        val s = newStore()
        val book = LedgerBook(s)
        val a = book.addAccount(app.ledgerline.core.store.AccountDraft("SBI Savings", AccountKind.BANK, 30_000_00, "1234"), T0).getOrThrow()
        book.setIncome(app.ledgerline.core.store.IncomeDraft(25_000_00, app.ledgerline.core.store.Cadence.MONTHLY, LocalDate(2026, 12, 31)), T0).getOrThrow()
        book.addBill(app.ledgerline.core.store.BillDraft("Rent", 8_000_00, app.ledgerline.core.store.Cadence.MONTHLY, LocalDate(2026, 12, 5)), T0).getOrThrow()
        val g = book.addGoal(app.ledgerline.core.store.GoalDraft("Laptop", 60_000_00), T0).getOrThrow()
        book.addWish(app.ledgerline.core.store.WishDraft("Glasses", 30_000_00, 4, goalId = g.id), T0).getOrThrow()
        book.ingest(ev("p", at = T0 + MIN, amount = 5_000_00, acct = "XX1234", app = "sbi"))
        book.addToGoal(book.ledger.transactions().single().id, g.id, T0 + 2 * MIN).getOrThrow()
        val reopened = LedgerBook(s)
        assertEquals(listOf(a), s.accounts())
        assertEquals(a.id, s.moneySettings().defaultAccountId)
        assertEquals(1, s.incomes().size)
        assertEquals(1, s.bills().size)
        assertEquals(5_000_00, s.goals().single().savedPaise)
        assertEquals(1, s.wishes().size)
        assertEquals(book.today(T0 + HOUR), reopened.today(T0 + HOUR))
    }

    @Test
    fun bookMoneyViewsOnAnEmptyBook() {
        val s = newStore()
        val book = LedgerBook(s)
        val v = book.today(T0)
        assertEquals(0, v.spentTodayPaise)
        assertTrue(book.canIAfford("Lamp", 100, T0).reason.isNotEmpty())
        assertTrue(book.wishlistPlan(T0).isEmpty())
        assertTrue(s.categories().isNotEmpty()) // defaults seeded on first open
    }

    // Quick-add Undo and a fortnightly income, through a real store and a reopen.
    @Test
    fun removedManualEntryStaysGoneAfterReopening() {
        val s = newStore()
        val book = LedgerBook(s)
        val manual = ev("manual_1", Source.MANUAL, at = T0, amount = 250_00, cp = "chai")
        book.ingest(manual)
        val id = book.ledger.transactionForEvidence("manual_1")!!.id
        book.ingest(ev("other", at = T0 + HOUR, amount = 99_00, cp = "Shop"))
        assertIs<app.ledgerline.core.store.SaveResult.Ok<Unit>>(book.removeManual(id))
        assertNull(s.transaction(id))
        assertEquals(listOf("other"), s.evidence().map { it.id })
        val reopened = LedgerBook(s)
        assertNull(reopened.ledger.resolve(id))
        assertEquals(s.transactions(), reopened.ledger.transactions())
    }

    @Test
    fun fortnightlyIncomeSurvivesReopening() {
        val s = newStore()
        val book = LedgerBook(s)
        val i = book.setIncome(app.ledgerline.core.store.IncomeDraft(12_000_00, app.ledgerline.core.store.Cadence.FORTNIGHTLY, LocalDate(2026, 12, 18)), T0).getOrThrow()
        assertEquals(Schedule.Fortnightly(LocalDate(2026, 12, 18)), i.schedule)
        assertEquals(listOf(i), LedgerBook(s).store.incomes())
    }
}

class InMemoryLedgerStoreTest : LedgerStoreContract() {
    override fun newStore(): LedgerStore = app.ledgerline.core.store.InMemoryLedgerStore()
}
