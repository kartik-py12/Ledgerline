package app.ledgerline.wear.logic

import app.ledgerline.core.category.Categories
import app.ledgerline.sync.AccountChoiceDto
import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.QuickAddStatus
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TxnDto
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchDirection
import kotlinx.serialization.json.Json
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BezelDialTest {
    @Test
    fun stepsFollowTheDesignBands() {
        assertEquals(1, BezelDial.up(0))
        assertEquals(100, BezelDial.up(99))
        assertEquals(105, BezelDial.up(100))
        assertEquals(105, BezelDial.up(103), "snaps to the ₹5 grid")
        assertEquals(500, BezelDial.up(495))
        assertEquals(510, BezelDial.up(500))
        assertEquals(510, BezelDial.up(503))
        assertEquals(99, BezelDial.down(100))
        assertEquals(100, BezelDial.down(103))
        assertEquals(495, BezelDial.down(500))
        assertEquals(500, BezelDial.down(507))
        assertEquals(0, BezelDial.down(1))
        assertEquals(0, BezelDial.down(0))
        assertEquals(BezelDial.MAX_RUPEES, BezelDial.up(BezelDial.MAX_RUPEES))
    }

    @Test
    fun upThenDownReturnsAlongTheGrid() {
        var r = 0L
        val ups = ArrayList<Long>()
        repeat(200) { r = BezelDial.up(r); ups.add(r) }
        for (i in ups.indices.reversed().drop(1)) assertEquals(ups[i], BezelDial.down(ups[i + 1]))
    }

    @Test
    fun pixelsAccumulateIntoDetents() {
        var s = BezelDial.State(30)
        var r = BezelDial.rotate(s, 20f, 1_000)
        assertEquals(0, r.detents); assertEquals(30, r.state.rupees)
        r = BezelDial.rotate(r.state, 30f, 2_000)
        assertEquals(1, r.detents); assertEquals(31, r.state.rupees); assertTrue(r.changed)
        assertEquals(2f, r.state.residualPx, 0.001f)
        r = BezelDial.rotate(r.state, -96f, 3_000)
        assertEquals(-1, r.detents) // -94 / 48 truncates to -1
        assertEquals(30, r.state.rupees)
        s = BezelDial.State(5)
        r = BezelDial.rotate(s, 48f * 3, 4_000)
        assertEquals(8, r.state.rupees)
    }

    @Test
    fun fastSpinAccelerates() {
        var st = BezelDial.State(100)
        var t = 10_000L
        repeat(4) { st = BezelDial.rotate(st, 48f, t).state; t += 50 }
        assertEquals(120, st.rupees, "first four detents step ₹5")
        st = BezelDial.rotate(st, 48f, t).state
        assertEquals(145, st.rupees, "fifth fast detent moves 5 steps")
        st = BezelDial.rotate(st, 48f, t + 1_000).state
        assertEquals(150, st.rupees, "a pause resets to single steps")
    }

    @Test
    fun limitsStopAndDropResidual() {
        val r = BezelDial.rotate(BezelDial.State(0, residualPx = 0f), -200f, 1)
        assertEquals(0, r.state.rupees)
        assertTrue(r.hitLimit)
        assertFalse(r.changed)
        assertEquals(0f, r.state.residualPx)
        assertEquals(6, BezelDial.nudge(BezelDial.State(5), increase = true).rupees)
        assertEquals(4, BezelDial.nudge(BezelDial.State(5), increase = false).rupees)
        assertEquals(BezelDial.MAX_RUPEES, BezelDial.set(BezelDial.State(), 10_00_000).rupees)
        assertEquals(300_00, BezelDial.State(300).paise)
    }
}

class QuickAddQueueTest {
    private fun req(id: String, rupees: Long = 30, dir: WatchDirection = WatchDirection.DEBIT) =
        QuickAddRequest(clientId = id, amount = rupees * 100, direction = dir, category = Categories.FOOD, createdAt = NOW)

    @Test
    fun heldItemsCanBeUndoneAndAreNotSent() {
        val q = QuickAddQueue().enqueue(req("a"), NOW)
        assertTrue(q.due(NOW + 1_000).isEmpty(), "held during the undo window")
        assertEquals(30_00, q.pendingSpentPaise)
        val undone = q.undo("a")
        assertNotNull(undone)
        assertTrue(undone.items.isEmpty())
        assertEquals(listOf("a"), q.due(NOW + 5_000).map { it.clientId })
        assertNull(q.release(NOW + 5_000).undo("a"), "too late once released")
        assertEquals(q, q.enqueue(req("a"), NOW + 10), "same client id is not queued twice")
    }

