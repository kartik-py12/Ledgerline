package app.ledgerline.android.logic

import app.ledgerline.core.CaptureMode
import app.ledgerline.core.CaptureState
import app.ledgerline.capture.core.CaptureState as CaptureModuleState

/**
 * The capture module persists its own switch ([CaptureModuleState]: pausedUntil + quiet packages,
 * plus counters); the watch contract and the phone UI speak the core [CaptureState]. One mapping,
 * here, so the tile, the watch and the app never disagree about "paused".
 */
object CaptureMapping {
    fun toCore(s: CaptureModuleState, now: Long): CaptureState = CaptureState(
        mode = s.pausedUntil?.takeIf { now < it }?.let { CaptureMode.PausedUntil(it) } ?: CaptureMode.On,
        quietApps = s.quietPackages.map { it.lowercase() }.toSet(),
    )
}
