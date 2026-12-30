package app.ledgerline.parse.common

/**
 * Time handling for Indian bank and UPI texts. Asia/Kolkata has been a fixed UTC+05:30 with no
 * daylight saving since 1945, so the conversion is plain arithmetic (no tz database, no
 * kotlinx-datetime version coupling). All results are epoch millis UTC.
 */
object IstTime {
    const val OFFSET_MS: Long = (5 * 60 + 30) * 60_000L
    private const val DAY_MS = 86_400_000L

    data class Civil(val year: Int, val month: Int, val day: Int, val hour: Int = 0, val minute: Int = 0, val second: Int = 0)

    fun toEpochMillis(c: Civil): Long =
        daysFromCivil(c.year, c.month, c.day) * DAY_MS + c.hour * 3_600_000L + c.minute * 60_000L + c.second * 1000L - OFFSET_MS

    fun toCivil(epochMillis: Long): Civil {
        val local = epochMillis + OFFSET_MS
        val days = floorDiv(local, DAY_MS)
        val ms = local - days * DAY_MS
        val (y, m, d) = civilFromDays(days)
        return Civil(y, m, d, (ms / 3_600_000L).toInt(), ((ms / 60_000L) % 60).toInt(), ((ms / 1000L) % 60).toInt())
    }

    /** "2026-12-28T10:42" in IST, for fixtures and logs. */
    fun format(epochMillis: Long): String {
        val c = toCivil(epochMillis)
        fun p(n: Int) = n.toString().padStart(2, '0')
        return "${c.year}-${p(c.month)}-${p(c.day)}T${p(c.hour)}:${p(c.minute)}"
    }

    /** Inverse of [format]; accepts "YYYY-MM-DDTHH:MM" or "YYYY-MM-DDTHH:MM:SS" in IST. */
    fun parseIso(s: String): Long? {
        val m = Regex("""(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2}))?""").matchEntire(s.trim()) ?: return null
        val g = m.groupValues
        return civilOrNull(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())?.let(::toEpochMillis)
    }

    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private const val MON = """(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Sept|Oct|Nov|Dec)[a-z]*"""
    private const val HM = """(\d{1,2})[:.](\d{2})(?:[:.](\d{2}))?\s*([AaPp]\.?[Mm]\.?)?"""

    private val opts = setOf(RegexOption.IGNORE_CASE)

    // 28 Dec 2026, 10:42 am | 28-Dec-26 10:42 | 28 December 2026 at 22:42:05 | 28Dec26 10:42
    private val dMonYTime = Regex("""(?<![0-9])(\d{1,2})[\s\-]?$MON[\s\-,']*(\d{4}|\d{2})?[\s,]*(?:at\s+|\|\s*)?$HM""", opts)
    // 10:42 AM on 28 Dec 2026 | 10:42 pm, 28 Dec
    private val timeDMonY = Regex("""$HM\s*(?:on|,|\|)?\s*(\d{1,2})[\s\-]?$MON[\s\-,']*(\d{4}|\d{2})?""", opts)
    // Dec 28, 2026 10:42 AM | Dec 28, 2026, 10:42 PM
    private val monDYTime = Regex("""$MON\s+(\d{1,2}),?\s+(\d{4})[\s,]*(?:at\s+)?$HM""", opts)
    // 28/12/2026 10:42 | 28-12-26 22:42:10 | 28/12/26, 10:42 PM
    private val dmyTime = Regex("""(?<![0-9])(\d{1,2})[/\-.](\d{1,2})[/\-.](\d{4}|\d{2})[\s,]+(?:at\s+)?$HM""", opts)
    // 2026-12-28 10:42:00 | 2026-12-28T10:42
    private val isoTime = Regex("""(\d{4})-(\d{2})-(\d{2})[T\s](\d{2}):(\d{2})(?::(\d{2}))?""")
    // Today, 10:42 AM | Yesterday 9:15 pm
    private val relTime = Regex("""\b(today|yesterday)[\s,]*(?:at\s+)?$HM""", opts)
    // Dates without time
    private val dMonY = Regex("""(?<![0-9])(\d{1,2})[\s\-]?$MON[\s\-,']*(\d{4}|\d{2})(?![0-9:])""", opts)
    private val dmy = Regex("""(?<![0-9])(\d{1,2})[/\-.](\d{1,2})[/\-.](\d{4}|\d{2})(?![0-9])""")
    private val isoDate = Regex("""(?<![0-9])(\d{4})-(\d{2})-(\d{2})(?![0-9])""")

