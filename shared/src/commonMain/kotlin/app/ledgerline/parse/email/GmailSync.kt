package app.ledgerline.parse.email

import kotlinx.serialization.Serializable

/**
 * Bookkeeping for Gmail sync, as pure functions so it is unit tested without Android or network.
 *
 * First run (no historyId): a full search with [GmailQuery] over the last [GmailSyncConfig.bootstrapDays].
 * Later runs: users.history.list from the stored historyId (messageAdded only); each new id is
 * fetched with format=metadata, kept only if its From is on the allowlist, then fetched in full.
 * If Gmail answers 404 for the historyId (too old), the state drops it and the next run does a
 * full search over the days since the last success (+1, capped).
 */
@Serializable
data class GmailSyncState(
    val historyId: String? = null,
    val lastSuccessAt: Long? = null,
    /** Message ids already handed to the parser, newest last, capped at [MAX_RECENT]. */
    val recentIds: List<String> = emptyList(),
    val consecutiveFailures: Int = 0,
    val v: Int = 1,
    /**
     * Ids already listed (so covered by the stored historyId) but not fetched yet because a run hit
     * its fetch cap. They are fetched first next run, so a busy inbox never loses a message.
     */
    val backlog: List<String> = emptyList(),
    /** The senders mail was accepted from so far. When the list changes, mail skipped under the old one is searched again. */
    val senders: List<String>? = null,
) {
    companion object {
        const val MAX_RECENT = 1000
        const val MAX_BACKLOG = 5000
    }
}

/** What one run fetches ([fetch]) and what waits for the next ([rest]). */
data class GmailBatch(val fetch: List<String>, val rest: List<String>)

data class GmailSyncConfig(
    val senders: List<String> = GmailQuery.DEFAULT_SENDERS,
    val bootstrapDays: Int = 30,
)

sealed interface SyncPlan {
    data class Full(val query: String) : SyncPlan
    data class Incremental(val startHistoryId: String) : SyncPlan
    /** Nothing to do: the sender allowlist is empty or invalid. */
    data object Disabled : SyncPlan
}

object GmailSyncPlanner {
    private const val DAY_MS = 86_400_000L

    /** [state], or a fresh start when the sender list isn't the one it was built with. Mail read twice is one sighting. */
    fun forSenders(state: GmailSyncState, config: GmailSyncConfig): GmailSyncState {
        val senders = GmailQuery.sanitise(config.senders)
        return if (state.senders == senders) state else GmailSyncState(senders = senders, consecutiveFailures = state.consecutiveFailures)
    }

    fun plan(state: GmailSyncState, now: Long, config: GmailSyncConfig = GmailSyncConfig()): SyncPlan {
        if (GmailQuery.sanitise(config.senders).isEmpty()) return SyncPlan.Disabled
        state.historyId?.let { return SyncPlan.Incremental(it) }
        val days = state.lastSuccessAt?.let { last -> (((now - last).coerceAtLeast(0) + DAY_MS - 1) / DAY_MS).toInt() + 1 }
            ?.coerceAtMost(config.bootstrapDays) ?: config.bootstrapDays
        return GmailQuery.build(config.senders, days)?.let { SyncPlan.Full(it) } ?: SyncPlan.Disabled
    }

    /** Ids not handed over before, in order, without repeats. */
    fun newIds(state: GmailSyncState, ids: List<String>): List<String> {
        val seen = state.recentIds.toHashSet()
        return ids.filter { seen.add(it) }
    }

    /**
     * Splits the backlog plus the newly [listed] ids (oldest first) into this run's [max] fetches and
     * the rest, skipping ids already handled.
     */
    fun batch(state: GmailSyncState, listed: List<String>, max: Int): GmailBatch {
        require(max > 0)
        val all = newIds(state, state.backlog + listed)
        return GmailBatch(all.take(max), all.drop(max))
    }

    /**
     * After a successful run. [newHistoryId] is the largest historyId Gmail reported.
     * [rest]: listed ids this run did not fetch (kept as the backlog, so advancing the historyId
     * loses nothing). [listComplete] false: the listing itself stopped early (page cap), so the
     * historyId must not move past what was listed; the next run lists again from the old one.
     */
    fun afterSuccess(
        state: GmailSyncState,
        handled: List<String>,
        newHistoryId: String?,
        now: Long,
        rest: List<String> = emptyList(),
        listComplete: Boolean = true,
    ): GmailSyncState {
        val recent = (state.recentIds + handled.filter { it !in state.recentIds }).takeLast(GmailSyncState.MAX_RECENT)
        val done = handled.toHashSet()
        return state.copy(
            historyId = if (listComplete) maxHistoryId(state.historyId, newHistoryId) else state.historyId,
            lastSuccessAt = now,
            recentIds = recent,
            consecutiveFailures = 0,
            backlog = rest.filter { it !in done }.distinct().take(GmailSyncState.MAX_BACKLOG),
        )
    }

    /** Gmail said the stored historyId is too old (HTTP 404): fall back to a full search next run. */
    fun afterHistoryExpired(state: GmailSyncState): GmailSyncState = state.copy(historyId = null)

    fun afterFailure(state: GmailSyncState): GmailSyncState = state.copy(consecutiveFailures = state.consecutiveFailures + 1)

    /** 15, 30, 60, 120, then 240 minutes between attempts while Gmail keeps failing. */
    fun backoffMinutes(state: GmailSyncState): Long = 15L shl state.consecutiveFailures.coerceIn(0, 4)

    /** historyIds are unsigned 64-bit decimals; compare by length, then lexically. */
    fun maxHistoryId(a: String?, b: String?): String? {
        val x = a?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
        val y = b?.takeIf { it.all(Char::isDigit) && it.isNotEmpty() }
        if (x == null) return y
        if (y == null) return x
        val xs = x.trimStart('0'); val ys = y.trimStart('0')
        return when {
            xs.length != ys.length -> if (xs.length > ys.length) x else y
            else -> if (xs >= ys) x else y
        }
    }
}
