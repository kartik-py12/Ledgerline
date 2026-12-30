package app.ledgerline.core

import app.ledgerline.core.category.Categories
import app.ledgerline.core.category.CategoryRules
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Goals
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.goals.Planner
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.Schedule
import app.ledgerline.parse.common.IstTime
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Review findings 7, 8, 10 and 11 as regression tests (the reviewer's probes, now asserting the fix). */
class MoneyCorrectnessTest {
    private val t0 = IstTime.parseIso("2026-12-28T10:45")!!
    private val m = MoneyModel()
    private val rules = CategoryRules()

    private fun txn(id: String, dir: Direction, amount: Long, acct: String?, cp: String?, vpa: String?, at: Long, cat: String? = rules.categorize(dir, cp, vpa),
                    status: TxnStatus = TxnStatus.CONFIRMED, goal: String? = null) =
        Transaction(id, dir, amount, acct, cp, vpa, cat, at, null, status, 0.9, listOf("e_$id"), false, goalId = goal)

    // ---- 7: transfers and card bills -------------------------------------------------------------

    @Test
    fun cardBillPaymentAndWalletLoadAreNotSpendingButTheSwipeIs() {
        val bank = Account("sbi", "SBI", AccountKind.BANK, "1234", openingBalancePaise = 50_000_00)
        val card = Account("card", "SBI Card", AccountKind.CARD, "4321", spendable = false)
        val swipe = txn("s", Direction.DEBIT, 1_000_00, "card", "MEGA MART", null, t0 - 3_600_000)
        val pay = txn("p", Direction.DEBIT, 1_000_00, "sbi", "SBI CARD", "sbicard@sbi", t0 - 1_800_000)
        val cred = txn("c", Direction.DEBIT, 3_000_00, "sbi", "CRED", "cred.club@axisb", t0 - 1_700_000)
        val load = txn("w", Direction.DEBIT, 2_000_00, "sbi", "Add Money to Wallet", null, t0 - 900_000)
        assertEquals(Categories.TRANSFER, pay.categoryId)
        assertEquals(Categories.TRANSFER, cred.categoryId)
        assertEquals(Categories.TRANSFER, load.categoryId)
        val v = m.today(MoneyInputs(listOf(bank, card), listOf(swipe, pay, cred, load)), t0)
        assertEquals(1_000_00, v.spentTodayPaise, "only the swipe is spending")
    }

    @Test
    fun aMoveBetweenOwnAccountsIsPairedAndExcludedButStaysVisible() {
        val accounts = listOf(
            Account("sbi", "SBI Savings", AccountKind.BANK, "5678", aliases = listOf("sbi"), openingBalancePaise = 20_000_00),
            Account("slice", "Slice", AccountKind.WALLET, "1234", aliases = listOf("slice"), openingBalancePaise = 0),
        )
        val l = Ledger(accounts, categorizer = rules)
        l.ingest(ev("d", Source.NOTIFICATION, at = T0, amount = 2_000_00, cp = "KARTIK S", acct = "XX5678", app = "sbi"))
        l.ingest(ev("c", Source.NOTIFICATION, at = T0 + 3 * MIN, amount = 2_000_00, direction = Direction.CREDIT, cp = "KARTIK S", acct = "slice", app = "slice"))
        val debit = l.transactionForEvidence("d")!!
        val credit = l.transactionForEvidence("c")!!
        assertEquals(Categories.TRANSFER, debit.categoryId)
        assertEquals(Categories.TRANSFER, credit.categoryId)
        assertEquals(credit.id, l.transferPeer(debit.id))
        val v = m.today(MoneyInputs(accounts, l.transactions()), T0 + HOUR)
        assertEquals(0, v.spentTodayPaise)
        assertEquals(20_000_00, v.spendableBalancePaise, "money moved, none left")
        // Order-independent and rebuildable.
        val r = Ledger.rebuild(l.evidence().reversed(), accounts, categorizer = rules)
        assertEquals(Categories.TRANSFER, r.transactionForEvidence("d")!!.categoryId)
        // The owner can say otherwise: a category edit wins and the pair dissolves.
        l.edit(debit.id, mapOf(TxnFields.CATEGORY to Categories.PEOPLE))
        assertEquals(Categories.PEOPLE, l.transaction(debit.id)!!.categoryId)
        assertNull(l.transferPeer(debit.id))
        assertNotEquals(Categories.TRANSFER, l.transaction(credit.id)!!.categoryId)
    }

    @Test
    fun aCreditOfTheSameAmountHoursLaterOnAnotherAccountIsNotATransfer() {
        val accounts = listOf(Account("sbi", "SBI", AccountKind.BANK, "5678"), Account("hdfc", "HDFC", AccountKind.BANK, "9999"))
        val l = Ledger(accounts, categorizer = rules)
        l.ingest(ev("d", at = T0, amount = 500_00, cp = "Asha Verma", acct = "XX5678", app = "sbi"))
        l.ingest(ev("c", at = T0 + 5 * HOUR, amount = 500_00, direction = Direction.CREDIT, cp = "Ravi Kumar", acct = "XX9999", app = "hdfc"))
        assertNull(l.transferPeer(l.transactionForEvidence("d")!!.id))
    }

    private val twoBanks = listOf(
        Account("sbi", "SBI", AccountKind.BANK, "5678", aliases = listOf("sbi")),
        Account("slice", "Slice", AccountKind.BANK, "1234", aliases = listOf("slice")),
    )

    @Test
    fun aTransferPairsWithItsOwnCreditNotAnEarlierPaymentOfTheSameAmount() {
        val l = Ledger(twoBanks, categorizer = rules)
        l.ingest(ev("friend", Source.GMAIL, at = T0, amount = 1_00, utr = "600000000001", cp = "Asha Verma", acct = "slice"))
        l.ingest(ev("friend2", Source.GMAIL, at = T0 + 11 * MIN, amount = 1_00, utr = "600000000002", cp = "Asha Verma", acct = "slice"))
        l.ingest(ev("self", Source.GMAIL, at = T0 + 25 * MIN, amount = 1_00, utr = "600000000003", cp = "Test Owner", acct = "slice"))
        l.ingest(ev("in", at = T0 + 25 * MIN, amount = 1_00, direction = Direction.CREDIT, cp = "Test Owner", acct = "XX5678", app = "sbi"))
        assertEquals(l.transactionForEvidence("in")!!.id, l.transferPeer(l.transactionForEvidence("self")!!.id))
        assertNotEquals(Categories.TRANSFER, l.transactionForEvidence("friend")!!.categoryId)
        assertNotEquals(Categories.TRANSFER, l.transactionForEvidence("friend2")!!.categoryId)
    }

    @Test
    fun twoUpiReferencesAreTwoPaymentsAndOneReferenceIsOneTransfer() {
        val l = Ledger(twoBanks, categorizer = rules)
        l.ingest(ev("out", at = T0, amount = 70_00, utr = "600000000011", cp = "Asha Verma", acct = "XX5678", app = "sbi"))
        l.ingest(ev("back", Source.GMAIL, at = T0 + 7 * MIN, amount = 70_00, direction = Direction.CREDIT, utr = "600000000012", cp = "Asha Verma", acct = "slice"))
        assertNull(l.transferPeer(l.transactionForEvidence("out")!!.id), "sent to someone who sent it on")
        l.ingest(ev("late", Source.GMAIL, at = T0 + 5 * HOUR, amount = 70_00, direction = Direction.CREDIT, utr = "600000000011", cp = "Test Owner", acct = "slice"))
        assertEquals(l.transactionForEvidence("late")!!.id, l.transferPeer(l.transactionForEvidence("out")!!.id))
    }

    @Test
    fun aCardBillCreditedTheNextDayStillPairsWhenThePaymentNamesTheCard() {
        val accounts = listOf(
            Account("sbi", "SBI Savings", AccountKind.BANK, "5678"),
            Account("card", "SBI Card", AccountKind.CARD, "4321", spendable = false),
        )
        val l = Ledger(accounts, categorizer = CategoryRules(emptyList()))
        l.ingest(ev("d", at = T0, amount = 7_500_00, cp = "SBI Card", acct = "XX5678", app = "sbi"))
        l.ingest(ev("c", at = T0 + 20 * HOUR, amount = 7_500_00, direction = Direction.CREDIT, cp = "Payment received", acct = "card ending 4321", app = "sbicard"))
        assertEquals(Categories.TRANSFER, l.transactionForEvidence("d")!!.categoryId)
        assertEquals(Categories.TRANSFER, l.transactionForEvidence("c")!!.categoryId)
    }

    @Test
    fun whatTheCardOwesIsReservedFromFreeCash() {
        val bank = Account("sbi", "SBI", AccountKind.BANK, "1234", openingBalancePaise = 50_000_00)
        val card = Account("card", "SBI Card", AccountKind.CARD, "4321", openingBalancePaise = -3_000_00, spendable = false)
        val swipe = txn("s", Direction.DEBIT, 1_000_00, "card", "MEGA MART", null, t0 - 2 * DAY)
        val withCard = m.today(MoneyInputs(listOf(bank, card), listOf(swipe)), t0)
        val noCard = m.today(MoneyInputs(listOf(bank), emptyList()), t0)
        assertEquals(4_000_00, withCard.cardDuesPaise)
        assertEquals(4_000_00, noCard.freeCashPaise - withCard.freeCashPaise)
    }

    // ---- 8: add to goal on a real transfer ------------------------------------------------------

    @Test
    fun addToGoalOnARealTransferOutLowersFreeCashOnce() {
        val acc = Account("a", "SBI", AccountKind.BANK, "1234", openingBalancePaise = 20_000_00)
        val goal = Goal("g", "Laptop", 60_000_00, savedPaise = 0)
        val base = MoneyInputs(listOf(acc), emptyList(), goals = listOf(goal))
        val before = m.today(base, t0)
        val t = txn("t", Direction.DEBIT, 5_000_00, "a", "SBI RD", null, t0 - DAY, cat = null, goal = "g")
        val c = GoalContribution("contrib_txn_t", "g", 5_000_00, t0 - DAY, "t")
        val after = m.today(base.copy(transactions = listOf(t), goals = listOf(Goals.apply(goal, c)), contributions = listOf(c)), t0)
        assertEquals(5_000_00, before.freeCashPaise - after.freeCashPaise, "the money left once")
        assertEquals(0, after.earmarkedPaise)
    }

    @Test
    fun anEnvelopeContributionWithoutAPaymentIsStillEarmarked() {
        val acc = Account("a", "SBI", AccountKind.BANK, "1234", openingBalancePaise = 20_000_00)
        val goal = Goal("g", "Laptop", 60_000_00, savedPaise = 0)
        val c = GoalContribution("contrib_manual", "g", 2_000_00, t0 - DAY)
        val v = m.today(MoneyInputs(listOf(acc), emptyList(), goals = listOf(Goals.apply(goal, c)), contributions = listOf(c)), t0)
        assertEquals(2_000_00, v.earmarkedPaise)
    }

    // ---- 10: pace across payday -----------------------------------------------------------------

    private fun salaryMonths(): List<Transaction> {
        val day = 86_400_000L
        val jan1 = IstTime.parseIso("2027-01-01T09:00")!!
        val feb1 = IstTime.parseIso("2027-02-01T09:00")!!
        val out = ArrayList<Transaction>()
        out += txn("s1", Direction.CREDIT, 30_000_00, null, "ACME", null, jan1, cat = Categories.INCOME)
        out += txn("s0", Direction.CREDIT, 30_000_00, null, "ACME", null, jan1 - 31 * day, cat = Categories.INCOME)
        var t = jan1 - 31 * day + 3_600_000L
        var i = 0
        while (t < feb1) { out += txn("d${i++}", Direction.DEBIT, 600_00, null, "Shop", null, t, cat = Categories.FOOD); t += day }
        return out
    }

    @Test
    fun paceHoldsAcrossPaydayWithAnIncome() {
        val inputs = MoneyInputs(emptyList(), salaryMonths(), incomes = listOf(Income("sal", "Salary", 30_000_00, Schedule.Monthly(1))))
        val jan31 = m.savingsPace(inputs, IstTime.parseIso("2027-01-31T20:00")!!)
        val feb1 = m.savingsPace(inputs, IstTime.parseIso("2027-02-01T08:00")!!)
        assertEquals(1_000_00 - 600_00, jan31.perDayPaise)
        assertEquals(jan31.perDayPaise, feb1.perDayPaise, "a salary not yet landed must not change the pace")
        val today = m.today(inputs, IstTime.parseIso("2027-02-01T08:00")!!)
        assertNotEquals(Lane.SOMEDAY, Planner.canIAfford("glasses", 30_000_00, today, feb1).lane)
    }

    @Test
    fun paceWithoutAnIncomeUsesALongWindowAndStaysPositive() {
        val inputs = MoneyInputs(emptyList(), salaryMonths())
        val feb1 = m.savingsPace(inputs, IstTime.parseIso("2027-02-01T08:00")!!)
        assertTrue(feb1.perDayPaise > 0, "pace $feb1")
    }

    @Test
    fun savingTowardAGoalNeverLowersThePace() {
        val base = salaryMonths()
        val inputs = MoneyInputs(emptyList(), base, incomes = listOf(Income("sal", "Salary", 30_000_00, Schedule.Monthly(1))))
        val moved = txn("rd", Direction.DEBIT, 5_000_00, null, "SBI RD", null, IstTime.parseIso("2027-01-10T09:00")!!, cat = null, goal = "g")
        val now = IstTime.parseIso("2027-01-31T20:00")!!
        assertEquals(m.savingsPace(inputs, now), m.savingsPace(inputs.copy(transactions = base + moved), now))
    }

    // ---- 11: pending and reversed ---------------------------------------------------------------

    @Test
    fun aPaymentPendingForDaysStopsCountingAndIsAskedAbout() {
        val acc = Account("a", "SBI", AccountKind.BANK, "1234", openingBalancePaise = 10_000_00)
        val p = txn("p", Direction.DEBIT, 1_000_00, "a", "Kirana", null, t0 - 30 * 60_000, status = TxnStatus.PENDING)
        val inputs = MoneyInputs(listOf(acc), listOf(p))
        val fresh = m.today(inputs, t0)
        assertEquals(1_000_00, fresh.spentTodayPaise, "a fresh pending payment counts")
        assertEquals(9_000_00, fresh.spendableBalancePaise)
        assertTrue(fresh.pendingToCheck.isEmpty())
        val nextDay = m.today(inputs, t0 + 25 * HOUR)
        assertEquals(listOf("p"), nextDay.pendingToCheck, "after a day: did this go through?")
        assertEquals(9_000_00, nextDay.spendableBalancePaise)
        val later = m.today(inputs, t0 + 4 * DAY)
        assertEquals(10_000_00, later.spendableBalancePaise, "a silently failed UPI payment no longer holds money")
        assertEquals(listOf("p"), later.pendingToCheck)
    }

    @Test
    fun theOwnerCanAnswerDidThisGoThrough() {
        val l = Ledger(testAccounts)
        l.ingest(ev("p", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", status = TxnStatus.PENDING))
        val id = l.transactions().single().id
        assertEquals(TxnStatus.CONFIRMED, l.edit(id, mapOf(TxnFields.STATUS to "CONFIRMED")).status)
        assertEquals(TxnStatus.FAILED, l.edit(id, mapOf(TxnFields.STATUS to "FAILED")).status)
        assertFalse(l.transaction(id)!!.countsInTotals)
        assertEquals(TxnStatus.PENDING, l.edit(id, mapOf(TxnFields.STATUS to null)).status)
        val rebuilt = Ledger.rebuild(l.evidence(), testAccounts, l.edits(), identities = l.identities())
        assertEquals(TxnStatus.PENDING, rebuilt.transaction(id)!!.status)
        kotlin.test.assertFailsWith<IllegalArgumentException> { l.edit(id, mapOf(TxnFields.STATUS to "REVERSED")) }
        // A reversal that arrives later outranks the owner's "it went through".
        l.edit(id, mapOf(TxnFields.STATUS to "CONFIRMED"))
        l.ingest(ev("rev", Source.GMAIL, at = T0 + DAY, cp = "Kirana", status = TxnStatus.REVERSED))
        assertEquals(TxnStatus.REVERSED, l.transactionForEvidence("p")!!.status)
    }
}
