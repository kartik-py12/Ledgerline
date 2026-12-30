package app.ledgerline.capture.gmail

import app.ledgerline.capture.core.CaptureStore
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.GmailSwitch
import app.ledgerline.capture.core.GmailTokenProvider
import app.ledgerline.capture.core.UnreadTextSink
import app.ledgerline.capture.core.UnreadTexts
import app.ledgerline.core.Source
import app.ledgerline.parse.email.EmailParser
import app.ledgerline.parse.email.GmailPayload
import app.ledgerline.parse.email.GmailQuery
import app.ledgerline.parse.email.GmailSyncConfig
import app.ledgerline.parse.email.GmailSyncPlanner
import app.ledgerline.parse.email.SyncPlan
import app.ledgerline.parse.reader.UnreadText
import app.ledgerline.parse.text.TextResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException

/** How a sync run ended; the worker maps it to a WorkManager Result. */
sealed interface SyncOutcome {
    /** [remaining]: ids listed but left in the backlog for the next run (over the per-run fetch cap). */
    data class Done(val fetched: Int, val evidence: Int, val remaining: Int = 0) : SyncOutcome
    /** Not signed in, Gmail turned off, empty allowlist, or still in failure backoff. */
    data class Skipped(val why: String) : SyncOutcome
    /** Network or server trouble: try again later. */
    data class Retry(val why: String) : SyncOutcome
    /** The token was refused twice: the owner must sign in again. */
    data object AuthNeeded : SyncOutcome
}

/**
 * One Gmail sync pass: plan (full search or history), list new ids, fetch, parse, hand Evidence
 * to the sink, save the bookkeeping. Pure Kotlin over [GmailApi], so it is tested with a fake.
 *
 * Gmail is not stopped by the capture pause, on purpose (review item 22): the pause is "don't read
 * my screen or notifications for a while"; Gmail reads only bank alert mail from the allowlisted
 * senders the owner connected, through its own switch ([GmailSwitch]).
 *
 * Nothing listed is dropped (review finding 14): ids over [maxFetchPerRun] go to the sync state's backlog ([GmailSyncPlanner.batch])
 * and are fetched first next run, and a history list longer than [maxPages] keeps the ids it read
 * and also searches the days since the last good run, because the historyId can't be advanced
 * past pages that were never read.
 */
