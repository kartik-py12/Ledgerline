package app.ledgerline.android.logic

import app.ledgerline.core.Evidence
import app.ledgerline.core.IngestResult
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.parse.ParsedEvidence
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * A stored secret that can't be unwrapped right now (Keystore busy, locked, or the key was
 * invalidated). It is never replaced: the wrapped blob stays, so a later try can still open it.
 */
class SecretUnreadableException(val key: String, cause: Throwable) :
    IllegalStateException("Ledgerline can't unlock its stored key ($key)", cause)

/**
 * The only writer of the ledger. Capture services hand Evidence over from binder and main threads;
 * every write (evidence, edits, quick-adds, goal contributions) runs here, one at a time, on one
 * dedicated thread, so the SQLDelight store never sees concurrent writers and the in-memory
 * [app.ledgerline.core.Ledger] is never touched from two threads.
 *
 * [submit] never blocks and never drops (unbounded queue, also before the book has opened): it is what the capture layer's
 * EvidenceSink calls. After each drained burst [version] goes up once, which is what the watch
 * sender and the hub sync listen to.
 */
class LedgerWriter(
    /** Opened on the writer thread: rebuilding the ledger from evidence must not run on the main thread. */
    private val openBook: () -> LedgerBook,
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    private val onError: (String, Throwable) -> Unit = { _, _ -> },
) {
    private sealed interface Job
    private class Ingest(val evidence: Evidence) : Job
    /** Try opening the book again after a failure (the activity sends it on resume). */
    private data object Reopen : Job
    /** [writes] false for reads: a read must not bump [version], or everyone who re-reads on a bump would loop. */
    private class Run<T>(val block: (LedgerBook) -> T, val done: CompletableDeferred<T>, val writes: Boolean) : Job {
        fun exec(b: LedgerBook) = try { done.complete(block(b)) } catch (e: Throwable) { done.completeExceptionally(e) }
        fun fail(e: Throwable) = done.completeExceptionally(e)
    }

    /** Whether the book is open. [Failed] is shown to the owner; nothing was deleted, and [retryOpen] tries again. */
    sealed interface State {
        data object Opening : State
        data object Ready : State
        /** [cause] is never shown or logged with personal data; [keyUnreadable]: the stored key wouldn't unwrap. */
        data class Failed(val cause: Throwable, val keyUnreadable: Boolean) : State
    }

    /** Thrown to reads and writes while the book can't be opened, so callers fail fast instead of waiting forever. */
    class LedgerUnavailableException(cause: Throwable?) : IllegalStateException("The ledger can't be opened right now", cause)

    private val inbox = Channel<Job>(Channel.UNLIMITED)
    private val _version = MutableStateFlow(0L)
    /** Goes up after every burst of writes that changed something. */
    val version: StateFlow<Long> = _version.asStateFlow()

    private val _ingested = MutableStateFlow(IngestStats())
    val stats: StateFlow<IngestStats> = _ingested.asStateFlow()

    data class IngestStats(val received: Long = 0, val created: Long = 0, val attached: Long = 0, val duplicates: Long = 0, val failed: Long = 0)

    private val _state = MutableStateFlow<State>(State.Opening)
    val state: StateFlow<State> = _state.asStateFlow()

    private lateinit var book: LedgerBook
    /** Evidence handed over while the book couldn't open; ingested once it does (never dropped). */
    private val parked = ArrayList<Ingest>()

    init {
        scope.launch(dispatcher) {
            var open = tryOpen()
            for (first in inbox) {
                if (!open) {
                    // Review finding 4: no rethrow (that killed the process and crash-looped on every start).
                    // Reads and writes fail at once; evidence waits for a successful reopen.
                    when (first) {
                        is Run<*> -> first.fail(LedgerUnavailableException((_state.value as? State.Failed)?.cause))
                        is Ingest -> parked += first
                        Reopen -> {
                            open = tryOpen()
                            if (open && parked.isNotEmpty()) {
                                var changed = false
                                parked.forEach { changed = handle(it) || changed }
                                parked.clear()
                                if (changed) _version.value = _version.value + 1
                            }
                        }
                    }
                    continue
                }
                var changed = handle(first)
                // Drain whatever queued up meanwhile, then announce once.
                while (true) {
                    val next = inbox.tryReceive().getOrNull() ?: break
                    changed = handle(next) || changed
                }
                if (changed) _version.value = _version.value + 1
            }
        }
    }

    /** Capture entry point (EvidenceSink). Thread-safe, non-blocking. */
    fun submit(parsed: ParsedEvidence): Boolean = submit(parsed.evidence)

    fun submit(evidence: Evidence): Boolean = inbox.trySend(Ingest(evidence)).isSuccess

    /** Runs [block] on the writer thread and returns its result; the block may write, and [version] goes up after it. */
    suspend fun <T> write(block: (LedgerBook) -> T): T = run(block, writes = true)

    /** Reads on the writer thread too, so a read never sees a half-applied write. Does not bump [version]. */
    suspend fun <T> read(block: (LedgerBook) -> T): T = run(block, writes = false)

    private suspend fun <T> run(block: (LedgerBook) -> T, writes: Boolean): T {
        val d = CompletableDeferred<T>()
        inbox.send(Run(block, d, writes))
        return d.await()
    }

    /**
     * Queues a write now, on the caller's thread, and returns its result to await. Writes queued this
     * way run in the order they were called; launching a coroutine that then calls [write] does not
     * guarantee that (two quick taps could apply in either order).
     */
    fun <T> enqueueWrite(block: (LedgerBook) -> T): kotlinx.coroutines.Deferred<T> {
        val d = CompletableDeferred<T>()
        if (!inbox.trySend(Run(block, d, writes = true)).isSuccess) d.completeExceptionally(LedgerUnavailableException(null))
        return d
    }

    fun close() { inbox.close() }

    /** Tries to open the book again if it failed (e.g. the Keystore was locked); a no-op once open. */
    fun retryOpen() { inbox.trySend(Reopen) }

    private fun tryOpen(): Boolean = try {
        _state.value = State.Opening
        book = openBook()
        _state.value = State.Ready
        true
    } catch (e: Throwable) {
        onError("could not open the ledger", e)
        _state.value = State.Failed(e, keyUnreadable = generateSequence(e) { it.cause }.any { it is SecretUnreadableException })
        false
    }

    private fun handle(job: Job): Boolean = when (job) {
        is Ingest -> try {
            val r = book.ingest(job.evidence)
            _ingested.value = _ingested.value.let {
                when (r) {
                    is IngestResult.Duplicate -> it.copy(received = it.received + 1, duplicates = it.duplicates + 1)
                    is IngestResult.Created -> it.copy(received = it.received + 1, created = it.created + 1)
                    else -> it.copy(received = it.received + 1, attached = it.attached + 1)
                }
            }
            r !is IngestResult.Duplicate
        } catch (e: Throwable) {
            _ingested.value = _ingested.value.let { it.copy(received = it.received + 1, failed = it.failed + 1) }
            // Never log the evidence itself (it is personal data); the parser version is enough to debug.
            onError("ingest failed (${job.evidence.parserVersion})", e)
            false
        }
        is Run<*> -> { job.exec(book); job.writes }
        Reopen -> false
    }
}
