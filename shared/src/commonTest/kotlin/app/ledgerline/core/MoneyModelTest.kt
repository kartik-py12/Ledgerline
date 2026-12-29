package app.ledgerline.core

import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Income
import app.ledgerline.core.money.MoneyInputs
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.MoneySettings
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.money.WinKind
import app.ledgerline.core.time.Days
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MoneyModelTest {
    private val d = Days.IST
    private val model = MoneyModel()
    private fun day(m: Int, dd: Int, y: Int = 2026) = LocalDate(y, m, dd)
    private fun at(m: Int, dd: Int, h: Int = 12, y: Int = 2026) = d.at(day(m, dd, y), h)

    private val accounts = listOf(
        Account("acc_sbi", "SBI Savings", AccountKind.BANK, "5678", openingBalancePaise = 20_000_00, openingAt = at(12, 1, 0)),
        Account("acc_slice", "Slice", AccountKind.BANK, "1234", openingBalancePaise = 5_000_00, openingAt = at(12, 1, 0)),
        Account("acc_fd", "Fixed deposit", AccountKind.BANK, openingBalancePaise = 50_000_00, spendable = false),
    )
    private val stipend = Income("inc_stipend", "Stipend", 25_000_00, Schedule.Monthly(1), "acc_sbi")
    private val rent = Bill("bill_rent", "Rent", 8_000_00, Schedule.Monthly(5), payeeName = "Asha Verma", payeeVpa = "asha.rent@okhdfc")
    private val netflix = Bill("bill_netflix", "Netflix", 199_00, Schedule.Monthly(15), payeeName = "Netflix", autopay = true, categoryId = Categories.SUBSCRIPTIONS)

    private var n = 0
    private fun txn(
        at: Long, amount: Long, dir: Direction = Direction.DEBIT, acc: String? = "acc_sbi", cp: String? = "Shop", vpa: String? = null,
        cat: String? = Categories.FOOD, status: TxnStatus = TxnStatus.CONFIRMED, goal: String? = null,
    ) = Transaction("t${n++}", dir, amount, acc, cp, vpa, cat, at, null, status, 0.9, listOf("e$n"), false, goalId = goal)

    private fun inputs(
        txns: List<Transaction> = emptyList(), bills: List<Bill> = listOf(rent, netflix), incomes: List<Income> = listOf(stipend),
        goals: List<Goal> = emptyList(), contributions: List<GoalContribution> = emptyList(), settings: MoneySettings = MoneySettings(),
        categories: List<Category> = Categories.defaults,
    ) = MoneyInputs(accounts, txns, bills, incomes, goals, contributions, categories, settings)

    @Test
    fun balancesCountOnlyConfirmedMovementsAfterOpening() {
        val txns = listOf(
            txn(at(12, 2), 500_00),
            txn(at(12, 3), 1_000_00, Direction.CREDIT),
            txn(at(12, 3), 300_00, status = TxnStatus.FAILED),
            txn(at(12, 3), 300_00, status = TxnStatus.REVERSED),
            txn(at(11, 30), 9_999_00), // before opening: already in the opening balance
            txn(at(12, 4), 200_00, acc = "acc_slice"),
            txn(at(12, 4), 77_00, acc = null),
        )
        val b = model.balances(inputs(txns), at(12, 31))
        assertEquals(20_000_00 - 500_00 + 1_000_00, b["acc_sbi"])
        assertEquals(5_000_00 - 200_00, b["acc_slice"])
        assertEquals(50_000_00, b["acc_fd"])
        assertEquals(20_500_00 + 4_800_00, model.spendableBalance(inputs(txns), at(12, 31)))
        // Unassigned transactions hit the default account when one is set.
        val withDefault = model.balances(inputs(txns, settings = MoneySettings(defaultAccountId = "acc_slice")), at(12, 31))
        assertEquals(5_000_00 - 200_00 - 77_00, withDefault["acc_slice"])
        // Balance "before" an instant excludes that instant.
        assertEquals(20_000_00, model.balances(inputs(txns), at(12, 2))["acc_sbi"])
    }

    @Test
    fun archivedAccountsAreIgnored() {
        val acc = accounts + Account("acc_old", "Old", openingBalancePaise = 1_00, archived = true)
        val i = MoneyInputs(acc, emptyList())
        assertNull(model.balances(i, at(12, 5))["acc_old"])
    }

    @Test
    fun nextIncomeIsStrictlyAfterToday() {
        assertEquals(day(1, 1, 2027), model.nextIncome(inputs(), day(12, 10))!!.date)
        assertEquals(day(2, 1, 2027), model.nextIncome(inputs(), day(1, 1, 2027))!!.date)
        assertNull(model.nextIncome(inputs(incomes = emptyList()), day(12, 10)))
        assertNull(model.nextIncome(inputs(incomes = listOf(stipend.copy(active = false))), day(12, 10)))
    }

    @Test
    fun billsDueSkipPaidAndOldOverdue() {
        val paidRent = txn(at(12, 4), 8_000_00, cp = "ASHA VERMA", vpa = "asha.rent@okhdfc", cat = Categories.RENT)
        val due = model.billsDue(inputs(listOf(paidRent)), day(12, 2), day(1, 1, 2027), at(12, 10, 0))
        assertEquals(listOf("bill_netflix"), due.map { it.billId })
        assertEquals(day(12, 15), due.single().dueDate)
        // Unpaid rent due on the 5th, checked on the 7th: still due (within 3 days' grace)...
        val overdue = model.billsDue(inputs(), day(12, 7), day(1, 1, 2027), at(12, 7, 0))
        assertEquals(listOf("bill_rent", "bill_netflix"), overdue.map { it.billId })
        // ...but not on the 10th.
        assertEquals(listOf("bill_netflix"), model.billsDue(inputs(), day(12, 10), day(1, 1, 2027), at(12, 10, 0)).map { it.billId })
    }

    @Test
    fun billMatchingNeedsAmountAndPayee() {
        val e = netflix
        assertTrue(e.isPaidBy(txn(at(12, 15), 199_00, cp = "NETFLIX.COM")))
        assertTrue(e.isPaidBy(txn(at(12, 15), 210_00, cp = "Netflix Entertainment")))  // within 10%
        assertFalse(e.isPaidBy(txn(at(12, 15), 499_00, cp = "Netflix")))
        assertFalse(e.isPaidBy(txn(at(12, 15), 199_00, cp = "Spotify")))
        assertFalse(e.isPaidBy(txn(at(12, 15), 199_00, cp = "Netflix", status = TxnStatus.FAILED)))
        assertFalse(e.isPaidBy(txn(at(12, 15), 199_00, Direction.CREDIT, cp = "Netflix")))
        assertFalse(rent.isPaidBy(txn(at(12, 5), 8_000_00, cp = "Asha Verma", vpa = "asha.verma@okicici"))) // VPA disagrees
    }

    @Test
    fun safeToSpendByHand() {
        // Dec 10: SBI 20,000 + Slice 5,000 - 1,000 spent on the 9th = 24,000 at day start.
        // Bills before Jan 1: Netflix 199 (rent paid on the 4th). Buffer 2,000. No goals. 22 days left.
        val txns = listOf(
            txn(at(12, 4), 8_000_00, cp = "Asha Verma", vpa = "asha.rent@okhdfc", cat = Categories.RENT),
            txn(at(12, 9), 1_000_00),
        )
        val v = model.today(inputs(txns), at(12, 10))
        val start = 25_000_00L - 8_000_00 - 1_000_00
        assertEquals(start, v.balanceAtDayStartPaise)
        assertEquals(22, v.daysLeft)
        assertEquals(199_00, v.billsBeforeIncomePaise)
        val free = start - 199_00 - 2_000_00
        assertEquals(free, v.freeCashPaise)
        assertEquals(free / 22, v.safeToSpendTodayPaise)
        assertEquals(0, v.spentTodayPaise)
        assertEquals(v.safeToSpendTodayPaise, v.leftTodayPaise)
        assertEquals(day(1, 1, 2027), v.nextIncome!!.date)
    }

    @Test
    fun spendingTodayMovesSpentAndLeftButNotTheAllowance() {
        val base = listOf(txn(at(12, 4), 8_000_00, vpa = "asha.rent@okhdfc", cp = "Asha Verma", cat = Categories.RENT))
        val before = model.today(inputs(base), at(12, 10, 9))
        val lunch = txn(at(12, 10, 13), 250_00, cp = "Swiggy")
        val after = model.today(inputs(base + lunch), at(12, 10, 14))
        assertEquals(before.safeToSpendTodayPaise, after.safeToSpendTodayPaise)
        assertEquals(250_00, after.spentTodayPaise)
        assertEquals(before.safeToSpendTodayPaise - 250_00, after.leftTodayPaise)
        assertEquals(before.spendableBalancePaise - 250_00, after.spendableBalancePaise)
    }

    @Test
    fun payingABillTodayIsNotSpendingAndKeepsTheAllowance() {
        val v1 = model.today(inputs(), at(12, 5, 8))
        val rentPaid = txn(at(12, 5, 10), 8_000_00, vpa = "asha.rent@okhdfc", cp = "Asha Verma", cat = Categories.RENT)
        val v2 = model.today(inputs(listOf(rentPaid)), at(12, 5, 11))
        assertEquals(v1.safeToSpendTodayPaise, v2.safeToSpendTodayPaise)
        assertEquals(0, v2.spentTodayPaise)
        assertEquals(8_000_00 + 199_00, v2.billsBeforeIncomePaise) // still reserved today
        assertEquals(listOf("bill_netflix"), v2.billsBeforeIncome.map { it.billId }) // but shown as paid
        // Tomorrow the bill is paid and no longer reserved; the balance already dropped by it.
        val v3 = model.today(inputs(listOf(rentPaid)), at(12, 6, 9))
        assertEquals(listOf("bill_netflix"), v3.billsBeforeIncome.map { it.billId })
    }

    @Test
    fun transfersSavingsGoalMovesAndFailuresAreNotSpending() {
        val txns = listOf(
            txn(at(12, 10, 10), 100_00, cat = Categories.TRANSFER),
            txn(at(12, 10, 10), 200_00, cat = Categories.SAVINGS),
            txn(at(12, 10, 10), 300_00, goal = "goal_x"),
            txn(at(12, 10, 10), 400_00, status = TxnStatus.FAILED),
            txn(at(12, 10, 10), 500_00, Direction.CREDIT),
            txn(at(12, 10, 10), 600_00, cat = null),
            txn(at(12, 10, 10), 700_00, cat = Categories.SHOPPING),
        )
        assertEquals(1_300_00, model.today(inputs(txns), at(12, 10, 20)).spentTodayPaise)
    }

    @Test
    fun datedGoalsSetTheDailySaveAndAreReserved() {
        val goal = Goal("goal_laptop", "Laptop", 30_000_00, 0, targetDate = day(1, 9, 2027))
        val v = model.today(inputs(goals = listOf(goal)), at(12, 10))
        assertEquals(1_000_00, v.saveTodayPaise) // 30,000 over 30 days
        val noGoal = model.today(inputs(), at(12, 10))
        assertEquals(noGoal.freeCashPaise - 1_000_00 * 22, v.freeCashPaise)
        assertEquals(listOf("goal_laptop"), v.saveBreakdown.map { it.goalId })
    }

    @Test
    fun undatedAndFundedGoalsNeedNothingDaily() {
        val goals = listOf(
            Goal("g1", "Someday trip", 50_000_00),
            Goal("g2", "Done", 1_000_00, 1_000_00, targetDate = day(12, 20)),
            Goal("g3", "Archived", 1_000_00, 0, targetDate = day(12, 20), archived = true),
        )
        assertEquals(0, model.today(inputs(goals = goals), at(12, 10)).saveTodayPaise)
    }

    @Test
    fun earmarkedGoalSavingsAreNotFreeCash() {
        val goal = Goal("g1", "Trip", 50_000_00, savedPaise = 3_000_00)
        val c = listOf(GoalContribution("c1", "g1", 3_000_00, at(12, 3)))
        val env = model.today(inputs(goals = listOf(goal), contributions = c), at(12, 10))
        val sep = model.today(inputs(goals = listOf(goal), contributions = c, settings = MoneySettings(goalsEarmarkedInSpendable = false)), at(12, 10))
        assertEquals(3_000_00, env.earmarkedPaise)
        assertEquals(sep.freeCashPaise - 3_000_00, env.freeCashPaise)
    }

    @Test
    fun noIncomeMeansAllowanceLastsToMonthEnd() {
        val v = model.today(inputs(incomes = emptyList()), at(12, 10))
        assertEquals(22, v.daysLeft) // Dec 10..31
        assertNull(v.nextIncome)
    }

    @Test
    fun negativeFreeCashGivesZeroAllowanceAndOverspend() {
        val big = txn(at(12, 2), 24_000_00, cat = Categories.SHOPPING)
        val today = txn(at(12, 10, 11), 50_00)
        val v = model.today(inputs(listOf(big, today)), at(12, 10, 12))
        assertTrue(v.freeCashPaise < 0)
        assertEquals(0, v.safeToSpendTodayPaise)
        assertEquals(-50_00, v.leftTodayPaise)
        assertTrue(v.overspent)
    }

    @Test
    fun streakCountsDaysTheSaveTargetWasMet() {
        val goal0 = Goal("g", "Bike", 10_000_00, targetDate = day(12, 31))
        // Dec 7, 8, 9 met, Dec 6 not.
        val cs = mutableListOf<GoalContribution>()
        var saved = 0L
        for (dd in listOf(7, 8, 9)) {
            val need = (10_000_00 - saved + (31 - dd) - 1) / (31 - dd)
            cs += GoalContribution("c$dd", "g", need, at(12, dd, 20)); saved += need
        }
        val goal = goal0.copy(savedPaise = saved)
        assertEquals(3, model.streak(inputs(goals = listOf(goal), contributions = cs), day(12, 10)))
        // Meeting today extends it.
        val needToday = (10_000_00 - saved + 20) / 21
        val cs2 = cs + GoalContribution("c10", "g", needToday, at(12, 10, 9))
        val v = model.today(inputs(goals = listOf(goal.copy(savedPaise = saved + needToday)), contributions = cs2), at(12, 10, 10))
        assertEquals(4, v.streakDays)
        assertTrue(v.saveMet)
        // A short day breaks it.
        val cs3 = cs.map { if (it.id == "c8") it.copy(amountPaise = it.amountPaise - 1) else it }
        val goal3 = goal.copy(savedPaise = saved - 1)
        assertEquals(1, model.streak(inputs(goals = listOf(goal3), contributions = cs3), day(12, 10)))
    }

    @Test
    fun streakWithoutDatedGoalsCountsAnySaving() {
        val goal = Goal("g", "Fund", 1_00_000_00, savedPaise = 300)
        val cs = listOf(GoalContribution("a", "g", 100, at(12, 8)), GoalContribution("b", "g", 100, at(12, 9)), GoalContribution("c", "g", 100, at(12, 6)))
        assertEquals(2, model.streak(inputs(goals = listOf(goal), contributions = cs), day(12, 10)))
        assertEquals(0, model.streak(inputs(), day(12, 10)))
    }

    @Test
    fun noSpendDayWin() {
        val txns = listOf(txn(at(12, 2), 100_00), txn(at(12, 3), 100_00), txn(at(12, 10, 9), 50_00))
        val wins = model.wins(inputs(txns), at(12, 10, 10))
        val w = wins.single { it.kind == WinKind.NO_SPEND_DAY }
        assertEquals(day(12, 9), w.date)
        // Dec 1 and Dec 4..9 had no spending: 7 no-spend days.
        assertEquals("No spending yesterday. That's 7 no-spend days this month.", w.message)
        // Spending yesterday: no win.
        assertTrue(model.wins(inputs(txns + txn(at(12, 9), 10_00)), at(12, 10)).none { it.kind == WinKind.NO_SPEND_DAY })
        // Empty ledger: no wins at all.
        assertTrue(model.wins(inputs(), at(12, 10)).isEmpty())
    }

    @Test
    fun billPaymentsDoNotBreakANoSpendDay() {
        val txns = listOf(txn(at(12, 2), 100_00), txn(at(12, 15, 6), 199_00, cp = "Netflix", cat = Categories.SUBSCRIPTIONS))
        assertTrue(model.wins(inputs(txns), at(12, 16)).any { it.kind == WinKind.NO_SPEND_DAY })
    }

    @Test
    fun goalMilestoneWin() {
        val goal = Goal("g", "Laptop fund", 60_000_00, savedPaise = 31_000_00)
        val cs = listOf(GoalContribution("a", "g", 28_000_00, at(11, 20)), GoalContribution("b", "g", 3_000_00, at(12, 8)))
        val w = model.wins(inputs(goals = listOf(goal), contributions = cs), at(12, 10)).single { it.kind == WinKind.GOAL_MILESTONE }
        assertEquals("Laptop fund passed 50%: ₹31,000 of ₹60,000.", w.message)
        // A milestone crossed more than a week ago is old news.
        assertTrue(model.wins(inputs(goals = listOf(goal), contributions = cs), at(12, 20)).none { it.kind == WinKind.GOAL_MILESTONE })
        val funded = goal.copy(savedPaise = 60_000_00)
        val cs2 = cs + GoalContribution("c", "g", 29_000_00, at(12, 9))
        assertEquals("Laptop fund is fully funded: ₹60,000.", model.wins(inputs(goals = listOf(funded), contributions = cs2), at(12, 10)).single { it.kind == WinKind.GOAL_MILESTONE }.message)
    }

    @Test
    fun categoryUnderBudgetWins() {
        val cats = Categories.defaults.map { if (it.id == Categories.FOOD) it.copy(monthlyBudgetPaise = 6_000_00) else it }
        val nov = listOf(txn(at(11, 2), 2_000_00), txn(at(11, 20), 3_240_00))
        val wins = model.wins(inputs(nov, categories = cats), at(12, 3))
        assertEquals("Food & drinks stayed ₹760 under its ₹6,000 budget in November.", wins.single { it.kind == WinKind.CATEGORY_UNDER_BUDGET }.message)
        // Over budget last month: no win.
        assertTrue(model.wins(inputs(nov + txn(at(11, 25), 1_000_00), categories = cats), at(12, 3)).none { it.kind == WinKind.CATEGORY_UNDER_BUDGET })
        // Second half of the month, on pace.
        val dec = listOf(txn(at(12, 2), 1_000_00), txn(at(12, 12), 1_000_00))
        val mid = model.wins(inputs(dec, categories = cats), at(12, 20)).single { it.kind == WinKind.CATEGORY_UNDER_BUDGET }
        assertEquals("Food & drinks: ₹2,000 of ₹6,000 so far, under pace with 11 days to go.", mid.message)
        // Mid-month but ahead of pace: no win.
        assertTrue(model.wins(inputs(dec + txn(at(12, 18), 3_000_00), categories = cats), at(12, 20)).none { it.kind == WinKind.CATEGORY_UNDER_BUDGET })
    }

    @Test
    fun savingsPaceFromRecentHistory() {
        val txns = listOf(
            txn(at(11, 10), 30_000_00, Direction.CREDIT, cat = Categories.INCOME),
            txn(at(11, 15), 12_000_00),
            txn(at(11, 20), 5_000_00, cat = Categories.TRANSFER),
            txn(at(12, 9, 23), 3_000_00),
        )
        // Without an expected income: net cash flow per day, own transfers left out.
        val p = model.savingsPace(inputs(txns, incomes = emptyList()), at(12, 10))
        assertEquals(30, p.basisDays)
        assertEquals((30_000_00L - 12_000_00 - 3_000_00) / 30, p.perDayPaise)
        assertEquals(0, model.savingsPace(inputs(incomes = emptyList()), at(12, 10)).perDayPaise)
        val young = model.savingsPace(inputs(listOf(txn(at(12, 6), 100_00, Direction.CREDIT)), incomes = emptyList()), at(12, 10))
        assertEquals(4, young.basisDays)
        assertEquals(25_00, young.perDayPaise)
        // With one: income per day minus outflow per day (the salary credit itself is not counted twice).
        val withIncome = model.savingsPace(inputs(txns), at(12, 10))
        assertEquals(stipend.amountPaise / 30 - (12_000_00L + 3_000_00) / 30, withIncome.perDayPaise)
    }

    @Test
    fun spendByCategoryGroups() {
        val txns = listOf(txn(at(12, 2), 100_00), txn(at(12, 3), 50_00, cat = Categories.TRANSPORT), txn(at(12, 3), 25_00))
        assertEquals(mapOf<String?, Long>(Categories.FOOD to 125_00, Categories.TRANSPORT to 50_00), model.spendByCategory(inputs(txns), day(12, 1), day(1, 1, 2027)))
    }
}