    @Test
    fun offlineRetriesBackOffThenSendConfirmPrune() {
        var q = QuickAddQueue().enqueue(req("a"), NOW).release(NOW + 5_000)
        q = q.attempted("a", NOW + 5_000, delivered = false)
        assertEquals(QuickAddQueue.Stage.QUEUED, q.items[0].stage)
        assertTrue(q.due(NOW + 7_000).isEmpty(), "backs off 5 s")
        assertEquals(1, q.due(NOW + 10_000).size)
        q = q.attempted("a", NOW + 10_000, delivered = true)
        assertEquals(QuickAddQueue.Stage.SENT, q.items[0].stage)
        assertTrue(q.due(NOW + 15_000).isEmpty(), "second attempt backs off 10 s")
        assertEquals(1, q.due(NOW + 20_000).size, "no reply: send again, the phone dedupes")
        q = q.onReply(QuickAddReply(clientId = "a", status = QuickAddStatus.SAVED, txnId = "t1"), NOW + 21_000)
        assertEquals(QuickAddQueue.Stage.CONFIRMED, q.items[0].stage)
        assertEquals("t1", q.items[0].txnId)
        assertTrue(q.due(NOW + 99_000).isEmpty())
        assertEquals(30_00, q.pendingSpentPaise, "still drains the ring until a newer Today arrives")
        assertEquals(1, q.onToday(app.ledgerline.sync.TodayDto(asOf = NOW + 20_000)).items.size, "older Today doesn't include it")
        assertTrue(q.onToday(app.ledgerline.sync.TodayDto(asOf = NOW + 22_000)).items.isEmpty())
        assertTrue(q.expire(NOW + 21_000 + QuickAddQueue.CONFIRMED_TTL_MS + 1).items.isEmpty())
    }

    @Test
    fun rejectedAndDuplicateReplies() {
        var q = QuickAddQueue().enqueue(req("a"), NOW).enqueue(req("b", 50), NOW).release(NOW + 6_000)
        q = q.onReply(QuickAddReply(clientId = "a", status = QuickAddStatus.DUPLICATE), NOW)
        q = q.onReply(QuickAddReply(clientId = "b", status = QuickAddStatus.REJECTED, message = "Amount looks too large"), NOW)
        assertEquals(QuickAddQueue.Stage.CONFIRMED, q.items[0].stage)
        assertEquals("Amount looks too large", q.rejected.single().message)
        assertEquals(30_00, q.pendingSpentPaise, "rejected never counts")
        assertTrue(q.waiting.isEmpty())
        assertEquals(q, q.onReply(QuickAddReply(clientId = "zzz", status = QuickAddStatus.SAVED), NOW))
        assertEquals(q, q.onReply(QuickAddReply(clientId = "a", status = QuickAddStatus.UNKNOWN), NOW))
        assertTrue(q.dismiss("b").rejected.isEmpty())
        // A confirmed item ignores a late attempt record.
        assertEquals(QuickAddQueue.Stage.CONFIRMED, q.attempted("a", NOW, delivered = true).items[0].stage)
    }

    @Test
    fun creditsDoNotDrainAndQueueIsBounded() {
        val q = QuickAddQueue().enqueue(req("c", 100, WatchDirection.CREDIT), NOW)
        assertEquals(0, q.pendingSpentPaise)
        var big = QuickAddQueue()
        repeat(QuickAddQueue.MAX_ITEMS + 5) { big = big.enqueue(req("x$it"), NOW) }
        assertEquals(QuickAddQueue.MAX_ITEMS, big.items.size)
        assertEquals("x54", big.items.last().clientId)
    }

    @Test
    fun backoffCaps() {
        assertEquals(0, QuickAddQueue.backoff(0))
        assertEquals(5_000, QuickAddQueue.backoff(1))
        assertEquals(10_000, QuickAddQueue.backoff(2))
        assertEquals(300_000, QuickAddQueue.backoff(20))
        assertEquals(300_000, QuickAddQueue.backoff(Int.MAX_VALUE))
    }

    @Test
    fun survivesSerialization() {
        val q = QuickAddQueue().enqueue(req("a"), NOW).release(NOW + 6_000).attempted("a", NOW + 6_000, true)
        val json = Json { ignoreUnknownKeys = true }
        val text = json.encodeToString(QuickAddQueue.serializer(), q)
        assertEquals(q, json.decodeFromString(QuickAddQueue.serializer(), text))
        assertEquals(q, WatchCodec.decode(QuickAddQueue.serializer(), WatchCodec.encode(QuickAddQueue.serializer(), q)))
    }
}

