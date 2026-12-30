package app.ledgerline.capture

import app.ledgerline.capture.core.CaptureState
import app.ledgerline.capture.core.EvidenceSink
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
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.Base64

class GmailSyncRunnerTest {
    private val now = 1_798_436_700_000L
    private val got = mutableListOf<ParsedEvidence>()
    private val cfg = GmailSyncConfig(senders = listOf("sbi.co.in"))

    private fun b64(s: String) = Base64.getUrlEncoder().withoutPadding().encodeToString(s.toByteArray())

    private fun msg(id: String, from: String, body: String) = """
        {"id":"$id","internalDate":"$now","payload":{"mimeType":"text/plain","headers":[{"name":"From","value":"$from"},{"name":"Subject","value":"Transaction alert"}],
         "body":{"data":"${b64(body)}"}}}""".trimIndent()

    private val alert = "Your A/C XXXXX1234 has a debit by transfer of Rs 4,500.00 on 28/12/26. Info: UPI/DR/412345678905/ASHA VERMA/SBIN/asha.verma@oksbi. Avl Bal Rs 10,000.00"

    inner class FakeApi : GmailApi {
        val messages = mutableMapOf(
            "m1" to msg("m1", "SBI <alerts@sbi.co.in>", alert),
            "m2" to msg("m2", "Shop <deals@shop.example>", "Big sale"),
        )
        var historyCode = 200
        var failAll = false
        val calls = mutableListOf<String>()
        var tokensSeen = mutableListOf<String>()
        var unauthorizedOnce = false

        private fun r(code: Int, body: String) = GmailResponse(code, body)
        private fun auth(t: String): GmailResponse? {
            tokensSeen += t
            if (failAll) throw IOException("offline")
            if (unauthorizedOnce) { unauthorizedOnce = false; return r(401, "{}") }
            return null
        }
        override suspend fun listMessages(token: String, query: String, pageToken: String?): GmailResponse {
            auth(token)?.let { return it }; calls += "list:$query"
            return r(200, """{"messages":[{"id":"m1"}]}""")
        }
        override suspend fun getMessage(token: String, id: String, metadataOnly: Boolean): GmailResponse {
            auth(token)?.let { return it }; calls += (if (metadataOnly) "meta:" else "full:") + id
            return messages[id]?.let { r(200, it) } ?: r(404, "{}")
        }
        override suspend fun listHistory(token: String, startHistoryId: String, pageToken: String?): GmailResponse {
            auth(token)?.let { return it }; calls += "history:$startHistoryId"
            if (historyCode != 200) return r(historyCode, "{}")
            return r(200, """{"history":[{"messagesAdded":[{"message":{"id":"m2"}},{"message":{"id":"m1"}}]}],"historyId":"2000"}""")
        }
        override suspend fun getProfile(token: String): GmailResponse {
            auth(token)?.let { return it }; calls += "profile"
            return r(200, """{"emailAddress":"owner@example.com","historyId":"1500"}""")
        }
    }

    class Tokens(var token: String? = "tok1") : GmailTokenProvider {
        var invalidated = mutableListOf<String>()
        override suspend fun accessToken() = token
        override suspend fun invalidate(token: String) { invalidated += token; this.token = "tok2" }
    }

    private fun store(state: GmailSyncState = GmailSyncState()) = MemoryCaptureStore(CaptureState(gmailEnabled = true), g = state)

    @Test fun mailNoTemplateReadsGoesToTheReaderAndTemplatesStayTheFastPath() = runBlocking {
        val api = FakeApi()
        val unread = mutableListOf<app.ledgerline.parse.reader.UnreadText>()
        fun run(body: String) = runBlocking {
            api.messages["m1"] = msg("m1", "SBI <alerts@sbi.co.in>", body)
            GmailSyncRunner(api, Tokens(), store(), { got += it }, config = { cfg }, unread = { unread += it }).run(now)
        }
        run(alert)
        assertTrue(unread.isEmpty() && got.size == 1)
        run("Rs 25 has left your account for TEST SHOP. Exclusive offers inside, click here")
        assertEquals("m1" to "sbi.co.in", unread.single().ref to unread.single().app)
        run("Your statement is ready")
        run("482913 is your OTP for Rs 25")
        assertEquals("no amount, or a one-time code: not sent", 1, unread.size)
        assertEquals(1, got.size)
    }

