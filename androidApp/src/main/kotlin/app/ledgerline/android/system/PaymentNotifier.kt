package app.ledgerline.android.system

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import app.ledgerline.android.HasGraph
import app.ledgerline.android.logic.PaymentAlerts
import app.ledgerline.core.TxnFields
import app.ledgerline.sync.PaymentNotificationContract
import kotlinx.coroutines.launch

/**
 * Posts the "new payment" notification that Wear OS bridges to the watch, item by item from
 * [PaymentNotificationContract]'s checklist: its channel, group and bridge tag, tag = transaction id
 * so updates replace in place, and three wearable actions (Category with RemoteInput choices, Split
 * and Not mine, the last two opening the phone). Framework APIs only (android.app.Notification,
 * RemoteInput, Notification.WearableExtender), so :appCheck type-checks it locally.
 */
class PaymentNotifier(
    private val context: Context,
    private val smallIcon: Int,
    private val openTxn: (txnId: String, action: String) -> Intent,
    /** The notification tag for a ledger id: the watch's opaque id (the tag bridges; the ledger id stays in phone-only intents). */
    private val tagOf: (String) -> String = { it },
) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    fun ensureChannel() {
        val ch = NotificationChannel(PaymentNotificationContract.CHANNEL_ID, "New payments", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "A payment Ledgerline just captured, with quick actions on your watch"
            setSound(null, null)
            enableVibration(true)
            vibrationPattern = PaymentNotificationContract.VIBRATE_NORMAL
        }
        nm?.createNotificationChannel(ch)
    }

    fun post(batch: PaymentAlerts.Batch) {
        val manager = nm ?: return
        if (Build.VERSION.SDK_INT >= 33 && !manager.areNotificationsEnabled()) return
        ensureChannel()
        // No tag (the id key can't be read right now): skip rather than tag with a UTR-derived id.
        for (a in batch.alerts) runCatching { tagOf(a.txnId) }.getOrNull()?.let { manager.notify(it, PaymentNotificationContract.NOTIFICATION_ID, build(a)) }
        batch.summary?.let { manager.notify(SUMMARY_TAG, PaymentNotificationContract.NOTIFICATION_ID, summary(it)) }
    }

    private fun build(a: PaymentAlerts.Alert): Notification {
        val categorise = Notification.Action.Builder(null, "Category", broadcast(a.txnId, PaymentNotificationContract.ACTION_CATEGORISE, mutable = true))
            .addRemoteInput(
                RemoteInput.Builder(PaymentNotificationContract.REMOTE_INPUT_CATEGORY)
                    .setLabel("Category")
                    .setChoices(a.choices.map { it.label }.toTypedArray())
                    .setAllowFreeFormInput(false)
                    .build(),
            )
            .build()
        val launches = Notification.Action.WearableExtender().setHintLaunchesActivity(true)
        val split = Notification.Action.Builder(null, "Split", activity(a.txnId, PaymentNotificationContract.ACTION_SPLIT)).extend(launches).build()
        val notMine = Notification.Action.Builder(null, "Not mine", activity(a.txnId, PaymentNotificationContract.ACTION_NOT_MINE)).extend(launches).build()
        val wear = Notification.WearableExtender()
            .setBridgeTag(PaymentNotificationContract.BRIDGE_TAG)
            .addAction(categorise).addAction(split).addAction(notMine)
        // setVibrate on the notification (deprecated for the phone, where the channel decides) still sets the watch buzz pattern.
        return Notification.Builder(context, PaymentNotificationContract.CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(a.title)
            .setContentText(a.text)
            .setWhen(a.at)
            .setShowWhen(true)
            .setGroup(PaymentNotificationContract.GROUP_KEY)
            .setOnlyAlertOnce(true)
            .setLocalOnly(false)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setVibrate(a.vibration)
            .setContentIntent(activity(a.txnId, ACTION_OPEN))
            .addAction(categorise).addAction(split).addAction(notMine)
            .extend(wear)
            // Lock screen: no payee or amount even with "show all content" (review item 22).
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(lockScreenVersion(LockScreen.PAYMENT))
            .build()
    }

    private fun summary(text: String): Notification = Notification.Builder(context, PaymentNotificationContract.CHANNEL_ID)
        .setSmallIcon(smallIcon)
        .setContentTitle(text)
        .setGroup(PaymentNotificationContract.GROUP_KEY)
        .setGroupSummary(true)
        .setOnlyAlertOnce(true)
        .setAutoCancel(true)
        .setVisibility(Notification.VISIBILITY_PRIVATE)
        .setPublicVersion(lockScreenVersion(LockScreen.PAYMENT))
        .build()

    /** What the lock screen shows instead of the payment: the app and a generic line, nothing personal. */
    private fun lockScreenVersion(text: String): Notification = Notification.Builder(context, PaymentNotificationContract.CHANNEL_ID)
        .setSmallIcon(smallIcon)
        .setContentTitle(LockScreen.TITLE)
        .setContentText(text)
        .build()

    private fun broadcast(txnId: String, action: String, mutable: Boolean): PendingIntent {
        val i = Intent(context, PaymentActionReceiver::class.java).setAction(action).putExtra(PaymentNotificationContract.EXTRA_TXN_ID, txnId)
        // FLAG_MUTABLE is required for RemoteInput to add the reply (API 31+); older releases are mutable by default.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (mutable && Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else if (!mutable) PendingIntent.FLAG_IMMUTABLE else 0
        return PendingIntent.getBroadcast(context, (txnId + action).hashCode(), i, flags)
    }

    private fun activity(txnId: String, action: String): PendingIntent =
        PendingIntent.getActivity(context, (txnId + action).hashCode(), openTxn(txnId, action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

    fun cancel(txnId: String) { runCatching { tagOf(txnId) }.getOrNull()?.let { nm?.cancel(it, PaymentNotificationContract.NOTIFICATION_ID) } }

    companion object {
        const val ACTION_OPEN = "app.ledgerline.action.OPEN_TXN"
        private const val SUMMARY_TAG = "ledgerline-payments-summary"
    }
}

/** The watch's (or phone's) Category reply: maps the picked label back to a category and edits the payment. */
class PaymentActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != PaymentNotificationContract.ACTION_CATEGORISE) return
        val txnId = intent.getStringExtra(PaymentNotificationContract.EXTRA_TXN_ID) ?: return
        val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(PaymentNotificationContract.REMOTE_INPUT_CATEGORY) ?: return
        val graph = (context.applicationContext as? HasGraph)?.graph ?: return
        val pending = goAsync()
        graph.scope.launch {
            try {
                graph.writer.write { b ->
                    val choices = PaymentNotificationContract.categoryChoices(b.store.categories().ifEmpty { app.ledgerline.core.category.Categories.defaults })
                    val cat = PaymentNotificationContract.categoryIdForChoice(reply, choices) ?: return@write
                    // A kept id: the payment may have merged into another since the notification went up.
                    b.ledger.resolve(txnId)?.let { t -> b.edit(t.id, mapOf(TxnFields.CATEGORY to cat), System.currentTimeMillis()) }
                }
                graph.notifier?.cancel(txnId)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * The answer to a question held while the Mac was away ("Ask when my Mac is back"): one quiet
 * notification on the payments channel, bridged to the watch like the rest.
 */
class HeldAnswerNotifier(private val context: Context, private val smallIcon: Int, private val openTxn: (txnId: String, action: String) -> Intent) {
    private val nm = context.getSystemService(NotificationManager::class.java)

    fun post(question: String, outcome: app.ledgerline.ui.data.AskOutcome) {
        val text = when (outcome) {
            is app.ledgerline.ui.data.AskOutcome.Answer -> outcome.speech
            is app.ledgerline.ui.data.AskOutcome.Failed -> outcome.message
            else -> return
        }
        show("held-" + question.hashCode(), question.take(60), text, LockScreen.ANSWER)
    }

    /** Something the assistant noticed by itself; tapping opens Ask to follow up. The same card shows once. */
    fun insight(card: app.ledgerline.hub.InsightCard) =
        show("insight-" + card.id, card.title.ifBlank { LockScreen.TITLE }, card.body.ifBlank { card.speech.orEmpty() }, LockScreen.INSIGHT)

    private fun show(tag: String, title: String, text: String, onLockScreen: String) {
        val manager = nm ?: return
        val n = Notification.Builder(context, PaymentNotificationContract.CHANNEL_ID)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setLocalOnly(false)
            .setContentIntent(PendingIntent.getActivity(context, tag.hashCode(), openTxn("", ACTION_ASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(
                Notification.Builder(context, PaymentNotificationContract.CHANNEL_ID).setSmallIcon(smallIcon)
                    .setContentTitle(LockScreen.TITLE).setContentText(onLockScreen).build(),
            )
            .build()
        manager.notify(tag, PaymentNotificationContract.NOTIFICATION_ID + 1, n)
    }

    companion object {
        const val ACTION_ASK = "app.ledgerline.action.OPEN_ASK"
    }
}

/** Lock-screen wording for Ledgerline's notifications: never a payee, an amount or a question. */
object LockScreen {
    const val TITLE = "Ledgerline"
    const val PAYMENT = "New payment captured"
    const val ANSWER = "Your answer is ready"
    const val INSIGHT = "Something new about your money"
}
