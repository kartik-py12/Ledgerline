package app.ledgerline.android.system

import android.content.Context
import app.ledgerline.android.data.AppSettings
import app.ledgerline.android.logic.PhoneEnv
import app.ledgerline.android.logic.PhonePrefs
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.data.PermissionStatus

/**
 * [PhoneEnv] over Android: the permission checklist from [Onboarding], the owner's switches from
 * [AppSettings], Gmail from the capture module's switch, and whether a watch with Ledgerline is reachable (set by the Data Layer code, which
 * needs Play services, through [watchConnected]). Framework-only, checked by :appCheck.
 */
/** What the capture module's Gmail switch says, for the permission row. */
data class CaptureGmail(val on: Boolean, val authNeeded: Boolean) {
    /** Granted only when switched on, authorised, and Gmail hasn't refused the token since. */
    fun granted(authorised: Boolean): Boolean = on && authorised && !authNeeded
}

class AndroidPhoneEnv(
    private val context: Context,
    private val settings: AppSettings,
    private val gmailConnected: () -> Boolean,
    /** The capture module's Gmail switch and its auth-needed flag (GmailSwitch), the one the sync worker reads. */
    private val gmail: () -> CaptureGmail,
    private val macName: () -> String,
    /** The nightly balance check was switched or moved. */
    private val onBalanceCheck: () -> Unit = {},
) : PhoneEnv {
    @Volatile var watchReachable: Boolean = false

    override fun permissions(): List<PermissionStatus> {
        val rows = Onboarding.status(context).associate { it.step to it.granted }
        return listOf(
            PermissionStatus(Permission.NOTIFICATIONS, rows[Onboarding.Step.NOTIFICATIONS_ACCESS] == true),
            PermissionStatus(Permission.ACCESSIBILITY, rows[Onboarding.Step.ACCESSIBILITY] == true),
            PermissionStatus(Permission.GMAIL, gmail().granted(gmailConnected())),
            PermissionStatus(Permission.BATTERY, rows[Onboarding.Step.BATTERY] == true),
            // Below Android 13 there is no runtime permission for posting notifications.
            PermissionStatus(Permission.POST_NOTIFICATIONS, rows[Onboarding.Step.POST_NOTIFICATIONS] ?: true),
        )
    }

    override fun prefs(): PhonePrefs = PhonePrefs(settings.reducedMotion, settings.speakAnswers, settings.relayAllowed, settings.appLock,
        settings.balanceCheck, settings.balanceCheckMinute)

    override fun savePrefs(p: PhonePrefs) {
        settings.reducedMotion = p.reducedMotion
        settings.speakAnswers = p.speakAnswers
        settings.relayAllowed = p.relayAllowed
        settings.appLock = p.appLock
        if (settings.balanceCheck != p.balanceCheck || settings.balanceCheckMinute != p.balanceCheckMinute) {
            settings.balanceCheck = p.balanceCheck
            settings.balanceCheckMinute = p.balanceCheckMinute
            onBalanceCheck()
        }
    }

    override fun watchConnected(): Boolean = watchReachable
    override fun macName(): String = macName.invoke()
    override fun setMacAiOff(off: Boolean) { settings.macAiOff = off }
}
