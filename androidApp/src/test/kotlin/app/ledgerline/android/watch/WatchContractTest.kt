package app.ledgerline.android.watch

import app.ledgerline.android.logic.HubBridge
import app.ledgerline.android.logic.LedgerWriter
import app.ledgerline.core.CaptureMode
import app.ledgerline.core.CaptureState
import app.ledgerline.core.category.Categories
import app.ledgerline.core.sample.SampleData
import app.ledgerline.hub.Answer
import app.ledgerline.hub.AnswerDisplay
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.AskMode
import app.ledgerline.hub.HubStatus
import app.ledgerline.hub.HubUiState
import app.ledgerline.sync.AffordReply
import app.ledgerline.sync.AskFailure
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskRequest
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.CapturePauseRequest
import app.ledgerline.sync.CaptureReply
import app.ledgerline.sync.GoalsDto
import app.ledgerline.sync.HubState
import app.ledgerline.sync.InsightsDto
import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.QuickAddStatus
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchCaptureMode
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchDirection
import app.ledgerline.sync.WatchLane
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/** The phone side of wear/CONTRACT.md, on the shared app.ledgerline.sync DTOs the watch decodes. */
class WatchContractTest {
    private val month = SampleData.month()
    private val book = month.book()
    private val now = month.now
    private val exec = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val writer = LedgerWriter({ book }, scope, exec.asCoroutineDispatcher())

    @After fun tearDown() { scope.cancel(); exec.shutdownNow() }

    @Test fun payloadsAreTheFourDataItemsTheWatchCaches() {
        val hub = HubStatus.of(HubUiState.USAGE_LIMITED, now, untilLabel = "4:30 PM", until = now + 3_600_000)
        val capture = CaptureState(mode = CaptureMode.PausedUntil(now + 1_800_000))
        val p = WatchPayloads.all(book, capture, HubBridge.mac(hub, now - 60_000), InsightsDto(asOf = now), now)
        assertEquals(WatchPaths.DATA_PATHS.toSet(), p.keys)

        val today = WatchCodec.decode(TodayDto.serializer(), p.getValue(WatchPaths.TODAY))
        assertEquals(book.today(now).safeToSpendTodayPaise, today.safeToSpend)
        assertEquals(WatchCaptureMode.PAUSED, today.captureState.mode)
        assertEquals(now + 1_800_000, today.captureState.pausedUntil)
        // The hub state rides in /today as macState, by its section-10 name.
        assertEquals(HubState.USAGE_LIMITED, today.macState.state)
        assertEquals(now + 3_600_000, today.macState.until)
        assertTrue(today.accounts.isNotEmpty())
        assertEquals(1, WatchCodec.versionOf(p.getValue(WatchPaths.TODAY)))

        val recent = WatchCodec.decode(RecentDto.serializer(), p.getValue(WatchPaths.RECENT))
        assertEquals(WatchPaths.RECENT_MAX_ITEMS, recent.items.size)
        val raw = p.values.joinToString("\n") { it.decodeToString() }
        // No VPA, UTR or account number reaches the watch.
        assertFalse(raw.contains("@ok"))
        book.ledger.transactions().mapNotNull { it.utr }.forEach { assertFalse("leaks UTR", raw.contains(it)) }
        book.ledger.transactions().mapNotNull { it.vpa }.forEach { assertFalse("leaks VPA", raw.contains(it)) }

        val goals = WatchCodec.decode(GoalsDto.serializer(), p.getValue(WatchPaths.GOALS))
        assertTrue(goals.goals.isNotEmpty())
        assertTrue(goals.wishes.all { it.lane != WatchLane.UNKNOWN })
    }

