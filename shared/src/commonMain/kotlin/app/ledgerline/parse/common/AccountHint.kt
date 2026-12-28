package app.ledgerline.parse.common

/**
 * Normalises how texts name an account into a short hint: "SBI XX1234", "SBI Card XX4321",
 * "Slice", "XX1234". The ledger maps hints to accounts; parsers never see full numbers.
 */
object AccountHint {
    private val banks: List<Pair<Regex, String>> = listOf(
        Regex("""\bstate\s+bank(?:\s+of\s+india)?\b|\bSBI|\bYONO\b""", RegexOption.IGNORE_CASE) to "SBI",
        Regex("""\bslice\b""", RegexOption.IGNORE_CASE) to "Slice",
        Regex("""\bHDFC""", RegexOption.IGNORE_CASE) to "HDFC",
        Regex("""\bICICI""", RegexOption.IGNORE_CASE) to "ICICI",
        Regex("""\bAxis(?:\b|BK)""", RegexOption.IGNORE_CASE) to "Axis",
        Regex("""\bKotak""", RegexOption.IGNORE_CASE) to "Kotak",
        Regex("""\bPaytm\s+Payments\s+Bank\b""", RegexOption.IGNORE_CASE) to "Paytm PB",
    )
    private val card = Regex("""\b(?:credit|debit)?\s*card\b""", RegexOption.IGNORE_CASE)

    /** The bank named earliest in [text] (the sender id comes first in parser contexts). */
    fun bankOf(text: String): String? =
        banks.mapNotNull { (rx, name) -> rx.find(text)?.let { it.range.first to name } }.minByOrNull { it.first }?.second

    /**
     * [raw] is the account fragment a rule extracted (may be null); [context] is the wider text,
     * used to find the bank name when the fragment has only digits; [fallback] is the rule's
     * default (e.g. "Slice" for the Slice app).
     */
    fun normalise(raw: String?, context: String? = null, fallback: String? = null): String? {
        val src = raw ?: ""
        val last4 = Patterns.LAST4.find(src)?.groupValues?.get(1)
            ?: Regex("""(?<![0-9])([0-9]{4})(?![0-9])""").find(src)?.groupValues?.get(1)?.takeIf { raw != null && src.trim().length <= 24 }
        val bank = bankOf(src) ?: context?.let(::bankOf) ?: fallback
        val isCard = card.containsMatchIn(src)
        return when {
            last4 != null && bank != null -> if (isCard) "$bank Card XX$last4" else "$bank XX$last4"
            last4 != null -> if (isCard) "Card XX$last4" else "XX$last4"
            bank != null -> bank
            else -> null
        }
    }
}
