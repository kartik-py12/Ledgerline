package app.ledgerline.android.logic

import app.ledgerline.core.CaptureMode
import app.ledgerline.core.CaptureState
import app.ledgerline.capture.core.CaptureState as CaptureModuleState

/**
 * The capture module's switch ([CaptureModuleState]: pausedUntil + quiet packages, plus counters) is
 * the only capture state that is stored and obeyed (review finding 19). The core [CaptureState] is
 * just how the watch contract and the phone UI read it: built here, one way, never stored. (Core's
 * LedgerStore.captureState and LedgerBook.shouldCapture have no caller in the app.)
 *
 * Quiet entries are package names, passed through unchanged: lowercasing them made a quiet app
 * with capitals in its package impossible to unquiet from the UI.
 */
object CaptureMapping {
    fun toCore(s: CaptureModuleState, now: Long): CaptureState = CaptureState(
        mode = s.pausedUntil?.takeIf { now < it }?.let { CaptureMode.PausedUntil(it) } ?: CaptureMode.On,
        quietApps = s.quietPackages,
    )

    /** When a running pause ends (to refresh the tile and the watch then), or null. */
    fun pauseEndsAt(s: CaptureState, now: Long): Long? = (s.effectiveMode(now) as? CaptureMode.PausedUntil)?.untilMillis
}
