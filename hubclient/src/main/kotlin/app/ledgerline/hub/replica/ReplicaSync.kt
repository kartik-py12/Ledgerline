package app.ledgerline.hub.replica

import app.ledgerline.hub.LedgerIn
import app.ledgerline.hub.LedgerOut
import app.ledgerline.hub.Ledgerline
import app.ledgerline.hub.ReplicaOp
import app.ledgerline.hub.protocol.Hex
import app.ledgerline.hub.protocol.Sha256
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What the phone believes the Mac's replica holds, persisted between syncs.
 *
 * [ackedSeq] is the worker's `haveSeq` as last confirmed; [sent] maps "entity/id" to a hash of the
 * minimised JSON the Mac acknowledged. Diffing the current snapshot against [sent] gives the ops to
 * send; nothing else is kept, so there is no op log to grow.
 */
@Serializable
data class ReplicaSyncState(
    val ackedSeq: Long = 0,
    val sent: Map<String, String> = emptyMap(),
    val lastSyncAt: Long? = null,
    /** Set after `ledger.forget`: the next sync sends `enable` and a full snapshot (section 9). */
    val needsEnable: Boolean = false,
)

interface ReplicaStateStore {
    fun load(): ReplicaSyncState
    fun save(state: ReplicaSyncState)
}

class MemoryReplicaStateStore(@Volatile var state: ReplicaSyncState = ReplicaSyncState()) : ReplicaStateStore {
    override fun load() = state
    override fun save(state: ReplicaSyncState) { this.state = state }
}

/** How the sync engine talks to the worker. Replies to `ledger.ops`/`ledger.sync.end` carry no id, so they come in order. */
interface SyncTransport {
    /** Sends [message] and returns the next `ledger.sync.state` (throws on disconnect or timeout). */
    suspend fun exchange(message: JsonObject): LedgerIn.SyncState
}

sealed interface SyncOutcome {
    data class Done(val mode: Mode, val opsSent: Int, val haveSeq: Long, val rejected: Int, val forbiddenDropped: Int, val planAccepted: Boolean) : SyncOutcome
    /** The worker's replica schema is not ours: the Mac side needs an update (UI: version_mismatch). */
    data class SchemaUnsupported(val haveSeq: Long) : SyncOutcome
    /** The worker refused for another reason (`off` handled by the caller, or an unexpected error code). */
    data class Failed(val error: String) : SyncOutcome
    enum class Mode { NOTHING_NEW, DELTA, SNAPSHOT }
}

/**
 * Replica sync (worker-api.md "Device messages"): `ledger.sync.begin` -> `ledger.ops`* -> `ledger.sync.end`.
 *
 * - Delta: begin(fromSeq = ackedSeq). Ops get seq ackedSeq+1.. and are committed batch by batch as
 *   the worker acknowledges them, so a dropped connection loses nothing and repeats nothing.
 * - Snapshot: when the Mac has nothing (haveSeq 0), when it has something other than what we think
 *   (seq_mismatch), after the off switch, or when asked. The worker clears its copy first.
 * - Plan block and anomaly flags ride on `ledger.sync.end` every time.
 */
