package app.ledgerline.ui.state

import app.ledgerline.core.CaptureMode
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.DotStyle
import app.ledgerline.ui.data.CaptureStatus
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.HubStatus

data class ChipModel(val text: String, val dot: DotStyle, val pulse: Boolean = false)

/** Pause / degraded state shared by Today, Timeline and Capture. */
data class PauseInfo(val until: Long?, val label: String)

object Chips {
    fun capture(c: CaptureStatus, now: Long): ChipModel {
        return when (val m = c.state.effectiveMode(now)) {
            is CaptureMode.PausedUntil -> ChipModel("Paused until ${Fmt.time(m.untilMillis)}", DotStyle.Tangerine)
            CaptureMode.Off -> ChipModel("Capture off", DotStyle.Tangerine)
            CaptureMode.On -> {
                val off = c.sources.firstOrNull { !it.permissionGranted }
                if (off != null) ChipModel("${sourceName(off.key)} off", DotStyle.TangerineRing)
                else ChipModel("Capturing · ${c.sources.count { !it.stale }} sources", DotStyle.Credit)
            }
        }
    }

    fun pause(c: CaptureStatus, now: Long): PauseInfo? = when (val m = c.state.effectiveMode(now)) {
        is CaptureMode.PausedUntil -> PauseInfo(m.untilMillis, "Paused until ${Fmt.time(m.untilMillis)}")
        CaptureMode.Off -> PauseInfo(null, "Capture is off")
        CaptureMode.On -> null
    }

    /** The first source Android turned off, if any (for the degraded banner). */
    fun degraded(c: CaptureStatus): String? = c.sources.firstOrNull { !it.permissionGranted }?.key

    fun sourceName(key: String): String = when (key) {
        "ACCESSIBILITY" -> "Screen reading"
        "NOTIFICATION" -> "Notifications"
        "GMAIL" -> "Gmail"
        else -> key.lowercase().replaceFirstChar { it.uppercase() }
    }

    /** The Mac chip for each hub state (design.md 3.10 table); null where the spec shows none. */
    fun hub(h: HubStatus): ChipModel? = when (h.state) {
        HubState.NOT_SET_UP, HubState.OFF, HubState.REVOKED -> null
        HubState.CONNECTING -> ChipModel("Connecting…", DotStyle.Hollow, pulse = true)
        HubState.CONNECTED_LAN, HubState.DEGRADED_VOICE, HubState.DEGRADED_WEB -> ChipModel("On home Wi-Fi", DotStyle.Credit)
        HubState.CONNECTED_RELAY -> ChipModel("Via your relay", DotStyle.Ink2)
        HubState.AWAY_LAN_ONLY -> ChipModel("Home Wi-Fi only", DotStyle.Hollow)
        HubState.MAC_UNREACHABLE -> ChipModel("Mac asleep" + (h.lastInsightAt?.let { " · last insight ${Fmt.time(it)}" } ?: ""), DotStyle.Hollow)
        HubState.RELAY_UNREACHABLE -> ChipModel("Relay down, trying Wi-Fi", DotStyle.Hollow, pulse = true)
        HubState.SYNCING -> ChipModel("Syncing ${h.pendingChanges} changes", DotStyle.Credit, pulse = true)
        HubState.AGENT_STARTING -> ChipModel("Waking the assistant", DotStyle.Credit, pulse = true)
        HubState.BUSY -> ChipModel("Busy", DotStyle.Credit)
        HubState.USAGE_LIMITED -> ChipModel("AI resting" + (h.resumeAt?.let { " until ${Fmt.time(it)}" } ?: ""), DotStyle.Hollow)
        HubState.BUDGET_PAUSED -> ChipModel("Daily AI limit reached", DotStyle.Hollow)
        HubState.AUTH_NEEDED -> ChipModel("Fix on Mac", DotStyle.Tangerine)
        HubState.VERSION_MISMATCH -> ChipModel("Update needed", DotStyle.Tangerine)
        HubState.AGENT_ERROR -> ChipModel("Assistant stopped", DotStyle.Tangerine)
    }

    /** The Ask button's small dot: lime when the Mac can answer, hollow otherwise. */
    fun askDotConnected(h: HubStatus): Boolean = h.state.canAnswer && h.state != HubState.CONNECTING
}
