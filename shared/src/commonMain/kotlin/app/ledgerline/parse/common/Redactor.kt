package app.ledgerline.parse.common

/**
 * Builds the short rawExcerpt kept on Evidence. The excerpt is for the owner's "why was this
 * captured?" view only, so it is cut to [MAX] characters and masked:
 * - anything that looks like a one-time code, PIN or password message yields null (never stored);
 * - digit runs of 9+ digits other than a 12-digit UTR (account, card, phone numbers) keep only
 *   the last four ("XX1234");
 * - "Avl Bal"/"balance" figures are dropped (a balance is not part of the transaction).
 */
object Redactor {
    const val MAX = 200

    private val secretHint = Regex(
        """\b(?:OTP|one[\s-]?time\s+pass(?:word|code)?|verification\s+code|security\s+code|passcode|password|UPI\s*PIN|M?PIN\b|CVV)\b""",
        RegexOption.IGNORE_CASE,
    )
    private val longDigits = Regex("""(?<![0-9])[0-9]{9,19}(?![0-9])""")
    private val cardLike = Regex("""(?<![0-9])(?:[0-9]{4}[\s-]){3}[0-9]{4}(?![0-9])""")
    private val balance = Regex(
        """(?:Avl\.?\s*Bal(?:ance)?|Available\s+Balance|A/c\s+Bal(?:ance)?|Bal(?:ance)?)\s*(?:is|:|-)?\s*(?:₹|Rs\.?|INR)?\s*[0-9,]+(?:\.[0-9]{1,2})?""",
        RegexOption.IGNORE_CASE,
    )

    fun containsSecret(text: String): Boolean = secretHint.containsMatchIn(text)

    fun excerpt(text: String?): String? {
        if (text.isNullOrBlank()) return null
        if (containsSecret(text)) return null
        var s = TextNorm.collapse(text)
        s = cardLike.replace(s) { "XX" + it.value.takeLast(4) }
        s = longDigits.replace(s) { if (it.value.length == 12) it.value else "XX" + it.value.takeLast(4) }
        s = balance.replace(s, "")
        s = TextNorm.collapse(s)
        if (s.length > MAX) s = s.substring(0, MAX - 1) + "…"
        return s.ifEmpty { null }
    }
}
