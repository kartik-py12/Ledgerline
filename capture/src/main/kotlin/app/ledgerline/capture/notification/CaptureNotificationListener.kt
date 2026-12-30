package app.ledgerline.capture.notification

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import androidx.core.app.NotificationCompat
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.gmail.GmailSyncWorker
import app.ledgerline.parse.notification.NotificationText
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Reads notifications from SMS apps and the allowlisted UPI/bank apps. The package and the
 * pause/quiet state are checked before any extra is read; other apps' notifications are never
 * opened. OTPs, requests and promos are rejected by the parser and nothing of them is stored.
 */
class CaptureNotificationListener : NotificationListenerService() {
    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r -> Thread(r, "ledgerline-notif") }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val s = sbn ?: return
        // A new mail: fetch the bank ones now. What the notification says is never read; the sync looks only at
        // mail whose real sender address is a bank's, which a notification's display name can't prove.
        if (s.packageName == GMAIL) { GmailSyncWorker.now(this); return }
        val processor = CaptureRuntime.processor(this)
        val now = System.currentTimeMillis()
        if (!processor.wantsNotification(s.packageName, now)) return
        val n = s.notification ?: return
        if (n.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        if (s.isOngoing) return
        val text = extract(s.packageName, n, s.postTime, n.`when`) ?: return
        executor.execute { runCatching { processor.onNotification(text, System.currentTimeMillis()) } }
    }

    override fun onDestroy() {
        executor.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val GMAIL = "com.google.android.gm"

        /**
         * Pulls title/text/bigText; for messaging-style SMS notifications, the newest message.
         * [whenMillis] is Notification.when (the SMS's own time for SMS apps): it keeps the sighting's
         * identity across re-posts, so the same message seen again attaches instead of doubling.
         */
        fun extract(pkg: String, n: Notification, postTime: Long, whenMillis: Long = n.`when`): NotificationText? {
            val extras = n.extras ?: return null
            var title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
            var text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
            val big = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
            NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(n)?.let { style ->
                val last = style.messages.lastOrNull()
                if (last != null) {
                    text = last.text?.toString() ?: text
                    title = last.person?.name?.toString() ?: style.conversationTitle?.toString() ?: title
                }
            }
            if (text.isNullOrBlank() && big.isNullOrBlank()) return null
            return NotificationText(pkg, title, text, big, postedAt = postTime, whenMillis = whenMillis.takeIf { it > 0 })
        }
    }
}
