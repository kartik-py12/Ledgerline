package app.ledgerline.hub

import app.ledgerline.hub.protocol.ConnState
import app.ledgerline.hub.protocol.FailReason

/**
 * The 19 states of hub-architecture.md section 10, with the same words the worker uses
 * (hub-worker `src/state.ts` STATE_COPY), so phone and watch say the same thing.
 */
enum class HubUiState(val wire: String, val phone: String, val watch: String?, val stillWorks: String) {
    NOT_SET_UP("not_set_up", "Connect your Mac", null, "Everything except AI"),
    OFF("off", "Mac AI is off", null, "Everything except AI"),
    CONNECTING("connecting", "Connecting to your Mac", null, "All"),
    CONNECTED_LAN("connected_lan", "On home Wi-Fi", "•", "All"),
    CONNECTED_RELAY("connected_relay", "Via your relay", "•", "All"),
    AWAY_LAN_ONLY("away_lan_only", "AI works on home Wi-Fi", "At home only", "Local features; queued asks"),
    MAC_UNREACHABLE("mac_unreachable", "Mac asleep or off", "Mac asleep", "Local + last insights"),
    RELAY_UNREACHABLE("relay_unreachable", "Relay down, trying Wi-Fi", null, "Local"),
    SYNCING("syncing", "Syncing changes", null, "All; answers wait for sync end"),
    AGENT_STARTING("agent_starting", "Waking the assistant", "One sec", "Asks queue"),
    BUSY("busy", "Answering another question first", "Busy, one moment", "Asks queue (max 5)"),
    USAGE_LIMITED("usage_limited", "AI resting until {until}", "Resting till {until}", "Local + last insights"),
    BUDGET_PAUSED("budget_paused", "Daily AI limit reached", "Daily limit reached", "Local"),
    AUTH_NEEDED("auth_needed", "Mac needs a Claude sign-in: run `ledgerline-worker set-token` on the Mac", "Fix on Mac", "Local"),
    DEGRADED_VOICE("degraded_voice", "Mic uses on-device recognition", null, "Text asks"),
    DEGRADED_WEB("degraded_web", "Couldn't check prices online", null, "Ledger answers"),
    VERSION_MISMATCH("version_mismatch", "Update Ledgerline on the Mac, then run `wristline apps restart ledgerline`", "Update needed", "Local"),
    REVOKED("revoked", "This Mac forgot this phone. Pair again", null, "Local"),
    AGENT_ERROR("agent_error", "Assistant stopped on the Mac (see the hub log)", null, "Local");

    /** Whether asks can be sent right now (they may still queue on the Mac). */
    val canAsk: Boolean get() = this in setOf(CONNECTED_LAN, CONNECTED_RELAY, SYNCING, AGENT_STARTING, BUSY, DEGRADED_WEB, DEGRADED_VOICE)

    companion object {
        fun fromWire(s: String?): HubUiState? = entries.firstOrNull { it.wire == s }
    }
}

/** What the UI and the watch get: one state plus the words to show. */
data class HubStatus(
    val state: HubUiState,
    val phone: String,
    val watch: String?,
    val until: Long? = null,
    val queue: Int = 0,
    val detail: String? = null,
    /** False when this is the last known state and no socket is open (the phone connects on demand). */
    val live: Boolean = false,
    val viaRelay: Boolean = false,
    val asOf: Long = 0,
) {
    companion object {
        fun of(state: HubUiState, asOf: Long, untilLabel: String? = null, until: Long? = null, detail: String? = null, live: Boolean = false, viaRelay: Boolean = false, queue: Int = 0) =
            HubStatus(state, fill(state.phone, untilLabel)!!, fill(state.watch, untilLabel), until, queue, detail, live, viaRelay, asOf)

        /** Same rule as the worker: "{until}" becomes a local time, or the clause goes away. */
        fun fill(t: String?, untilLabel: String?): String? = when {
            t == null -> null
            untilLabel != null -> t.replace("{until}", untilLabel)
            else -> t.replace(" until {until}", "").replace(" till {until}", "")
        }
    }
}

