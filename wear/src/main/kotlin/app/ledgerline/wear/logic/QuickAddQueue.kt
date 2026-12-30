package app.ledgerline.wear.logic

import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.QuickAddStatus
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchDirection
import kotlinx.serialization.Serializable

/**
 * The watch's offline queue of quick adds (design.md §4.3, hub-architecture.md §7 "Offline quick add").
 *
 * Life of an item: HELD for the 5 s undo window -> QUEUED -> SENT (the Data Layer accepted the
 * message) -> CONFIRMED (the phone replied saved/duplicate) -> pruned once a TodayDto lists its client
 * id in [TodayDto.reflectedQuickAdds] (until then its amount still drains the ring, so the ring never
 * jumps back). Only the phone's ledger decides what /today counts, so no watch time is ever compared
 * with a phone time; a SENT item whose reply was lost is pruned the same way and never re-sent.
 * A SENT item with no reply is sent again after a backoff; the phone dedupes by clientId.
 * REJECTED items stay until the owner sees and dismisses them.
 *
 * Immutable: every operation returns a new queue. Serializable so it survives a reboot.
 */
@Serializable
data class QuickAddQueue(val items: List<PendingAdd> = emptyList()) {

    @Serializable
    enum class Stage { HELD, QUEUED, SENT, CONFIRMED, REJECTED }

    @Serializable
    data class PendingAdd(
        val request: QuickAddRequest,
        val stage: Stage = Stage.HELD,
        val attempts: Int = 0,
        val lastAttemptAt: Long = 0,
        val holdUntil: Long = 0,
        val confirmedAt: Long = 0,
        val txnId: String? = null,
        val message: String? = null,
    ) {
        val clientId: String get() = request.clientId
    }

    /** Adds a new quick add, held for [undoWindowMs] so Undo never reaches the phone. */
    fun enqueue(request: QuickAddRequest, now: Long, undoWindowMs: Long = UNDO_WINDOW_MS): QuickAddQueue {
        if (items.any { it.clientId == request.clientId }) return this
        val trimmed = if (items.size >= MAX_ITEMS) dropOldestSettled() else this
        return trimmed.copy(items = trimmed.items + PendingAdd(request, Stage.HELD, holdUntil = now + undoWindowMs))
    }

    /** Undo: only possible while the item is still held on the watch. Returns null if too late. */
    fun undo(clientId: String): QuickAddQueue? {
        val item = items.firstOrNull { it.clientId == clientId } ?: return null
        if (item.stage != Stage.HELD) return null
        return copy(items = items - item)
    }

    /** Moves held items whose undo window passed into the send queue. */
    fun release(now: Long): QuickAddQueue = map { if (it.stage == Stage.HELD && now >= it.holdUntil) it.copy(stage = Stage.QUEUED) else it }

    /** Items to send now: queued ones, and sent ones whose reply is overdue (with backoff). */
    fun due(now: Long): List<PendingAdd> = release(now).items.filter { p ->
        when (p.stage) {
            Stage.QUEUED -> p.attempts == 0 || now - p.lastAttemptAt >= backoff(p.attempts)
            Stage.SENT -> now - p.lastAttemptAt >= backoff(p.attempts)
            else -> false
        }
    }

    /**
     * Records a send attempt. [delivered] = the Data Layer accepted the message (a phone node was
     * reachable); false = no phone, the item stays QUEUED and backs off.
     */
    fun attempted(clientId: String, now: Long, delivered: Boolean): QuickAddQueue = map {
        if (it.clientId != clientId || it.stage == Stage.CONFIRMED || it.stage == Stage.REJECTED) it
        else it.copy(stage = if (delivered) Stage.SENT else Stage.QUEUED, attempts = it.attempts + 1, lastAttemptAt = now)
    }

    /** Applies the phone's reply. Unknown client ids and unknown statuses change nothing. */
    fun onReply(reply: QuickAddReply, now: Long): QuickAddQueue = map {
        if (it.clientId != reply.clientId) it
        else when (reply.status) {
            QuickAddStatus.SAVED, QuickAddStatus.DUPLICATE -> it.copy(stage = Stage.CONFIRMED, confirmedAt = now, txnId = reply.txnId ?: it.txnId)
            QuickAddStatus.REJECTED -> it.copy(stage = Stage.REJECTED, message = reply.message ?: "The phone couldn't save this")
            QuickAddStatus.UNKNOWN -> it
        }
    }

    /**
     * Drops every item [today] already counts: those whose client id it lists (any stage but REJECTED,
     * which waits for the owner). An older phone sends no list; then, as before, a TodayDto computed at
     * or after an item's confirmation is taken to include it (watch time against phone time: only a
     * fallback, and the confirmed TTL bounds the error).
     */
    fun onToday(today: TodayDto): QuickAddQueue {
        val reflected = today.reflectedQuickAdds
        return if (reflected != null) {
            val ids = reflected.toSet()
            copy(items = items.filterNot { it.stage != Stage.REJECTED && it.clientId in ids })
        } else {
            copy(items = items.filterNot { it.stage == Stage.CONFIRMED && it.confirmedAt <= today.asOf })
        }
    }

    /** Confirmed items older than this are dropped even without a newer TodayDto. */
    fun expire(now: Long, confirmedTtlMs: Long = CONFIRMED_TTL_MS): QuickAddQueue =
        copy(items = items.filterNot { it.stage == Stage.CONFIRMED && now - it.confirmedAt > confirmedTtlMs })

    fun dismiss(clientId: String): QuickAddQueue = copy(items = items.filterNot { it.clientId == clientId && it.stage == Stage.REJECTED })

    /** Debits the phone hasn't reflected yet (everything except rejected), for the optimistic ring. */
    val pendingSpentPaise: Long get() = items.filter { it.stage != Stage.REJECTED && it.request.direction == WatchDirection.DEBIT }.sumOf { it.request.amount }

    /** Items still waiting for the phone (not confirmed, not rejected). */
    val waiting: List<PendingAdd> get() = items.filter { it.stage == Stage.HELD || it.stage == Stage.QUEUED || it.stage == Stage.SENT }
    val rejected: List<PendingAdd> get() = items.filter { it.stage == Stage.REJECTED }
    val unreflected: List<PendingAdd> get() = items.filter { it.stage != Stage.REJECTED }

    private fun map(f: (PendingAdd) -> PendingAdd) = copy(items = items.map(f))

    private fun dropOldestSettled(): QuickAddQueue {
        val victim = items.firstOrNull { it.stage == Stage.CONFIRMED || it.stage == Stage.REJECTED } ?: items.first()
        return copy(items = items - victim)
    }

    companion object {
        const val UNDO_WINDOW_MS: Long = 5_000
        const val CONFIRMED_TTL_MS: Long = 6 * 60 * 60 * 1000L
        const val MAX_ITEMS: Int = 50
        private const val BASE_BACKOFF_MS: Long = 5_000
        private const val MAX_BACKOFF_MS: Long = 5 * 60 * 1000L

        /** 5 s, 10 s, 20 s ... capped at 5 min. */
        fun backoff(attempts: Int): Long {
            if (attempts <= 0) return 0
            val shift = minOf(attempts - 1, 16)
            return minOf(MAX_BACKOFF_MS, BASE_BACKOFF_MS shl shift)
        }
    }
}