    private class Actions : WatchActions {
        var paused: Int? = null
        var resumed = false
        var cancelled: String? = null
        var republished = 0
        val held = mutableListOf<String>()
        var askId: String? = null
        var answer: List<AskEvent> = listOf(
            AskEvent.Queued("a", 1, 1000),
            AskEvent.Progress("a", "searching"),
            AskEvent.Answered("a", Answer("a", speech = "You have 800 rupees left today.", display = AnswerDisplay("Left today", listOf("₹800")))),
        )
        var capture = CaptureState()
        override fun pauseCapture(minutes: Int) { paused = minutes; capture = CaptureState(mode = CaptureMode.PausedUntil(1_000_000 + minutes * 60_000L)) }
        override fun resumeCapture() { resumed = true; capture = CaptureState() }
        override fun captureState(now: Long) = capture
        override fun ask(text: String, mode: AskMode, from: AskFrom, lang: String?, id: String): Flow<AskEvent> { askId = id; return flowOf(*answer.toTypedArray()) }
        override fun cancelAsk(id: String) { cancelled = id }
        override fun holdAsk(text: String, from: AskFrom, lang: String?): Boolean { held += text; return true }
        override suspend fun republish() { republished++ }
    }

    @Test fun quickAddIsIdempotentAppliesEditsAndRepliesOnTheReplyPath() = runBlocking {
        val actions = Actions()
        val h = WatchMessageHandler(writer, actions, now = { now })
        val replies = mutableListOf<Pair<String, ByteArray>>()
        val before = writer.read { it.ledger.transactions().size }
        val account = month.accounts.first { !it.archived }.id
        val req = QuickAddRequest(clientId = "c-1", amount = 4_317, direction = WatchDirection.DEBIT, category = Categories.TRANSPORT, account = account, note = "Auto", createdAt = now - 60_000)
        val bytes = WatchCodec.encode(QuickAddRequest.serializer(), req)

        h.handle(WatchPaths.QUICK_ADD, bytes) { p, b -> replies += p to b }
        h.handle(WatchPaths.QUICK_ADD, bytes) { p, b -> replies += p to b } // a retried send
        assertEquals(replies.joinToString { it.second.decodeToString() }, before + 1, writer.read { it.ledger.transactions().size })
        assertEquals(listOf(WatchPaths.QUICK_ADD_REPLY, WatchPaths.QUICK_ADD_REPLY), replies.map { it.first })
        val (first, second) = replies.map { WatchCodec.decode(QuickAddReply.serializer(), it.second) }
        assertEquals(QuickAddStatus.SAVED, first.status)
        assertEquals("c-1", first.clientId)
        assertEquals(QuickAddStatus.DUPLICATE, second.status)
        assertEquals(first.txnId, second.txnId)
        val t = writer.read { it.ledger.transaction(first.txnId!!)!! }
        assertEquals(Categories.TRANSPORT, t.categoryId)
        assertEquals(account, t.accountId)
        assertEquals(1, actions.republished) // /today goes out again after a saved quick add, not after the duplicate
        // It shows as "from watch" on the watch's Recent list.
        assertTrue(first.txnId in writer.read { WatchPayloads.watchTxnIds(it) })

        replies.clear()
        val bad = WatchCodec.encode(QuickAddRequest.serializer(), req.copy(clientId = "c-2", category = "no_such_category"))
        h.handle(WatchPaths.QUICK_ADD, bad) { p, b -> replies += p to b }
        val r = WatchCodec.decode(QuickAddReply.serializer(), replies.single().second)
        assertEquals(QuickAddStatus.REJECTED, r.status)
        assertEquals("Unknown category", r.message)
    }

