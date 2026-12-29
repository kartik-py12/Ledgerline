package app.ledgerline.core

import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.goals.Planner
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.money.IncomeDue
import app.ledgerline.core.money.SavingsPace
import app.ledgerline.core.money.TodayView
import app.ledgerline.core.time.daysTo
import kotlinx.datetime.LocalDate
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PlannerTest {
    private val date = LocalDate(2026, 12, 10)

    /** Free cash 22,000 over 22 days (1,000 a day), next stipend on 1 Jan. */
    private fun today(free: Long = 22_000_00, daysLeft: Int = 22) = TodayView(
        date = date, safeToSpendTodayPaise = if (free > 0) free / daysLeft else 0, spentTodayPaise = 0,
        leftTodayPaise = 0, saveTodayPaise = 0, savedTodayPaise = 0, saveBreakdown = emptyList(),
        spendableBalancePaise = free + 2_000_00, balanceAtDayStartPaise = free + 2_000_00, earmarkedPaise = 0,
        bufferPaise = 2_000_00, nextIncome = IncomeDue("inc", "Stipend", 25_000_00, LocalDate(2027, 1, 1)),
        daysLeft = daysLeft, billsBeforeIncome = emptyList(), billsBeforeIncomePaise = 0, freeCashPaise = free,
        streakDays = 0, wins = emptyList(),
    )
    private val pace = SavingsPace(300_00, 30) // ₹300 a day left over

    @Test
    fun buyNowWhenItFitsFreeCash() {
        val a = Planner.canIAfford("Headphones", 4_400_00, today(), pace)
        assertEquals(Lane.BUY_NOW, a.lane)
        assertEquals(1_000_00, a.safeToSpendBeforePaise)
        assertEquals((22_000_00 - 4_400_00) / 22, a.safeToSpendAfterPaise)
        assertEquals("Fits. After ₹4,400 you'd still have ₹800 a day until 1 Jan, with bills and your ₹2,000 buffer covered.", a.reason)
    }

    @Test
    fun exactlyFreeCashIsStillBuyNow() {
        val a = Planner.canIAfford("Exact", 22_000_00, today(), pace)
        assertEquals(Lane.BUY_NOW, a.lane)
        assertEquals(0, a.safeToSpendAfterPaise)
    }

    @Test
    fun planWithDailySetAsideAndDate() {
        // Glasses ₹44,300: ₹22,300 short; at ₹300 a day that is 75 days -> 23 Feb 2027.
        val a = Planner.canIAfford("Smart glasses", 44_300_00, today(), pace)
        assertEquals(Lane.PLAN, a.lane)
        assertEquals(22_300_00, a.shortfallPaise)
        assertEquals(LocalDate(2027, 2, 23), a.readyBy)
        assertEquals(29_734, a.dailySetAsidePaise) // ceil(22,30,000 / 75)
        assertEquals("Set aside ₹297 a day and it's yours by 23 Feb. Today's spending room would be ₹703.", a.reason)
        assertTrue(a.safeToSpendAfterPaise < a.safeToSpendBeforePaise)
    }

    @Test
    fun planHonoursAReachableTargetDate() {
        val a = Planner.canIAfford("Shoes", 30_000_00, today(), pace, targetDate = LocalDate(2027, 2, 8))
        assertEquals(Lane.PLAN, a.lane)
        assertEquals(LocalDate(2027, 2, 8), a.readyBy)
        assertEquals(Goalsish.ceil(8_000_00, 60), a.dailySetAsidePaise)
    }

    @Test
    fun unreachableTargetDateFallsBackToPace() {
        val a = Planner.canIAfford("Shoes", 30_000_00, today(), pace, targetDate = LocalDate(2026, 12, 12))
        assertEquals(Lane.PLAN, a.lane)
        assertEquals(LocalDate(2027, 1, 6), a.readyBy) // ₹8,000 short at ₹300 a day = 27 days
    }

    @Test
    fun somedayWhenMoreThanSixMonthsAway() {
        val a = Planner.canIAfford("Bike", 1_50_000_00, today(), pace)
        assertEquals(Lane.SOMEDAY, a.lane)
        assertEquals("At ₹300 a day left over, ₹1,50,000 is about 15 months away.", a.reason)
        assertEquals(a.safeToSpendBeforePaise, a.safeToSpendAfterPaise)
    }

    @Test
    fun somedayWhenNothingIsLeftOver() {
        val a = Planner.canIAfford("Bike", 50_000_00, today(), SavingsPace(0, 30))
        assertEquals(Lane.SOMEDAY, a.lane)
        assertTrue(a.reason.contains("₹28,000 short"))
    }

    @Test
    fun goalSavingsCountTowardTheItem() {
        val a = Planner.canIAfford("Laptop", 60_000_00, today(), pace, alreadySavedPaise = 60_000_00)
        assertEquals(Lane.BUY_NOW, a.lane)
        assertEquals(a.safeToSpendBeforePaise, a.safeToSpendAfterPaise)
        val b = Planner.canIAfford("Laptop", 60_000_00, today(), pace, alreadySavedPaise = 40_000_00)
        assertEquals(Lane.BUY_NOW, b.lane)
        assertEquals((22_000_00 - 20_000_00) / 22, b.safeToSpendAfterPaise)
    }

    @Test
    fun negativeFreeCashNeverHelps() {
        val a = Planner.canIAfford("Snack", 100_00, today(free = -5_000_00), pace)
        assertEquals(Lane.PLAN, a.lane)
        assertEquals(100_00, a.shortfallPaise)
        assertEquals(0, a.safeToSpendBeforePaise)
    }

    @Test
    fun spendingSoFarTodayCountsAgainstAPurchaseNow() {
        val spent = today().copy(spentTodayPaise = 2_000_00)
        assertEquals(Lane.BUY_NOW, Planner.canIAfford("Lamp", 20_000_00, spent, pace).lane)
        assertEquals(Lane.PLAN, Planner.canIAfford("Lamp", 20_000_01, spent, pace).lane)
    }

    @Test
    fun negativePriceIsRejected() {
        assertFailsWith<IllegalArgumentException> { Planner.canIAfford("x", -1, today(), pace) }
    }

    @Test
    fun wishlistSharesFreeCashAndPace() {
        val wishes = listOf(
            Wish("w1", "Desk lamp", 2_000_00, wantLevel = 3),
            Wish("w2", "Watch strap", 1_500_00, wantLevel = 5),
            Wish("w3", "Headphones", 19_000_00, wantLevel = 4),
            Wish("w4", "Camera", 60_000_00, wantLevel = 2),
            Wish("w5", "Already bought", 100_00, wantLevel = 5, boughtTxnId = "txn_x"),
        )
        val plans = Planner.planWishlist(wishes, emptyList(), today(), pace)
        assertEquals(listOf("w2", "w3", "w1", "w4"), plans.map { it.wish.id })
        assertEquals(Lane.BUY_NOW, plans[0].answer.lane)  // 1,500 of 22,000
        assertEquals(Lane.BUY_NOW, plans[1].answer.lane)  // 19,000 of 20,500
        assertEquals(Lane.PLAN, plans[2].answer.lane)     // only 1,500 left: 500 short
        assertEquals(Lane.SOMEDAY, plans[3].answer.lane)  // pace mostly used, 60,000 short
    }

    @Test
    fun wishLinkedToGoalUsesItsSavingsAndDate() {
        val goal = Goal("g", "Glasses", 44_300_00, 20_000_00, targetDate = LocalDate(2027, 3, 1))
        val plans = Planner.planWishlist(listOf(Wish("w", "Smart glasses", 44_300_00, goalId = "g", wantLevel = 5)), listOf(goal), today(), pace)
        val a = plans.single().answer
        assertEquals(Lane.PLAN, a.lane)
        assertEquals(LocalDate(2027, 3, 1), a.readyBy)
        assertEquals(2_300_00, a.shortfallPaise)
    }

    @Test
    fun wishesOnTheSameGoalDoNotReuseTheSameSavings() {
        // Review finding 15: 20k saved and two 20k wishes on the goal both came out "your savings already cover it".
        val goal = Goal("g", "Gadgets", 40_000_00, 20_000_00)
        val wishes = listOf(
            Wish("w1", "Tablet", 20_000_00, goalId = "g", wantLevel = 5),
            Wish("w2", "Speaker", 20_000_00, goalId = "g", wantLevel = 4),
        )
        val plans = Planner.planWishlist(wishes, listOf(goal), today(free = 0), pace)
        assertEquals(Lane.BUY_NOW, plans[0].answer.lane)
        assertEquals(0, plans[0].answer.shortfallPaise)
        assertTrue(plans[1].answer.lane != Lane.BUY_NOW, "second wish reused the goal's savings: ${plans[1].answer}")
        assertEquals(20_000_00, plans[1].answer.shortfallPaise)
    }

    @Test
    fun lanesAreMonotonicInPrice() {
        val r = Random(11)
        repeat(300) {
            val free = r.nextLong(-10_000_00, 50_000_00)
            val t = today(free = free, daysLeft = r.nextInt(1, 31))
            val p = SavingsPace(r.nextLong(0, 2_000_00), 30)
            val prices = (0 until 20).map { r.nextLong(0, 5_00_000_00) }.sorted()
            val lanes = prices.map { Planner.canIAfford("x", it, t, p).lane.ordinal }
            assertEquals(lanes.sorted(), lanes, "lanes not monotonic for free=$free pace=$p")
            for (price in prices) {
                val a = Planner.canIAfford("x", price, t, p)
                assertTrue(a.safeToSpendAfterPaise <= a.safeToSpendBeforePaise)
                assertTrue(a.safeToSpendAfterPaise >= 0)
                if (a.lane == Lane.PLAN) {
                    assertTrue(a.dailySetAsidePaise!! in 1..p.perDayPaise)
                    assertTrue(a.dailySetAsidePaise!! * date.daysUntilSafe(a.readyBy!!) >= a.shortfallPaise)
                }
            }
        }
    }
}

private object Goalsish {
    fun ceil(a: Long, b: Long) = (a + b - 1) / b
}

private fun LocalDate.daysUntilSafe(other: LocalDate): Long = this.daysTo(other).toLong()
