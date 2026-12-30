package app.ledgerline.android.logic

import app.ledgerline.parse.reader.ReadItem
import app.ledgerline.parse.reader.ReaderRedactor
import app.ledgerline.parse.reader.RedactedText
import app.ledgerline.parse.reader.UnreadText
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.Serializable

@Serializable
data class QueuedRead(val text: UnreadText, val queuedAt: Long, val attempts: Int = 0)

/** Where unread texts wait, encrypted. Throws [SecretUnreadableException] while the Keystore can't open it ([app.ledgerline.android.data.PrefsReadQueueStore]). */
interface ReadQueueStore {
    /** Oldest first. */
    fun ids(): List<String>
    fun load(id: String): QueuedRead?
    fun save(q: QueuedRead)
    fun remove(id: String)
    fun clear()
    /** When texts were given up on, so the owner is told. */
    var givenUpAt: List<Long>
}

class MemoryReadQueueStore : ReadQueueStore {
    private val items = LinkedHashMap<String, QueuedRead>()
    override fun ids() = items.keys.toList()
    override fun load(id: String) = items[id]
    override fun save(q: QueuedRead) { items[q.text.id] = q }
    override fun remove(id: String) { items.remove(id) }
    override fun clear() { items.clear(); givenUpAt = emptyList() }
    override var givenUpAt: List<Long> = emptyList()
}

sealed interface ReadReply {
    data class Items(val items: List<ReadItem>) : ReadReply
    data class Failed(val code: String, val until: Long? = null) : ReadReply
}

/**
 * The phone's side of the payment reader (hub-architecture.md §9.1): keeps texts no template
 * understood in an encrypted queue, sends each to the Mac redacted, and hands the quoted items to
 * [apply]. A text leaves the queue only after it was applied, was given up on after
 * [maxAttempts] real tries, or the owner turned Mac AI off. While the Mac is away, limited or
 * signed out nothing counts as a try.
 */
