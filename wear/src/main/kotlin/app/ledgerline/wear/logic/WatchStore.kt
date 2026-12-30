package app.ledgerline.wear.logic

import app.ledgerline.sync.AffordReply
import app.ledgerline.sync.AffordRequest
import app.ledgerline.sync.AskCancel
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskRequest
import app.ledgerline.sync.CapturePauseRequest
import app.ledgerline.sync.CaptureReply
import app.ledgerline.sync.CaptureResumeRequest
import app.ledgerline.sync.GoalsDto
import app.ledgerline.sync.InsightsDto
import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlin.random.Random

/** Persistent bytes by key (Android: AtomicFile under filesDir). */
interface BytesStore {
    fun read(key: String): ByteArray?
    fun write(key: String, bytes: ByteArray)
}

/** The phone over the Data Layer (Android: CapabilityClient + MessageClient). */
interface PhoneLink {
    /** True when a phone node accepted the message (not that the phone processed it). */
    suspend fun send(path: String, bytes: ByteArray): Boolean
    suspend fun reachable(): Boolean
}

/** Asks the system to redraw the tile and complications. */
fun interface GlanceRefresher {
    fun refresh()
}

@Serializable
data class WatchSettings(
    val speakAnswers: Boolean = true,
    val haptics: Boolean = true,
)

/**
 * The watch app's single source of truth. The Data Layer listener feeds it DataItems and reply
 * messages; screens read its flows and call its actions. Everything the phone sent is cached in
 * [BytesStore] as the raw JSON, so the watch opens instantly offline and shows "as of".
 */
