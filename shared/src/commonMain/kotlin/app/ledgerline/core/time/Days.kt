package app.ledgerline.core.time

import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.daysUntil
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/**
 * Calendar helpers. Money and goals reason in whole local days in the owner's zone
 * (Asia/Kolkata by default); storage stays epoch millis UTC.
 */
class Days(val zone: TimeZone = TimeZone.of(DEFAULT_ZONE)) {

    /** Local date of an epoch-millis instant. */
    fun dateOf(millis: Long): LocalDate =
        Instant.fromEpochMilliseconds(millis).toLocalDateTime(zone).date

    /** Epoch millis of the local midnight that starts [date]. */
    fun startOf(date: LocalDate): Long = date.atStartOfDayIn(zone).toEpochMilliseconds()

    /** Epoch millis of the local midnight that ends [date] (start of the next day). */
    fun endOf(date: LocalDate): Long = startOf(date.plusDays(1))

    fun isOn(millis: Long, date: LocalDate): Boolean = millis >= startOf(date) && millis < endOf(date)

    /** Epoch millis for a local wall time. */
    fun at(date: LocalDate, hour: Int, minute: Int = 0, second: Int = 0): Long =
        startOf(date) + ((hour * 60L + minute) * 60L + second) * 1000L

    companion object {
        const val DEFAULT_ZONE = "Asia/Kolkata"
        val IST: Days by lazy { Days() }
    }
}

fun LocalDate.plusDays(n: Int): LocalDate = this.plus(DatePeriod(days = n))
fun LocalDate.plusMonths(n: Int): LocalDate = this.plus(DatePeriod(months = n))

/** Whole days from this date to [other] (negative when [other] is earlier). */
fun LocalDate.daysTo(other: LocalDate): Int = this.daysUntil(other)

/** Number of days in this date's month. */
fun LocalDate.lengthOfMonth(): Int {
    val first = LocalDate(year, month.number, 1)
    return first.daysUntil(first.plusMonths(1))
}

/** First day of this date's month. */
fun LocalDate.firstOfMonth(): LocalDate = LocalDate(year, month.number, 1)

/** The [day]-th of this date's month, clamped to the month length (31 -> 28 in February). */
fun LocalDate.withDayClamped(day: Int): LocalDate =
    LocalDate(year, month.number, day.coerceIn(1, lengthOfMonth()))
