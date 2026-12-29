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
    /**
     * StatusBarNotification.postTime. Not stable: an update or a re-post gets a new one, so it only
     * dates the sighting; it is part of the identity only when [whenMillis] is unknown.
     */
    val postedAt: Long,
    val seenAt: Long = postedAt,
    /**
     * Notification.when, set by the posting app: for SMS apps the message's own timestamp, so the
     * same SMS keeps it across updates, re-posts after a reboot and a second SMS app. Pass it
     * whenever the platform gives it (0 or null means unknown).
     */
    val whenMillis: Long? = null,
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
        TextMessage(TextChannel.NOTIFICATION, n.packageName, n.title, null, body, sourceRef(n, body), receivedAt(n), n.seenAt)

    /** The app's `when` when it is plausible (not in the future, not days before the post), else the post time. */
    private fun receivedAt(n: NotificationText): Long {
        val w = n.whenMillis?.takeIf { it > 0 } ?: return n.postedAt
        return if (w <= n.postedAt + 5 * 60_000L && w >= n.postedAt - 2 * 86_400_000L) w else n.postedAt
    }

    /**
     * sourceRef = fingerprint of (sms|package, sender, normalised text, the app's own `when`). Nothing
     * the platform changes on an update or re-post is in it, so the same SMS shown by two SMS apps,
     * updated, or re-posted after a reboot gets the same ref, while two separate identical SMS
     * (different message times) stay two. Without `when` the posted minute stands in, and the
     * matcher's same-observer re-sighting rule catches a re-post in a later minute.
     */
    fun sourceRef(n: NotificationText, body: String): String {
        val channel = if (n.packageName in engine.smsPackagesView) "sms" else n.packageName
        val w = n.whenMillis?.takeIf { it > 0 }
        val stamp = if (w != null) "w" + w.toString() else (n.postedAt / 60_000L).toString()
        return "n_" + Fingerprint.of("notif", channel, TextNorm.key(n.title), TextNorm.key(body), stamp)
    }
}
