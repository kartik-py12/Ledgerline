package app.ledgerline.parse.notification

import app.ledgerline.parse.common.Fingerprint
import app.ledgerline.parse.common.TextNorm
import app.ledgerline.parse.text.TextChannel
import app.ledgerline.parse.text.TextMessage
import app.ledgerline.parse.text.TextResult
import app.ledgerline.parse.text.TextTemplateEngine

/**
 * A posted notification, reduced to what the parser may see. For SMS apps [title] is the sender
 * (e.g. "AD-SBIUPI"); for UPI/bank apps it is the app's headline. [bigText] wins over [text]
 * when the app supplied the expanded form.
 */
data class NotificationText(
    val packageName: String,
    val title: String?,
    val text: String?,
    val bigText: String? = null,
    /** StatusBarNotification.postTime: stable when the same notification is re-delivered. */
    val postedAt: Long,
    val seenAt: Long = postedAt,
)

class NotificationParser(val engine: TextTemplateEngine = TextTemplateEngine.fromJson(BundledNotificationTemplates.all)) {

    /** Packages worth listening to; everything else is dropped before any text is read. */
    val packages: Set<String> get() = engine.notificationPackages

    fun parse(n: NotificationText): TextResult {
        if (n.packageName !in packages) return TextResult.NoTemplate
        val body = (n.bigText?.takeIf { it.isNotBlank() } ?: n.text)?.takeIf { it.isNotBlank() } ?: return TextResult.NoTemplate
        val isSms = n.packageName in engine.smsPackagesView
        val first = engine.parse(message(n, body))
        // App notifications sometimes put the whole sentence in the title; retry with both.
        if (!isSms && first !is TextResult.Matched && first !is TextResult.Rejected && !n.title.isNullOrBlank()) {
            val second = engine.parse(message(n, n.title + ". " + body))
            if (second is TextResult.Matched || second is TextResult.Rejected) return second
        }
        return first
    }

    private fun message(n: NotificationText, body: String) =
        TextMessage(TextChannel.NOTIFICATION, n.packageName, n.title, null, body, sourceRef(n, body), n.postedAt, n.seenAt)

    /**
     * sourceRef = fingerprint of (sms|package, sender, normalised text, posted minute). The same
     * SMS shown by two SMS apps, or re-delivered after a reboot, gets the same ref.
     */
    fun sourceRef(n: NotificationText, body: String): String {
        val channel = if (n.packageName in engine.smsPackagesView) "sms" else n.packageName
        return "n_" + Fingerprint.of("notif", channel, TextNorm.key(n.title), TextNorm.key(body), (n.postedAt / 60_000L).toString())
    }
}
