package app.ledgerline.parse.common

object TextNorm {
    private val spaces = Regex("""[\s\u00A0]+""")

    fun collapse(s: String): String = s.replace(spaces, " ").trim()

    /** Lower-case, letters and digits only, single spaces. Used for fingerprints. */
    fun key(s: String?): String =
        s?.lowercase()?.replace(Regex("""[^a-z0-9@.]+"""), " ")?.let(::collapse) ?: ""

    /**
     * Clean a payee/counterparty string: trims labels ("Paid to", "To:"), a trailing VPA in
     * brackets, and stray punctuation. Returns null when nothing name-like is left.
     */
    fun cleanCounterparty(raw: String?): String? {
        if (raw == null) return null
        var s = collapse(raw)
        s = s.replace(Regex("""^(?:paid\s+to|sent\s+to|payment\s+to|received\s+from|money\s+sent\s+to|to|from|trf\s+to|transfer\s+to|at)[:\s]+""", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("""\s*[(\[][^)\]]*@[^)\]]*[)\]]\s*$"""), "")
        s = s.trim(' ', '.', ',', ':', '-', '/')
        if (s.length > 80) s = s.substring(0, 80).trim()
        if (s.isEmpty()) return null
        if (!s.any { it.isLetter() }) return null
        if (Money.AMOUNT_WITH_CURRENCY.containsMatchIn(s)) return null
        return s
    }
}
