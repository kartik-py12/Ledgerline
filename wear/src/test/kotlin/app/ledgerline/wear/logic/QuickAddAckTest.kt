package app.ledgerline.wear.logic

import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.QuickAddStatus
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchDirection
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Review finding 9 (kotlin-review.md): the ring double counted a quick add for up to 6 h when the
 * watch clock ran ahead of the phone's, when /today arrived before the reply, or when the quick add
 * merged into an already captured payment. The watch now prunes by the ids /today says it reflects.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class QuickAddAckTest {
    private val phoneNow = 1_000_000L

    private fun sent(id: String, at: Long) = QuickAddQueue()
        .enqueue(QuickAddRequest(clientId = id, amount = 50_00, direction = WatchDirection.DEBIT, createdAt = at), at)
        .release(at + 6_000).attempted(id, at + 6_000, delivered = true)

    @Test
    fun watchClockAheadNoLongerDoubleCounts() {
        // QueueSkewProbeTest from the review: watch 2 s ahead of the phone.
        val skew = 2_000L
        var q = sent("c1", phoneNow + skew)
        q = q.onReply(QuickAddReply(clientId = "c1", status = QuickAddStatus.SAVED, txnId = "t"), phoneNow + skew + 6_150)
        q = q.onToday(TodayDto(asOf = phoneNow + 6_200, reflectedQuickAdds = listOf("c1")))
        assertEquals(0, q.pendingSpentPaise, "the /today that reflects c1 drops it, whatever the clocks say")
    }

    @Test
    fun todayBeforeTheReplyStillPrunesTheItem() {
        var q = sent("c1", phoneNow)
        q = q.onToday(TodayDto(asOf = phoneNow + 7_000, reflectedQuickAdds = listOf("c1")))
        assertEquals(0, q.pendingSpentPaise, "a SENT item the phone already reflects is done, even if its reply is lost")
        assertTrue(q.due(phoneNow + 60 * 60_000).isEmpty(), "and is never re-sent")
    }

    @Test
    fun itemsTheTodayDoesNotReflectStay() {
        var q = sent("c1", phoneNow).onReply(QuickAddReply(clientId = "c1", status = QuickAddStatus.SAVED), phoneNow + 7_000)
        q = q.onToday(TodayDto(asOf = phoneNow + 60_000, reflectedQuickAdds = listOf("other")))
        assertEquals(50_00, q.pendingSpentPaise, "a newer asOf alone proves nothing when the phone lists ids")
        q = q.onToday(TodayDto(asOf = phoneNow + 61_000, reflectedQuickAdds = emptyList()))
        assertEquals(50_00, q.pendingSpentPaise)
    }

    @Test
    fun rejectedItemsAreNotTouchedByAToday() {
        var q = sent("c1", phoneNow).onReply(QuickAddReply(clientId = "c1", status = QuickAddStatus.REJECTED, message = "no"), phoneNow + 7_000)
        q = q.onToday(TodayDto(asOf = phoneNow + 8_000, reflectedQuickAdds = listOf("c1")))
        assertEquals(1, q.rejected.size, "the owner still has to see and dismiss it")
    }

    @Test
    fun anOldPhoneWithoutIdsFallsBackToItsTime() {
        var q = sent("c1", phoneNow).onReply(QuickAddReply(clientId = "c1", status = QuickAddStatus.SAVED), phoneNow + 7_000)
        assertEquals(1, q.onToday(TodayDto(asOf = phoneNow + 6_000)).items.size)
        assertTrue(q.onToday(TodayDto(asOf = phoneNow + 8_000)).items.isEmpty())
    }

    @Test
    fun aReplyAfterTheTodayIsPrunedAgainstTheTodayWeHold() = runTest {
        val phone = FakePhone()
        val s = WatchStore(MemoryBytes(), phone, {}, backgroundScope, clock = { phoneNow + 10_000 + testScheduler.currentTime }, random = Random(1))
        s.addQuickAdd(QuickAddRequest(clientId = "c1", amount = 50_00, createdAt = phoneNow))
        testScheduler.advanceTimeBy(QuickAddQueue.UNDO_WINDOW_MS + 100); runCurrent()
        assertEquals(listOf(WatchPaths.QUICK_ADD), phone.paths())
        // The DataItem overtakes the reply message (no ordering between the two).
        s.onDataItem(WatchPaths.TODAY, WatchCodec.encodeToday(TodayDto(date = "2026-12-20", left = 100_00, asOf = phoneNow + 3_000, reflectedQuickAdds = listOf("c1"))))
        assertEquals(0, s.queue.value.pendingSpentPaise)
        s.onMessage(WatchPaths.QUICK_ADD_REPLY, WatchCodec.encode(QuickAddReply.serializer(), QuickAddReply(clientId = "c1", status = QuickAddStatus.SAVED, txnId = "t1")))
        assertEquals(0, s.queue.value.pendingSpentPaise, "the late reply must not bring it back")
        assertTrue(s.queue.value.items.isEmpty())
    }
}
