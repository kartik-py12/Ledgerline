package app.ledgerline.hub

import app.ledgerline.hub.protocol.Inbound
import app.ledgerline.hub.protocol.Wire
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.put

/**
 * Ledgerline protocol 1 (hub-architecture.md section 4, hub-worker docs/worker-api.md): the app
 * messages that travel inside the Wristline hub's encrypted channel between this phone and the
 * Ledgerline worker on the Mac. Hub core messages (hello, hub.hello, device.unpair, ...) stay in
 * [app.ledgerline.hub.protocol].
 */
object Ledgerline {
    const val APP_ID = "ledgerline"
    const val PROTO_MIN = 1
    const val PROTO_MAX = 1
    /** Replica schema the worker accepts (`REPLICA_SCHEMA`). */
    const val REPLICA_SCHEMA = 1
    /** Batches stay under this (the worker allows 256 KB per `ledger.ops`; the hub's maxPayload is 512 KB). */
    const val MAX_OPS_BYTES = 240_000
    /** The worker's zod schema caps a batch at 5000 ops. */
    const val MAX_OPS_PER_BATCH = 5000
    const val MAX_ASK_CHARS = 500

    val json = Wire.json
}

enum class AskMode(val wire: String) { VOICE("voice"), TEXT("text") }
enum class AskFrom(val wire: String) { PHONE("phone"), WATCH("watch") }
enum class AskKind(val wire: String) { ASK("ask"), WHATIF("whatif") }
enum class InsightAction(val wire: String) { SEEN("seen"), DISMISS("dismiss"), ACCEPT("accept") }

/** One replica change. [data] is the minimised entity JSON (always carries `id`). */
data class ReplicaOp(val seq: Long, val op: String, val entity: String, val data: JsonObject) {
    fun toJson(): JsonObject = buildJsonObject {
        put("seq", seq); put("op", op); put("entity", entity); put("data", data)
    }
}

/** Phone -> worker messages. */
object LedgerOut {
    fun syncBegin(id: String, fromSeq: Long, snapshot: Boolean, enable: Boolean = false, schema: Int = Ledgerline.REPLICA_SCHEMA) =
        msg("ledger.sync.begin") {
            put("id", id); put("schema", schema); put("fromSeq", fromSeq)
            if (snapshot) put("snapshot", true)
            if (enable) put("enable", true)
        }

    fun ops(ops: List<ReplicaOp>) = msg("ledger.ops") { put("ops", JsonArray(ops.map { it.toJson() })) }

    fun syncEnd(seq: Long, plan: JsonObject?, anomalies: List<Anomaly> = emptyList()) = msg("ledger.sync.end") {
        put("seq", seq)
        if (plan != null) put("plan", plan)
        if (anomalies.isNotEmpty()) put("anomalies", Ledgerline.json.encodeToJsonElement(anomalies.take(10)))
    }

    fun ask(id: String, text: String, mode: AskMode, from: AskFrom, askedAt: Long, lang: String? = null, kind: AskKind = AskKind.ASK) =
        msg("ledger.ask") {
            put("id", id); put("text", text.take(Ledgerline.MAX_ASK_CHARS)); put("mode", mode.wire); put("from", from.wire)
            put("askedAt", askedAt)
            if (lang != null) put("lang", lang)
            if (kind != AskKind.ASK) put("kind", kind.wire)
        }

    fun askCancel(id: String) = msg("ledger.ask.cancel") { put("id", id) }

    fun whatIfResult(id: String, result: WhatIfResult?, error: String? = null) = msg("plan.whatIf.result") {
        put("id", id)
        if (result != null) put("result", Ledgerline.json.encodeToJsonElement(result))
        if (error != null) put("error", error.take(80))
    }

    fun insightsList(id: String, limit: Int = 20) = msg("insights.list") { put("id", id); put("limit", limit.coerceIn(1, 50)) }

    fun insightsAck(ids: List<String>, action: InsightAction) = msg("insights.ack") {
        put("ids", buildJsonArray { ids.take(100).forEach { add(JsonPrimitive(it)) } }); put("action", action.wire)
    }

    fun agentLogPage(id: String, before: Long? = null, limit: Int = 30) = msg("agent.log.page") {
        put("id", id); if (before != null) put("before", before); put("limit", limit.coerceIn(1, 100))
    }

    /** One payment text for the reader on the Mac; [text] is already redacted. [id] is reused on a retry. */
    fun captureRead(id: String, kind: String, app: String, text: String, seenAt: Long) = msg("capture.read") {
        put("id", id); put("kind", kind); put("app", app.take(120)); put("text", text.take(MAX_READ_CHARS)); put("seenAt", seenAt)
    }

    /** The worker's limit for one text. */
    const val MAX_READ_CHARS = 6000