class WatchStore(
    private val store: BytesStore,
    private val link: PhoneLink,
    private val glance: GlanceRefresher,
    private val scope: CoroutineScope,
    private val clock: () -> Long,
    private val random: Random = Random.Default,
) {
    private val _today = MutableStateFlow(load(WatchPaths.TODAY, TodayDto.serializer()))
    private val _recent = MutableStateFlow(load(WatchPaths.RECENT, RecentDto.serializer()))
    private val _goals = MutableStateFlow(load(WatchPaths.GOALS, GoalsDto.serializer()))
    private val _insights = MutableStateFlow(load(WatchPaths.INSIGHTS, InsightsDto.serializer()))
    private val _queue = MutableStateFlow(load(KEY_QUEUE, QuickAddQueue.serializer()) ?: QuickAddQueue())
    private val _settings = MutableStateFlow(load(KEY_SETTINGS, WatchSettings.serializer()) ?: WatchSettings())
    private val _reachable = MutableStateFlow(false)
    private val _lastContact = MutableStateFlow(0L)

    val today: StateFlow<TodayDto?> = _today.asStateFlow()
    val recent: StateFlow<RecentDto?> = _recent.asStateFlow()
    val goals: StateFlow<GoalsDto?> = _goals.asStateFlow()
    val insights: StateFlow<InsightsDto?> = _insights.asStateFlow()
    val queue: StateFlow<QuickAddQueue> = _queue.asStateFlow()
    val settings: StateFlow<WatchSettings> = _settings.asStateFlow()
    val phoneReachable: StateFlow<Boolean> = _reachable.asStateFlow()
    val lastPhoneContactAt: StateFlow<Long> = _lastContact.asStateFlow()

    private val _askReplies = MutableSharedFlow<AskReply>(extraBufferCapacity = 32)
    private val _affordReplies = MutableSharedFlow<AffordReply>(extraBufferCapacity = 8)
    private val _captureReplies = MutableSharedFlow<CaptureReply>(extraBufferCapacity = 8)
    val askReplies: SharedFlow<AskReply> = _askReplies.asSharedFlow()
    val affordReplies: SharedFlow<AffordReply> = _affordReplies.asSharedFlow()
    val captureReplies: SharedFlow<CaptureReply> = _captureReplies.asSharedFlow()

    private val flushLock = Mutex()

    private fun <T> load(key: String, ser: KSerializer<T>): T? = WatchCodec.decodeOrNull(ser, runCatching { store.read(key) }.getOrNull())

    private fun persistQueue(q: QuickAddQueue) = store.write(KEY_QUEUE, WatchCodec.encode(QuickAddQueue.serializer(), q))

    private fun contact() {
        _reachable.value = true
        _lastContact.value = clock()
    }

    // ---- inbound -----------------------------------------------------------------------------

    /** A DataItem changed (or was read at start-up). Unknown paths and unreadable payloads are ignored. */
    fun onDataItem(path: String, bytes: ByteArray) {
        when (path) {
            WatchPaths.TODAY -> WatchCodec.decodeOrNull(TodayDto.serializer(), bytes)?.let { dto ->
                // Never let an older snapshot (redelivered item) replace a newer one.
                if ((_today.value?.asOf ?: 0) > dto.asOf) return
                store.write(path, bytes)
                _today.value = dto
                updateQueue { it.onToday(dto.asOf).expire(clock()) }
                glance.refresh()
            }
            WatchPaths.RECENT -> WatchCodec.decodeOrNull(RecentDto.serializer(), bytes)?.let { if ((_recent.value?.asOf ?: 0) <= it.asOf) { store.write(path, bytes); _recent.value = it } }
            WatchPaths.GOALS -> WatchCodec.decodeOrNull(GoalsDto.serializer(), bytes)?.let { if ((_goals.value?.asOf ?: 0) <= it.asOf) { store.write(path, bytes); _goals.value = it } }
            WatchPaths.INSIGHTS -> WatchCodec.decodeOrNull(InsightsDto.serializer(), bytes)?.let { if ((_insights.value?.asOf ?: 0) <= it.asOf) { store.write(path, bytes); _insights.value = it } }
            else -> return
        }
        contact()
    }

    /** A reply message from the phone. */
    fun onMessage(path: String, bytes: ByteArray) {
        when (path) {
            WatchPaths.QUICK_ADD_REPLY -> WatchCodec.decodeOrNull(QuickAddReply.serializer(), bytes)?.let { r ->
                updateQueue { it.onReply(r, clock()) }
                glance.refresh()
            }
            WatchPaths.ASK_REPLY -> WatchCodec.decodeOrNull(AskReply.serializer(), bytes)?.let { _askReplies.tryEmit(it) }
            WatchPaths.AFFORD_REPLY -> WatchCodec.decodeOrNull(AffordReply.serializer(), bytes)?.let { _affordReplies.tryEmit(it) }
            WatchPaths.CAPTURE_REPLY -> WatchCodec.decodeOrNull(CaptureReply.serializer(), bytes)?.let { r ->
                _today.update { t -> t?.copy(captureState = r.captureState) }
                _captureReplies.tryEmit(r)
                glance.refresh()
            }
            else -> return
        }
        contact()
    }

    /** The phone's capability came or went; flush when it comes back. */
    fun onPhoneReachability(reachable: Boolean) {
        _reachable.value = reachable
        if (reachable) scope.launch { flush() }
    }

    // ---- quick add ---------------------------------------------------------------------------

    private inline fun updateQueue(f: (QuickAddQueue) -> QuickAddQueue) {
        var next: QuickAddQueue
        while (true) {
            val cur = _queue.value
            next = f(cur)
            if (_queue.compareAndSet(cur, next)) break
        }
        persistQueue(next)
    }

    /** Queues a quick add; it is sent after the undo window. The ring drains right away. */
    fun addQuickAdd(request: QuickAddRequest) {
        val now = clock()
        updateQueue { it.enqueue(request, now) }
        glance.refresh()
        scope.launch {
            delay(QuickAddQueue.UNDO_WINDOW_MS + 50)
            flush()
        }
    }

    fun newClientId(): String = QuickAddModel.newClientId(clock(), random)

    /** True when undone in time (nothing reached the phone). */
    fun undo(clientId: String): Boolean {
        var ok = false
        updateQueue { q -> q.undo(clientId)?.also { ok = true } ?: q }
        if (ok) glance.refresh()
        return ok
    }

    fun dismissRejected(clientId: String) = updateQueue { it.dismiss(clientId) }

    /** Sends every due item once. Safe to call from anywhere, any time. */
    suspend fun flush(): Int = flushLock.withLock {
        val now = clock()
        updateQueue { it.release(now) }
        val due = _queue.value.due(now)
        var delivered = 0
        for (p in due) {
            val ok = runCatching { link.send(WatchPaths.QUICK_ADD, WatchCodec.encodeMessage(WatchPaths.QUICK_ADD, QuickAddRequest.serializer(), p.request)) }.getOrDefault(false)
            updateQueue { it.attempted(p.clientId, clock(), ok) }
            if (ok) delivered++ else { _reachable.value = false; break }
        }
        if (delivered > 0) _reachable.value = true
        delivered
    }

    /** Re-sends overdue items while anything waits; the app calls this on a timer while it is open. */
    suspend fun flushIfDue() { if (_queue.value.due(clock()).isNotEmpty()) flush() }

    // ---- requests ----------------------------------------------------------------------------

    fun newRequestId(prefix: String): String = prefix + clock().toString(36) + random.nextInt(0, 1 shl 30).toString(36)

    private suspend fun <T> request(path: String, ser: KSerializer<T>, value: T): Boolean {
        val ok = runCatching { link.send(path, WatchCodec.encodeMessage(path, ser, value)) }.getOrDefault(false)
        _reachable.value = ok
        return ok
    }

    suspend fun pauseCapture(minutes: Int?, requestId: String = newRequestId("c")): Boolean =
        request(WatchPaths.CAPTURE_PAUSE, CapturePauseRequest.serializer(),
            CapturePauseRequest(requestId = requestId, minutes = minutes ?: 0, untilResumed = minutes == null))

    suspend fun resumeCapture(requestId: String = newRequestId("c")): Boolean =
        request(WatchPaths.CAPTURE_RESUME, CaptureResumeRequest.serializer(), CaptureResumeRequest(requestId = requestId))

    suspend fun afford(requestId: String, item: String, price: Long, wishId: String?): Boolean =
        request(WatchPaths.AFFORD, AffordRequest.serializer(), AffordRequest(requestId = requestId, item = item, price = price, wishId = wishId))

    suspend fun ask(requestId: String, text: String, lang: String = "en-IN", queueIfAway: Boolean = false): Boolean =
        request(WatchPaths.ASK, AskRequest.serializer(),
            AskRequest(requestId = requestId, text = text.take(500), lang = lang, createdAt = clock(), queueIfAway = queueIfAway))

    suspend fun cancelAsk(requestId: String): Boolean = request(WatchPaths.ASK_CANCEL, AskCancel.serializer(), AskCancel(requestId = requestId))

    /** Asks the phone to republish when what we hold is older than [maxAgeMs] (or missing). */
    suspend fun refreshIfStale(maxAgeMs: Long = 5 * 60_000L): Boolean {
        val asOf = _today.value?.asOf ?: 0
        if (clock() - asOf < maxAgeMs) return false
        return runCatching { link.send(WatchPaths.REFRESH, ByteArray(0)) }.getOrDefault(false).also { _reachable.value = it }
    }

    suspend fun checkReachable(): Boolean = runCatching { link.reachable() }.getOrDefault(false).also { _reachable.value = it }

    // ---- settings ----------------------------------------------------------------------------

    fun updateSettings(f: (WatchSettings) -> WatchSettings) {
        val next = f(_settings.value)
        _settings.value = next
        store.write(KEY_SETTINGS, WatchCodec.encode(WatchSettings.serializer(), next))
    }

    companion object {
        const val KEY_QUEUE = "watch/queue"
        const val KEY_SETTINGS = "watch/settings"
    }
}