class QuickAddModelTest {
    private val slice = AccountChoiceDto("acc_slice", "Slice")
    private val sbi = AccountChoiceDto("acc_sbi", "SBI")

    @Test
    fun picksComeFromHistoryThenDefaults() {
        val recent = RecentDto(items = listOf(
            TxnDto("1", WatchDirection.DEBIT, 118_00, "CAMPUS CANTEEN", Categories.FOOD, time = NOW - 1),
            TxnDto("2", WatchDirection.DEBIT, 76_00, "Campus Canteen", Categories.FOOD, time = NOW - 2),
            TxnDto("3", WatchDirection.DEBIT, 349_00, "Reliance Jio", Categories.BILLS, time = NOW - 3),
            TxnDto("4", WatchDirection.CREDIT, 9_000_00, "Stipend", Categories.INCOME, time = NOW - 4),
            TxnDto("5", WatchDirection.DEBIT, 10_00, "No category", null, time = NOW - 5),
        ))
        val picks = QuickAddModel.picks(recent)
        assertEquals("Campus", picks[0].label, "long payees shorten to the first word")
        assertEquals("Campus Canteen", picks[0].note)
        assertTrue(picks.none { it.label == "Reliance Jio" }, "paid once: not a quick pick")
        assertEquals("Chai", picks[1].label, "then the defaults")
        assertTrue(picks.none { it.label == "Stipend" })
        assertEquals(QuickAddModel.MAX_PICKS, picks.size)
        assertEquals(picks.map { it.label.lowercase() }.toSet().size, picks.size)
        assertEquals(QuickAddModel.DEFAULT_PICKS, QuickAddModel.picks(null))
    }

    @Test
    fun accountsCycleAndRequestsAreBuilt() {
        assertEquals(sbi, QuickAddModel.nextAccount(slice, listOf(slice, sbi)))
        assertEquals(slice, QuickAddModel.nextAccount(sbi, listOf(slice, sbi)))
        assertEquals(slice, QuickAddModel.nextAccount(null, listOf(slice, sbi)))
        assertNull(QuickAddModel.nextAccount(null, emptyList()))
        assertEquals(listOf(null), QuickAddModel.accounts(emptyList()))
        val r = QuickAddModel.request("c1", 30, QuickAddModel.DEFAULT_PICKS[0], slice, NOW)
        assertEquals(QuickAddRequest(clientId = "c1", amount = 30_00, category = Categories.FOOD, account = "acc_slice", note = "Chai", createdAt = NOW), r)
        assertNull(app.ledgerline.sync.WatchMapper.validate(r))
        assertEquals("Added ₹30 · Chai · Slice", QuickAddModel.confirmLine(30, QuickAddModel.DEFAULT_PICKS[0], slice))
    }

    @Test
    fun clientIdsAreUniqueAndShort() {
        val rnd = Random(7)
        val ids = (1..2_000).map { QuickAddModel.newClientId(NOW, rnd) }.toSet()
        assertEquals(2_000, ids.size)
        assertTrue(ids.all { it.length <= 64 && it.startsWith("w") })
        assertNotEquals(QuickAddModel.newClientId(NOW, Random(1)), QuickAddModel.newClientId(NOW, Random(2)))
    }

    @Test
    fun spokenQuickAddParses() {
        val accts = listOf(slice, sbi)
        assertEquals(SpokenQuickAdd.Parsed(250, "Chai", Categories.FOOD, slice), SpokenQuickAdd.parse("250 chai from Slice", accts))
        assertEquals(SpokenQuickAdd.Parsed(1299, "Flipkart", Categories.SHOPPING, sbi), SpokenQuickAdd.parse("₹1,299 flipkart on SBI", accts))
        assertEquals(SpokenQuickAdd.Parsed(60, "Auto", Categories.TRANSPORT, null), SpokenQuickAdd.parse("auto 60", accts))
        assertEquals(SpokenQuickAdd.Parsed(50, "Milk", Categories.GROCERIES, null), SpokenQuickAdd.parse("fifty rupees milk", accts))
        assertEquals(SpokenQuickAdd.Parsed(40, null, null, slice), SpokenQuickAdd.parse("rs 40 slice", accts))
        assertEquals(120, SpokenQuickAdd.parse("spent 120.50 at the canteen", accts)!!.rupees)
        assertNull(SpokenQuickAdd.parse("chai from slice", accts))
        assertNull(SpokenQuickAdd.parse("", accts))
        assertNull(SpokenQuickAdd.parse("0 chai", accts))
        assertNull(SpokenQuickAdd.parse("99999999 car", accts))
    }
}
