package app.ledgerline.parse.reader

import app.ledgerline.parse.common.Fingerprint
import app.ledgerline.parse.email.EmailMessage
import app.ledgerline.parse.email.GmailQuery
import app.ledgerline.parse.email.HtmlText
import app.ledgerline.parse.notification.NotificationText
import kotlinx.serialization.Serializable

@Serializable
enum class ReadKind(val wire: String) { EMAIL("email"), SCREEN("screen"), NOTIFICATION("notification") }

/**
 * A text no template understood, waiting for the reader on the Mac. [text] is the original (kept
 * encrypted on the phone only); what is sent is [ReaderRedactor.redact] of it.
 */
@Serializable
data class UnreadText(
    /** Stable per message, so the same mail or screen is queued once. */
    val id: String,
    val kind: ReadKind,
    /** Package name, or the sender's domain for a mail. */
    val app: String,
    val text: String,
    /** Gmail message id or notification fingerprint; the evidence's sourceRef. Null for a screen: its content names it. */
    val ref: String? = null,
    /** When the message arrived or the screen was seen. */
    val at: Long,
) {
    companion object {
        /** Null when there is nothing to read. */
        fun of(m: EmailMessage): UnreadText? {
            val body = m.bodyText?.takeIf { it.isNotBlank() } ?: HtmlText.toPlain(m.bodyHtml)
            val domain = GmailQuery.addressOf(m.from)?.substringAfter('@') ?: return null
            return build(ReadKind.EMAIL, domain, "Subject: ${m.subject}\n$body", m.id, m.internalDate)
        }

        fun of(n: NotificationText): UnreadText? {
            val at = n.whenMillis?.takeIf { it in 1..n.postedAt } ?: n.postedAt
            val body = listOfNotNull(n.title, n.bigText?.takeIf { it.isNotBlank() } ?: n.text).joinToString("\n")
            return build(ReadKind.NOTIFICATION, n.packageName, body, Fingerprint.of(n.packageName, body, at.toString()), at)
        }

        fun screen(packageName: String, text: String, at: Long): UnreadText? = build(ReadKind.SCREEN, packageName, text, null, at)

        private fun build(kind: ReadKind, app: String, raw: String, ref: String?, at: Long): UnreadText? {
            val text = ReaderRedactor.clean(raw).take(ReaderRedactor.MAX_CHARS)
            if (text.none { it.isDigit() }) return null // no digit, no amount
            return UnreadText("c-" + Fingerprint.of(kind.wire, app, ref ?: text, if (ref == null) (at / 600_000).toString() else null), kind, app, text, ref, at)
        }
    }
}

/** One item of a `capture.read.result` (hub-worker docs/worker-api.md). Every string but the enums is a quote. */
@Serializable
data class ReadItem(
    val type: String = "",
    val amount: String = "",
    val basis: String = "",
    val direction: String? = null,
    val status: String? = null,
    val party: String? = null,
    val account: String? = null,
    val accountKind: String? = null,
    val toAccount: String? = null,
    val toAccountKind: String? = null,
    val time: String? = null,
    val reference: String? = null,
    val sure: Boolean = false,
)

/**
 * What an account was seen to hold. [exact] is false when the screen showed whole rupees only. A
 * reading that isn't [sure] (a picture lost the rupee sign, or may have made a digit of it) can only
 * confirm the balance worked out here, never change it.
 */
@Serializable
data class BalanceReading(val accountId: String, val paise: Long, val exact: Boolean, val at: Long, val app: String, val sure: Boolean = true)

/** The reader answer turned into facts the ledger takes. */
data class Reading(
    val evidence: List<app.ledgerline.parse.ParsedEvidence> = emptyList(),
    val balances: List<BalanceReading> = emptyList(),
    /** Items refused because a quote or amount didn't hold up. */
    val refused: Int = 0,
)

/** Who a package or sender is: the evidence `app` the templates use for it, and its own account's hint. */
data class ReadSource(val app: String, val ownAccount: String?) {
    companion object {
        private val known = listOf(
            listOf("indwin.c3.shareapp", "slice.bank.in", "sliceit.com") to ReadSource("slice", "Slice"),
            listOf("sbicard.com") to ReadSource("sbi_card", "SBI Card"),
            listOf("sbi.bank.in", "sbi.co.in") to ReadSource("sbi", "SBI"),
            listOf("com.phonepe.app", "phonepe.com") to ReadSource("phonepe", null),
            listOf("com.google.android.apps.nbu.paisa.user") to ReadSource("gpay", null),
            listOf("net.one97.paytm", "paytm.com") to ReadSource("paytm", null),
            listOf("in.org.npci.upiapp") to ReadSource("bhim", null),
        )

        fun of(app: String): ReadSource =
            known.firstOrNull { (names, _) -> names.any { app == it || app.endsWith(".$it") } }?.second ?: ReadSource(app, null)
    }
}
