package app.ledgerline.wear.logic

import app.ledgerline.sync.CaptureDto
import app.ledgerline.sync.HubState
import app.ledgerline.sync.MacDto
import app.ledgerline.sync.WatchCaptureMode

/** How the watch talks about the Mac assistant (hub-architecture.md §10 "Watch shows"). */
data class MacStatus(
    /** Short label, or null when the watch shows nothing for this state. */
    val label: String?,
    /** Whether Ask appears in the app list at all. */
    val askVisible: Boolean,
    /** Whether an ask can be sent now (the phone may still queue it). */
    val askReady: Boolean,
    /** Dot style next to the label. */
    val dot: Dot,
) {
    enum class Dot { NONE, ON, HOLLOW, ALERT }
}

object MacStatusModel {
    fun of(mac: MacDto?, now: Long, fmt: WatchFormat = WatchFormat.IST): MacStatus {
        val m = mac ?: MacDto()
        fun untilText(prefix: String) = m.until?.takeIf { it > now }?.let { "$prefix ${fmt.until(it, now)}" } ?: prefix
        return when (m.state) {
            HubState.NOT_SET_UP, HubState.OFF, HubState.REVOKED, HubState.AGENT_ERROR ->
                MacStatus(null, askVisible = false, askReady = false, dot = MacStatus.Dot.NONE)
            HubState.CONNECTED_LAN -> MacStatus("Home Wi-Fi", true, true, MacStatus.Dot.ON)
            HubState.CONNECTED_RELAY -> MacStatus("Via your relay", true, true, MacStatus.Dot.ON)
            HubState.CONNECTING, HubState.SYNCING, HubState.DEGRADED_VOICE, HubState.DEGRADED_WEB, HubState.RELAY_UNREACHABLE ->
                MacStatus("Mac", true, true, MacStatus.Dot.HOLLOW)
            HubState.AWAY_LAN_ONLY -> MacStatus("At home only", true, true, MacStatus.Dot.HOLLOW)
            HubState.MAC_UNREACHABLE -> MacStatus("Mac asleep", true, true, MacStatus.Dot.HOLLOW)
            HubState.AGENT_STARTING -> MacStatus("One sec", true, true, MacStatus.Dot.HOLLOW)
            HubState.BUSY -> MacStatus(if (m.queue > 0) "Answering ${m.queue} first" else "Busy", true, true, MacStatus.Dot.HOLLOW)
            // Resting is a fact, not a fault (design.md §1.2, ui-review.md finding 30): hollow, not tangerine.
            HubState.USAGE_LIMITED -> MacStatus(untilText("AI resting"), true, false, MacStatus.Dot.HOLLOW)
            HubState.BUDGET_PAUSED -> MacStatus("Daily AI limit reached", true, false, MacStatus.Dot.HOLLOW)
            HubState.AUTH_NEEDED -> MacStatus("Fix on Mac", true, false, MacStatus.Dot.ALERT)
            HubState.VERSION_MISMATCH -> MacStatus("Update needed", true, false, MacStatus.Dot.ALERT)
            // A newer phone sent a state this watch doesn't know: keep Ask, let the phone decide.
            HubState.UNKNOWN -> MacStatus(null, askVisible = true, askReady = true, dot = MacStatus.Dot.NONE)
        }
    }
}

/** Capture state words for the ring's bottom text, the Capture screen and the tile. */
data class CaptureStatus(
    val word: String,
    val detail: String?,
    val paused: Boolean,
    val alert: Boolean,
    /** The phone hasn't told us yet (or sent a mode this watch doesn't know). */
    val unknown: Boolean = false,
)

object CaptureStatusModel {
    fun of(c: CaptureDto?, now: Long, fmt: WatchFormat = WatchFormat.IST): CaptureStatus {
        val dto = c ?: CaptureDto()
        return when (dto.mode) {
            WatchCaptureMode.ON -> CaptureStatus("Capturing", null, paused = false, alert = false)
            WatchCaptureMode.PAUSED -> {
                val until = dto.pausedUntil
                if (until != null && until <= now) CaptureStatus("Capturing", null, paused = false, alert = false)
                else CaptureStatus("Paused", until?.let { fmt.until(it, now) } ?: "until you resume", paused = true, alert = true)
            }
            WatchCaptureMode.OFF -> CaptureStatus("Capture off", "turn it on in the phone app", paused = false, alert = true)
            WatchCaptureMode.UNKNOWN -> CaptureStatus("Capture", null, paused = false, alert = false, unknown = true)
        }
    }
}
