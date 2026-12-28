package app.ledgerline.wear.logic

import app.ledgerline.core.category.Categories
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskRequest
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.CaptureDto
import app.ledgerline.sync.CapturePauseRequest
import app.ledgerline.sync.CaptureReply
import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.QuickAddStatus
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchCaptureMode
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MemoryBytes : BytesStore {
    val map = HashMap<String, ByteArray>()
    override fun read(key: String) = map[key]
    override fun write(key: String, bytes: ByteArray) { map[key] = bytes }
}

class FakePhone(var up: Boolean = true) : PhoneLink {
    val sent = ArrayList<Pair<String, ByteArray>>()
    override suspend fun send(path: String, bytes: ByteArray): Boolean { if (up) sent.add(path to bytes); return up }
    override suspend fun reachable() = up
    fun paths() = sent.map { it.first }
}

@OptIn(ExperimentalCoroutinesApi::class)
class WatchStoreTest {
    private val today = TodayDto(date = "2026-12-20", safeToSpend = 484_59, spent = 194_00, left = 290_59, captureState = CaptureDto(WatchCaptureMode.ON), asOf = NOW)
    private var refreshes = 0

    private fun TestScope.store(bytes: MemoryBytes = MemoryBytes(), phone: FakePhone = FakePhone()) =
        WatchStore(bytes, phone, { refreshes++ }, backgroundScope, clock = { NOW + testScheduler.currentTime }, random = Random(1))

    private fun req(id: String) = QuickAddRequest(clientId = id, amount = 30_00, category = Categories.FOOD, createdAt = NOW)

    @Test
    fun dataItemsUpdateStateCacheAndGlance() = runTest {
        val bytes = MemoryBytes()
        val s = store(bytes)
        assertNull(s.today.value)
        s.onDataItem(WatchPaths.TODAY, WatchCodec.encodeToday(today))
        assertEquals(today, s.today.value)
        assertEquals(1, refreshes)
        assertTrue(s.phoneReachable.value)
        // An older redelivered snapshot never wins.
        s.onDataItem(WatchPaths.TODAY, WatchCodec.encodeToday(today.copy(left = 1, asOf = NOW - 1)))
        assertEquals(290_59, s.today.value!!.left)
        // Garbage and unknown paths are ignored.
        s.onDataItem(WatchPaths.TODAY, "{oops".encodeToByteArray())
        s.onDataItem("/ledgerline/unknown", ByteArray(3))
        assertEquals(today, s.today.value)
        // A fresh store reads the cache: works offline after a restart.
        val again = store(bytes, FakePhone(up = false))
        assertEquals(today, again.today.value)
    }

    @Test
    fun recentAndRepliesFlow() = runTest {
        val s = store()
        s.onDataItem(WatchPaths.RECENT, WatchCodec.encodeRecent(RecentDto(asOf = NOW)))
        assertNotNull(s.recent.value)
        val got = backgroundScope.launch { s.askReplies.first() }
        runCurrent()
        s.onMessage(WatchPaths.ASK_REPLY, WatchCodec.encode(AskReply.serializer(), AskReply(requestId = "q", status = AskStatus.ANSWER)))
        runCurrent()
        assertTrue(got.isCompleted)
        s.onDataItem(WatchPaths.TODAY, WatchCodec.encodeToday(today))
        s.onMessage(WatchPaths.CAPTURE_REPLY, WatchCodec.encode(CaptureReply.serializer(), CaptureReply(requestId = "c", captureState = CaptureDto(WatchCaptureMode.PAUSED, NOW + HOUR))))
        assertEquals(WatchCaptureMode.PAUSED, s.today.value!!.captureState.mode, "capture reply updates the ring at once")
    }

