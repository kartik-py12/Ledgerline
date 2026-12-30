package app.ledgerline.capture

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import app.ledgerline.capture.core.GmailSwitch
import app.ledgerline.capture.gmail.GmailSyncWorker

/** After a reboot: re-arm Gmail sync if it is on and refresh the tile. Accessibility and the
 * notification listener are re-bound by the system on their own. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED && intent?.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (GmailSwitch.isOn(CaptureRuntime.store(context))) GmailSyncWorker.schedule(context)
        CaptureRuntime.refreshTile(context)
    }
}