    /**
     * Finds a timestamp in [text]. [reference] (usually seenAt) supplies a missing year and bounds
     * the result: anything later than reference + 1 day or older than 400 days is rejected.
     * A date with no time becomes [reference] when it is the same IST day, else 12:00 IST that day.
     */
    fun find(text: String, reference: Long): Long? {
        val candidates = sequence {
            isoTime.find(text)?.let { m -> val g = m.groupValues; yield(civilOrNull(g[1].toInt(), g[2].toInt(), g[3].toInt(), g[4].toInt(), g[5].toInt(), g[6].ifEmpty { "0" }.toInt())) }
            dMonYTime.find(text)?.let { m -> val g = m.groupValues; yield(build(g[1], g[2], g[3], g[4], g[5], g[6], g[7], reference)) }
            monDYTime.find(text)?.let { m -> val g = m.groupValues; yield(build(g[2], g[1], g[3], g[4], g[5], g[6], g[7], reference)) }
            timeDMonY.find(text)?.let { m -> val g = m.groupValues; yield(build(g[5], g[6], g[7], g[1], g[2], g[3], g[4], reference)) }
            dmyTime.find(text)?.let { m -> val g = m.groupValues; yield(buildNumeric(g[1], g[2], g[3], g[4], g[5], g[6], g[7])) }
            relTime.find(text)?.let { m ->
                val g = m.groupValues
                val base = toCivil(reference - if (g[1].equals("yesterday", true)) DAY_MS else 0L)
                val h = hour24(g[2].toInt(), g[5]) ?: return@let
                yield(civilOrNull(base.year, base.month, base.day, h, g[3].toInt(), g[4].ifEmpty { "0" }.toInt()))
            }
        }
        for (c in candidates) {
            val ms = c?.let(::toEpochMillis) ?: continue
            if (inBounds(ms, reference)) return ms
        }
        val dateOnly = sequence {
            isoDate.find(text)?.let { m -> val g = m.groupValues; yield(civilOrNull(g[1].toInt(), g[2].toInt(), g[3].toInt(), 12, 0, 0)) }
            dMonY.find(text)?.let { m -> val g = m.groupValues; yield(build(g[1], g[2], g[3], "12", "00", "", "", reference)) }
            dmy.find(text)?.let { m -> val g = m.groupValues; yield(buildNumeric(g[1], g[2], g[3], "12", "00", "", "")) }
        }
        val ref = toCivil(reference)
        for (c in dateOnly) {
            c ?: continue
            if (c.year == ref.year && c.month == ref.month && c.day == ref.day) return reference
            val ms = toEpochMillis(c)
            if (inBounds(ms, reference)) return ms
        }
        return null
    }

    private fun inBounds(ms: Long, reference: Long) = ms <= reference + DAY_MS && ms >= reference - 400 * DAY_MS

    private fun build(day: String, mon: String, year: String, h: String, mi: String, s: String, ampm: String, reference: Long): Civil? {
        val month = MONTHS.indexOf(mon.lowercase().take(3)) + 1
        if (month == 0) return null
        val hour = hour24(h.toInt(), ampm) ?: return null
        val d = day.toInt()
        val y = when {
            year.length == 4 -> year.toInt()
            year.length == 2 -> 2000 + year.toInt()
            else -> {
                val ref = toCivil(reference)
                val guess = civilOrNull(ref.year, month, d, hour, mi.toInt(), 0) ?: return null
                if (toEpochMillis(guess) > reference + DAY_MS) ref.year - 1 else ref.year
            }
        }
        return civilOrNull(y, month, d, hour, mi.toInt(), s.ifEmpty { "0" }.toInt())
    }

    private fun buildNumeric(day: String, month: String, year: String, h: String, mi: String, s: String, ampm: String): Civil? {
        val y = if (year.length == 2) 2000 + year.toInt() else year.toInt()
        val hour = hour24(h.toInt(), ampm) ?: return null
        return civilOrNull(y, month.toInt(), day.toInt(), hour, mi.toInt(), s.ifEmpty { "0" }.toInt())
    }

    private fun hour24(h: Int, ampm: String): Int? {
        val a = ampm.lowercase().replace(".", "")
        return when {
            a.isEmpty() -> if (h in 0..23) h else null
            h !in 1..12 -> null
            a == "am" -> if (h == 12) 0 else h
            else -> if (h == 12) 12 else h + 12
        }
    }

    fun civilOrNull(y: Int, m: Int, d: Int, h: Int, mi: Int, s: Int): Civil? {
        if (y !in 2000..2100 || m !in 1..12 || h !in 0..23 || mi !in 0..59 || s !in 0..59) return null
        if (d !in 1..daysInMonth(y, m)) return null
        return Civil(y, m, d, h, mi, s)
    }

    private fun daysInMonth(y: Int, m: Int): Int = when (m) {
        2 -> if ((y % 4 == 0 && y % 100 != 0) || y % 400 == 0) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    private fun floorDiv(a: Long, b: Long): Long {
        val q = a / b
        return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q
    }

    // Howard Hinnant's days_from_civil / civil_from_days.
    internal fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (month + (if (month > 2) -3 else 9)).toLong()
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097 + doe - 719468
    }

    internal fun civilFromDays(days: Long): Triple<Int, Int, Int> {
        val z = days + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val y = yoe + era * 400
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        return Triple((y + if (m <= 2) 1 else 0).toInt(), m, d)
    }
}