class CaptureReader(
    private val scope: CoroutineScope,
    private val store: ReadQueueStore,
    private val now: () -> Long,
    /** False when Mac AI is off: nothing is queued or sent. */
    private val enabled: () -> Boolean,
    private val ask: suspend (UnreadText, RedactedText) -> ReadReply,
    private val apply: suspend (UnreadText, RedactedText, List<ReadItem>) -> Unit,
    private val log: (String) -> Unit = {},
    private val max: Int = 300,
    private val maxAgeMs: Long = 30 * DAY,
    private val maxAttempts: Int = 5,
) {
    data class Status(val waiting: Int = 0, val givenUp: Int = 0, /** Why the last try stopped, or null. */ val stopped: String? = null)

    private val _status = MutableStateFlow(Status())
    val status: StateFlow<Status> = _status.asStateFlow()
    private val draining = Mutex()
    private val lock = Any()
    @Volatile private var notBefore = 0L
    private var wake: Job? = null
    /** Texts that arrived while the store couldn't be opened; written with the next one that can. */
    private val unsaved = ArrayList<QueuedRead>()

    /** Queues [u] (written before this returns) and starts sending. The same text is kept once. */
    fun submit(u: UnreadText) {
        if (!enabled()) return
        synchronized(lock) {
            if (unsaved.none { it.text.id == u.id }) unsaved += QueuedRead(u, now())
            saveUnsaved()
        }
        publish(_status.value.stopped)
        kick()
    }

    /** Call with [lock] held. */
    private fun saveUnsaved(): Boolean {
        try {
            while (unsaved.isNotEmpty()) {
                val q = unsaved.first()
                val ids = store.ids()
                if (q.text.id !in ids) {
                    // Full: the oldest makes room, and is counted as not read.
                    ids.take((ids.size - max + 1).coerceAtLeast(0)).forEach(::giveUp)
                    store.save(q)
                }
                unsaved.removeAt(0)
            }
            return true
        } catch (e: SecretUnreadableException) { log("reader: the queue can't be opened now"); return false }
    }

    /** Tries now: the Mac connected, the app opened, the network changed, or the periodic worker ran. */
    fun kick() { scope.launch { drain() } }

    /** Mac AI was turned off: texts waiting for it go too. */
    fun clear() {
        synchronized(lock) { unsaved.clear(); store.clear() }
        publish(null)
    }

    suspend fun drain() {
        if (!enabled() || now() < notBefore) return publish(_status.value.stopped)
        if (!draining.tryLock()) return
        var stopped: String? = null
        try {
            if (!synchronized(lock) { saveUnsaved() }) { stopped = "locked"; return }
            val tried = HashSet<String>()
            while (enabled()) {
                // Newest first: today's payments matter more than an old backlog.
                val q = synchronized(lock) { store.ids().lastOrNull { it !in tried }?.let { id -> store.load(id) ?: run { store.remove(id); null } } }
                if (q == null) { if (store.ids().any { it !in tried }) continue else break }
                val id = q.text.id
                if (now() - q.queuedAt > maxAgeMs) { synchronized(lock) { giveUp(id) }; continue }
                tried += id
                val redacted = ReaderRedactor.redact(q.text.text)
                val reply = try { ask(q.text, redacted) } catch (e: CancellationException) { throw e } catch (e: Exception) { ReadReply.Failed("mac_unreachable") }
                when {
                    !enabled() -> break // turned off while waiting: the answer is dropped with the queue
                    reply is ReadReply.Items -> {
                        try { apply(q.text, redacted, reply.items) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                            stopped = "ledger"; log("reader: could not store a result (${e::class.simpleName})"); break
                        }
                        synchronized(lock) { store.remove(id) }
                    }
                    reply is ReadReply.Failed && reply.code in ABOUT_THIS_TEXT -> synchronized(lock) {
                        val n = q.attempts + 1
                        if (n >= maxAttempts) giveUp(id) else store.save(q.copy(attempts = n))
                    }
                    reply is ReadReply.Failed -> { stopped = reply.code; reply.until?.let(::sleepUntil); break }
                }
                publish(null)
            }
        } catch (e: SecretUnreadableException) {
            stopped = "locked" // everything stays where it is
        } finally {
            draining.unlock()
            publish(stopped)
        }
        if (stopped != null) log("reader: waiting ($stopped), ${_status.value.waiting} queued")
    }

    private fun sleepUntil(until: Long) {
        notBefore = until.coerceAtMost(now() + DAY)
        wake?.cancel()
        wake = scope.launch { delay((notBefore - now()).coerceAtLeast(0) + 1_000); drain() }
    }

    private fun giveUp(id: String) {
        store.remove(id)
        store.givenUpAt = (store.givenUpAt.filter { now() - it < SHOW_GIVEN_UP_MS } + now()).takeLast(100)
    }

    private fun publish(stopped: String?) {
        _status.value = try { synchronized(lock) { Status(store.ids().size, store.givenUpAt.count { now() - it < SHOW_GIVEN_UP_MS }, stopped) } } catch (e: SecretUnreadableException) { _status.value.copy(stopped = "locked") }
    }

    companion object {
        const val DAY = 86_400_000L
        private const val SHOW_GIVEN_UP_MS = 3 * DAY
        /** Failures that say something about the text itself; every other code is about the Mac and keeps it waiting. */
        val ABOUT_THIS_TEXT = setOf("no_answer", "agent_error", "timeout", "bad_request", "bad_message", "internal")

        /** The line for the capture screen, or null when there is nothing to say. */
        fun note(s: Status): String? {
            val waiting = if (s.waiting == 1) "1 message is" else "${s.waiting} messages are"
            return when {
                s.waiting > 0 && s.stopped == "forbidden" -> "$waiting waiting. Pair your Mac again so it may read new payment messages."
                s.waiting > 0 && s.stopped == "auth_needed" -> "$waiting waiting. Sign Claude in on your Mac again."
                s.waiting > 0 && s.stopped == "budget_paused" -> "$waiting waiting. Today's reading limit on your Mac is used up."
                s.waiting > 0 && s.stopped == "usage_limited" -> "$waiting waiting. Claude's usage limit is reached."
                s.waiting > 0 && s.stopped != null -> "$waiting waiting for your Mac to read."
                s.givenUp > 0 -> (if (s.givenUp == 1) "1 message" else "${s.givenUp} messages") + " couldn't be read. Check your bank app for a missing payment."
                else -> null
            }
        }
    }
}