/** Everything the phone knows that decides the state. Pure data so the derivation is unit tested. */
data class HubFacts(
    val paired: Boolean,
    /** The owner turned Mac AI off on the phone (the Mac copy was wiped). */
    val aiOff: Boolean = false,
    val relayAllowed: Boolean = false,
    val conn: ConnState = ConnState.Idle,
    val welcomed: Boolean = false,
    val agent: AgentState? = null,
    /** Last hub/worker error code on this connection (policy_lan_only, app_unavailable, unknown_app, version_mismatch, ...). */
    val hubError: String? = null,
    /** How long app_unavailable has persisted (ms); past [APP_UNAVAILABLE_GRACE_MS] it reads as agent_error. */
    val hubErrorForMs: Long = 0,
    /** The Mac forgot this phone (bad_device, wrong_app, revoked). */
    val revoked: Boolean = false,
    val versionMismatch: Boolean = false,
    /** True/false when the phone can tell whether it is on the home network (gateway/subnet of the last direct connection); null when unknown. */
    val onHomeNetwork: Boolean? = null,
    /** Last state we showed, kept when idle between on-demand connections. */
    val lastKnown: HubStatus? = null,
    val now: Long = 0,
    val untilLabel: (Long) -> String? = { null },
) {
    companion object {
        const val APP_UNAVAILABLE_GRACE_MS = 60_000L
    }
}

object HubStateMachine {
    fun derive(f: HubFacts): HubStatus {
        fun s(st: HubUiState, detail: String? = null, live: Boolean = false, viaRelay: Boolean = false) =
            HubStatus.of(st, f.now, detail = detail, live = live, viaRelay = viaRelay)

        if (!f.paired) return s(HubUiState.NOT_SET_UP)
        if (f.revoked) return s(HubUiState.REVOKED)
        if (f.aiOff) return s(HubUiState.OFF)
        if (f.versionMismatch || f.hubError == "version_mismatch") return s(HubUiState.VERSION_MISMATCH)
        if (f.hubError == "policy_lan_only" && f.conn !is ConnState.Connecting) return s(HubUiState.AWAY_LAN_ONLY, live = f.conn is ConnState.Connected)

        return when (val c = f.conn) {
            is ConnState.Connected -> connected(f, c.viaRelay)
            is ConnState.Connecting, is ConnState.AwaitingMac -> s(HubUiState.CONNECTING)
            is ConnState.Retrying -> unreachable(f, c.reason, c.message)
            is ConnState.Failed -> when (c.reason) {
                FailReason.BAD_DEVICE, FailReason.WRONG_MAC -> s(HubUiState.REVOKED, c.message)
                FailReason.SECURITY, FailReason.PROTOCOL -> s(HubUiState.AGENT_ERROR, c.message)
                else -> unreachable(f, c.reason, c.message)
            }
            ConnState.Idle -> f.lastKnown?.copy(live = false) ?: s(HubUiState.CONNECTING)
        }
    }

    private fun connected(f: HubFacts, viaRelay: Boolean): HubStatus {
        fun s(st: HubUiState, detail: String? = null) = HubStatus.of(st, f.now, detail = detail, live = true, viaRelay = viaRelay)
        when (f.hubError) {
            "policy_lan_only" -> return s(HubUiState.AWAY_LAN_ONLY)
            "unknown_app" -> return s(HubUiState.AGENT_ERROR, "Ledgerline isn't set up on the Mac: run `wristline apps add` for it")
            "app_unavailable" -> return s(if (f.hubErrorForMs >= HubFacts.APP_UNAVAILABLE_GRACE_MS) HubUiState.AGENT_ERROR else HubUiState.AGENT_STARTING)
        }
        if (!f.welcomed) return s(HubUiState.CONNECTING)
        val a = f.agent ?: return s(HubUiState.AGENT_STARTING)
        val st = HubUiState.fromWire(a.state) ?: return s(HubUiState.AGENT_ERROR, "unknown state ${a.state}")
        // The worker sends its own copy; prefer it (it carries the local "until" label), else ours.
        val base = HubStatus.of(st, f.now, untilLabel = a.untilLabel ?: a.until?.let(f.untilLabel), until = a.until, detail = a.detail, live = true, viaRelay = viaRelay, queue = a.queue)
        return base.copy(phone = a.phone.ifBlank { base.phone }, watch = a.watch ?: base.watch)
    }

    private fun unreachable(f: HubFacts, reason: FailReason, message: String): HubStatus {
        fun s(st: HubUiState) = HubStatus.of(st, f.now, detail = message)
        if (reason == FailReason.NOT_ALLOWED) return s(HubUiState.AWAY_LAN_ONLY)
        val relayDown = message.contains("relay", ignoreCase = true) && !message.contains("Mac isn't connected to the relay")
        return when {
            f.onHomeNetwork == false && !f.relayAllowed -> s(HubUiState.AWAY_LAN_ONLY)
            f.onHomeNetwork == false && relayDown -> s(HubUiState.RELAY_UNREACHABLE)
            else -> s(HubUiState.MAC_UNREACHABLE)
        }
    }
}