    @Test fun captureRequestsReplyWithTheNewState() = runBlocking {
        val actions = Actions()
        val h = WatchMessageHandler(writer, actions, now = { 1_000_000 })
        val replies = mutableListOf<Pair<String, ByteArray>>()
        h.handle(WatchPaths.CAPTURE_PAUSE, WatchCodec.encode(CapturePauseRequest.serializer(), CapturePauseRequest(requestId = "p1", minutes = 60))) { p, b -> replies += p to b }
        assertEquals(60, actions.paused)
        val r = WatchCodec.decode(CaptureReply.serializer(), replies.single().second)
        assertEquals(WatchPaths.CAPTURE_REPLY, replies.single().first)
        assertEquals("p1", r.requestId)
        assertEquals(WatchCaptureMode.PAUSED, r.captureState.mode)

        h.handle(WatchPaths.CAPTURE_PAUSE, WatchCodec.encode(CapturePauseRequest.serializer(), CapturePauseRequest(requestId = "p2", untilResumed = true))) { _, _ -> }
        assertEquals(WatchMessageHandler.MAX_PAUSE_MINUTES, actions.paused)

        replies.clear()
        h.handle(WatchPaths.CAPTURE_RESUME, ByteArray(0)) { p, b -> replies += p to b }
        assertTrue(actions.resumed)
        assertEquals(WatchCaptureMode.ON, WatchCodec.decode(CaptureReply.serializer(), replies.single().second).captureState.mode)
    }

    @Test fun affordAskCancelAndRefresh() = runBlocking {
        val actions = Actions()
        val h = WatchMessageHandler(writer, actions, now = { now })
        val replies = mutableListOf<Pair<String, ByteArray>>()

        h.handle(WatchPaths.AFFORD, """{"v":1,"requestId":"q","item":"Smart glasses","price":300000000}""".toByteArray()) { p, b -> replies += p to b }
        assertEquals(WatchPaths.AFFORD_REPLY, replies.single().first)
        val af = WatchCodec.decode(AffordReply.serializer(), replies.single().second)
        assertEquals("q", af.requestId)
        assertTrue(af.lane == WatchLane.PLAN || af.lane == WatchLane.SOMEDAY)
        assertNotNull(af.reason)

        replies.clear()
        h.handle(WatchPaths.ASK, WatchCodec.encode(AskRequest.serializer(), AskRequest(requestId = "k1", text = "how much left today"))) { p, b -> replies += p to b }
        val asks = replies.map { WatchCodec.decode(AskReply.serializer(), it.second) }
        assertTrue(replies.all { it.first == WatchPaths.ASK_REPLY })
        assertEquals(listOf(AskStatus.QUEUED, AskStatus.PROGRESS, AskStatus.ANSWER), asks.map { it.status })
        assertEquals(1, asks[0].position)
        assertEquals("You have 800 rupees left today.", asks.last().speech)
        assertEquals(listOf("₹800"), asks.last().lines)

        h.handle(WatchPaths.ASK_CANCEL, """{"v":1,"requestId":"k1"}""".toByteArray()) { _, _ -> error("no reply to a cancel") }
        assertEquals(actions.askId, actions.cancelled) // the cancel reaches the same hub ask

        h.handle(WatchPaths.REFRESH, ByteArray(0)) { _, _ -> error("no reply to a refresh") }
        assertEquals(1, actions.republished)

        // Mac away + queueIfAway: the phone keeps the question and says so.
        actions.answer = listOf(AskEvent.Failed("a", "mac_unreachable"))
        replies.clear()
        h.handle(WatchPaths.ASK, WatchCodec.encode(AskRequest.serializer(), AskRequest(requestId = "k2", text = "can I buy the glasses", queueIfAway = true))) { p, b -> replies += p to b }
        val held = WatchCodec.decode(AskReply.serializer(), replies.single().second)
        assertEquals(AskStatus.FAILED, held.status)
        assertEquals(AskFailure.MAC_ASLEEP, held.failure)
        assertTrue(held.queuedForLater)
        assertEquals(listOf("can I buy the glasses"), actions.held)

        // Junk never crashes the handler and gets no reply.
        h.handle(WatchPaths.ASK, "not json".toByteArray()) { _, _ -> error("no reply expected") }
        h.handle(WatchPaths.AFFORD, """{"v":1,"requestId":"z","price":-5}""".toByteArray()) { _, _ -> error("no reply expected") }
    }
}
