package app.ledgerline.ui

import app.ledgerline.core.MoneyFormat
import app.ledgerline.core.time.Days
import app.ledgerline.core.time.daysTo
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Display formatting in the owner's zone. Money always comes from [MoneyFormat] (Indian grouping). */
object Fmt {
    var days: Days = Days.IST

    private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
    private val DOW = mapOf(
        DayOfWeek.MONDAY to "Mon", DayOfWeek.TUESDAY to "Tue", DayOfWeek.WEDNESDAY to "Wed", DayOfWeek.THURSDAY to "Thu",
        DayOfWeek.FRIDAY to "Fri", DayOfWeek.SATURDAY to "Sat", DayOfWeek.SUNDAY to "Sun",
    )
    private val DOW_LONG = mapOf(
        DayOfWeek.MONDAY to "Monday", DayOfWeek.TUESDAY to "Tuesday", DayOfWeek.WEDNESDAY to "Wednesday", DayOfWeek.THURSDAY to "Thursday",
        DayOfWeek.FRIDAY to "Friday", DayOfWeek.SATURDAY to "Saturday", DayOfWeek.SUNDAY to "Sunday",
    )

    fun money(paise: Long): String = MoneyFormat.rupees(paise)
    fun whole(paise: Long): String = MoneyFormat.wholeRupees(paise)

    /** Signed for lists: credits "+₹600", debits "₹240" (debits are the default, so no minus). */
    fun signed(paise: Long, credit: Boolean): String = if (credit) "+" + money(paise) else money(paise)

    /** "7:30 PM" (design.md 5: 12-hour with AM/PM). */
    fun time(millis: Long): String {
        val t = Instant.fromEpochMilliseconds(millis).toLocalDateTime(days.zone)
        val h12 = if (t.hour % 12 == 0) 12 else t.hour % 12
        return "$h12:${t.minute.toString().padStart(2, '0')} ${if (t.hour < 12) "AM" else "PM"}"
    }

    /** "11:00 PM" for minutes after midnight. */
    fun clock(minuteOfDay: Int): String {
        val h = minuteOfDay / 60
        return "${if (h % 12 == 0) 12 else h % 12}:${(minuteOfDay % 60).toString().padStart(2, '0')} ${if (h < 12) "AM" else "PM"}"
    }

    /** "20 Dec". */
    fun shortDate(d: LocalDate): String = "${d.day} ${MONTHS[d.month.number - 1]}"

    /** "Sun 20 Dec". */
    fun dayDate(d: LocalDate): String = "${DOW.getValue(d.dayOfWeek)} ${d.day} ${MONTHS[d.month.number - 1]}"

    fun weekday(d: LocalDate): String = DOW_LONG.getValue(d.dayOfWeek)

    fun date(millis: Long): LocalDate = days.dateOf(millis)

    /** "Today", "Yesterday", "Fri 18 Dec". */
    fun dayLabel(d: LocalDate, today: LocalDate): String = when (d.daysTo(today)) {
        0 -> "Today"
        1 -> "Yesterday"
        else -> dayDate(d)
    }

    /** "just now", "2 min ago", "3 h ago", "yesterday", "4 days ago". */
    fun ago(millis: Long?, now: Long): String {
        if (millis == null) return "never"
        val s = (now - millis) / 1000
        return when {
            s < 60 -> "just now"
            s < 3_600 -> "${s / 60} min ago"
            s < 86_400 -> "${s / 3_600} h ago"
            s < 2 * 86_400 -> "yesterday"
            else -> "${s / 86_400} days ago"
        }
    }

    /** "in 4 days", "tomorrow", "today". */
    fun until(d: LocalDate, today: LocalDate): String = when (val n = today.daysTo(d)) {
        0 -> "today"
        1 -> "tomorrow"
        in 2..60 -> "in $n days"
        else -> "on ${shortDate(d)}"
    }

    fun bytes(b: Long): String = when {
        b >= 1_048_576 -> "${(b * 10 / 1_048_576) / 10.0} MB"
        b >= 1024 -> "${b / 1024} KB"
        else -> "$b B"
    }

    /** Whole percent, always floored (₹8,039 of ₹15,000 is 53%, never 54%): the one percent rule for every screen. */
    fun percent(part: Long, whole: Long): Int = if (whole <= 0) 0 else ((part.coerceAtLeast(0) * 100) / whole).toInt().coerceAtMost(100)

    fun percentOf(fraction: Float): Int = kotlin.math.floor(fraction.coerceIn(0f, 1f) * 100f + 1e-4f).toInt()

    /** A true minus sign (U+2212), never a hyphen: "−₹59.41". */
    const val MINUS = "\u2212"
    fun negative(paise: Long): String = MINUS + money(kotlin.math.abs(paise))

    /** Elapsed seconds in mono without the double-wide gap: "4s". */
    fun seconds(n: Int): String = "${n}s"

    /** A range with an en dash: "1–10 Dec". */
    fun range(a: String, b: String): String = "$a\u2013$b"
}
