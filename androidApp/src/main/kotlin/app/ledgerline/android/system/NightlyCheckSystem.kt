package app.ledgerline.android.system

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import app.ledgerline.android.HasGraph
import app.ledgerline.android.data.AppSettings
import app.ledgerline.android.logic.CaptureReader
import app.ledgerline.android.logic.LedgerWriter
import app.ledgerline.android.logic.NightlyCheck
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.a11y.BankMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.time.ZoneId

/** [NightlyCheck] on Android: AlarmManager (inexact, so no exact-alarm permission), one notification, the app's stores. */
class NightlyCheckSystem(
    private val context: Context,
    private val settings: AppSettings,
    private val writer: LedgerWriter,
    private val readerStatus: () -> CaptureReader.Status,
    private val macReads: () -> Boolean,
    private val smallIcon: Int,
) : NightlyCheck.Port {
    private val nm = context.getSystemService(NotificationManager::class.java)
    private val alarms = context.getSystemService(AlarmManager::class.java)

    override fun now(): Long = System.currentTimeMillis()
    override fun zone(): ZoneId = ZoneId.systemDefault()
    override val on: Boolean get() = settings.balanceCheck
    override val minuteOfDay: Int get() = settings.balanceCheckMinute
    override var dueAt: Long? by settings::balanceCheckDueAt
    override var windowFrom: Long? by settings::balanceCheckFrom

    /**
     * Two alarms for one reminder. The window alarm comes within ten minutes but not while the phone
     * is dozing; the other one also comes while dozing, though Android may hold it for up to an hour.
     * Whichever comes first sets both for the next night.
     */
    override fun alarm(at: Long?) {
        val inWindow = dueIntent(0)
        val whileDozing = dueIntent(1)
        if (at == null) { alarms?.cancel(inWindow); alarms?.cancel(whileDozing); return }
        alarms?.setWindow(AlarmManager.RTC_WAKEUP, at, SPREAD_MS, inWindow)
        alarms?.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, whileDozing)
    }

    private fun dueIntent(code: Int): PendingIntent = PendingIntent.getBroadcast(
        context, code, Intent(context, NightlyCheckReceiver::class.java).setAction(ACTION_DUE), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    override suspend fun facts(): NightlyCheck.Facts? = try {
        writer.read { b -> NightlyCheck.Facts(b.store.accounts(), b.balanceChecks(), b.balanceGaps().keys) }
    } catch (e: CancellationException) { throw e } catch (e: Exception) { null }

    override fun block(): NightlyCheck.Block? {
        val s = CaptureRuntime.store(context).state()
        return when {
            Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE -> NightlyCheck.Block.OLD_ANDROID
            !BankMode.readingOn(context) -> if (s.bankMode) NightlyCheck.Block.BANK_MODE else NightlyCheck.Block.READING_OFF
            s.isPaused(now()) -> NightlyCheck.Block.PAUSED
            SLICE in s.quietPackages -> NightlyCheck.Block.QUIET
            !macReads() -> NightlyCheck.Block.NO_MAC
            else -> null
        }
    }

    override fun sliceInstalled(): Boolean = sliceIntent(context) != null
    override fun readerNote(): String? = readerStatus().takeIf { it.waiting > 0 }?.let(CaptureReader::note)
    override fun allowReading(until: Long?) { CaptureRuntime.store(context).updateState { it.copy(balanceCheckUntil = until, balancePageHidden = false) } }
    override fun pageHidden(): Boolean = CaptureRuntime.store(context).state().balancePageHidden

    override fun show(note: NightlyCheck.Note?) {
        val manager = nm ?: return
        if (note == null) { manager.cancel(TAG, ID); return }
        manager.createNotificationChannel(NotificationChannel(CHANNEL, "Nightly balance check", NotificationManager.IMPORTANCE_DEFAULT))
        val tap = PendingIntent.getActivity(context, ID, BalanceCheckActivity.intent(context, accounts = note.over), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        fun base(text: String) = Notification.Builder(context, CHANNEL).setSmallIcon(smallIcon).setContentText(text)
        val n = base(note.text).setContentTitle(note.title)
            .setStyle(Notification.BigTextStyle().bigText(note.text))
            .setContentIntent(tap)
            .setOnlyAlertOnce(true)
            .setOngoing(note.ongoing)
            .setAutoCancel(!note.ongoing)
            .setLocalOnly(true)
            // The lock screen names no account; no version of this notification holds an amount.
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(base(note.public).setContentTitle(LockScreen.TITLE).build())
            .build()
        runCatching { manager.notify(TAG, ID, n) }
    }

    companion object {
        const val SLICE = "indwin.c3.shareapp"
        const val ACTION_DUE = "app.ledgerline.action.BALANCE_CHECK_DUE"
        private const val CHANNEL = "ledgerline-balance-check"
        private const val TAG = "ledgerline-balance-check"
        private const val ID = 7401
        /** The narrowest spread Android gives without the exact-alarm permission. */
        private const val SPREAD_MS = 10 * 60_000L

        fun sliceIntent(context: Context): Intent? = context.packageManager.getLaunchIntentForPackage(SLICE)
    }
}

/** The alarm, and everything that moves or clears an alarm: reboot, update, clock and time zone changes. */
class NightlyCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action !in ACTIONS) return
        val graph = (context.applicationContext as? HasGraph)?.graph ?: return
        val pending = goAsync()
        graph.scope.launch { try { graph.nightly.arm() } finally { pending.finish() } }
    }

    private companion object {
        val ACTIONS = setOf(NightlyCheckSystem.ACTION_DUE, Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIMEZONE_CHANGED, Intent.ACTION_TIME_CHANGED)
    }
}

/**
 * The tap on the notification. It has no screen of its own (Android 12+ lets a notification start only
 * an activity): it starts the window and opens Slice's normal start page, or Ledgerline's own page.
 */
class BalanceCheckActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val graph = (applicationContext as? HasGraph)?.graph
        val target = when {
            graph == null || intent.getBooleanExtra(EXTRA_ACCOUNTS, false) -> NightlyCheck.Target.ACCOUNTS
            else -> graph.nightly.tapped()
        }
        val slice = if (target == NightlyCheck.Target.SLICE) NightlyCheckSystem.sliceIntent(this) else null
        val own = graph?.openPageIntent?.invoke(if (target == NightlyCheck.Target.CAPTURE) ACTION_CAPTURE else ACTION_ACCOUNTS)
        try { (slice ?: own)?.let { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } } catch (e: ActivityNotFoundException) { own?.let(::startActivity) }
        finish()
    }

    companion object {
        const val ACTION_ACCOUNTS = "app.ledgerline.action.OPEN_ACCOUNTS"
        const val ACTION_CAPTURE = "app.ledgerline.action.OPEN_CAPTURE"
        private const val EXTRA_ACCOUNTS = "accounts"

        fun intent(context: Context, accounts: Boolean): Intent =
            Intent(context, BalanceCheckActivity::class.java).putExtra(EXTRA_ACCOUNTS, accounts).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}
