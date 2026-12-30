package app.ledgerline.hub

/**
 * Writes the numbers in a text as English words before it is spoken, with Indian grouping (thousand, lakh,
 * crore). The Indian voices read digits in Hindi ("\u20b9381" becomes "teen sau ikyaasi rupaye"), and the owner
 * wants numbers in English in every language, Hindi sentences included.
 */
object SpokenNumbers {
    private val ONES = ("zero one two three four five six seven eight nine ten eleven twelve thirteen fourteen fifteen " +
        "sixteen seventeen eighteen nineteen").split(" ")
    private val TENS = ",,twenty,thirty,forty,fifty,sixty,seventy,eighty,ninety".split(",")
    private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
    private const val MONTH = "(Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|June?|July?|Aug(?:ust)?|Sept?(?:ember)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)"
    private const val NUM = """\d{1,3}(?:,\d{2,3})+(?:\.\d+)?|\d+(?:\.\d+)?"""

    private val MONEY = Regex("""(-)?(?:\u20b9|\bRs\.?)\s?($NUM)(?:\s?(lakhs?|crores?|thousand|k|L|Cr)\b)?""", RegexOption.IGNORE_CASE)
    private val DATE = Regex("""\b(\d{1,2})(?:st|nd|rd|th)?\s$MONTH\b(?:,?\s((?:19|20)\d{2})\b)?""")
    private val TIME = Regex("""\b(\d{1,2}):(\d{2})\b""")
    private val ORDINAL = Regex("""\b(\d{1,3})(?:st|nd|rd|th)\b""")
    private val PERCENT = Regex("""($NUM)\s?%""")
    private val PLAIN = Regex("""(?<![\w.,])(?:$NUM)(?![\w]|[.,]\d)""")

    fun of(text: String): String {
        return text
            .replace(MONEY) { m -> (if (m.groupValues[1].isEmpty()) "" else "minus ") + money(m.groupValues[2], m.groupValues[3]) }
            .replace(DATE) { m ->
                val day = m.groupValues[1].toInt()
                if (day !in 1..31) return@replace m.value
                val month = MONTHS.first { it.startsWith(m.groupValues[2].take(3)) }
                ordinal(day) + " " + month + (m.groupValues[3].takeIf { it.isNotEmpty() }?.let { " " + year(it.toInt()) } ?: "")
            }
            .replace(TIME) { m ->
                val min = m.groupValues[2].toInt()
                words(m.groupValues[1].toLong()) + when { min == 0 -> ""; min < 10 -> " oh " + ONES[min]; else -> " " + words(min.toLong()) }
            }
            .replace(ORDINAL) { m -> ordinal(m.groupValues[1].toInt()) }
            .replace(PERCENT) { m -> decimal(m.groupValues[1]) + " percent" }
            .replace(PLAIN) { m -> decimal(m.value) }
    }

    private fun money(n: String, unit: String): String {
        if (unit.isNotEmpty()) {
            // "\u20b92.5k" is a sum of money people say in full: two thousand five hundred.
            if (unit.lowercase() == "k") return money(java.math.BigDecimal(n.replace(",", "")).movePointRight(3).stripTrailingZeros().toPlainString(), "")
            return decimal(n) + " " + (if (unit.startsWith("l", true)) "lakh" else if (unit.startsWith("c", true)) "crore" else "thousand") + " rupees"
        }
        val (whole, part) = split(n)
        val rupees = whole.toLongOrNull() ?: return decimal(n) + " rupees"
        val paise = part.padEnd(2, '0').take(2).toInt()
        val r = words(rupees) + if (rupees == 1L) " rupee" else " rupees"
        return when {
            paise == 0 -> r
            rupees == 0L -> words(paise.toLong()) + " paise"
            else -> r + " and " + words(paise.toLong()) + " paise"
        }
    }

    private fun split(n: String): Pair<String, String> = n.replace(",", "").let { it.substringBefore('.') to it.substringAfter('.', "") }

    private fun decimal(n: String): String {
        val (whole, part) = split(n)
        val digits = { s: String -> s.map { ONES[it - '0'] }.joinToString(" ") }
        // An id or a phone number, not an amount: digit by digit.
        val w = if (whole.length > 9 || (whole.length > 1 && whole[0] == '0')) digits(whole) else words(whole.toLong())
        return if (part.isEmpty()) w else w + " point " + digits(part)
    }

    private fun year(y: Int): String = when {
        y in 2000..2009 -> words(y.toLong())
        y % 100 == 0 -> words(y / 100L) + " hundred"
        else -> words(y / 100L) + " " + (if (y % 100 < 10) "oh " else "") + words(y % 100L)
    }

    /** Indian grouping: thousand, lakh, crore. */
    fun words(n: Long): String = when {
        n < 20 -> ONES[n.toInt()]
        n < 100 -> TENS[(n / 10).toInt()].trim() + if (n % 10 == 0L) "" else "-" + ONES[(n % 10).toInt()]
        n < 1_000 -> join(n, 100, "hundred")
        n < 100_000 -> join(n, 1_000, "thousand")
        n < 10_000_000 -> join(n, 100_000, "lakh")
        else -> join(n, 10_000_000, "crore")
    }

    private fun join(n: Long, unit: Long, name: String): String = words(n / unit) + " " + name + if (n % unit == 0L) "" else " " + words(n % unit)

    private fun ordinal(n: Int): String {
        val w = words(n.toLong())
        val at = maxOf(w.lastIndexOf('-'), w.lastIndexOf(' ')) + 1
        val last = w.substring(at)
        val o = when (last) {
            "one" -> "first"; "two" -> "second"; "three" -> "third"; "five" -> "fifth"; "eight" -> "eighth"; "nine" -> "ninth"; "twelve" -> "twelfth"
            else -> if (last.endsWith("y")) last.dropLast(1) + "ieth" else last + "th"
        }
        return w.substring(0, at) + o
    }
}