    @Test
    fun quickAddIsHeldThenSentThenConfirmed() = runTest {
        val phone = FakePhone()
        val bytes = MemoryBytes()
        val s = store(bytes, phone)
        s.onDataItem(WatchPaths.TODAY, WatchCodec.encodeToday(today))
        s.addQuickAdd(req("a"))
        assertEquals(30_00, s.queue.value.pendingSpentPaise)
        advanceTimeBy(4_000); runCurrent()
        assertTrue(phone.sent.isEmpty(), "held for undo")
        advanceTimeBy(2_000); runCurrent()
        assertEquals(listOf(WatchPaths.QUICK_ADD), phone.paths())
        val sentReq = WatchCodec.decode(QuickAddRequest.serializer(), phone.sent[0].second)
        assertEquals("a", sentReq.clientId)
        s.onMessage(WatchPaths.QUICK_ADD_REPLY, WatchCodec.encode(QuickAddReply.serializer(), QuickAddReply(clientId = "a", status = QuickAddStatus.SAVED, txnId = "t1")))
        assertEquals(QuickAddQueue.Stage.CONFIRMED, s.queue.value.items.single().stage)
        // The queue survives a restart.
        assertEquals(s.queue.value, store(bytes).queue.value)
        // A Today computed after the confirmation clears it.
        s.onDataItem(WatchPaths.TODAY, WatchCodec.encodeToday(today.copy(spent = 224_00, left = 260_59, asOf = NOW + testScheduler.currentTime + 1)))
        assertTrue(s.queue.value.items.isEmpty())
    }

    @Test
    fun undoInsideTheWindowSendsNothing() = runTest {
        val phone = FakePhone()
        val s = store(phone = phone)
        s.addQuickAdd(req("a"))
        assertTrue(s.undo("a"))
        advanceTimeBy(10_000); runCurrent()
        assertTrue(phone.sent.isEmpty())
        assertFalse(s.undo("a"))
    }

    @Test
    fun offlineQueueFlushesWhenThePhoneComesBack() = runTest {
        val phone = FakePhone(up = false)
        val s = store(phone = phone)
        s.addQuickAdd(req("a"))
        s.addQuickAdd(req("b"))
        advanceTimeBy(6_000); runCurrent()
        assertTrue(phone.sent.isEmpty())
        assertFalse(s.phoneReachable.value)
        assertEquals(2, s.queue.value.waiting.size)
        phone.up = true
        advanceTimeBy(10_000)
        s.onPhoneReachability(true)
        runCurrent()
        assertEquals(listOf("a", "b"), phone.sent.map { WatchCodec.decode(QuickAddRequest.serializer(), it.second).clientId })
        assertEquals(0, s.flush(), "nothing due right after sending")
    }

    @Test
    fun requestsCarryTheContractPayloads() = runTest {
        val phone = FakePhone()
        val s = store(phone = phone)
        assertTrue(s.pauseCapture(30, "c1"))
        assertTrue(s.pauseCapture(null, "c2"))
        assertTrue(s.resumeCapture("c3"))
        assertTrue(s.ask("q1", "how much on food"))
        assertTrue(s.afford("a1", "Earbuds", 12_999_00, "w1"))
        assertTrue(s.cancelAsk("q1"))
        assertEquals(listOf(WatchPaths.CAPTURE_PAUSE, WatchPaths.CAPTURE_PAUSE, WatchPaths.CAPTURE_RESUME, WatchPaths.ASK, WatchPaths.AFFORD, WatchPaths.ASK_CANCEL), phone.paths())
        assertEquals(CapturePauseRequest(requestId = "c1", minutes = 30), WatchCodec.decode(CapturePauseRequest.serializer(), phone.sent[0].second))
        assertTrue(WatchCodec.decode(CapturePauseRequest.serializer(), phone.sent[1].second).untilResumed)
        assertEquals("how much on food", WatchCodec.decode(AskRequest.serializer(), phone.sent[3].second).text)
        phone.up = false
        assertFalse(s.ask("q2", "x"))
        assertFalse(s.phoneReachable.value)
    }

    @Test
    fun refreshOnlyWhenStaleAndSettingsPersist() = runTest {
        val phone = FakePhone()
        val bytes = MemoryBytes()
        val s = store(bytes, phone)
        assertTrue(s.refreshIfStale(), "no data yet: ask the phone")
        s.onDataItem(WatchPaths.TODAY, WatchCodec.encodeToday(today.copy(asOf = NOW)))
        assertFalse(s.refreshIfStale())
        s.updateSettings { it.copy(speakAnswers = false) }
        assertFalse(store(bytes).settings.value.speakAnswers)
        assertEquals(listOf(WatchPaths.REFRESH), phone.paths())
    }
}
