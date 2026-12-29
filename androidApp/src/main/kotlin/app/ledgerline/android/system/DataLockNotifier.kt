package app.ledgerline.android.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import app.ledgerline.android.logic.LedgerWriter

/**
 * Tells the owner when the ledger can't be opened (review finding 4): one ongoing notification
 * that says nothing was deleted and that opening the app tries again ([LedgerWriter.retryOpen] on
 * resume). Removed as soon as the ledger opens. Framework only, so :appCheck compiles it.
 */
class DataLockNotifier(private val context: Context, private val smallIcon: Int) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    fun show(state: LedgerWriter.State) {
        val manager = nm ?: return
        val text = DataLockText.of(state)
        if (text == null) { manager.cancel(TAG, ID); return }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Problems opening your data", NotificationManager.IMPORTANCE_HIGH))
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val b = Notification.Builder(context, CHANNEL)
            .setSmallIcon(smallIcon)
            .setContentTitle(text.first)
            .setContentText(text.second)
            .setStyle(Notification.BigTextStyle().bigText(text.second))
            .setOngoing(true)
            .setLocalOnly(true)
        if (open != null) b.setContentIntent(PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
        runCatching { manager.notify(TAG, ID, b.build()) }
    }

    /**
     * "Turn off Mac AI" couldn't reach the Mac yet (review finding 6): a quiet ongoing line until the
     * Mac confirms it deleted its copy, so "off" is never read as "deleted".
     */
    fun forgetPending(pending: Boolean, macName: String) {
        val manager = nm ?: return
        if (!pending) { manager.cancel(FORGET_TAG, ID); return }
        manager.createNotificationChannel(NotificationChannel(FORGET_CHANNEL, "Mac AI", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(context, FORGET_CHANNEL)
            .setSmallIcon(smallIcon)
            .setContentTitle(DataLockText.forgetTitle(macName))
            .setContentText(DataLockText.FORGET_TEXT)
            .setStyle(Notification.BigTextStyle().bigText(DataLockText.FORGET_TEXT))
            .setOngoing(true)
            .setLocalOnly(true)
            .build()
        runCatching { manager.notify(FORGET_TAG, ID, n) }
    }

    private companion object {
        const val CHANNEL = "ledgerline-data-lock"
        const val TAG = "ledgerline-data-lock"
        const val FORGET_CHANNEL = "ledgerline-mac-ai"
        const val FORGET_TAG = "ledgerline-forget-pending"
        const val ID = 7301
    }
}

/** The words for [DataLockNotifier], pure so they are unit tested. Null: nothing to show. */
object DataLockText {
    fun of(state: LedgerWriter.State): Pair<String, String>? = when (state) {
        is LedgerWriter.State.Failed -> if (state.keyUnreadable) {
            "Ledgerline can't unlock your data" to
                "Android's key store didn't open your data key just now. Nothing has been deleted. Unlock your phone and open Ledgerline to try again."
        } else {
            "Ledgerline can't open your data" to
                "Your ledger didn't open. Nothing has been deleted. Open Ledgerline to try again; if it keeps happening, restart the phone."
        }
        else -> null
    }

    fun forgetTitle(macName: String) = "Waiting to reach $macName to delete its copy"
    const val FORGET_TEXT = "Mac AI is off: nothing more is sent. Your Mac still has the copy from before; Ledgerline asks it to delete it as soon as the phone reaches it."
}
