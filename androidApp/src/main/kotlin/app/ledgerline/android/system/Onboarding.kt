package app.ledgerline.android.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.text.TextUtils

/** One row of the permission checklist. */
data class PermissionRow(val step: Onboarding.Step, val granted: Boolean, val required: Boolean)

/**
 * The permission onboarding: what is granted, and the intent that takes the owner to each switch.
 * Every intent has a fallback, because OEM settings screens move between One UI versions.
 */
object Onboarding {
    enum class Step {
        /** Reads payment result screens of allowlisted UPI apps (Accessibility settings). */
        ACCESSIBILITY,
        /** Reads bank SMS and UPI app notifications. */
        NOTIFICATIONS_ACCESS,
        /** Lets Ledgerline post its own notifications (Android 13+ runtime permission). */
        POST_NOTIFICATIONS,
        /** Exempts the app from Doze battery optimisation. */
        BATTERY,
        /** Samsung's "Never sleeping apps" list (Device care), which otherwise kills listeners. */
        SAMSUNG_NEVER_SLEEP,
    }

    private const val A11Y_SERVICE = "app.ledgerline.capture.a11y.LedgerlineAccessibilityService"
    private const val NOTIF_SERVICE = "app.ledgerline.capture.notification.CaptureNotificationListener"
    const val REQUEST_POST_NOTIFICATIONS = 4101

    fun status(context: Context): List<PermissionRow> = buildList {
        add(PermissionRow(Step.ACCESSIBILITY, accessibilityEnabled(context), required = false))
        add(PermissionRow(Step.NOTIFICATIONS_ACCESS, notificationListenerEnabled(context), required = true))
        if (Build.VERSION.SDK_INT >= 33) add(PermissionRow(Step.POST_NOTIFICATIONS, postNotificationsGranted(context), required = false))
        add(PermissionRow(Step.BATTERY, ignoringBatteryOptimisations(context), required = true))
        // We can't read Samsung's list; the row stays a reminder the owner ticks off themselves.
        if (isSamsung()) add(PermissionRow(Step.SAMSUNG_NEVER_SLEEP, granted = false, required = false))
    }

    fun accessibilityEnabled(context: Context): Boolean {
        val enabled = Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(context.packageName, A11Y_SERVICE)
        val splitter = TextUtils.SimpleStringSplitter(':').apply { setString(enabled) }
        return splitter.any { ComponentName.unflattenFromString(it) == me }
    }

    fun notificationListenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners") ?: return false
        val me = ComponentName(context.packageName, NOTIF_SERVICE)
        return flat.split(':').any { ComponentName.unflattenFromString(it) == me }
    }

    fun postNotificationsGranted(context: Context): Boolean =
        Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    fun ignoringBatteryOptimisations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(context.packageName) == true

    fun isSamsung(): Boolean = Build.MANUFACTURER.equals("samsung", ignoreCase = true)

    /** Opens the screen for [step]; returns false if nothing could be opened. */
    fun open(activity: Activity, step: Step): Boolean = when (step) {
        Step.ACCESSIBILITY -> start(activity, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        Step.NOTIFICATIONS_ACCESS -> {
            val detail = if (Build.VERSION.SDK_INT >= 30) {
                listOf(
                    Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                        .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, ComponentName(activity.packageName, NOTIF_SERVICE).flattenToString()),
                )
            } else emptyList()
            start(activity, *(detail + Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)).toTypedArray())
        }
        Step.POST_NOTIFICATIONS -> {
            if (Build.VERSION.SDK_INT >= 33) activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQUEST_POST_NOTIFICATIONS)
            true
        }
        Step.BATTERY -> start(activity, batteryExemptionRequest(activity), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails(activity))
        Step.SAMSUNG_NEVER_SLEEP -> start(activity, *samsungDeviceCare().toTypedArray(), Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS), appDetails(activity))
    }

    /**
     * The direct "allow Ledgerline to run in the background?" dialog. Sideloaded (no Play policy
     * applies); capture is the app's core function, which is the use case the API exists for.
     */
    @SuppressLint("BatteryLife")
    fun batteryExemptionRequest(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))

    /** Samsung Device care > Battery, newest component first; One UI moved it more than once. */
    fun samsungDeviceCare(): List<Intent> = listOf(
        "com.samsung.android.sm.ui.battery.BatteryActivity",
        "com.samsung.android.sm.battery.ui.BatteryActivity",
    ).flatMap { cls ->
        listOf("com.samsung.android.lool", "com.samsung.android.sm").map { pkg -> Intent().setComponent(ComponentName(pkg, cls)) }
    }

    private fun appDetails(context: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))

    /** Tries each intent in turn; OEM screens may be missing or not exported. */
    private fun start(activity: Activity, vararg intents: Intent): Boolean {
        for (i in intents) {
            try {
                activity.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return true
            } catch (e: ActivityNotFoundException) {
                continue
            } catch (e: SecurityException) {
                continue
            }
        }
        return false
    }
}
