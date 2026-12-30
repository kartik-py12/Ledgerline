package app.ledgerline.parse.common

/**
 * Indian rupee amount parsing. Money is always Long paise.
 *
 * Accepts "₹1,23,456.78", "Rs. 1,234.5", "Rs 500/-", "INR 99", "1,000.00", "₹ 20".
 * Rejects zero, negative, more than two decimals, and anything above [MAX_PAISE]
 * (₹10 crore, a sanity cap for a personal ledger).
 */
object Money {
    const val MAX_PAISE: Long = 10_000_000_000L // ₹10,00,00,000.00 in paise

    /** Currency prefix used by every amount search pattern. */
    const val CURRENCY = """(?:₹|\u20B9|Rs\.?|INR|Rupees)"""

    /** A rupee figure with Indian or Western grouping and optional paise. Group 1 is the number. */
    const val NUMBER = """([0-9]{1,3}(?:,[0-9]{2,3})*(?:\.[0-9]{1,2})?|[0-9]+(?:\.[0-9]{1,2})?)"""

    /** Currency followed by a number; group 1 is the number. */
    val AMOUNT_WITH_CURRENCY = Regex("""$CURRENCY\s*$NUMBER(?![0-9])""", RegexOption.IGNORE_CASE)

    fun parsePaise(raw: String?): Long? = parseBalance(raw)?.takeIf { it > 0 }

    /** Like [parsePaise], but an account can hold exactly zero. */
    fun parseBalance(raw: String?): Long? {
        if (raw == null) return null
        var s = raw.trim()
        s = s.replace(Regex("""^(?:₹|\u20B9|Rs\.?|INR|Rupees)\s*""", RegexOption.IGNORE_CASE), "")
        s = s.removeSuffix("/-").trim()
        s = s.replace(Regex("""\s*(?:Dr|Cr|DR|CR)\.?$"""), "").trim()
        s = s.replace(",", "").replace(" ", "")
        if (!Regex("""[0-9]+(\.[0-9]{1,2})?""").matches(s)) return null
        val parts = s.split('.')
        val rupees = parts[0].trimStart('0').ifEmpty { "0" }
        if (rupees.length > 10) return null
        val paise = if (parts.size == 2) parts[1].padEnd(2, '0') else "00"
        val value = rupees.toLong() * 100 + paise.toLong()
        if (value > MAX_PAISE) return null
        return value
    }

    /** First amount with a currency marker anywhere in [text]. */
    fun findFirst(text: String): Long? =
        AMOUNT_WITH_CURRENCY.find(text)?.groupValues?.get(1)?.let(::parsePaise)

    /** "₹1,234.50" for logs and excerpts (no locale formatting: that lives in the UI). */
    fun format(paise: Long): String {
        val r = paise / 100
        val p = paise % 100
        return "₹" + r + "." + p.toString().padStart(2, '0')
    }
}
