package app.ledgerline.core

import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.split.SplitIds
import app.ledgerline.core.store.AccountDraft
import app.ledgerline.core.store.BillDraft
import app.ledgerline.core.store.Cadence
import app.ledgerline.core.store.GoalDraft
import app.ledgerline.core.store.IncomeDraft
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.store.SaveResult
import app.ledgerline.core.store.WishDraft
import app.ledgerline.parse.common.IstTime
import app.ledgerline.core.time.plusDays
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Review finding 1: a real install must be able to enter accounts, income, bills, goals and wishes,
 * with checks, through [LedgerBook]. Plus findings 13 (idempotent add-to-goal and split).
 */
class BookApiTest {
    private val now = IstTime.parseIso("2026-12-28T10:45")!!
    private val today = LocalDate(2026, 12, 28)

    private fun book() = LedgerBook(InMemoryLedgerStore())

    private fun <T> SaveResult<T>.ok(): T = getOrThrow()
    private fun SaveResult<*>.problems(): Set<String> = (this as SaveResult.Invalid).problems.map { it.field }.toSet()

    @Test
    fun aFreshInstallGetsARealSafeToSpendOnceAccountAndIncomeAreEntered() {
        val b = book()
        assertEquals(0, b.today(now).safeToSpendTodayPaise, "nothing entered yet")
        val sbi = b.addAccount(AccountDraft("SBI Savings", AccountKind.BANK, 30_000_00, last4 = "1234", aliases = listOf("sbi", "yono")), now).ok()
        b.setIncome(IncomeDraft(25_000_00, Cadence.MONTHLY, LocalDate(2027, 1, 1), "Stipend", sbi.id), now).ok()
        assertEquals(sbi.id, b.store.moneySettings().defaultAccountId, "the first spendable account is the default")
        val v = b.today(now)
        assertTrue(v.safeToSpendTodayPaise > 0, "$v")
        assertEquals(LocalDate(2027, 1, 1), v.nextIncome?.date)
        assertEquals(Schedule.Monthly(1), b.store.incomes().single().schedule)
        // A payment before the account was added is already in the balance; one after moves it.
        b.ingest(ev("old", at = now - DAY, amount = 500_00, acct = "XX1234", app = "sbi"))
        b.ingest(ev("new", at = now + MIN, amount = 200_00, acct = "XX1234", app = "sbi"))
        assertEquals(29_800_00, b.today(now + HOUR).spendableBalancePaise)
        assertEquals(Lane.BUY_NOW, b.canIAfford("Lamp", 500_00, now).lane)
    }

    @Test
    fun accountChecks() {
        val b = book()
        b.addAccount(AccountDraft("SBI Savings", AccountKind.BANK, 0, last4 = "1234"), now).ok()
        assertEquals(setOf("name"), b.addAccount(AccountDraft(" ", AccountKind.BANK, 0), now).problems())
        assertEquals(setOf("name", "last4"), b.addAccount(AccountDraft("sbi savings", AccountKind.WALLET, 0, last4 = "1234"), now).problems())
        assertEquals(setOf("last4"), b.addAccount(AccountDraft("HDFC", AccountKind.BANK, 0, last4 = "12a4"), now).problems())
        assertEquals(setOf("balancePaise"), b.addAccount(AccountDraft("Cash", AccountKind.CASH, -1), now).problems())
        assertEquals(setOf("balancePaise"), b.addAccount(AccountDraft("Card", AccountKind.CARD, -1), now).problems())
        assertEquals(1, b.store.accounts().size, "nothing invalid was written")
    }

    @Test
    fun aCardStoresWhatItOwesAsANegativeBalanceAndIsNotSpendable() {
        val b = book()
        b.addAccount(AccountDraft("SBI Savings", AccountKind.BANK, 50_000_00, last4 = "1234"), now).ok()
        val card = b.addAccount(AccountDraft("SBI Card", AccountKind.CARD, 3_000_00, last4 = "4321"), now).ok()
        assertEquals(-3_000_00, card.openingBalancePaise)
        assertEquals(false, card.spendable)
        assertEquals(3_000_00, b.today(now).cardDuesPaise)
        // The card's bill is kept aside automatically: adding it as a bill too is refused.
        assertEquals(setOf("name"), b.addBill(BillDraft("SBI Card", 3_000_00, Cadence.MONTHLY, LocalDate(2027, 1, 5)), now).problems())
    }

