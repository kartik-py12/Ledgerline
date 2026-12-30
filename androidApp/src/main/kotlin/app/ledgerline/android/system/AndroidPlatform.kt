package app.ledgerline.android.system

import android.Manifest
import android.app.Activity
import android.app.StatusBarManager
import android.app.TimePickerDialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.os.Build
import android.text.format.DateFormat
import app.ledgerline.capture.a11y.BankMode
import app.ledgerline.capture.tile.BankModeTileService
import app.ledgerline.capture.tile.PauseTileService
import app.ledgerline.hub.LedgerlineHubClient
import app.ledgerline.ui.Platform
import app.ledgerline.ui.SpeechListener
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.UpiRequest

/**
 * The phone's [Platform]: what only Android can do for the shared UI. Framework APIs only, so
 * :appCheck type-checks it locally. Owned by [app.ledgerline.android.MainActivity] (create in
 * onCreate, [release] in onDestroy); the activity passes in what needs AndroidX or R:
 * [openSettingsFor] (permission screens, the POST_NOTIFICATIONS launcher, Gmail consent),
 * [requestMic] (RECORD_AUDIO launcher) and the tile icons.
 */
class AndroidPlatform(
    private val activity: Activity,
    private val openSettingsFor: (Permission) -> Unit,
    private val requestMic: () -> Unit,
    private val tileIcon: Int,
    private val bankTileIcon: Int,
    hub: LedgerlineHubClient,
) : Platform {

    // ---- money hand-off, share, copy ------------------------------------------------------------

    /** Ledgerline never moves money: the owner's own UPI app shows payee and amount and asks for the PIN. */
    override fun openUpi(request: UpiRequest): Boolean = UpiLauncher.open(activity, request.deepLink()) == UpiLauncher.Result.Opened

    override fun share(text: String) {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
        try { activity.startActivity(Intent.createChooser(send, null)) } catch (e: ActivityNotFoundException) { /* nothing can share */ }
    }

    override fun copy(text: String) {
        activity.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Ledgerline", text))
    }

    override fun openSettings(permission: Permission) = openSettingsFor(permission)

    override fun pickTime(minuteOfDay: Int, onPicked: (Int) -> Unit) {
        TimePickerDialog(activity, { _, h, m -> onPicked(h * 60 + m) }, minuteOfDay / 60, minuteOfDay % 60, DateFormat.is24HourFormat(activity)).show()
    }

    override fun setBankMode(on: Boolean) {
        val r = if (on) BankMode.turnOn(activity) else BankMode.turnOff(activity)
        if (r == BankMode.Result.NEEDS_SETTINGS) openSettingsFor(Permission.ACCESSIBILITY)
    }

    /** Android 13+: the system's "Add tile" prompt; older: Quick Settings edit is manual. */
    override fun requestAddTile() = addTile(PauseTileService::class.java, "Pause capture", tileIcon)
    override fun requestAddBankTile() = addTile(BankModeTileService::class.java, "Bank mode", bankTileIcon)

    private fun addTile(tile: Class<*>, label: String, icon: Int) {
        if (Build.VERSION.SDK_INT < 33) return
        val sbm = activity.getSystemService(StatusBarManager::class.java) ?: return
        sbm.requestAddTileService(
            ComponentName(activity, tile),
            label,
            Icon.createWithResource(activity, icon),
            activity.mainExecutor,
        ) { /* result code: added, already added or dismissed; the capture screen re-reads its state anyway */ }
    }

    // ---- voice -------------------------------------------------------------------------------------

    private val speaker = Speaker(activity.applicationContext, hub)
    private val listening = Listening(activity.applicationContext, hub)

    override fun speak(text: String, onDone: () -> Unit) = speaker.speak(text, onDone)
    override fun stopSpeaking() = speaker.stop()

    override fun startListening(listener: SpeechListener) {
        if (activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMic()
            listener.onError("Microphone permission needed")
            return
        }
        speaker.stop() // or the microphone hears the answer being read
        listening.start(listener)
    }

    override fun stopListening(): Boolean = listening.finish()
    override fun cancelListening() = listening.cancel()

    override fun exit() = activity.finish()

    /** Call from Activity.onDestroy. */
    fun release() {
        listening.cancel()
        speaker.release()
    }
}
