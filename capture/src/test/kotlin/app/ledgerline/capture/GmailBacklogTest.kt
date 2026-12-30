package app.ledgerline.capture

import app.ledgerline.capture.core.CaptureState
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.GmailSwitch
import app.ledgerline.capture.core.GmailTokenProvider
import app.ledgerline.capture.core.MemoryCaptureStore
import app.ledgerline.capture.gmail.GmailApi
import app.ledgerline.capture.gmail.GmailResponse
import app.ledgerline.capture.gmail.GmailSyncRunner
import app.ledgerline.capture.gmail.SyncOutcome
import app.ledgerline.parse.ParsedEvidence
import app.ledgerline.parse.email.GmailSyncConfig
import app.ledgerline.parse.email.GmailSyncState
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/**
 * Review findings 2 (one Gmail switch) and 14 (nothing listed is ever dropped): the switch the app
 * flips is the one the runner reads, a refused token shows up in the capture state, and ids beyond
 * the per-run fetch cap or the page cap are fetched on later runs instead of being skipped.
 */
class GmailBacklogTest {
    private val now = 1_798_436_700_000L
    private val cfg = GmailSyncConfig(senders = listOf("sbi.co.in"))
    private val got = mutableListOf<ParsedEvidence>()

    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())

    private fun alert(i: Int) = "Your A/C XXXXX1234 has a debit by transfer of Rs ${100 + i}.00 on 28/12/26. " +
        "Info: UPI/DR/4123456789${"%02d".format(i)}/CHAI WALA/SBIN/chai.wala@okaxis. Avl Bal Rs 10,000.00"

    private fun msg(id: String, body: String) = """
        {"id":"$id","internalDate":"$now","payload":{"mimeType":"text/plain","headers":[{"name":"From","value":"SBI <alerts@sbi.co.in>"},{"name":"Subject","value":"Transaction alert"}],
         "body":{"data":"${b64(body)}"}}}""".trimIndent()

    /** [count] bank alerts m0..m(count-1); history and search answer in pages of [pageSize]. */
    inner class ManyApi(count: Int, private val pageSize: Int = 100, var code401: Boolean = false) : GmailApi {
        val ids = (0 until count).map { "m$it" }
        val bodies = ids.withIndex().associate { (i, id) -> id to msg(id, alert(i)) }
        val calls = mutableListOf<String>()

        private fun page(of: List<String>, token: String?): Pair<List<String>, String?> {
            val start = token?.toInt() ?: 0
            val end = minOf(of.size, start + pageSize)
            return of.subList(start, end) to (if (end < of.size) end.toString() else null)
        }

        override suspend fun listMessages(token: String, query: String, pageToken: String?): GmailResponse {
            if (code401) return GmailResponse(401, "{}")
            calls += "list:$query"
            // Search answers newest first.
            val (p, next) = page(ids.reversed(), pageToken)
            val list = p.joinToString(",") { "{\"id\":\"$it\"}" }
            val tail = if (next != null) ",\"nextPageToken\":\"$next\"" else ""
            return GmailResponse(200, "{\"messages\":[$list]$tail}")
        }

        override suspend fun getMessage(token: String, id: String, metadataOnly: Boolean): GmailResponse {
            calls += (if (metadataOnly) "meta:" else "full:") + id
            return bodies[id]?.let { GmailResponse(200, it) } ?: GmailResponse(404, "{}")
        }

        override suspend fun listHistory(token: String, startHistoryId: String, pageToken: String?): GmailResponse {
            if (code401) return GmailResponse(401, "{}")
            calls += "history:$startHistoryId:${pageToken ?: "-"}"
            val (p, next) = page(ids, pageToken)
            val added = p.joinToString(",") { "{\"messagesAdded\":[{\"message\":{\"id\":\"$it\"}}]}" }
            val tail = if (next != null) ",\"nextPageToken\":\"$next\"" else ""
            return GmailResponse(200, "{\"history\":[$added],\"historyId\":\"9000\"$tail}")
        }

        override suspend fun getProfile(token: String): GmailResponse {
            calls += "profile"
            return GmailResponse(200, """{"historyId":"9000"}""")
        }
    }

    class Tokens : GmailTokenProvider {
        override suspend fun accessToken() = "tok"
    }

    private fun sourceRefs() = got.map { it.evidence.sourceRef }.toSet()

    @Test fun theSwitchTheAppFlipsIsTheOneTheRunnerReads() = runBlocking {
        val st = MemoryCaptureStore(CaptureState())
        val runner = GmailSyncRunner(ManyApi(1), Tokens(), st, EvidenceSink { got += it }, config = { cfg })
        assertEquals(SyncOutcome.Skipped("gmail off"), runner.run(now))
        GmailSwitch.connect(st) // what MainActivity's "Connect Gmail" calls
        assertEquals(SyncOutcome.Done(1, 1), runner.run(now + 1))
        assertTrue(GmailSwitch.isOn(st))
    }

    @Test fun refusedTokenIsShownAsAuthNeededUntilTheNextGoodRun() = runBlocking {
        val st = MemoryCaptureStore(CaptureState()).also(GmailSwitch::connect)
        val api = ManyApi(1, code401 = true)
        assertEquals(SyncOutcome.AuthNeeded, GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg }).run(now))
        assertTrue(st.state().gmailAuthNeeded)
        GmailSwitch.connect(st) // the owner signed in again
        assertFalse(st.state().gmailAuthNeeded)
    }

    @Test fun messagesBeyondTheFetchCapAreFetchedOnLaterRuns() = runBlocking {
        val st = MemoryCaptureStore(CaptureState(gmailEnabled = true), g = GmailSyncState(senders = cfg.senders, historyId = "1000"))
        val api = ManyApi(5)
        val runner = GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg }, maxFetchPerRun = 2)
        val first = runner.run(now)
        assertEquals(SyncOutcome.Done(2, 2, remaining = 3), first)
        assertEquals(listOf("m2", "m3", "m4"), st.gmailSync().backlog)
        runner.run(now + 15 * 60_000L)
        runner.run(now + 30 * 60_000L)
        assertEquals((0 until 5).map { "m$it" }.toSet(), sourceRefs())
        assertTrue(st.gmailSync().backlog.isEmpty())
        assertEquals(5, got.size) // and nothing twice
    }

    @Test fun historyLongerThanThePageCapFallsBackToASearchSinceTheLastGoodRun() = runBlocking {
        val lastGood = now - 3 * 86_400_000L
        val st = MemoryCaptureStore(CaptureState(gmailEnabled = true), g = GmailSyncState(senders = cfg.senders, historyId = "1000", lastSuccessAt = lastGood))
        val api = ManyApi(25, pageSize = 5)
        val runner = GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg }, maxPages = 3)
        runner.run(now)
        // The history list was cut after 3 of its 5 pages (m0..m14). The ids it did list are kept, and
        // the run also searched the days since the last good run (newest first, cut at m10), so
        // between them every message is fetched.
        assertTrue(api.calls.toString(), api.calls.any { it.startsWith("list:") && it.contains("newer_than:4d") })
        assertEquals((0 until 25).map { "m$it" }.toSet(), sourceRefs())
        assertEquals(25, got.size)
    }
}
