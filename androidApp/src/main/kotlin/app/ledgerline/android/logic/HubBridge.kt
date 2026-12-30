package app.ledgerline.android.logic

import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.HubUiState
import app.ledgerline.hub.LedgerIn
import app.ledgerline.parse.reader.ReadItem
import kotlinx.serialization.json.Json
import app.ledgerline.sync.AskFailure
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.InsightDto
import app.ledgerline.sync.InsightsDto
import app.ledgerline.sync.MacDto
import app.ledgerline.ui.data.AskOutcome
import app.ledgerline.ui.data.AskStage
import app.ledgerline.ui.data.Confidence
import app.ledgerline.ui.data.InsightKind
import app.ledgerline.ui.data.InsightNumber
import app.ledgerline.hub.ForgetReceipt as HubForgetReceipt
import app.ledgerline.hub.HubStatus as HubClientStatus
import app.ledgerline.hub.InsightCard as HubInsight
import app.ledgerline.sync.HubState as WatchHubState
import app.ledgerline.ui.data.ForgetReceipt as UiForgetReceipt
import app.ledgerline.ui.data.HubState as UiHubState
import app.ledgerline.ui.data.HubStatus as UiHubStatus
import app.ledgerline.ui.data.InsightCard as UiInsight

/**
 * The one place the three spellings of the hub's 19 states (hub-architecture.md section 10) meet:
 *  - [HubUiState] in :hubclient is the source of truth (derived from the socket and the worker);
 *  - [UiHubState] in :ui is what the phone screens render;
 *  - [WatchHubState] in :shared sync is what the watch reads in `/ledgerline/today` macState.
 * All three carry the same wire names; the maps below are built from them and a test checks that
 * each map is total and wire-preserving, so a state added on one side fails the build's tests.
 */
object HubBridge {
    private val json = Json { ignoreUnknownKeys = true; coerceInputValues = true }

    /** The hub client's answer to `capture.read`. An item that doesn't decode is skipped, not the whole answer. */
    fun readReply(m: LedgerIn): ReadReply = when (m) {
        is LedgerIn.CaptureRead -> ReadReply.Items(m.items.mapNotNull { runCatching { json.decodeFromJsonElement(ReadItem.serializer(), it) }.getOrNull() })
        is LedgerIn.CaptureReadFailed -> ReadReply.Failed(m.code, m.until)
        else -> ReadReply.Failed("agent_error")
    }

    private val toUi: Map<HubUiState, UiHubState> = HubUiState.entries.associateWith { s -> UiHubState.entries.firstOrNull { it.wire == s.wire } ?: UiHubState.AGENT_ERROR }
    private val toWatch: Map<HubUiState, WatchHubState> = HubUiState.entries.associateWith { s -> WatchHubState.entries.firstOrNull { it.name == s.name } ?: WatchHubState.UNKNOWN }

    fun uiState(s: HubUiState): UiHubState = toUi.getValue(s)
    fun watchState(s: HubUiState): WatchHubState = toWatch.getValue(s)

    /** The phone screens' view of the hub (the Mac's name and counters come from the app). */
    fun uiStatus(
        h: HubClientStatus,
        macName: String,
        lastInsightAt: Long?,
        heldAsks: Int = 0,
        pendingChanges: Int = 0,
        receipt: HubForgetReceipt? = null,
    ): UiHubStatus = UiHubStatus(
        state = uiState(h.state),
        macName = macName,
        lastInsightAt = lastInsightAt,
        pendingChanges = pendingChanges,
        queueLength = h.queue,
        resumeAt = h.until,
        receipt = receipt?.let { UiForgetReceipt(it.files, it.bytes, it.at) },
        heldAsks = heldAsks,
    )

    /** `/ledgerline/today` macState: the hub's state name verbatim (wear/CONTRACT.md). */
    fun mac(h: HubClientStatus, lastInsightAt: Long?): MacDto = MacDto(state = watchState(h.state), until = h.until, queue = h.queue, lastInsightAt = lastInsightAt)

    // ---- insights --------------------------------------------------------------------------------

    private val kinds = InsightKind.entries.associateBy { it.name.lowercase() }

    /** A card is stale when its TTL ran out or the ledger moved past the seq it was based on. */
    fun stale(card: HubInsight, now: Long, ledgerSeq: Long? = null): Boolean =
        (card.ttlHours > 0 && now - card.createdAt > card.ttlHours * 3_600_000L) ||
            (ledgerSeq != null && card.basedOnSeq > 0 && ledgerSeq > card.basedOnSeq)

    fun uiInsight(card: HubInsight, now: Long, ledgerSeq: Long? = null): UiInsight = UiInsight(
        id = card.id,
        kind = kinds[card.kind.lowercase()] ?: InsightKind.TIP,
        title = card.title,
        body = card.body,
        numbers = card.numbers.map { InsightNumber(it.label, it.paise) },
        createdAt = card.createdAt,
        asOf = card.asOf,
        confidence = when (card.confidence.lowercase()) { "high" -> Confidence.HIGH; "low" -> Confidence.LOW; else -> Confidence.MEDIUM },
        stale = stale(card, now, ledgerSeq),
    )

    fun watchInsights(cards: List<HubInsight>, now: Long, ledgerSeq: Long? = null): InsightsDto = InsightsDto(
        cards = cards.map { c ->
            InsightDto(id = c.id, kind = c.kind.ifBlank { "tip" }, title = c.title, body = c.body, speech = c.speech, createdAt = c.createdAt, asOf = c.asOf, stale = stale(c, now, ledgerSeq))
        },
        asOf = now,
    )