    fun notesGet(id: String) = msg("ledger.notes.get") { put("id", id) }
    fun notesClear(id: String) = msg("ledger.notes.clear") { put("id", id) }
    fun forget(id: String) = msg("ledger.forget") { put("id", id) }

    private inline fun msg(t: String, body: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit): JsonObject =
        buildJsonObject { put("t", t); body() }
}

@Serializable data class Anomaly(val category: String, val ratio: Double, val periodPaise: Long? = null)

/** The phone's what-if answer (worker `WhatIfSchema`). Lane is BUY_NOW, PLAN or SOMEDAY. */
@Serializable
data class WhatIfResult(
    val amountPaise: Long,
    val lane: String,
    val dailySetAsidePaise: Long? = null,
    val byDate: Long? = null,
    val freeCashAfterPaise: Long? = null,
    val keepsBuffer: Boolean? = null,
)

@Serializable data class AnswerNumber(val label: String = "", val paise: Long = 0, val source: String = "")
@Serializable data class AnswerDisplay(val title: String = "", val lines: List<String> = emptyList(), val numbers: List<AnswerNumber> = emptyList())
@Serializable data class SourceLink(val title: String = "", val url: String = "")

@Serializable
data class Proposal(
    val id: String,
    val kind: String = "",
    val payload: JsonObject = JsonObject(emptyMap()),
    val title: String = "",
    val why: String? = null,
)

/** `ledger.answer` (worker `deliverAnswer`). */
@Serializable
data class Answer(
    val id: String,
    val speech: String = "",
    val display: AnswerDisplay = AnswerDisplay(),
    val followUp: String? = null,
    val sources: List<SourceLink> = emptyList(),
    val proposals: List<Proposal> = emptyList(),
    val unverified: Boolean = false,
    val durationMs: Long = 0,
    val asOf: Long = 0,
    val basedOnSeq: Long = 0,
)

@Serializable data class InsightRefs(val categories: List<String> = emptyList(), val txnIds: List<String> = emptyList())

/** An AI insight card (worker `InsightCard`). Provenance is always "ai". */
@Serializable
data class InsightCard(
    val id: String,
    val kind: String = "",
    val title: String = "",
    val body: String = "",
    val speech: String? = null,
    val numbers: List<AnswerNumber> = emptyList(),
    val proposalId: String? = null,
    val proposal: Proposal? = null,
    val createdAt: Long = 0,
    val asOf: Long = 0,
    val basedOnSeq: Long = 0,
    val refs: InsightRefs = InsightRefs(),
    val ttlHours: Int = 0,
    val confidence: String = "medium",
    val provenance: String = "ai",
    val sources: List<SourceLink> = emptyList(),
)

/** `agent.state` from the worker (hub-worker src/state.ts `AgentStateMsg`). */
@Serializable
data class AgentState(
    val state: String,
    val until: Long? = null,
    val untilLabel: String? = null,
    val queue: Int = 0,
    val inFlightFrom: String? = null,
    val route: String? = null,
    val phone: String = "",
    val watch: String? = null,
    val detail: String? = null,
    val epoch: Int = 0,
    val asOf: Long = 0,
)

@Serializable
data class AgentLogEntry(
    val ts: Long = 0,
    val kind: String = "",
    val device: String? = null,
    val text: String? = null,
    val code: String? = null,
    val durationMs: Long? = null,
)

@Serializable data class ForgetReceipt(val files: Int = 0, val bytes: Long = 0, val keychainItems: Int = 0, val at: Long = 0, val alreadyOff: Boolean = false)

@Serializable data class Rejected(val seq: Long = 0, val reason: String = "")

/** Worker -> phone, decoded. Anything this client doesn't know stays [Other]. */
sealed interface LedgerIn {
    data class SyncState(
        val id: String?,
        val ok: Boolean,
        val haveSeq: Long,
        val error: String? = null,
        val done: Boolean = false,
        val applied: Int = 0,
        val skipped: Int = 0,
        val rejected: List<Rejected> = emptyList(),
        val forbiddenDropped: Int = 0,
        val planAccepted: Boolean = false,
        val enabled: Boolean = false,
        /** True for the unsolicited state the worker sends on connect (no `ok` field). */
        val announce: Boolean = false,
    ) : LedgerIn

