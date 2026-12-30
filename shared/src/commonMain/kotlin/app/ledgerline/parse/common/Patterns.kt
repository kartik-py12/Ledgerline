package app.ledgerline.parse.common

/** Shared regexes. Kept here so screen rules, templates and tests agree. */
object Patterns {
    /** A UPI VPA such as chai.wala@okaxis. The handle has no dot, which keeps emails out. */
    val VPA = Regex("""(?<![A-Za-z0-9.\-_])([A-Za-z0-9][A-Za-z0-9.\-_]{1,255}@[A-Za-z][A-Za-z0-9]{1,63})(?![A-Za-z0-9.@])""")

    /** A bare 12-digit UPI reference / UTR. */
    val UTR12 = Regex("""(?<![0-9])([0-9]{12})(?![0-9])""")

    /** The account's last four after a mask such as XX1234, ****1234, x1234, ending 1234. */
    val LAST4 = Regex("""(?:[Xx*•]{1,12}\s?|ending\s+(?:in\s+|with\s+)?|a/c\s+no\.?\s*|a/c\s+)([0-9]{4})(?![0-9])""", RegexOption.IGNORE_CASE)

    fun vpa(text: String?): String? = text?.let { VPA.find(it)?.groupValues?.get(1)?.lowercase() }

    fun utr(text: String?): String? = text?.let { UTR12.find(it)?.groupValues?.get(1) }
}
