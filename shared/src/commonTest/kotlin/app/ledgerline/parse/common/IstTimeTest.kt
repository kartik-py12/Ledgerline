package app.ledgerline.parse.common

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class IstTimeTest {
    private val ref = IstTime.parseIso("2026-12-28T10:45")!!
    private fun f(s: String) = IstTime.find(s, ref)?.let(IstTime::format)

    @Test fun epochIsIstOffset() {
        // 2026-12-28T00:00 IST is 2026-12-27T18:30Z.
        assertEquals(1_798_396_200_000L, IstTime.parseIso("2026-12-28T00:00"))
    }
    @Test fun roundTrip() = assertEquals("2026-12-28T10:45", IstTime.format(ref))
    @Test fun dayMonYearAmPm() = assertEquals("2026-12-28T10:38", f("28 Dec 2026, 10:38 am"))
    @Test fun twoDigitYearCompact() = assertEquals("2026-12-28T09:15", f("on date 28Dec26 09:15"))
    @Test fun timeOnDate() = assertEquals("2026-12-28T22:40", f("10:40 pm on 28 Dec 2026"))
    @Test fun monthFirst() = assertEquals("2026-12-27T21:05", f("Dec 27, 2026 9:05 PM"))
    @Test fun numericDmy() = assertEquals("2026-12-28T10:20", f("28/12/2026 10:20:15"))
    @Test fun numericDmyTwoDigitYear() = assertEquals("2026-12-27T22:42", f("27-12-26 22:42"))
    @Test fun isoInText() = assertEquals("2026-12-28T08:00", f("at 2026-12-28 08:00:00 IST"))
    @Test fun yesterday() = assertEquals("2026-12-27T21:15", f("Yesterday 9:15 pm"))
    @Test fun today() = assertEquals("2026-12-28T09:02", f("Today, 9:02 am"))
    @Test fun missingYearUsesReferenceYear() = assertEquals("2026-12-27T21:05", f("27 Dec, 09:05 PM"))
    @Test fun missingYearInFutureRollsBack() = assertEquals("2025-12-30T09:00", f("30 Dec, 09:00 AM"))
    @Test fun dateOnlySameDayUsesReference() = assertEquals(ref, IstTime.find("on 28-12-2026", ref))
    @Test fun dateOnlyOtherDayIsNoon() = assertEquals("2026-12-26T12:00", f("on 26/12/2026"))
    @Test fun futureRejected() = assertNull(f("05 Jan 2027, 10:00 am"))
    @Test fun ancientRejected() = assertNull(f("01 Jan 2024, 10:00 am"))
    @Test fun invalidDateRejected() = assertNull(f("31/02/2026 10:00"))
    @Test fun noDate() = assertNull(f("Payment successful"))
    @Test fun leapDay() = assertEquals(IstTime.Civil(2028, 2, 29, 0, 0, 0), IstTime.toCivil(IstTime.toEpochMillis(IstTime.Civil(2028, 2, 29))))
}
