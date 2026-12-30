package app.ledgerline.ui.data

/**
 * Assistant (Mac hub) connection states, one per row of hub-architecture.md section 10.
 * The phone renders every one of them; the watch reads the same value from `/ledgerline/today` macState
 * (wear/CONTRACT.md). androidApp logic/HubBridge maps the hub client's HubUiState to this and to the watch enum.
 */
enum class HubState(val wire: String) {
    NOT_SET_UP("not_set_up"),
    OFF("off"),
    CONNECTING("connecting"),
    CONNECTED_LAN("connected_lan"),
    CONNECTED_RELAY("connected_relay"),
    AWAY_LAN_ONLY("away_lan_only"),
    MAC_UNREACHABLE("mac_unreachable"),
    RELAY_UNREACHABLE("relay_unreachable"),
    SYNCING("syncing"),
    AGENT_STARTING("agent_starting"),
    BUSY("busy"),
    USAGE_LIMITED("usage_limited"),
    BUDGET_PAUSED("budget_paused"),
    AUTH_NEEDED("auth_needed"),
    DEGRADED_VOICE("degraded_voice"),
    DEGRADED_WEB("degraded_web"),
    VERSION_MISMATCH("version_mismatch"),
    REVOKED("revoked"),
    AGENT_ERROR("agent_error");

    /** Whether a question can be answered by the Mac right now (possibly after a short wait). */
    val canAnswer: Boolean get() = this in setOf(CONNECTED_LAN, CONNECTED_RELAY, SYNCING, AGENT_STARTING, BUSY, DEGRADED_VOICE, DEGRADED_WEB, CONNECTING)

    /** Whether asks are held and sent later ("Ask when my Mac is back"). */
    val queuesAsks: Boolean get() = this in setOf(AWAY_LAN_ONLY, MAC_UNREACHABLE, RELAY_UNREACHABLE, AGENT_STARTING, BUSY, SYNCING, CONNECTING)

    companion object {
        fun fromWire(s: String): HubState? = entries.firstOrNull { it.wire == s }
    }
}

/** What the Mac deleted when the owner turned Mac AI off (`ledger.forgotten`). */
data class ForgetReceipt(val files: Int, val bytes: Long, val at: Long)

data class HubStatus(
    val state: HubState,
    val macName: String = "Kartik's MacBook Air",
    val lastInsightAt: Long? = null,
    /** SYNCING: ops in flight. */
    val pendingChanges: Int = 0,
    /** BUSY: asks ahead of yours. */
    val queueLength: Int = 0,
    /** USAGE_LIMITED: when answers resume. */
    val resumeAt: Long? = null,
    /** OFF: the crypto-shred receipt. */
    val receipt: ForgetReceipt? = null,
    /** Asks held for later (TTL 6 h). */
    val heldAsks: Int = 0,
    /** OFF, but the Mac hasn't confirmed deleting its copy yet: the delete goes first when it is next reachable. */
    val forgetPending: Boolean = false,
)

/**
 * Whether the phone's encrypted ledger is open. [CANT_OPEN] / [KEY_UNREADABLE]: nothing was deleted,
 * captured payments are kept aside, and Try again opens it once more.
 */
enum class DataState { READY, OPENING, CANT_OPEN, KEY_UNREADABLE }

enum class InsightKind { DIGEST, TREND, ALERT, GOAL, WISH, TIP, ANSWER }
enum class Confidence { HIGH, MEDIUM, LOW }

/** A figure an insight or answer turns on; [suffix] follows the amount when drawn (" a day"). */
data class InsightNumber(val label: String, val paise: Long, val suffix: String = "")

/** An insight card from the Mac (hub-architecture.md section 8), already checked by the phone. */
data class InsightCard(
    val id: String,
    val kind: InsightKind,
    val title: String,
    val body: String,
    val numbers: List<InsightNumber> = emptyList(),
    val createdAt: Long,
    val asOf: Long,
    val confidence: Confidence = Confidence.HIGH,
    /** The ledger moved past this card's basis, or its TTL ran out. */
    val stale: Boolean = false,
)

/** A UPI payment request handed to the owner's UPI app; Ledgerline never moves money itself. */
data class UpiRequest(val payeeVpa: String, val payeeName: String, val amountPaise: Long, val note: String) {
    /** `upi://pay` deep link (NPCI linking spec): the UPI app shows it and the owner confirms there. */
    fun deepLink(): String {
        val rupees = "${amountPaise / 100}.${(amountPaise % 100).toString().padStart(2, '0')}"
        return "upi://pay?pa=${enc(payeeVpa)}&pn=${enc(payeeName)}&am=$rupees&cu=INR&tn=${enc(note)}"
    }

    private fun enc(s: String): String = buildString {
        for (ch in s) when {
            ch.isLetterOrDigit() && ch.code < 128 -> append(ch)
            ch in "-_.~@" -> append(ch)
            ch == ' ' -> append("%20")
            else -> ch.toString().encodeToByteArray().forEach { b -> append('%'); append(((b.toInt() and 0xFF) + 0x100).toString(16).substring(1).uppercase()) }
        }
    }
}

/** A permission or access the capture pipeline needs. */
enum class Permission { NOTIFICATIONS, ACCESSIBILITY, GMAIL, BATTERY, POST_NOTIFICATIONS }

data class PermissionStatus(val permission: Permission, val granted: Boolean)

/** App preferences the settings screen edits. */
data class AppSettings(
    val reducedMotion: Boolean = false,
    val safetyBufferPaise: Long = 2_000_00,
    val speakAnswers: Boolean = true,
    val relayAllowed: Boolean = false,
    val watchConnected: Boolean = true,
    val appLock: Boolean = true,
    val balanceCheck: Boolean = true,
    /** Minutes after midnight. */
    val balanceCheckMinute: Int = 23 * 60,
)
