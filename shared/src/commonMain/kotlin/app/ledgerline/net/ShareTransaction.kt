package app.ledgerline.net

import app.ledgerline.core.Direction
import app.ledgerline.core.Names
import app.ledgerline.core.Transaction
import app.ledgerline.core.time.Days
import kotlinx.datetime.TimeZone

/**
 * Guards what may go to the sharing server. The server enforces the same rules (unknown fields
 * rejected, 9+ digit runs rejected in free text); checking here first means a capture-derived
 * string never even leaves the phone, and the user gets a clear error instead of a 400.
 */
object SharingPrivacy {
    private val LONG_DIGITS = Regex("\\d(?:[\\s-]?\\d){8,}")
    private val VPA = Regex("[a-z0-9._-]{2,}@[a-z][a-z0-9]+", RegexOption.IGNORE_CASE)
    private val MASKED_ACCOUNT = Regex("(?:x{2,}|\\*{2,})\\s?\\d{3,}", RegexOption.IGNORE_CASE)

    class PrivacyException(message: String) : IllegalArgumentException(message)

    fun checkText(s: String) {
        if (LONG_DIGITS.containsMatchIn(s)) throw PrivacyException("Text looks like it has a reference or account number in it")
        if (VPA.containsMatchIn(s)) throw PrivacyException("Text looks like it has a UPI ID in it")
        if (MASKED_ACCOUNT.containsMatchIn(s)) throw PrivacyException("Text looks like it has an account number in it")
    }

    fun check(req: CreateExpenseRequest) {
        checkText(req.description)
        req.category?.let(::checkText)
    }

    /** A safe display name from a captured counterparty: identifiers removed, one line, at most [max] chars. */
    fun scrub(raw: String?, max: Int = 60): String? {
        if (raw == null) return null
        val t = raw.replace(VPA, " ").replace(MASKED_ACCOUNT, " ").replace(Regex("\\d(?:[\\s-]?\\d){5,}"), " ")
            .replace(Regex("[\\p{Cntrl}\\u200b-\\u200f\\u202a-\\u202e\\u2066-\\u2069]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (t.isEmpty()) return null
        return if (t.length > max) t.take(max).trimEnd() else t
    }
}

/** Who shares a "split this" expense, and how. Member ids are the group's server member ids. */
data class SplitChoice(
    val groupId: String,
    val payerMemberId: String,
    val memberIds: List<String>,
    /** Equal by default; for exact/percent/shares give one value per member id. */
    val splitType: String = SplitType.EQUAL,
    val values: Map<String, Long> = emptyMap(),
    /** The user's own words win over the captured counterparty. */
    val description: String? = null,
    val categoryName: String? = null,
)

/**
 * "Split this transaction": turns a captured debit into a shared expense request.
 *
 * Only the amount, a scrubbed description, the category name and the date (India) go out. The
 * transaction id, UTR, VPA, account, evidence and note stay on the phone; the expense gets a fresh
 * client UUID as its idempotency key, so the server never learns which ledger row it came from.
 */
object ShareTransaction {
    fun request(txn: Transaction, choice: SplitChoice, newId: () -> String, zone: TimeZone = TimeZone.of(Days.DEFAULT_ZONE)): CreateExpenseRequest {
        require(txn.direction == Direction.DEBIT) { "only money you paid can be split" }
        require(txn.amountPaise > 0) { "nothing to split" }
        require(choice.memberIds.isNotEmpty()) { "pick who shares it" }
        val description = SharingPrivacy.scrub(choice.description, 120)
            // Scrub the raw text first: display() would split "chai.wala@okaxis" into harmless-looking words.
            ?: SharingPrivacy.scrub(txn.counterparty)?.let { Names.display(it) }?.let { SharingPrivacy.scrub(it) }
            ?: "Shared expense"
        val shares = choice.memberIds.map { m ->
            ShareInput(m, if (choice.splitType == SplitType.EQUAL) null else (choice.values[m] ?: 0L))
        }
        val req = CreateExpenseRequest(
            id = newId(),
            payerMemberId = choice.payerMemberId,
            totalPaise = txn.amountPaise,
            description = description,
            category = SharingPrivacy.scrub(choice.categoryName, 40),
            date = Days(zone).dateOf(txn.occurredAt).toString(),
            splitType = choice.splitType,
            shares = shares,
        )
        SharingPrivacy.check(req)
        return req
    }
}
