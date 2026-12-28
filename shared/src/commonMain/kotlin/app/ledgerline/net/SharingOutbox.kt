package app.ledgerline.net

import io.ktor.http.HttpMethod
import io.ktor.http.encodeURLPathPart
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** One write waiting for the network. Creates carry their client UUID, so a retry is idempotent on the server. */
@Serializable
data class PendingWrite(
    /** The idempotency key: the client id in the body for creates, a fresh UUID for edits/deletes. */
    val id: String,
    val kind: String,
    val method: String,
    val path: String,
    val body: JsonElement? = null,
    val groupId: String? = null,
    val createdAt: Long,
    val attempts: Int = 0,
    val lastError: String? = null,
)

interface OutboxStore {
    fun load(): List<PendingWrite>
    fun save(items: List<PendingWrite>)
}

class MemoryOutboxStore(var items: List<PendingWrite> = emptyList()) : OutboxStore {
    override fun load() = items
    override fun save(items: List<PendingWrite>) { this.items = items }
}

data class DroppedWrite(val write: PendingWrite, val status: Int, val code: String, val message: String)

data class FlushReport(
    val sent: List<PendingWrite> = emptyList(),
    /** Refused for good (validation, version or idempotency conflict, gone): shown to the user, not retried. */
    val dropped: List<DroppedWrite> = emptyList(),
    val remaining: Int = 0,
    /** Why the flush stopped early (offline, server error, sign-in needed); null when the queue emptied. */
    val stoppedOn: String? = null,
)

/**
 * Offline queue for sharing writes. Writes are kept in order and sent one by one, so a group
 * created offline exists before the expense added to it. A network failure or a 5xx/429 stops the
 * flush and keeps everything for later; a definite refusal (4xx) drops that write and reports it.
 * Retrying a create is safe: the same client id and body returns the same record (201).
 */
class SharingOutbox(
    private val client: SharingClient,
    private val store: OutboxStore,
    private val now: () -> Long,
    private val newId: () -> String,
) {
    private val mutex = Mutex()

    fun pending(): List<PendingWrite> = store.load()

    suspend fun createGroup(req: CreateGroupRequest) = add("group.create", HttpMethod.Post, "/groups", req.id, req, CreateGroupRequest.serializer(), req.id)

    suspend fun addMember(groupId: String, req: AddMemberRequest) =
        add("member.add", HttpMethod.Post, "/groups/${seg(groupId)}/members", req.id, req, AddMemberRequest.serializer(), groupId)

    suspend fun createExpense(groupId: String, req: CreateExpenseRequest): PendingWrite {
        SharingPrivacy.check(req)
        return add("expense.create", HttpMethod.Post, "/groups/${seg(groupId)}/expenses", req.id, req, CreateExpenseRequest.serializer(), groupId)
    }

    suspend fun updateExpense(groupId: String, expenseId: String, req: UpdateExpenseRequest): PendingWrite {
        req.description?.let(SharingPrivacy::checkText)
        return add("expense.update", HttpMethod.Patch, "/groups/${seg(groupId)}/expenses/${seg(expenseId)}", newId(), req, UpdateExpenseRequest.serializer(), groupId)
    }

    suspend fun deleteExpense(groupId: String, expenseId: String, version: Int?) =
        add<Unit>("expense.delete", HttpMethod.Delete, "/groups/${seg(groupId)}/expenses/${seg(expenseId)}" + (version?.let { "?version=$it" } ?: ""), newId(), null, null, groupId)

    suspend fun createSettlement(groupId: String, req: CreateSettlementRequest): PendingWrite {
        req.note?.let(SharingPrivacy::checkText)
        return add("settlement.create", HttpMethod.Post, "/groups/${seg(groupId)}/settlements", req.id, req, CreateSettlementRequest.serializer(), groupId)
    }

    suspend fun addComment(groupId: String, expenseId: String, req: CreateCommentRequest): PendingWrite {
        SharingPrivacy.checkText(req.body)
        return add("comment.create", HttpMethod.Post, "/groups/${seg(groupId)}/expenses/${seg(expenseId)}/comments", req.id, req, CreateCommentRequest.serializer(), groupId)
    }

    private suspend fun <B> add(kind: String, method: HttpMethod, path: String, id: String, body: B?, ser: KSerializer<B>?, groupId: String?): PendingWrite =
        mutex.withLock {
            val w = PendingWrite(
                id = id, kind = kind, method = method.value, path = path,
                body = if (body != null && ser != null) SharingClient.SharingJson.encodeToJsonElement(ser, body) else null,
                groupId = groupId, createdAt = now(),
            )
            val cur = store.load()
            // The same create queued twice (double tap) stays one write.
            if (cur.none { it.id == w.id && it.path == w.path }) store.save(cur + w)
            w
        }

    /** Sends what it can, in order. Call when the network comes back, after a write, and periodically. */
    suspend fun flush(): FlushReport = mutex.withLock {
        val sent = mutableListOf<PendingWrite>()
        val dropped = mutableListOf<DroppedWrite>()
        var queue = store.load()
        var stopped: String? = null
        while (queue.isNotEmpty()) {
            val w = queue.first()
            val outcome: String? = try {
                val r = client.raw(HttpMethod.parse(w.method), w.path, w.body)
                when {
                    r.status.isSuccess() -> { sent += w; null }
                    r.status.value == 401 -> "sign_in"
                    else -> {
                        val e = SharingClient.apiError(r)
                        if (e.retryable) "server_${e.status}" else { dropped += DroppedWrite(w, e.status, e.code, e.message); null }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SignInRequiredException) {
                "sign_in"
            } catch (e: Exception) {
                "offline"
            }
            if (outcome != null) {
                stopped = outcome
                queue = listOf(w.copy(attempts = w.attempts + 1, lastError = outcome)) + queue.drop(1)
                store.save(queue)
                break
            }
            queue = queue.drop(1)
            store.save(queue)
        }
        FlushReport(sent, dropped, queue.size, stopped)
    }

    private fun seg(s: String) = s.encodeURLPathPart()
}