    /** Categories the assistant chose: the replica's transaction id to a category name. */
    data class Categories(val items: Map<String, String>) : LedgerIn
    data class AskQueued(val id: String, val position: Int, val etaMs: Long) : LedgerIn
    data class AnswerProgress(val id: String, val stage: String) : LedgerIn
    data class Answered(val answer: Answer) : LedgerIn
    data class AskFailed(val id: String?, val code: String, val until: Long?) : LedgerIn
    data class InsightsPush(val cards: List<InsightCard>) : LedgerIn
    data class InsightsList(val id: String?, val cards: List<InsightCard>) : LedgerIn
    data class State(val state: AgentState) : LedgerIn
    data class Log(val id: String?, val entries: List<AgentLogEntry>, val next: Long?) : LedgerIn
    data class Notes(val id: String?, val notes: List<JsonElement>, val cleared: Int?) : LedgerIn
    data class Forgotten(val id: String?, val receipt: ForgetReceipt) : LedgerIn
    data class WhatIfRequest(val id: String, val amountPaise: Long, val byDate: Long?) : LedgerIn
    /** The reader's items, still as quotes; the app turns them into evidence. */
    data class CaptureRead(val id: String?, val items: List<JsonObject>) : LedgerIn
    data class CaptureReadFailed(val id: String?, val code: String, val until: Long?) : LedgerIn
    /** A hub or worker `error` (policy_lan_only, app_unavailable, hello_required, version_mismatch, ...). */
    data class HubError(val id: String?, val code: String, val message: String) : LedgerIn
    data class Other(val type: String) : LedgerIn

    companion object {
        private val j get() = Ledgerline.json

        /** Maps a decrypted hub message to a Ledgerline event; null for hub core traffic (pong, hub.welcome, ...). */
        fun from(msg: Inbound): LedgerIn? = when (msg) {
            is Inbound.Error -> HubError(msg.id, msg.code, msg.message)
            is Inbound.Unknown -> decode(msg.type, msg.raw)
            else -> null
        }

        fun decode(t: String, o: JsonObject): LedgerIn = try {
            when (t) {
                "ledger.sync.state" -> SyncState(
                    id = o.s("id"),
                    ok = o.b("ok") ?: true,
                    haveSeq = o.l("haveSeq") ?: 0,
                    error = o.s("error"),
                    done = o.b("done") ?: false,
                    applied = o.l("applied")?.toInt() ?: 0,
                    skipped = o.l("skipped")?.toInt() ?: 0,
                    rejected = o["rejected"]?.let { j.decodeFromJsonElement<List<Rejected>>(it) } ?: emptyList(),
                    forbiddenDropped = o.l("forbiddenDropped")?.toInt() ?: 0,
                    planAccepted = o.b("planAccepted") ?: false,
                    enabled = o.b("enabled") ?: false,
                    announce = o["ok"] == null,
                )
                "ledger.sync.categories" -> Categories(
                    (o["items"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                        .mapNotNull { i -> i.s("id")?.let { id -> i.s("category")?.let { id to it } } }.toMap(),
                )
                "ledger.ask.queued" -> AskQueued(o.s("id") ?: "", o.l("position")?.toInt() ?: 0, o.l("etaMs") ?: 0)
                "ledger.answer.progress" -> AnswerProgress(o.s("id") ?: "", o.s("stage") ?: "thinking")
                "ledger.answer" -> Answered(j.decodeFromJsonElement(Answer.serializer(), o))
                "ledger.ask.failed" -> AskFailed(o.s("id"), o.s("code") ?: "agent_error", o.l("until"))
                "insights.push" -> InsightsPush(cards(o["cards"]))
                "insights.list.result" -> InsightsList(o.s("id"), cards(o["cards"]))
                "agent.state" -> State(j.decodeFromJsonElement(AgentState.serializer(), o))
                "agent.log" -> Log(o.s("id"), o["entries"]?.let { j.decodeFromJsonElement<List<AgentLogEntry>>(it) } ?: emptyList(), o.l("next"))
                "ledger.notes" -> Notes(o.s("id"), (o["notes"] as? JsonArray)?.toList() ?: emptyList(), o.l("cleared")?.toInt())
                "ledger.forgotten" -> Forgotten(o.s("id"), j.decodeFromJsonElement(ForgetReceipt.serializer(), o))
                "plan.whatIf.request" -> WhatIfRequest(o.s("id") ?: "", o.l("amountPaise") ?: 0, o.l("byDate"))
                "capture.read.result" -> CaptureRead(o.s("id"), (o["items"] as? JsonArray)?.filterIsInstance<JsonObject>() ?: emptyList())
                "capture.read.failed" -> CaptureReadFailed(o.s("id"), o.s("code") ?: "agent_error", o.l("until"))
                else -> Other(t)
            }
        } catch (e: Exception) {
            // A malformed app message must not take the connection down; the hub already authenticated it.
            Other(t)
        }

        /** Cards that fail to decode are skipped one by one, not the whole push. */
        private fun cards(e: JsonElement?): List<InsightCard> =
            (e as? JsonArray)?.mapNotNull { runCatching { j.decodeFromJsonElement(InsightCard.serializer(), it) }.getOrNull() } ?: emptyList()

        private fun JsonObject.s(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
        private fun JsonObject.l(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toDoubleOrNull()?.toLong()
        private fun JsonObject.b(k: String) = (this[k] as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.content?.toBooleanStrictOrNull()
    }
}
