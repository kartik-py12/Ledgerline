package app.ledgerline.ui.data

/**
 * Deterministic quick add with no AI: "250 chai from Slice", "₹1,200.50 groceries on SBI",
 * "rs 40 auto". Returns null when the text is not a quick add (it is then a question for the Mac).
 */
object QuickAdd {
    data class Parsed(val amountPaise: Long, val what: String, val account: String?)

    private val pattern = Regex(
        """^\s*(?:add\s+)?(?:₹|rs\.?\s*|inr\s*)?([0-9][0-9,]*(?:\.[0-9]{1,2})?)\s*(?:rupees|rs)?\s+(?:for\s+)?(.+?)(?:\s+(?:from|on|via|using)\s+([A-Za-z][A-Za-z ]{0,20}))?\s*$""",
        RegexOption.IGNORE_CASE,
    )
    private val questionWords = Regex("""\b(can|could|how|what|why|when|should|afford|much|am i|do i|did i)\b|\?""", RegexOption.IGNORE_CASE)

    fun parse(text: String): Parsed? {
        if (questionWords.containsMatchIn(text)) return null
        val m = pattern.matchEntire(text) ?: return null
        val digits = m.groupValues[1].replace(",", "")
        val whole = digits.substringBefore('.').toLongOrNull() ?: return null
        val fracText = digits.substringAfter('.', "")
        val frac = if (fracText.isEmpty()) 0 else fracText.padEnd(2, '0').toLong()
        val paise = whole * 100 + frac
        if (paise <= 0 || paise > 10_00_000_00L) return null
        val what = m.groupValues[2].trim().replaceFirstChar { it.uppercase() }
        if (what.isEmpty() || what.all { it.isDigit() }) return null
        val account = m.groupValues[3].trim().ifEmpty { null }
        return Parsed(paise, what, account)
    }
}
