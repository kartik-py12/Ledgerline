package app.ledgerline.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/*
 * Watch DTOs. Rules that keep old and new apps talking:
 *  - Money is Long paise, time is epoch millis UTC, dates are ISO "yyyy-mm-dd" strings.
 *  - Every field has a default, so a field the sender doesn't know yet decodes to its default.
 *  - Readers ignore unknown fields, and an unknown enum value decodes to the field's default
 *    (usually UNKNOWN), via [WatchCodec.json]'s ignoreUnknownKeys + coerceInputValues.
 *  - A nullable field's default is always null (nulls are omitted on the wire, so a non-null default
 *    would swallow an intended null).
 *  - Enums therefore only ever appear as object properties with a default, never as list elements.
 *  - Never rename or repurpose a field; add a new one. Bump [WatchSchema.VERSION] only when a change
 *    can't be ignored by an old reader.
 */

// ================================================================================================
// Shared pieces
// ================================================================================================

@Serializable
enum class WatchCaptureMode {
    @SerialName("on") ON,
    @SerialName("paused") PAUSED,
    @SerialName("off") OFF,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class CaptureDto(
    val mode: WatchCaptureMode = WatchCaptureMode.UNKNOWN,
    /** Set when [mode] is PAUSED. */
    val pausedUntil: Long? = null,
)

/**
 * The Mac assistant's state as the phone last saw it. Values mirror the hub's state names
 * (docs/hub-architecture.md §10) so the phone can pass them through unchanged.
 */
@Serializable
enum class HubState {
    @SerialName("not_set_up") NOT_SET_UP,
    @SerialName("off") OFF,
    @SerialName("connecting") CONNECTING,
    @SerialName("connected_lan") CONNECTED_LAN,
    @SerialName("connected_relay") CONNECTED_RELAY,
    @SerialName("away_lan_only") AWAY_LAN_ONLY,
    @SerialName("mac_unreachable") MAC_UNREACHABLE,
    @SerialName("relay_unreachable") RELAY_UNREACHABLE,
    @SerialName("syncing") SYNCING,
    @SerialName("agent_starting") AGENT_STARTING,
    @SerialName("busy") BUSY,
    @SerialName("usage_limited") USAGE_LIMITED,
    @SerialName("budget_paused") BUDGET_PAUSED,
    @SerialName("auth_needed") AUTH_NEEDED,
    @SerialName("degraded_voice") DEGRADED_VOICE,
    @SerialName("degraded_web") DEGRADED_WEB,
    @SerialName("version_mismatch") VERSION_MISMATCH,
    @SerialName("revoked") REVOKED,
    @SerialName("agent_error") AGENT_ERROR,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class MacDto(
    val state: HubState = HubState.UNKNOWN,
    /** USAGE_LIMITED / BUDGET_PAUSED: when asks work again. */
    val until: Long? = null,
    /** BUSY: asks waiting ahead of a new one. */
    val queue: Int = 0,
    /** When the newest insight arrived from the Mac (for "last insight 9:40"). */
    val lastInsightAt: Long? = null,
)

@Serializable
enum class WatchDirection {
    @SerialName("debit") DEBIT,
    @SerialName("credit") CREDIT,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
enum class WatchTxnStatus {
    @SerialName("pending") PENDING,
    @SerialName("confirmed") CONFIRMED,
    @SerialName("failed") FAILED,
    @SerialName("reversed") REVERSED,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
enum class WatchLane {
    @SerialName("buy_now") BUY_NOW,
    @SerialName("plan") PLAN,
    @SerialName("someday") SOMEDAY,
    @SerialName("unknown") UNKNOWN,
}

// ================================================================================================
// DataItems, phone -> watch
// ================================================================================================

/** `/ledgerline/today`: the ring, the tile and the complication. */
@Serializable
data class TodayDto(
    val v: Int = WatchSchema.VERSION,
    /** Local date this view is for (owner's zone), ISO. The watch treats a past date as stale. */
    val date: String = "",
    /** Paise the owner can spend today. */
    val safeToSpend: Long = 0,
    /** Paise of day-to-day spending so far today. */
    val spent: Long = 0,
    /** safeToSpend - spent; negative when over. */
    val left: Long = 0,
    /** Today's goal set-aside target. */
    val saveToday: Long = 0,
    val savedToday: Long = 0,
    /** Days in a row the save target was met. */
    val streak: Int = 0,
    /** One short piece of good news, or null. */
    val smallWin: String? = null,
    val captureState: CaptureDto = CaptureDto(),
    val macState: MacDto = MacDto(),
    /** Days the allowance must last, today included. */
    val daysLeft: Int = 1,
    /** "Stipend on 1 Jan", or null. */
    val nextIncome: String? = null,
    /** Transactions waiting for the owner's review on the phone. */
    val needsReview: Int = 0,
    /** Accounts Quick add can pick from, default first. Empty: the phone picks. */
    val accounts: List<AccountChoiceDto> = emptyList(),
    /** When the phone computed this (the phone's clock: for "as of" labels, never compared with the watch's clock). */
    val asOf: Long = 0,
    /**
     * Client ids of the watch quick adds this snapshot already counts ([WatchMapper.reflectedQuickAdds]:
     * the ledger's watch evidence of the last day, newest first, at most [WatchMapper.QUICK_ADD_ACK_MAX]).
     * The watch drops a queued quick add from its optimistic ring once its id is listed here, so the ring
     * never counts it twice, whatever the two clocks say and in whatever order the reply and this item
     * arrive. It also makes the bytes change when a quick add merges into an already captured payment
     * (totals unchanged), so the phone's unchanged-bytes skip still republishes. Null: an older phone
     * that doesn't list ids (the watch then falls back to comparing times).
     */
    val reflectedQuickAdds: List<String>? = null,
)

/** An account the watch's Quick add can pick ("Slice", "SBI", "Cash"). */
@Serializable
data class AccountChoiceDto(
    val id: String = "",
    /** Short display name. */
    val name: String = "",
)

/** One row of `/ledgerline/recent`. */
@Serializable
data class TxnDto(
    val id: String = "",
    val direction: WatchDirection = WatchDirection.UNKNOWN,
    val amount: Long = 0,
    val counterparty: String? = null,
    /** Category id, e.g. "cat_food". */
    val category: String? = null,
    val categoryName: String? = null,
    val emoji: String? = null,
    /** Account display name, e.g. "Slice". */
    val account: String? = null,
    val time: Long = 0,
    val status: WatchTxnStatus = WatchTxnStatus.UNKNOWN,
    val needsReview: Boolean = false,
    /** True when the row came from a watch quick add. */
    val fromWatch: Boolean = false,
)

/** `/ledgerline/recent`: the last [WatchPaths.RECENT_MAX_ITEMS] transactions, newest first. */
@Serializable
data class RecentDto(
    val v: Int = WatchSchema.VERSION,
    val items: List<TxnDto> = emptyList(),
    val asOf: Long = 0,
)

@Serializable
data class GoalDto(
    val id: String = "",
    val name: String = "",
    val emoji: String? = null,
    val target: Long = 0,
    val saved: Long = 0,
    val percent: Int = 0,
    val targetDate: String? = null,
    /** Daily set-aside to hit [targetDate], 0 when undated or funded. */
    val dailyNeed: Long = 0,
    val reason: String? = null,
)

@Serializable
data class WishDto(
    val id: String = "",
    val name: String = "",
    val price: Long = 0,
    val wantLevel: Int = 3,
    val lane: WatchLane = WatchLane.UNKNOWN,
    /** The planner's one or two sentences. */
    val reason: String = "",
    val dailySetAside: Long? = null,
    val readyBy: String? = null,
    val goalId: String? = null,
)

/** `/ledgerline/goals`: goals plus the top wishes with their planner lanes. */
@Serializable
data class GoalsDto(
    val v: Int = WatchSchema.VERSION,
    val goals: List<GoalDto> = emptyList(),
    val wishes: List<WishDto> = emptyList(),
    val asOf: Long = 0,
)

@Serializable
data class InsightDto(
    val id: String = "",
    /** digest | trend | alert | goal | wish | tip | answer (free text: new kinds may appear). */
    val kind: String = "tip",
    val title: String = "",
    val body: String = "",
    val speech: String? = null,
    val createdAt: Long = 0,
    /** Data the card is based on is as of this time. */
    val asOf: Long = 0,
    /** The phone marks cards stale when the ledger moved on or the TTL passed; the watch greys them. */
    val stale: Boolean = false,
)

/** `/ledgerline/insights`: top cards from the Mac assistant. */
@Serializable
data class InsightsDto(
    val v: Int = WatchSchema.VERSION,
    val cards: List<InsightDto> = emptyList(),
    val asOf: Long = 0,
)

// ================================================================================================
// Messages, watch -> phone, and their replies
// ================================================================================================

/**
 * `/ledgerline/quick-add`. [clientId] is made on the watch and is the idempotency key: the phone
 * turns it into Evidence with sourceRef "watch:<clientId>", so a retried send never double counts.
 */
@Serializable
data class QuickAddRequest(
    val v: Int = WatchSchema.VERSION,
    val clientId: String = "",
    val amount: Long = 0,
    val direction: WatchDirection = WatchDirection.DEBIT,
    val category: String? = null,
    /** Account id, e.g. "acc_slice"; null lets the phone use its default. */
    val account: String? = null,
    val note: String? = null,
    /** When the owner tapped Save on the watch (the payment time). */
    val createdAt: Long = 0,
)

@Serializable
enum class QuickAddStatus {
    @SerialName("saved") SAVED,
    /** Already had this clientId: treat as saved. */
    @SerialName("duplicate") DUPLICATE,
    /** Invalid; the watch drops it from its queue and shows [QuickAddReply.message]. */
    @SerialName("rejected") REJECTED,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class QuickAddReply(
    val v: Int = WatchSchema.VERSION,
    val clientId: String = "",
    val status: QuickAddStatus = QuickAddStatus.UNKNOWN,
    val txnId: String? = null,
    val message: String? = null,
)

/**
 * `/ledgerline/capture/pause` for [minutes], or until resumed when [untilResumed].
 * (Not a nullable `minutes`: with nulls omitted on the wire, null would read back as the default.)
 */
@Serializable
data class CapturePauseRequest(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
    val minutes: Int = 60,
    val untilResumed: Boolean = false,
)

/** `/ledgerline/capture/resume`. */
@Serializable
data class CaptureResumeRequest(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
)

/** `/ledgerline/capture/reply`: the capture state after the phone applied the request. */
@Serializable
data class CaptureReply(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
    val captureState: CaptureDto = CaptureDto(),
)

/** `/ledgerline/afford`: "Can I buy it?" for a wish or any item and price. */
@Serializable
data class AffordRequest(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
    val item: String = "",
    val price: Long = 0,
    val wishId: String? = null,
)

@Serializable
data class AffordReply(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
    val ok: Boolean = true,
    val item: String = "",
    val price: Long = 0,
    val lane: WatchLane = WatchLane.UNKNOWN,
    val reason: String = "",
    val dailySetAside: Long? = null,
    val readyBy: String? = null,
    val safeBefore: Long = 0,
    val safeAfter: Long = 0,
    val shortfall: Long = 0,
    val asOf: Long = 0,
)

/** `/ledgerline/ask`: a spoken question as text. */
@Serializable
data class AskRequest(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
    val text: String = "",
    val lang: String = "en-IN",
    val createdAt: Long = 0,
    /** The owner tapped "Ask when it's back": if the Mac is asleep or away, keep it and answer later as a notification. */
    val queueIfAway: Boolean = false,
)

/** `/ledgerline/ask/cancel`. */
@Serializable
data class AskCancel(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
)

@Serializable
enum class AskStatus {
    /** Final answer: show and speak it. */
    @SerialName("answer") ANSWER,
    /** Still working; [AskReply.stage] says on what. */
    @SerialName("progress") PROGRESS,
    /** Waiting behind other asks; [AskReply.position]. */
    @SerialName("queued") QUEUED,
    /** Final failure; [AskReply.failure] says why. */
    @SerialName("failed") FAILED,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
enum class AskFailure {
    @SerialName("not_set_up") NOT_SET_UP,
    @SerialName("off") OFF,
    @SerialName("mac_asleep") MAC_ASLEEP,
    @SerialName("away") AWAY,
    @SerialName("busy") BUSY,
    @SerialName("usage_limited") USAGE_LIMITED,
    @SerialName("budget_paused") BUDGET_PAUSED,
    @SerialName("auth_needed") AUTH_NEEDED,
    @SerialName("version_mismatch") VERSION_MISMATCH,
    @SerialName("agent_error") AGENT_ERROR,
    /** The Mac forgot this phone (hub `revoked`, `bad_device`): pair again. Older watches read UNKNOWN. */
    @SerialName("revoked") REVOKED,
    @SerialName("timeout") TIMEOUT,
    @SerialName("phone_error") PHONE_ERROR,
    @SerialName("unknown") UNKNOWN,
}

/** `/ledgerline/ask/reply`: zero or more PROGRESS/QUEUED, then one ANSWER or FAILED. */
@Serializable
data class AskReply(
    val v: Int = WatchSchema.VERSION,
    val requestId: String = "",
    val status: AskStatus = AskStatus.UNKNOWN,
    /** PROGRESS: "thinking" | "searching" | "checking plan". */
    val stage: String? = null,
    /** QUEUED: asks ahead of this one. */
    val position: Int? = null,
    /** ANSWER: <= 2 sentences, <= 35 words; what the watch speaks. */
    val speech: String? = null,
    val title: String? = null,
    val lines: List<String> = emptyList(),
    val followUp: String? = null,
    /** A number in the answer couldn't be verified against the ledger. */
    val unverified: Boolean = false,
    val failure: AskFailure = AskFailure.UNKNOWN,
    /** USAGE_LIMITED / BUDGET_PAUSED: when asks work again. */
    val until: Long? = null,
    /** FAILED because the Mac is away: the phone kept the ask and will answer later as a notification. */
    val queuedForLater: Boolean = false,
)
