package app.ledgerline.parse.common

/**
 * Builds the short rawExcerpt kept on Evidence. The excerpt is for the owner's "why was this
 * captured?" view only, so it is cut to [MAX] characters and masked:
 * - a sentence that mentions a one-time code, PIN, password or CVV is dropped whole (bank safety
 *   footers such as "Never share your OTP" go, the transaction sentence stays); if a secret word
 *   is still left after that, or a code-like figure sits next to one, the excerpt is null;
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

    /** A code sitting next to a secret word: "482913 is your OTP", "OTP: 4829", "PIN 1234". */
    private val codeNearSecret = Regex(
        """(?:\b[0-9]{4,8}\b\s+(?:is\s+)?(?:your\s+|the\s+)?(?:OTP|one[\s-]?time|verification\s+code|passcode)\b)|(?:\b(?:OTP|one[\s-]?time\s+pass(?:word|code)?|verification\s+code|passcode|M?PIN)\b[^0-9]{0,20}\b[0-9]{4,8}\b)""",
        RegexOption.IGNORE_CASE,
    )
    private val sentenceSplit = Regex("""(?<!\bRs)(?<!\bNo)(?<!\bA/c)(?<=[.!?])\s+|\n+|\s+\|\s+""", RegexOption.IGNORE_CASE)

    fun containsSecret(text: String): Boolean = secretHint.containsMatchIn(text)

    /** True when [text] carries an actual one-time code or PIN (not just a "never share" warning). */
    fun containsCode(text: String): Boolean = codeNearSecret.containsMatchIn(text)

    fun excerpt(text: String?): String? {
        if (text.isNullOrBlank()) return null
        if (containsCode(text)) return null
        val kept = text.split(sentenceSplit).filterNot { containsSecret(it) }.joinToString(" ")
        if (containsSecret(kept)) return null
        var s = TextNorm.collapse(kept)
        s = cardLike.replace(s) { "XX" + it.value.takeLast(4) }
        s = longDigits.replace(s) { if (it.value.length == 12) it.value else "XX" + it.value.takeLast(4) }
        s = balance.replace(s, "")
        s = TextNorm.collapse(s)
        if (s.length > MAX) s = s.substring(0, MAX - 1) + "…"
        return s.ifEmpty { null }
    }
}
