package app.ledgerline.core

/**
 * Indian-style rupee formatting for short messages: "₹1,23,456", "₹12.50", "-₹40".
 * Whole rupees drop the paise; otherwise two decimals are shown.
 */
object MoneyFormat {
    fun rupees(paise: Long): String {
        val neg = paise < 0
        // Use the magnitude via unsigned-safe arithmetic (Long.MIN_VALUE has no positive twin).
        val abs = if (neg) -(paise + 1) + 1 else paise
        val whole = abs / 100
        val frac = (abs % 100).toInt()
        val body = group(whole.toString()) + if (frac != 0) "." + frac.toString().padStart(2, '0') else ""
        return (if (neg) "-₹" else "₹") + body
    }

    /** Rounds to whole rupees (half up) before formatting; for headline numbers. */
    fun wholeRupees(paise: Long): String {
        val r = if (paise >= 0) (paise + 50) / 100 else -((-paise + 50) / 100)
        return rupees(r * 100)
    }

    /** "1234567" -> "12,34,567": last three digits, then groups of two. */
    fun group(digits: String): String {
        if (digits.length <= 3) return digits
        val head = digits.substring(0, digits.length - 3)
        val tail = digits.substring(digits.length - 3)
        val sb = StringBuilder()
        val firstLen = head.length % 2
        if (firstLen > 0) sb.append(head.substring(0, firstLen))
        var i = firstLen
        while (i < head.length) {
            if (sb.isNotEmpty()) sb.append(',')
            sb.append(head.substring(i, i + 2))
            i += 2
        }
        return "$sb,$tail"
    }
}