    @Test
    fun updatingABalanceMeansThisIsTheBalanceNow() {
        val b = book()
        val a = b.addAccount(AccountDraft("SBI", AccountKind.BANK, 10_000_00, last4 = "1234"), now).ok()
        b.ingest(ev("p", at = now + MIN, amount = 1_000_00, acct = "XX1234", app = "sbi"))
        val renamed = b.updateAccount(a.id, AccountDraft("SBI Savings", AccountKind.BANK, 9_000_00, last4 = "1234"), now + HOUR).ok()
        assertEquals(now, renamed.openingAt, "same balance: history kept")
        val reset = b.updateAccount(a.id, AccountDraft("SBI Savings", AccountKind.BANK, 12_000_00, last4 = "1234"), now + 2 * HOUR).ok()
        assertEquals(now + 2 * HOUR, reset.openingAt)
        assertEquals(12_000_00, b.today(now + 3 * HOUR).spendableBalancePaise)
        assertIs<SaveResult.Invalid>(b.updateAccount("nope", AccountDraft("X", AccountKind.BANK, 0), now))
    }

    @Test
    fun deletingAnAccountWithHistoryArchivesItAndMovesTheDefault() {
        val b = book()
        val sbi = b.addAccount(AccountDraft("SBI", AccountKind.BANK, 1_000_00, last4 = "1234"), now).ok()
        val cash = b.addAccount(AccountDraft("Cash", AccountKind.CASH, 500_00), now).ok()
        b.ingest(ev("p", at = now + MIN, amount = 100_00, acct = "XX1234", app = "sbi"))
        b.deleteAccount(sbi.id).ok()
        assertTrue(b.store.accounts().single { it.id == sbi.id }.archived)
        assertEquals(cash.id, b.store.moneySettings().defaultAccountId)
        b.deleteAccount(cash.id).ok()
        assertNull(b.store.accounts().firstOrNull { it.id == cash.id }, "no history: really deleted")
        assertNull(b.store.moneySettings().defaultAccountId)
    }

    @Test
    fun incomeAndBillChecksAndSchedules() {
        val b = book()
        assertEquals(setOf("amountPaise", "nextDate"), b.setIncome(IncomeDraft(0, Cadence.MONTHLY, today.minusDays(1)), now).problems())
        b.setIncome(IncomeDraft(5_000_00, Cadence.WEEKLY, LocalDate(2027, 1, 1)), now).ok() // a Friday
        assertEquals(Schedule.Weekly(5), b.store.incomes().single().schedule)
        b.setIncome(IncomeDraft(30_000_00, Cadence.MONTHLY, LocalDate(2027, 1, 31)), now).ok()
        assertEquals(1, b.store.incomes().size, "set replaces")
        val rent = b.addBill(BillDraft("Rent", 8_000_00, Cadence.MONTHLY, LocalDate(2027, 1, 5), payeeVpa = "landlord@okhdfc"), now).ok()
        assertEquals(Schedule.Monthly(5), rent.schedule)
        assertEquals(Categories.BILLS, rent.categoryId)
        assertEquals(setOf("payeeVpa", "amountPaise"), b.addBill(BillDraft("Wifi", -1, Cadence.MONTHLY, today, payeeVpa = "not a vpa"), now).problems())
        b.updateBill(rent.id, BillDraft("Rent", 8_500_00, Cadence.MONTHLY, LocalDate(2027, 1, 5)), now).ok()
        assertEquals(8_500_00, b.store.bills().single().amountPaise)
        b.removeBill(rent.id).ok()
        assertTrue(b.store.bills().isEmpty())
        assertIs<SaveResult.Invalid>(b.removeBill(rent.id))
        b.removeIncome().ok()
        assertTrue(b.store.incomes().isEmpty())
    }

    @Test
    fun goalsAndWishes() {
        val b = book()
        assertEquals(setOf("name", "targetPaise", "targetDate", "priority"), b.addGoal(GoalDraft("", 0, today.minusDays(1), priority = 9), now).problems())
        val g = b.addGoal(GoalDraft("Laptop", 60_000_00, LocalDate(2027, 6, 1), 1, "stop borrowing one"), now).ok()
        assertEquals("goal_laptop", g.id)
        assertEquals("goal_laptop_2", b.addGoal(GoalDraft("Laptop", 1_000_00), now).ok().id)
        b.contribute(app.ledgerline.core.goals.GoalContribution("c1", g.id, 5_000_00, now))
        val edited = b.updateGoal(g.id, GoalDraft("New laptop", 70_000_00, LocalDate(2027, 6, 1), 2), now).ok()
        assertEquals(5_000_00, edited.savedPaise, "savings kept")
        assertEquals(setOf("link", "wantLevel", "goalId"), b.addWish(WishDraft("Glasses", 30_000_00, 7, "javascript:alert(1)", "goal_nope"), now).problems())
        val w = b.addWish(WishDraft("Glasses", 30_000_00, 5, "https://example.com/glasses", g.id), now).ok()
        b.updateWish(w.id, WishDraft("Glasses", 28_000_00, 4, null, g.id)).ok()
        assertEquals(28_000_00, b.store.wishes().single().pricePaise)
        b.archiveGoal(g.id).ok()
        assertNull(b.store.wishes().single().goalId, "an archived goal's wishes are unlinked")
        val bought = b.markWishBought(w.id, null, now).ok()
        assertTrue(bought.boughtTxnId!!.startsWith(LedgerBook.BOUGHT_WITHOUT_PAYMENT))
        assertTrue(b.wishlistPlan(now).isEmpty())
        assertEquals(bought, b.markWishBought(w.id, null, now + DAY).ok(), "marking again changes nothing")
    }