    @Test fun aNewSenderListSearchesMailSkippedUnderTheOldOne() = runBlocking {
        val api = FakeApi()
        val st = store(GmailSyncState(historyId = "1000", lastSuccessAt = now - 60_000, recentIds = listOf("m1", "m2"), senders = listOf("old.example")))
        val r = GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg })
        assertEquals(SyncOutcome.Done(1, 1), r.run(now))
        assertTrue(api.calls.first().startsWith("list:from:(sbi.co.in) newer_than:30d"))
        api.calls.clear()
        r.run(now + 1)
        assertTrue("the same list goes on from where it was", api.calls.first().startsWith("history:"))
    }

    @Test fun firstRunFullSearchParsesAlert() = runBlocking {
        val api = FakeApi(); val st = store()
        val out = GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg }).run(now)
        assertEquals(SyncOutcome.Done(1, 1), out)
        assertEquals("1500", st.gmailSync().historyId)
        assertEquals(listOf("m1"), st.gmailSync().recentIds)
        assertEquals("m1", got.single().evidence.sourceRef)
        assertTrue(api.calls.first().startsWith("list:from:(sbi.co.in) newer_than:30d"))
    }

    @Test fun incrementalSkipsNonAllowlistedByMetadata() = runBlocking {
        val api = FakeApi(); val st = store(GmailSyncState(senders = cfg.senders, historyId = "1000"))
        val out = GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg }).run(now)
        assertEquals(SyncOutcome.Done(2, 1), out)
        assertTrue("full:m2" !in api.calls)
        assertEquals("2000", st.gmailSync().historyId)
    }

    @Test fun alreadyHandledIdsNotFetchedAgain() = runBlocking {
        val api = FakeApi(); val st = store(GmailSyncState(senders = cfg.senders, historyId = "1000", recentIds = listOf("m1", "m2")))
        GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg }).run(now)
        assertTrue(got.isEmpty())
        assertTrue(api.calls.none { it.startsWith("full:") || it.startsWith("meta:") })
    }

    @Test fun expiredHistoryFallsBackToFullInSameRun() = runBlocking {
        val api = FakeApi().apply { historyCode = 404 }; val st = store(GmailSyncState(senders = cfg.senders, historyId = "1", lastSuccessAt = now - 3_600_000L))
        val out = GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg }).run(now)
        assertEquals(SyncOutcome.Done(1, 1), out)
        assertTrue(api.calls.any { it.startsWith("list:") && it.contains("newer_than:2d") })
    }

    @Test fun networkFailureRetriesAndBacksOff() = runBlocking {
        val api = FakeApi().apply { failAll = true }; val st = store()
        val r = GmailSyncRunner(api, Tokens(), st, EvidenceSink { got += it }, config = { cfg })
        assertTrue(r.run(now) is SyncOutcome.Retry)
        assertEquals(1, st.gmailSync().consecutiveFailures)
        api.failAll = false
        assertEquals(SyncOutcome.Skipped("backoff"), r.run(now + 60_000L))
        assertTrue(r.run(now + 31 * 60_000L) is SyncOutcome.Done)
    }

    @Test fun unauthorizedRefreshesTokenOnce() = runBlocking {
        val api = FakeApi().apply { unauthorizedOnce = true }; val tokens = Tokens(); val st = store()
        val out = GmailSyncRunner(api, tokens, st, EvidenceSink { got += it }, config = { cfg }).run(now)
        assertTrue(out is SyncOutcome.Done)
        assertEquals(listOf("tok1"), tokens.invalidated)
        assertEquals("tok2", api.tokensSeen.last())
    }

    @Test fun notSignedInSkips() = runBlocking {
        assertEquals(SyncOutcome.Skipped("not signed in"), GmailSyncRunner(FakeApi(), Tokens(null), store(), EvidenceSink { got += it }, config = { cfg }).run(now))
    }

    @Test fun gmailOffSkips() = runBlocking {
        val st = MemoryCaptureStore(CaptureState(gmailEnabled = false))
        assertEquals(SyncOutcome.Skipped("gmail off"), GmailSyncRunner(FakeApi(), Tokens(), st, EvidenceSink { got += it }, config = { cfg }).run(now))
    }
}
