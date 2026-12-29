package app.ledgerline.wear.logic

import app.ledgerline.core.MoneyFormat
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Text the watch shows: money, times and day labels in the owner's zone (design.md §1.3, §5). */
class WatchFormat(val zone: TimeZone = TimeZone.of("Asia/Kolkata")) {

    /** "₹290" and ".59" for a hero number (paise part rendered at half size); paise empty when whole. */
    data class HeroParts(val sign: String, val rupees: String, val paise: String) {
        val text: String get() = sign + rupees + paise
    }

    fun hero(paise: Long): HeroParts {
        val neg = paise < 0
        val abs = if (neg) -paise else paise
        val whole = MoneyFormat.rupees((abs / 100) * 100)
        val frac = (abs % 100).toInt()
        return HeroParts(if (neg) MINUS else "", whole, if (frac == 0) "" else "." + frac.toString().padStart(2, '0'))
    }

    /** List amounts: whole when paise are 0 ("₹118"), else two decimals ("₹12.50"). */
    fun amount(paise: Long): String = MoneyFormat.rupees(paise).replace("-", MINUS)

    /** Rupees rounded down (what is left must never read as more than it is): "₹290". */
    fun floorRupees(paise: Long): String {
        val neg = paise < 0
        val abs = if (neg) -paise else paise
        return (if (neg) MINUS else "") + MoneyFormat.rupees((abs / 100) * 100)
    }

    /**
     * Whole rupees, half up, as the phone's planner writes plan figures ("₹260 a day", "Today's room →
     * ₹209"): the watch shows the same number the phone does, in one format.
     */
    fun whole(paise: Long): String = MoneyFormat.wholeRupees(paise).replace("-", MINUS)

    /** At most 6 characters for complications: "₹9,999", "₹12.6k", "₹1.2L", "−₹62". */
    fun compact(paise: Long): String {
        val neg = paise < 0
        val r = (if (neg) -paise else paise) / 100
        val body = when {
            r < 10_000 -> MoneyFormat.rupees(r * 100)
            r < 1_00_000 -> "₹" + oneDecimal(r, 1_000) + "k"
            r < 1_00_00_000 -> "₹" + oneDecimal(r, 1_00_000) + "L"
            else -> "₹" + oneDecimal(r, 1_00_00_000) + "Cr"
        }
        return (if (neg) MINUS else "") + body
    }

    private fun oneDecimal(value: Long, unit: Long): String {
        val tenths = value * 10 / unit // floor, so ₹12,690 reads ₹12.6k
        val whole = tenths / 10
        val frac = tenths % 10
        return if (frac == 0L || whole >= 100) whole.toString() else "$whole.$frac"
    }

    fun date(millis: Long): LocalDate = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone).date

    /** "9:43 AM". */
    fun time12(millis: Long): String {
        val t = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone)
        val h = t.hour % 12
        return "${if (h == 0) 12 else h}:${t.minute.toString().padStart(2, '0')} ${if (t.hour < 12) "AM" else "PM"}"
    }

    /** "9:43" (rows, where AM/PM is clear from context). */
    fun timeShort(millis: Long): String {
        val t = Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone)
        val h = t.hour % 12
        return "${if (h == 0) 12 else h}:${t.minute.toString().padStart(2, '0')}"
    }

    /** "Today", "Yesterday", "Fri" within the week, else "18 Dec". */
    fun dayLabel(millis: Long, now: Long): String {
        val d = date(millis)
        val diff = d.daysUntil(date(now))
        return when {
            diff == 0 -> "Today"
            diff == 1 -> "Yesterday"
            diff in 2..6 -> weekday(d.dayOfWeek)
            else -> shortDate(d)
        }
    }

    fun shortDate(d: LocalDate): String = "${d.day} ${MONTHS[d.month.number - 1]}"

    /** "20 Dec" from an ISO date string; the string itself if it doesn't parse. */
    fun shortDateIso(iso: String?): String? {
        if (iso.isNullOrBlank()) return null
        return runCatching { shortDate(LocalDate.parse(iso)) }.getOrDefault(iso)
    }

    /** "as of 7:30 PM" today, else "as of 18 Dec". */
    fun asOf(millis: Long, now: Long): String =
        if (date(millis) == date(now)) "as of ${time12(millis)}" else "as of ${shortDate(date(millis))}"

    /** "until 8:30 PM", or "until tomorrow 8:30 AM" / "until 22 Dec" further out. */
    fun until(millis: Long, now: Long): String {
        val diff = date(now).daysUntil(date(millis))
        return when {
            diff <= 0 -> "until ${time12(millis)}"
            diff == 1 -> "until tomorrow ${time12(millis)}"
            else -> "until ${shortDate(date(millis))}"
        }
    }

    /** Spoken form for TalkBack: "290 rupees 59 paise". */
    fun spoken(paise: Long): String {
        val neg = paise < 0
        val abs = if (neg) -paise else paise
        val r = abs / 100
        val p = abs % 100
        val base = if (p == 0L) "$r rupees" else "$r rupees $p paise"
        return if (neg) "minus $base" else base
    }

    companion object {
        /** U+2212, the typographic minus the design uses for "−₹62". */
        const val MINUS: String = "\u2212"
        private val MONTHS = listOf("Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec")
        fun weekday(d: DayOfWeek): String = when (d) {
            DayOfWeek.MONDAY -> "Mon"
            DayOfWeek.TUESDAY -> "Tue"
            DayOfWeek.WEDNESDAY -> "Wed"
            DayOfWeek.THURSDAY -> "Thu"
            DayOfWeek.FRIDAY -> "Fri"
            DayOfWeek.SATURDAY -> "Sat"
            DayOfWeek.SUNDAY -> "Sun"
            else -> d.name.take(3)
        }
        val IST: WatchFormat by lazy { WatchFormat() }
    }
}
