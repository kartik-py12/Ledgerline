package app.ledgerline.parse.email

/**
 * Builds the Gmail search query for alert mails and checks a From header against the allowlist.
 * Allowlist entries are either full addresses ("alerts@bank.example") or domains ("sbi.co.in",
 * which also covers subdomains such as "alerts.sbi.co.in").
 */
object GmailQuery {
    /**
     * Default senders: every bank in India at once, and the UPI and card apps. "bank.in" is the domain the
     * Reserve Bank moved all banks to; only a licensed bank can hold a name under it (slice.bank.in,
     * sbi.bank.in), so a bank that is added or moves there is read without a change here.
     */
    val DEFAULT_SENDERS: List<String> = listOf("bank.in", "sbi.co.in", "sbicard.com", "sliceit.com", "phonepe.com", "paytm.com")

    private val validToken = Regex("""^[A-Za-z0-9._%+\-]+(?:@[A-Za-z0-9.\-]+)?$""")
    private val addressInAngles = Regex("""<([^<>\s]+@[^<>\s]+)>""")
    private val bareAddress = Regex("""([A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,})""")

    /** Drops anything that could change the query's meaning (spaces, quotes, braces, operators). */
    fun sanitise(senders: List<String>): List<String> =
        senders.map { it.trim().lowercase() }.filter { it.isNotEmpty() && validToken.matches(it) && it.contains('.') }.distinct()

    /** e.g. `from:(sbi.co.in OR sliceit.com) newer_than:2d -in:chats`. Null when no valid sender is left. */
    fun build(senders: List<String> = DEFAULT_SENDERS, newerThanDays: Int): String? {
        val s = sanitise(senders)
        if (s.isEmpty()) return null
        val days = newerThanDays.coerceIn(1, 365)
        return "from:(" + s.joinToString(" OR ") + ") newer_than:${days}d -in:chats"
    }

    /** The email address in a From header ("SBI Alerts <alerts@sbi.co.in>" → "alerts@sbi.co.in"). */
    fun addressOf(from: String): String? =
        (addressInAngles.find(from)?.groupValues?.get(1) ?: bareAddress.find(from)?.groupValues?.get(1))?.lowercase()

    fun senderAllowed(from: String, senders: List<String> = DEFAULT_SENDERS): Boolean {
        val addr = addressOf(from) ?: return false
        val domain = addr.substringAfter('@')
        return sanitise(senders).any { s ->
            if ('@' in s) addr == s else domain == s || domain.endsWith(".$s")
        }
    }
}