class ReplicaSyncEngine(
    private val store: ReplicaStateStore,
    private val now: () -> Long = System::currentTimeMillis,
    private val maxBatchBytes: Int = Ledgerline.MAX_OPS_BYTES,
    private val maxBatchOps: Int = Ledgerline.MAX_OPS_PER_BATCH,
    private val ids: () -> String = { "s" + java.util.UUID.randomUUID().toString().take(8) },
) {
    suspend fun sync(snapshot: ReplicaSnapshot, transport: SyncTransport, forceSnapshot: Boolean = false, anomalies: List<app.ledgerline.hub.Anomaly> = emptyList()): SyncOutcome {
        val state = store.load()
        val current = flatten(snapshot.entities())
        val plan = snapshot.planJson()
        val wantSnapshot = forceSnapshot || state.needsEnable || state.ackedSeq == 0L

        if (!wantSnapshot) {
            val begin = transport.exchange(LedgerOut.syncBegin(ids(), state.ackedSeq, snapshot = false))
            if (begin.ok) return delta(state, current, plan, anomalies, transport)
            when (begin.error) {
                "schema_unsupported" -> return SyncOutcome.SchemaUnsupported(begin.haveSeq)
                "seq_mismatch" -> Unit // the Mac lost its copy (haveSeq 0) or holds something else: start over
                else -> return SyncOutcome.Failed(begin.error ?: "sync_refused")
            }
        }
        return fullSnapshot(state, current, plan, anomalies, transport)
    }

    private suspend fun delta(
        state0: ReplicaSyncState,
        current: Map<String, Pair<String, JsonObject>>,
        plan: JsonObject?,
        anomalies: List<app.ledgerline.hub.Anomaly>,
        transport: SyncTransport,
    ): SyncOutcome {
        var state = state0
        val changes = buildList {
            // Deletes first so an id that moved entity can't collide; then upserts in entity order.
            for (key in state.sent.keys.sorted()) if (key !in current) add(Change(key, null))
            for ((key, v) in current) if (state.sent[key] != v.first) add(Change(key, v))
        }
        var seq = state.ackedSeq
        val numbered = changes.map { ++seq to it }
        var rejected = 0
        var dropped = 0
        for (batch in batches(numbered)) {
            val r = transport.exchange(LedgerOut.ops(batch.map { (s, c) -> c.op(s) }))
            if (!r.ok) return mismatchOrFail(r)
            rejected += r.rejected.size
            dropped += r.forbiddenDropped
            // Everything up to haveSeq is applied (or rejected for good, which we must not resend forever).
            val applied = batch.filter { it.first <= r.haveSeq }
            val sent = state.sent.toMutableMap()
            for ((_, c) in applied) if (c.value == null) sent.remove(c.key) else sent[c.key] = c.value.first
            state = state.copy(ackedSeq = maxOf(state.ackedSeq, r.haveSeq), sent = sent)
            store.save(state)
        }
        val end = transport.exchange(LedgerOut.syncEnd(seq, plan, anomalies))
        if (!end.ok) return mismatchOrFail(end)
        state = state.copy(ackedSeq = end.haveSeq, lastSyncAt = now())
        store.save(state)
        val mode = if (changes.isEmpty()) SyncOutcome.Mode.NOTHING_NEW else SyncOutcome.Mode.DELTA
        return SyncOutcome.Done(mode, changes.size, end.haveSeq, rejected, dropped, end.planAccepted)
    }

    private suspend fun fullSnapshot(
        state0: ReplicaSyncState,
        current: Map<String, Pair<String, JsonObject>>,
        plan: JsonObject?,
        anomalies: List<app.ledgerline.hub.Anomaly>,
        transport: SyncTransport,
    ): SyncOutcome {
        val begin = transport.exchange(LedgerOut.syncBegin(ids(), 0, snapshot = true, enable = state0.needsEnable))
        if (!begin.ok) {
            return if (begin.error == "schema_unsupported") SyncOutcome.SchemaUnsupported(begin.haveSeq) else SyncOutcome.Failed(begin.error ?: "sync_refused")
        }
        var seq = 0L
        val numbered = current.map { (k, v) -> ++seq to Change(k, v) }
        var rejected = 0
        var dropped = 0
        for (batch in batches(numbered)) {
            val r = transport.exchange(LedgerOut.ops(batch.map { (s, c) -> c.op(s) }))
            if (!r.ok) return SyncOutcome.Failed(r.error ?: "ops_refused")
            rejected += r.rejected.size
            dropped += r.forbiddenDropped
        }
        val end = transport.exchange(LedgerOut.syncEnd(seq, plan, anomalies))
        if (!end.ok) return SyncOutcome.Failed(end.error ?: "end_refused")
        // A snapshot only counts once the worker closed it (it sets haveSeq at the end).
        store.save(ReplicaSyncState(ackedSeq = end.haveSeq, sent = current.mapValues { it.value.first }, lastSyncAt = now(), needsEnable = false))
        return SyncOutcome.Done(SyncOutcome.Mode.SNAPSHOT, numbered.size, end.haveSeq, rejected, dropped, end.planAccepted)
    }

    /** After `ledger.forget`: the Mac's copy is gone; the next sync re-enables and starts from a full snapshot. */
    fun markForgotten() = store.save(ReplicaSyncState(needsEnable = true))

    /** The owner changed something that invalidates everything we sent (e.g. a new Mac paired). */
    fun reset() = store.save(ReplicaSyncState())

    private fun mismatchOrFail(r: LedgerIn.SyncState): SyncOutcome {
        // Next sync will see seq_mismatch (or haveSeq 0) and fall back to a snapshot; keep what was committed.
        return SyncOutcome.Failed(r.error ?: "sync_refused")
    }

    private data class Change(val key: String, val value: Pair<String, JsonObject>?) {
        val entity get() = key.substringBefore('/')
        val id get() = key.substringAfter('/')
        fun op(seq: Long): ReplicaOp =
            if (value == null) ReplicaOp(seq, "delete", entity, buildJsonObject { put("id", id) })
            else ReplicaOp(seq, "upsert", entity, value.second)
    }

    /** Splits ops into `ledger.ops` messages under the size and count caps, preserving order. */
    private fun batches(ops: List<Pair<Long, Change>>): List<List<Pair<Long, Change>>> {
        val out = mutableListOf<List<Pair<Long, Change>>>()
        var cur = mutableListOf<Pair<Long, Change>>()
        var bytes = 64
        for (o in ops) {
            val size = o.second.op(o.first).toJson().toString().toByteArray(Charsets.UTF_8).size + 1
            if (cur.isNotEmpty() && (bytes + size > maxBatchBytes || cur.size >= maxBatchOps)) {
                out += cur; cur = mutableListOf(); bytes = 64
            }
            cur += o; bytes += size
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    companion object {
        fun hash(o: JsonObject): String = Hex.encode(Sha256.digest(o.toString().toByteArray(Charsets.UTF_8))).take(32)

        /** "entity/id" -> (hash, json), in snapshot order. */
        fun flatten(entities: Map<String, Map<String, JsonObject>>): Map<String, Pair<String, JsonObject>> {
            val out = LinkedHashMap<String, Pair<String, JsonObject>>()
            for ((entity, rows) in entities) for ((id, o) in rows) out["$entity/$id"] = hash(o) to o
            return out
        }
    }
}
