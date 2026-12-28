package app.ledgerline.capture.gmail

import app.ledgerline.capture.core.CaptureStore
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.GmailTokenProvider
import app.ledgerline.core.Source
import app.ledgerline.parse.email.EmailParser
import app.ledgerline.parse.email.GmailPayload
import app.ledgerline.parse.email.GmailQuery
import app.ledgerline.parse.email.GmailSyncConfig
import app.ledgerline.parse.email.GmailSyncPlanner
import app.ledgerline.parse.email.SyncPlan
import app.ledgerline.parse.text.TextResult
import java.io.IOException

/** How a sync run ended; the worker maps it to a WorkManager Result. */
sealed interface SyncOutcome {
    data class Done(val fetched: Int, val evidence: Int) : SyncOutcome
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
) {
    suspend fun run(now: Long): SyncOutcome {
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
            var state = state0
            var plan = GmailSyncPlanner.plan(state, now, cfg)
            var ids: List<String> = emptyList()
            var newHistoryId: String? = null
            var incremental = false
            if (plan is SyncPlan.Incremental) {
                val pages = historyPages(plan.startHistoryId, ::call)
                if (pages == null) {
                    state = GmailSyncPlanner.afterHistoryExpired(state)
                    plan = GmailSyncPlanner.plan(state, now, cfg)
                } else {
                    ids = pages.first; newHistoryId = pages.second; incremental = true
                }
            }
            when (plan) {
                SyncPlan.Disabled -> return SyncOutcome.Skipped("no senders")
                is SyncPlan.Full -> {
                    ids = listPages(plan.query, ::call)
                    val profile = call { api.getProfile(it) }
                    checkOk(profile)
                    newHistoryId = GmailPayload.decodeHistoryId(profile.body)
                }
                is SyncPlan.Incremental -> Unit
            }
            val fresh = GmailSyncPlanner.newIds(state, ids.reversed()).take(maxFetchPerRun)
            var evidence = 0
            val handled = ArrayList<String>()
            for (id in fresh) {
                if (incremental) {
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
                }
                handled += id
            }
            store.saveGmailSync(GmailSyncPlanner.afterSuccess(state, handled, newHistoryId, now))
            SyncOutcome.Done(fresh.size, evidence)
        } catch (e: AuthException) {
            store.saveGmailSync(GmailSyncPlanner.afterFailure(store.gmailSync()))
            SyncOutcome.AuthNeeded
        } catch (e: IOException) {
            store.saveGmailSync(GmailSyncPlanner.afterFailure(store.gmailSync()))
            SyncOutcome.Retry(e.message ?: "io")
        }
    }

    /** Ids from users.history.list, or null when Gmail says the historyId is too old (404). */
    private suspend fun historyPages(start: String, call: suspend (suspend (String) -> GmailResponse) -> GmailResponse): Pair<List<String>, String?>? {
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
            page = h.nextPageToken ?: return ids.distinct() to hid
        }
        return ids.distinct() to hid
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