    // ---- asks ------------------------------------------------------------------------------------

    /** `ledger.answer.progress` stages ("thinking" | "searching" | "checking plan") as the phone shows them. */
    fun stage(s: String): AskStage = when {
        s.contains("search", ignoreCase = true) -> AskStage.SEARCHING_WEB
        s.contains("plan", ignoreCase = true) || s.contains("ledger", ignoreCase = true) -> AskStage.READING_LEDGER
        else -> AskStage.WRITING
    }

    /** Ask failure codes (hubclient [AskEvent.Failed]) that mean "hold it and ask when the Mac is back". */
    fun holdable(code: String): Boolean = code in setOf("mac_unreachable", "away_lan_only", "policy_lan_only", "disconnected", "agent_restarting", "queue_full")

    fun failure(code: String): AskFailure = when (code) {
        "not_set_up" -> AskFailure.NOT_SET_UP
        // The Mac forgot this phone: the watch says "pair again" (older watches read UNKNOWN).
        "revoked", "bad_device" -> AskFailure.REVOKED
        "off" -> AskFailure.OFF
        "mac_unreachable", "disconnected", "agent_restarting" -> AskFailure.MAC_ASLEEP
        "away_lan_only", "policy_lan_only" -> AskFailure.AWAY
        "queue_full" -> AskFailure.BUSY
        "usage_limited" -> AskFailure.USAGE_LIMITED
        "budget_paused" -> AskFailure.BUDGET_PAUSED
        "auth_needed" -> AskFailure.AUTH_NEEDED
        "version_mismatch" -> AskFailure.VERSION_MISMATCH
        "agent_error", "too_many_steps", "no_answer", "unknown_app" -> AskFailure.AGENT_ERROR
        "timeout", "expired" -> AskFailure.TIMEOUT
        else -> AskFailure.UNKNOWN
    }

    /** The hub state a failure code implies, for the phone's "held" message. */
    fun heldState(code: String): UiHubState = when (code) {
        "away_lan_only", "policy_lan_only" -> UiHubState.AWAY_LAN_ONLY
        "queue_full" -> UiHubState.BUSY
        "agent_restarting" -> UiHubState.AGENT_STARTING
        else -> UiHubState.MAC_UNREACHABLE
    }

    /** One hub ask event as the watch's `/ledgerline/ask/reply`. */
    fun askReply(requestId: String, ev: AskEvent, queuedForLater: Boolean = false): AskReply = when (ev) {
        is AskEvent.Queued -> AskReply(requestId = requestId, status = AskStatus.QUEUED, position = ev.position)
        is AskEvent.Progress -> AskReply(requestId = requestId, status = AskStatus.PROGRESS, stage = ev.stage)
        is AskEvent.Answered -> AskReply(
            requestId = requestId, status = AskStatus.ANSWER, speech = ev.answer.speech, title = ev.answer.display.title,
            lines = ev.answer.display.lines.take(4), followUp = ev.answer.followUp, unverified = ev.answer.unverified,
        )
        is AskEvent.Failed -> AskReply(requestId = requestId, status = AskStatus.FAILED, failure = failure(ev.code), until = ev.until, queuedForLater = queuedForLater)
    }

    /** The final hub ask event as the phone's [AskOutcome]. */
    fun outcome(question: String, ev: AskEvent, now: Long, held: Boolean): AskOutcome = when (ev) {
        is AskEvent.Answered -> AskOutcome.Answer(
            question = question,
            speech = ev.answer.speech,
            display = (listOf(ev.answer.display.title) + ev.answer.display.lines).filter { it.isNotBlank() }.joinToString("\n"),
            numbers = ev.answer.display.numbers.map { InsightNumber(it.label, it.paise) },
            fromMac = true,
            asOf = ev.answer.asOf.takeIf { it > 0 } ?: now,
            webChecked = ev.answer.sources.isNotEmpty(),
        )
        is AskEvent.Failed -> if (held) AskOutcome.Held(question, heldState(ev.code)) else AskOutcome.Failed(question, failureText(ev.code))
        else -> AskOutcome.Failed(question, "No answer came back.")
    }

    fun failureText(code: String): String = when (failure(code)) {
        AskFailure.REVOKED -> REVOKED_TEXT
        AskFailure.NOT_SET_UP -> "Connect your Mac first (Settings, Mac assistant)."
        AskFailure.OFF -> "Mac AI is off."
        AskFailure.MAC_ASLEEP -> "Your Mac is asleep or off."
        AskFailure.AWAY -> "The Mac assistant works on home Wi-Fi."
        AskFailure.BUSY -> "Your Mac is busy with other questions. Try again in a minute."
        AskFailure.USAGE_LIMITED -> "The assistant is resting for now."
        AskFailure.BUDGET_PAUSED -> "Today's AI limit is reached."
        AskFailure.AUTH_NEEDED -> "Your Mac needs a Claude sign-in."
        AskFailure.VERSION_MISMATCH -> "Update Ledgerline on the Mac."
        AskFailure.AGENT_ERROR -> "The assistant stopped on your Mac."
        AskFailure.TIMEOUT -> "No answer yet. Try again in a bit."
        else -> "Couldn't get an answer."
    }

    const val REVOKED_TEXT = "Your Mac forgot this phone. Pair again (Settings, Mac assistant)."
}
