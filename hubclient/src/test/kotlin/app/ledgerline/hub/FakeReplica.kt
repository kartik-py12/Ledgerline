package app.ledgerline.hub

import app.ledgerline.hub.replica.Minimiser
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import kotlinx.serialization.json.put

/**
 * The worker's replica bookkeeping (hub-worker src/replica/replica.ts begin/apply/end), ported to
 * Kotlin for tests: same seq rules, same snapshot behaviour, same forbidden-key counting.
 */
class FakeReplica {
    var haveSeq = 0L
    private var sessionFrom: Long? = null
    private var snapshot = false
    val rows = LinkedHashMap<String, JsonObject>()
    var plan: JsonObject? = null
    var begins = 0
    var snapshots = 0
    var opsMessages = 0
    var forbiddenSeen = 0
    /** Simulates a dropped connection: the batch with this many messages applied answers nothing further. */
    var lose = false

    private val entities = setOf("transaction", "goal", "wish", "account", "pocket", "split_balance", "month_agg")

    fun handle(m: JsonObject): JsonObject = when (m["t"]!!.jsonPrimitive.content) {
        "ledger.sync.begin" -> begin(m)
        "ledger.ops" -> apply(m)
        "ledger.sync.end" -> end(m)
        else -> error("not a sync message")
    }

    private fun state(ok: Boolean, extra: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {}) = buildJsonObject {
        put("t", "ledger.sync.state"); put("ok", ok); put("haveSeq", haveSeq); extra()
    }

    private fun begin(m: JsonObject): JsonObject {
        begins++
        val schema = m["schema"]!!.jsonPrimitive.long
        if (schema != 1L) return state(false) { put("error", "schema_unsupported") }
        val snap = (m["snapshot"] as? JsonPrimitive)?.content == "true"
        val id = m["id"]?.jsonPrimitive?.content
        if (snap) {
            snapshots++
            rows.clear(); haveSeq = 0; sessionFrom = 0; snapshot = true
            return state(true) { put("id", id) }
        }
        val from = m["fromSeq"]!!.jsonPrimitive.long
        if (from != haveSeq) return state(false) { put("id", id); put("error", "seq_mismatch") }
        sessionFrom = from; snapshot = false
        return state(true) { put("id", id) }
    }

    private fun apply(m: JsonObject): JsonObject {
        opsMessages++
        if (sessionFrom == null) return state(false) { put("error", "no_session") }
        var last = if (snapshot) 0 else haveSeq
        var applied = 0
        for (o in m["ops"]!!.jsonArray.map { it.jsonObject }) {
            val seq = o["seq"]!!.jsonPrimitive.long
            if (!snapshot && seq <= last) continue
            last = seq
            val entity = o["entity"]!!.jsonPrimitive.content
            if (entity !in entities) continue
            val data = o["data"]!!.jsonObject
            val id = data["id"]!!.jsonPrimitive.content
            if (o["op"]!!.jsonPrimitive.content == "delete") rows.remove("$entity/$id")
            else {
                forbiddenSeen += data.keys.count { it in Minimiser.FORBIDDEN_KEYS }
                rows["$entity/$id"] = data
            }
            applied++
        }
        if (!snapshot) haveSeq = maxOf(haveSeq, last)
        return state(true) { put("applied", applied) }
    }

    private fun end(m: JsonObject): JsonObject {
        if (sessionFrom == null) return state(false) { put("error", "no_session") }
        plan = m["plan"] as? JsonObject
        val seq = m["seq"]!!.jsonPrimitive.long
        haveSeq = if (snapshot) seq else maxOf(haveSeq, seq)
        sessionFrom = null; snapshot = false
        return state(true) { put("done", true); put("planAccepted", plan != null) }
    }

    /** The Mac lost its copy (e.g. wiped): haveSeq back to 0. */
    fun wipe() { rows.clear(); haveSeq = 0; plan = null; sessionFrom = null }
}