    @Test
    fun aWishBoughtByAPaymentKeepsTheStableId() {
        val b = book()
        b.ingest(ev("n", app = "gpay", cp = "Optician", seen = T0 + 10 * SEC))
        val id = b.ledger.transactions().single().id
        val w = b.addWish(WishDraft("Glasses", 20_000, 3), T0).ok()
        assertEquals(id, b.markWishBought(w.id, id, T0).ok().boughtTxnId)
        assertIs<SaveResult.Invalid>(b.markWishBought(w.id, "txn_nope", T0))
    }

    @Test
    fun addToGoalIsIdempotentAndAMove() {
        val b = book()
        b.addAccount(AccountDraft("SBI", AccountKind.BANK, 20_000_00, last4 = "1234"), T0 - DAY).ok()
        val laptop = b.addGoal(GoalDraft("Laptop", 60_000_00), T0).ok()
        val trip = b.addGoal(GoalDraft("Trip", 20_000_00), T0).ok()
        b.ingest(ev("rd", amount = 5_000_00, cp = "SBI RD", acct = "XX1234", app = "sbi"))
        val t = b.ledger.transactions().single()
        val freeBefore = b.today(T0 + HOUR).freeCashPaise
        b.addToGoal(t.id, laptop.id, T0).ok()
        b.addToGoal(t.id, laptop.id, T0 + MIN).ok() // double tap
        assertEquals(5_000_00, b.store.goals().single { it.id == laptop.id }.savedPaise)
        b.addToGoal(t.id, trip.id, T0 + 2 * MIN).ok() // moved to another goal
        assertEquals(0, b.store.goals().single { it.id == laptop.id }.savedPaise, "the money left the old goal")
        assertEquals(5_000_00, b.store.goals().single { it.id == trip.id }.savedPaise)
        assertEquals(trip.id, b.ledger.transaction(t.id)!!.goalId)
        // The money already left with the payment: putting it toward a goal doesn't take it again (finding 8).
        assertEquals(freeBefore, b.today(T0 + HOUR).freeCashPaise)
        b.removeFromGoal(t.id, T0 + 3 * MIN).ok()
        b.removeFromGoal(t.id, T0 + 4 * MIN).ok()
        assertEquals(0, b.store.goals().sumOf { it.savedPaise })
        assertNull(b.ledger.transaction(t.id)!!.goalId)
        assertIs<SaveResult.Invalid>(b.addToGoal(t.id, "goal_nope", T0))
    }

    @Test
    fun aPaymentIsSharedOnceAndTheExpenseIdIsStable() {
        val b = book()
        b.ingest(ev("n", app = "gpay", cp = "Dinner place"))
        val t = b.ledger.transactions().single()
        val salt = "install-secret-0123456789"
        val id = SplitIds.clientExpenseId(t.id, "group-1", salt)
        assertEquals(id, SplitIds.clientExpenseId(t.id, "group-1", salt))
        assertNotEquals(id, SplitIds.clientExpenseId(t.id, "group-2", salt))
        assertNotEquals(id, SplitIds.clientExpenseId(t.id, "group-1", salt + "x"))
        assertTrue(Regex("^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$").matches(id), id)
        assertFailsWith<IllegalArgumentException> { SplitIds.clientExpenseId(t.id, "g", "short") }
        b.markSplit(t.id, id, T0).ok()
        b.markSplit(t.id, id, T0 + MIN).ok() // retry: same expense, fine
        assertIs<SaveResult.Invalid>(b.markSplit(t.id, "other-expense", T0 + 2 * MIN))
        assertEquals("other-expense", b.markSplit(t.id, "other-expense", T0 + 3 * MIN, replace = true).ok().splitId)
    }
}

private fun LocalDate.minusDays(n: Int): LocalDate = plusDays(-n)
