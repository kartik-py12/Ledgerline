package app.ledgerline.sync

/**
 * The payee name the watch may show and cache (review finding 17): identifiers removed first, the
 * same patterns the replica minimiser redacts (UPI ids, masked account numbers, long digit runs such
 * as UTRs and phone numbers), then the labels left dangling by them ("A/c", "Ref", "UTR"). Casing is
 * kept, so "SBI Card" stays "SBI Card"; the watch title-cases shouting names itself.
 *
 * Null when nothing readable is left ("ravi.k@okicici"): the watch then shows the category. Never
 * rebuilds a UPI id from its pieces (no "Ravi K" from the local part).
 *
 * The phone's `Payees.scrub` (new-payment notification, watch Recent rows, Mac replica) delegates
 * here, so every surface strips the same identifiers.
 */
object PayeeScrub {
    const val MAX_CHARS: Int = 40

    private val VPA = Regex("[a-z0-9._-]{2,}@[a-z][a-z0-9]+", RegexOption.IGNORE_CASE)
    private val MASKED_ACCOUNT = Regex("(?:x{2,}|\\*{2,})\\s?\\d{3,}", RegexOption.IGNORE_CASE)
    private val LONG_DIGITS = Regex("\\d(?:[\\s-]?\\d){5,}")
    private val LABELS = Regex("\\b(?:a/c(?:\\s*no\\.?)?|acct|account|ref(?:\\s*no\\.?)?|utr|rrn|txn(?:\\s*id)?|upi\\s*ref)(?=\\s|$|[^\\w/])", RegexOption.IGNORE_CASE)
    private val CONTROL = Regex("[\\u0000-\\u001f\\u007f-\\u009f\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]")
    private val EDGE_PUNCTUATION = Regex("^[\\s\\-:/|·,.#]+|[\\s\\-:/|·,.#]+$")

    fun payee(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val t = raw.replace(CONTROL, "")
            .replace(VPA, " ").replace(MASKED_ACCOUNT, " ").replace(LONG_DIGITS, " ")
            .replace(LABELS, " ")
            .replace(Regex("\\s+"), " ")
            .replace(EDGE_PUNCTUATION, "")
            .trim()
        if (t.none { it.isLetter() }) return null
        return if (t.length > MAX_CHARS) t.take(MAX_CHARS - 1).trimEnd() + "…" else t
    }
}
