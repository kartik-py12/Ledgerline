package app.ledgerline.capture.a11y

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import app.ledgerline.capture.CaptureRuntime
import app.ledgerline.capture.core.EnabledServices
import java.lang.ref.WeakReference

/**
 * Bank mode: the owner turns screen reading fully off before opening a bank app that refuses to run
 * beside an accessibility service, and on again afterwards. It is the owner's own switch: Ledgerline
 * never looks for a bank app, never switches by itself, and while it is on nothing is hidden, the
 * service really is off.
 *
 * Android lets an app switch its own service off, but on only from Settings, unless the owner once
 * gave it WRITE_SECURE_SETTINGS from a computer:
 * `adb shell pm grant app.ledgerline android.permission.WRITE_SECURE_SETTINGS`
 */
object BankMode {
    enum class Result { DONE, /** Only the owner can do it: open Accessibility settings. */ NEEDS_SETTINGS }

    private val service = LedgerlineAccessibilityService::class.java.name
    @Volatile private var running: WeakReference<LedgerlineAccessibilityService>? = null

    /** Whether Ledgerline's screen reading is switched on in Android. */
    fun readingOn(context: Context): Boolean = EnabledServices.has(list(context), context.packageName, service)

    fun canSwitch(context: Context): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /** Bank mode on: screen reading off. */
    fun turnOn(context: Context): Result {
        val done = when {
            !readingOn(context) -> true
            canSwitch(context) -> write(context, EnabledServices.without(list(context), context.packageName, service))
            else -> running?.get()?.let { it.disableSelf(); true } ?: false
        }
        if (!done) return Result.NEEDS_SETTINGS
        remember(context, true)
        return Result.DONE
    }

    /** Bank mode off: screen reading on again. */
    fun turnOff(context: Context): Result {
        if (readingOn(context)) { remember(context, false); return Result.DONE }
        if (!canSwitch(context) || !write(context, EnabledServices.with(list(context), context.packageName, service))) return Result.NEEDS_SETTINGS
        remember(context, false)
        return Result.DONE
    }

    /** The service came up, whoever switched it on: bank mode is over. */
    internal fun started(s: LedgerlineAccessibilityService) { running = WeakReference(s); remember(s, false) }

    internal fun stopped(s: LedgerlineAccessibilityService) {
        if (running?.get() === s) running = null
        CaptureRuntime.refreshTile(s)
    }

    private fun list(context: Context): String? = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)

    /** Android updates its own "accessibility is on" flag from this list. */
    private fun write(context: Context, value: String): Boolean =
        try { Settings.Secure.putString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, value) } catch (e: SecurityException) { false }

    private fun remember(context: Context, on: Boolean) {
        val store = CaptureRuntime.store(context)
        if (store.state().bankMode != on) store.updateState { it.copy(bankMode = on) }
        CaptureRuntime.refreshTile(context)
    }
}