class GmailSyncRunner(
    private val api: GmailApi,
    private val tokens: GmailTokenProvider,
    private val store: CaptureStore,
    private val sink: EvidenceSink,
    private val parser: EmailParser = EmailParser(),
    private val config: () -> GmailSyncConfig = { GmailSyncConfig() },
    private val maxFetchPerRun: Int = 200,
    private val maxPages: Int = 10,
    /** Mail from an allowed sender that no template understood. */
    private val unread: UnreadTextSink = UnreadTextSink.NONE,
) {
    /** One run at a time: the periodic one and one started by a new mail would undo each other's bookkeeping. */
    suspend fun run(now: Long): SyncOutcome = oneAtATime.withLock { sync(now) }

    private suspend fun sync(now: Long): SyncOutcome {
        if (!store.state().gmailEnabled) return SyncOutcome.Skipped("gmail off")
        val state0 = store.gmailSync()
        val last = store.gmailLastAttemptAt()
        if (state0.consecutiveFailures > 0 && last != null && now - last < GmailSyncPlanner.backoffMinutes(state0) * 60_000L) {
            return SyncOutcome.Skipped("backoff")
        }
        val cfg = config()
        store.setGmailLastAttemptAt(now)
        var token = tokens.accessToken() ?: return SyncOutcome.Skipped("not signed in")
        var authRetried = false

        suspend fun call(f: suspend (String) -> GmailResponse): GmailResponse {
            var r = f(token)
            if (r.code == 401 && !authRetried) {
                authRetried = true
                tokens.invalidate(token)
                token = tokens.accessToken() ?: return r
                r = f(token)
            }
            return r
        }

        return try {
            var state = GmailSyncPlanner.forSenders(state0, cfg)
            var plan = GmailSyncPlanner.plan(state, now, cfg)
            // Oldest first. Ids from the search are already sender-filtered; the rest get a metadata check.
            val listed = ArrayList<String>()
            val searched = HashSet<String>()
            var newHistoryId: String? = null
            if (plan is SyncPlan.Incremental) {
                val pages = historyPages(plan.startHistoryId, ::call)
                if (pages == null || pages.truncated) {
                    pages?.let { listed += it.ids }
                    // Too old (404) or longer than the page cap: search the days since the last good run.
                    state = GmailSyncPlanner.afterHistoryExpired(state)
                    plan = GmailSyncPlanner.plan(state, now, cfg)
                } else {
                    listed += pages.ids; newHistoryId = pages.historyId
                }
            }
            when (plan) {
                SyncPlan.Disabled -> return SyncOutcome.Skipped("no senders")
                is SyncPlan.Full -> {
                    // Search answers newest first, so a cut search keeps the newest; the backlog and
                    // the next run's history pick up the rest.
                    val found = listPages(plan.query, ::call).reversed()
                    searched += found
                    listed += found
                    val profile = call { api.getProfile(it) }
                    checkOk(profile)
                    newHistoryId = GmailPayload.decodeHistoryId(profile.body)
                }
                is SyncPlan.Incremental -> Unit
            }
            // One backlog, kept in the sync state: last run's leftovers first, then what was listed now.
            val batch = GmailSyncPlanner.batch(state, listed, maxFetchPerRun)
            val fresh = batch.fetch
            var evidence = 0
            val handled = ArrayList<String>()
            for (id in fresh) {
                if (id !in searched) {
                    val meta = call { api.getMessage(it, id, metadataOnly = true) }
                    if (meta.code == 404) { handled += id; continue }
                    checkOk(meta)
                    val from = GmailPayload.decodeMessage(meta.body)?.from.orEmpty()
                    if (!GmailQuery.senderAllowed(from, cfg.senders)) { handled += id; continue }
                }
                val full = call { api.getMessage(it, id, metadataOnly = false) }
                if (full.code == 404) { handled += id; continue }
                checkOk(full)
                val msg = GmailPayload.decodeMessage(full.body, seenAt = now)
                if (msg == null || !GmailQuery.senderAllowed(msg.from, cfg.senders)) { handled += id; continue }
                val res = parser.parse(msg)
                store.updateHealth { it.recordText(Source.GMAIL, res, now) }
                if (res is TextResult.Matched) {
                    res.items.forEach(sink::submit)
                    evidence += res.items.size
                    repeat(res.items.size) { store.updateState { s -> s.countedOne(now) } }
                } else {
                    UnreadText.of(msg)?.takeIf { UnreadTexts.worthReading(res, it.text) }?.let(unread::submit)
                }
                handled += id
            }
            val next = GmailSyncPlanner.afterSuccess(state, handled, newHistoryId, now, rest = batch.rest)
            store.saveGmailSync(next)
            GmailSwitch.authOk(store)
            SyncOutcome.Done(fresh.size, evidence, remaining = next.backlog.size)
        } catch (e: AuthException) {
            store.saveGmailSync(GmailSyncPlanner.afterFailure(store.gmailSync()))
            GmailSwitch.authNeeded(store)
            SyncOutcome.AuthNeeded
        } catch (e: IOException) {
            store.saveGmailSync(GmailSyncPlanner.afterFailure(store.gmailSync()))
            SyncOutcome.Retry(e.message ?: "io")
        }
    }

    private class HistoryList(val ids: List<String>, val historyId: String?, val truncated: Boolean)

    /** Ids from users.history.list (oldest first), or null when Gmail says the historyId is too old (404). */
    private suspend fun historyPages(start: String, call: suspend (suspend (String) -> GmailResponse) -> GmailResponse): HistoryList? {
        val ids = ArrayList<String>()
        var page: String? = null
        var hid: String? = null
        repeat(maxPages) {
            val r = call { api.listHistory(it, start, page) }
            if (r.code == 404) return null
            checkOk(r)
            val h = GmailPayload.decodeHistory(r.body)
            ids += h.addedIds
            hid = GmailSyncPlanner.maxHistoryId(hid, h.historyId)
            page = h.nextPageToken ?: return HistoryList(ids.distinct(), hid, truncated = false)
        }
        return HistoryList(ids.distinct(), hid, truncated = true)
    }

    private suspend fun listPages(query: String, call: suspend (suspend (String) -> GmailResponse) -> GmailResponse): List<String> {
        val ids = ArrayList<String>()
        var page: String? = null
        repeat(maxPages) {
            val r = call { api.listMessages(it, query, page) }
            checkOk(r)
            val (got, next) = GmailPayload.decodeList(r.body)
            ids += got
            page = next ?: return ids.distinct()
        }
        return ids.distinct()
    }

    private companion object { val oneAtATime = Mutex() }

    private class AuthException : Exception()

    private fun checkOk(r: GmailResponse) {
        when {
            r.code in 200..299 -> return
            r.code == 401 -> throw AuthException()
            r.code == 403 && !r.body.contains("rateLimit", ignoreCase = true) -> throw AuthException()
            else -> throw IOException("gmail http ${r.code}")
        }
    }
}
