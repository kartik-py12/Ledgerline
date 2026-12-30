package app.ledgerline.sync

/**
 * The phone <-> watch contract over the Wearable Data Layer (see docs in wear/CONTRACT.md).
 *
 * State flows phone -> watch as DataItems (DataClient, one item per path, latest wins, survives
 * disconnects). Requests flow watch -> phone as MessageClient messages; the phone answers each
 * with a message on `<request path>/reply` that carries the same request or client id.
 *
 * Every payload is UTF-8 JSON produced by [WatchCodec]; every DTO has a schema field `v`.
 */
object WatchPaths {
    const val PREFIX: String = "/ledgerline"

    // ---- DataItems, phone -> watch ------------------------------------------------------------
    const val TODAY: String = "/ledgerline/today"
    const val RECENT: String = "/ledgerline/recent"
    const val GOALS: String = "/ledgerline/goals"
    const val INSIGHTS: String = "/ledgerline/insights"

    /** All DataItem paths the watch caches. */
    val DATA_PATHS: List<String> = listOf(TODAY, RECENT, GOALS, INSIGHTS)

    // ---- Messages, watch -> phone -------------------------------------------------------------
    const val QUICK_ADD: String = "/ledgerline/quick-add"
    const val CAPTURE_PAUSE: String = "/ledgerline/capture/pause"
    const val CAPTURE_RESUME: String = "/ledgerline/capture/resume"
    const val AFFORD: String = "/ledgerline/afford"
    const val ASK: String = "/ledgerline/ask"
    const val ASK_CANCEL: String = "/ledgerline/ask/cancel"

    /** Watch asks the phone to republish every DataItem (sent when the watch app opens with stale data). */
    const val REFRESH: String = "/ledgerline/refresh"

    // ---- Messages, phone -> watch (replies) ---------------------------------------------------
    const val REPLY_SUFFIX: String = "/reply"
    const val QUICK_ADD_REPLY: String = QUICK_ADD + REPLY_SUFFIX
    const val CAPTURE_REPLY: String = "/ledgerline/capture/reply"
    const val AFFORD_REPLY: String = AFFORD + REPLY_SUFFIX
    const val ASK_REPLY: String = ASK + REPLY_SUFFIX

    /** The reply path for a request path. Both capture requests share [CAPTURE_REPLY]. */
    fun replyPathFor(requestPath: String): String = when (requestPath) {
        CAPTURE_PAUSE, CAPTURE_RESUME -> CAPTURE_REPLY
        else -> requestPath + REPLY_SUFFIX
    }

    // ---- Capabilities (declared in each app's res/values/wear.xml) ---------------------------
    /** The phone app declares this; the watch sends requests to the reachable node that has it. */
    const val CAPABILITY_PHONE: String = "ledgerline_phone"

    /** The watch app declares this; the phone can check a watch is installed before publishing. */
    const val CAPABILITY_WATCH: String = "ledgerline_watch"

    // ---- Limits -------------------------------------------------------------------------------
    /** Wearable DataItem payload limit (100 KB). */
    const val DATA_ITEM_LIMIT_BYTES: Int = 100 * 1024

    /** MessageClient payloads have the same practical ceiling; watch requests are far smaller. */
    const val MESSAGE_LIMIT_BYTES: Int = 100 * 1024

    /** Budget for /ledgerline/insights (hub architecture §8: top 5, <= 8 KB). */
    const val INSIGHTS_BUDGET_BYTES: Int = 8 * 1024
    const val INSIGHTS_MAX_CARDS: Int = 5
    const val RECENT_MAX_ITEMS: Int = 10
    const val GOALS_MAX_WISHES: Int = 5

    // ---- Timing -------------------------------------------------------------------------------
    /**
     * The phone sends the final `/ledgerline/ask/reply` (answer or failed) within this long of
     * receiving an ask: it is the hub client's ask timeout (`LedgerlineHubClient.askTimeoutMs`), after
     * which the phone cancels the ask on the Mac and replies `failed` + `timeout`. Keep the two equal.
     */
    const val ASK_PHONE_DEADLINE_MS: Long = 180_000

    /** Extra the watch allows on top of [ASK_PHONE_DEADLINE_MS]: connecting to the hub and the Bluetooth hops. */
    const val ASK_TRANSIT_GRACE_MS: Long = 20_000
}

/** Schema version written into every DTO's `v`. Bump only for a change old readers can't ignore. */
object WatchSchema {
    const val VERSION: Int = 1
}
