package app.ledgerline.ui.state

import app.ledgerline.ui.data.SourceHealth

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
                val off = degraded(c)
                if (off != null) ChipModel("${sourceName(off)} off", DotStyle.TangerineRing)
                else ChipModel("Capturing · ${healthyCount(c)} ${if (healthyCount(c) == 1) "source" else "sources"}", DotStyle.Credit)
            }
        }
    }

    fun pause(c: CaptureStatus, now: Long): PauseInfo? = when (val m = c.state.effectiveMode(now)) {
        is CaptureMode.PausedUntil -> PauseInfo(m.untilMillis, "Paused until ${Fmt.time(m.untilMillis)}")
        CaptureMode.Off -> PauseInfo(null, "Capture is off")
        CaptureMode.On -> null
    }

    /**
     * Sources Android can turn off behind the owner's back (a permission that an update or the battery
     * saver revokes). Gmail and bank statements are optional connections: not connected is not "off".
     */
    val required = setOf("ACCESSIBILITY", "NOTIFICATION")

    /** The first required source Android turned off, if any (for the degraded banner and chip). */
    fun degraded(c: CaptureStatus): String? = c.sources.firstOrNull { it.key in required && !it.permissionGranted }?.key

    /** Sources that are connected and seeing payments: the one count Today, Capture and Settings show. */
    fun connected(c: CaptureStatus): List<SourceHealth> = c.sources.filter { it.permissionGranted }
    fun healthyCount(c: CaptureStatus): Int = connected(c).count { !it.stale }

    fun sourceName(key: String): String = when (key) {
        "ACCESSIBILITY" -> "Screen reading"
        "NOTIFICATION" -> "Notifications"
        "GMAIL" -> "Gmail"
        "ACCOUNT_AGGREGATOR" -> "Bank statements"
        else -> key.lowercase().replaceFirstChar { it.uppercase() }
    }

    /** The Mac chip for each hub state (design.md 3.10 table); null where the spec shows none. */
    fun hub(h: HubStatus): ChipModel? = when (h.state) {
        HubState.NOT_SET_UP, HubState.OFF, HubState.REVOKED -> null
        HubState.CONNECTING -> ChipModel("Connecting…", DotStyle.Hollow, pulse = true)
        HubState.CONNECTED_LAN, HubState.DEGRADED_VOICE, HubState.DEGRADED_WEB -> ChipModel("On home Wi-Fi", DotStyle.Credit)
        HubState.CONNECTED_RELAY -> ChipModel("Via your relay", DotStyle.Ink2)
        HubState.AWAY_LAN_ONLY -> ChipModel("Home Wi-Fi only", DotStyle.Hollow)
        // Short forms (one line in a header next to the capture chip); the full words are in the Ask sheet.
        HubState.MAC_UNREACHABLE -> ChipModel("Mac asleep" + (h.lastInsightAt?.let { " · ${Fmt.time(it)}" } ?: ""), DotStyle.Hollow)
        HubState.RELAY_UNREACHABLE -> ChipModel("Relay down, trying Wi-Fi", DotStyle.Hollow, pulse = true)
        // Transitional states: a neutral pulsing dot, never the green "ready" dot.
        HubState.SYNCING -> ChipModel("Syncing ${h.pendingChanges} changes", DotStyle.Ink2, pulse = true)
        HubState.AGENT_STARTING -> ChipModel("Waking the assistant", DotStyle.Ink2, pulse = true)
        HubState.BUSY -> ChipModel("Busy", DotStyle.Ink2, pulse = true)
        HubState.USAGE_LIMITED -> ChipModel("AI resting" + (h.resumeAt?.let { " · back ${Fmt.time(it)}" } ?: ""), DotStyle.Hollow)
        HubState.BUDGET_PAUSED -> ChipModel("Daily AI limit reached", DotStyle.Hollow)
        HubState.AUTH_NEEDED -> ChipModel("Fix on Mac", DotStyle.Tangerine)
        HubState.VERSION_MISMATCH -> ChipModel("Update needed", DotStyle.Tangerine)
        HubState.AGENT_ERROR -> ChipModel("Assistant stopped", DotStyle.Tangerine)
    }

    /** The Ask button's small dot: lime when the Mac can answer, hollow otherwise. */
    fun askDotConnected(h: HubStatus): Boolean = h.state.canAnswer && h.state != HubState.CONNECTING
}
