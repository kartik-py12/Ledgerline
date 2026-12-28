package app.ledgerline.core

import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.Goals
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.time.Days
import app.ledgerline.core.time.lengthOfMonth
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ScheduleAndFormatTest {
    private fun day(y: Int, m: Int, d: Int) = LocalDate(y, m, d)

    @Test
    fun monthlyClampsToMonthEnd() {
        val s = Schedule.Monthly(31)
        assertEquals(day(2027, 1, 31), s.next(day(2027, 1, 5)))
        assertEquals(day(2027, 2, 28), s.next(day(2027, 2, 1)))
        assertEquals(day(2028, 2, 29), s.next(day(2028, 2, 1)))
        assertEquals(day(2027, 3, 31), s.next(day(2027, 3, 1)))
        assertEquals(day(2027, 4, 30), s.next(day(2027, 4, 1)))
        assertEquals(12, s.occurrences(day(2027, 1, 1), day(2028, 1, 1)).size)
    }

    @Test
    fun monthlyRollsOver() {
        val s = Schedule.Monthly(1)
        assertEquals(day(2026, 12, 1), s.next(day(2026, 12, 1)))
        assertEquals(day(2027, 1, 1), s.next(day(2026, 12, 2)))
    }

    @Test
    fun weeklyYearlyOnce() {
        // 2026-12-10 is a Thursday.
        assertEquals(day(2026, 12, 14), Schedule.Weekly(1).next(day(2026, 12, 10)))
        assertEquals(day(2026, 12, 10), Schedule.Weekly(4).next(day(2026, 12, 10)))
        assertEquals(5, Schedule.Weekly(4).occurrences(day(2026, 12, 1), day(2027, 1, 1)).size)
        assertEquals(day(2027, 3, 8), Schedule.Yearly(3, 8).next(day(2026, 12, 10)))
        assertEquals(day(2027, 2, 28), Schedule.Yearly(2, 29).next(day(2026, 12, 10)))
        assertEquals(day(2026, 12, 20), Schedule.Once(day(2026, 12, 20)).next(day(2026, 12, 10)))
        assertNull(Schedule.Once(day(2026, 12, 1)).next(day(2026, 12, 10)))
        assertEquals(emptyList(), Schedule.Once(day(2026, 12, 1)).occurrences(day(2026, 12, 2), day(2027, 1, 1)))
    }

    @Test
    fun rupeeFormatting() {
        assertEquals("₹0", MoneyFormat.rupees(0))
        assertEquals("₹0.05", MoneyFormat.rupees(5))
        assertEquals("₹12.50", MoneyFormat.rupees(1250))
        assertEquals("₹999", MoneyFormat.rupees(99900))
        assertEquals("₹1,000", MoneyFormat.rupees(100000))
        assertEquals("₹12,345", MoneyFormat.rupees(1234500))
        assertEquals("₹1,23,456.78", MoneyFormat.rupees(12345678))
        assertEquals("₹1,00,00,000", MoneyFormat.rupees(1_000_000_000))
        assertEquals("-₹40", MoneyFormat.rupees(-4000))
        assertEquals("₹13", MoneyFormat.wholeRupees(1250))
        assertEquals("₹12", MoneyFormat.wholeRupees(1249))
        assertEquals("-₹13", MoneyFormat.wholeRupees(-1250))
        MoneyFormat.rupees(Long.MIN_VALUE) // must not throw
    }

    @Test
    fun daysUseIndiaTime() {
        val d = Days.IST
        // 2026-12-01 00:00 IST is 2026-11-30 18:30 UTC.
        assertEquals(1_796_063_400_000L, d.startOf(day(2026, 12, 1)))
        assertEquals(day(2026, 11, 30), d.dateOf(1_796_063_400_000L - 1))
        assertEquals(day(2026, 12, 1), d.dateOf(T0))
        assertEquals(31, day(2026, 12, 5).lengthOfMonth())
        assertEquals(29, day(2028, 2, 5).lengthOfMonth())
        val utc = Days(TimeZone.UTC)
        assertEquals(day(2026, 11, 30), utc.dateOf(d.startOf(day(2026, 12, 1))))
    }

    @Test
    fun goalHelpers() {
        val g = Goal("g", "Phone", 10_000_00, 2_500_00, targetDate = day(2026, 12, 31))
        assertEquals(25, g.percent)
        assertEquals(7_500_00, g.remainingPaise)
        assertEquals(Goals.ceilDiv(7_500_00, 21), Goals.dailyNeed(g, g.savedPaise, day(2026, 12, 10)))
        assertEquals(7_500_00, Goals.dailyNeed(g, g.savedPaise, day(2027, 1, 5))) // past due: all of it now
        assertEquals(0, Goals.dailyNeed(g.copy(targetDate = null), 0, day(2026, 12, 10)))
        assertEquals(3, Goals.ceilDiv(7, 3))
        assertEquals(-2, Goals.ceilDiv(-7, 3))
        assertEquals(100, Goal("x", "x", 0).percent)
    }
}
