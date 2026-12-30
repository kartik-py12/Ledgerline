package app.ledgerline.capture.core

import app.ledgerline.parse.common.IstTime
import kotlinx.serialization.Serializable

/**
 * What the owner has told capture to do. Pure value: the Android store persists it, the tile,
 * the watch (/ledgerline/capture/pause) and the services read it.
 */
@Serializable
data class CaptureState(
    /** Capture is paused until this time (epoch millis). Null or past = running. */
    val pausedUntil: Long? = null,
    /** Packages the owner muted ("quiet list"): never read, even if allowlisted. */
    val quietPackages: Set<String> = emptySet(),
    /** IST day ("2026-12-28") that [todayCount] belongs to. */
    val todayKey: String? = null,
    val todayCount: Int = 0,
    /**
     * The one Gmail switch (the app's "Connect Gmail", the worker, boot and the capture screen all read
     * this; see [GmailSwitch]).
     */
    val gmailEnabled: Boolean = false,
    /** Gmail refused the token twice: the owner has to sign in again. Cleared by [GmailSwitch.connect] or a good run. */
    val gmailAuthNeeded: Boolean = false,
    /** The owner turned screen reading off for a bank app ([app.ledgerline.capture.a11y.BankMode]); Android turning it off is not this. */
    val bankMode: Boolean = false,
    /** IST day and number of screens sent to the reader ([UnreadScreens]). */
    val readDay: String? = null,
    val readCount: Int = 0,
    /** The nightly balance check is running until then: its screens don't count against the daily share. */
    val balanceCheckUntil: Long? = null,
    /** The page in front during the balance check is one its app keeps hidden from other apps. */
    val balancePageHidden: Boolean = false,
    val v: Int = 1,
) {
    fun isPaused(now: Long): Boolean = pausedUntil != null && now < pausedUntil

    fun allows(packageName: String, now: Long): Boolean = !isPaused(now) && packageName !in quietPackages

    fun pausedFor(now: Long, minutes: Int = DEFAULT_PAUSE_MINUTES): CaptureState =
        copy(pausedUntil = now + minutes.coerceIn(1, 24 * 60) * 60_000L)

    fun resumed(): CaptureState = copy(pausedUntil = null)

    /** Removing matches regardless of case, so a name that came back through a lowercasing UI still unquiets. */
    fun withQuiet(packageName: String, quiet: Boolean): CaptureState =
        copy(quietPackages = if (quiet) quietPackages + packageName else quietPackages.filterNot { it.equals(packageName, ignoreCase = true) }.toSet())

    /** Captures counted today (IST); 0 once the day has turned. */
    fun countToday(now: Long): Int = if (todayKey == dayKey(now)) todayCount else 0

    fun countedOne(now: Long): CaptureState {
        val key = dayKey(now)
        return if (key == todayKey) copy(todayCount = todayCount + 1) else copy(todayKey = key, todayCount = 1)
    }

    companion object {
        const val DEFAULT_PAUSE_MINUTES = 30

        fun dayKey(now: Long): String = IstTime.format(now).substring(0, 10)
    }
}
