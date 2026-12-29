package app.ledgerline.wear.logic

import app.ledgerline.core.category.Categories
import app.ledgerline.sync.AffordReply
import app.ledgerline.sync.AskFailure
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.CaptureDto
import app.ledgerline.sync.GoalDto
import app.ledgerline.sync.GoalsDto
import app.ledgerline.sync.HubState
import app.ledgerline.sync.MacDto
import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.QuickAddStatus
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.TxnDto
import app.ledgerline.sync.WatchCaptureMode
import app.ledgerline.sync.WatchDirection
import app.ledgerline.sync.WatchLane
import app.ledgerline.sync.WatchTxnStatus
import app.ledgerline.sync.WishDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AskMachineTest {
    private fun sending(): AskState {
        var s: AskState = AskMachine.initial(MacDto(HubState.CONNECTED_LAN), NOW)
        s = AskMachine.reduce(s, AskEvent.StartListening)
        assertEquals(AskState.Listening, s)
        return AskMachine.reduce(s, AskEvent.Heard("  how much on food  ", "q1", NOW))
    }

    @Test
    fun happyPathWithProgressQueueAndAnswer() {
        var s = sending()
        assertEquals(AskState.Sending("q1", "how much on food", NOW), s)
        s = AskMachine.reduce(s, AskEvent.Sent("q1", true, NOW + 100))
        assertIs<AskState.Waiting>(s); assertEquals("Thinking on your Mac", s.line)
        s = AskMachine.reduce(s, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.QUEUED, position = 2), NOW + 500))
        assertEquals("Answering 2 questions first", (s as AskState.Waiting).line)
        s = AskMachine.reduce(s, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.PROGRESS, stage = "searching"), NOW + 900))
        assertEquals("Checking prices", (s as AskState.Waiting).line)
        s = AskMachine.reduce(s, AskEvent.Reply(AskReply(requestId = "other", status = AskStatus.ANSWER, speech = "nope"), NOW + 950))
        assertIs<AskState.Waiting>(s, "replies for other questions are ignored")
        s = AskMachine.reduce(s, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.ANSWER, speech = "About ₹1,400.", title = "Food"), NOW + 2_000))
        assertIs<AskState.Answered>(s)
        assertEquals("About ₹1,400.", s.speech)
        assertEquals(AskMachine.initial(null, NOW).copy(hint = null), AskMachine.reduce(s, AskEvent.Reset))
    }

    @Test
    fun answerWithoutSpeechSpeaksTheTitle() {
        var s = AskMachine.reduce(sending(), AskEvent.Sent("q1", true, NOW))
        s = AskMachine.reduce(s, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.ANSWER, speech = " ", title = "Food: ₹1,400"), NOW))
        assertEquals("Food: ₹1,400", (s as AskState.Answered).speech)
    }

    @Test
    fun phoneUnreachableAndTimeouts() {
        val s = sending()
        assertEquals(AskFailure.PHONE_ERROR, (AskMachine.reduce(s, AskEvent.Sent("q1", false, NOW)) as AskState.Failed).reason)
        assertEquals(s, AskMachine.reduce(s, AskEvent.Tick(NOW + 5_000)))
        assertEquals(AskFailure.PHONE_ERROR, (AskMachine.reduce(s, AskEvent.Tick(NOW + 16_000)) as AskState.Failed).reason)
        var w = AskMachine.reduce(s, AskEvent.Sent("q1", true, NOW))
        w = AskMachine.reduce(w, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.PROGRESS), NOW + 40_000))
        assertIs<AskState.Waiting>(AskMachine.reduce(w, AskEvent.Tick(NOW + 86_000)), "the phone's own deadline hasn't passed")
        assertEquals(AskFailure.TIMEOUT, (AskMachine.reduce(w, AskEvent.Tick(NOW + AskMachine.ANSWER_DEADLINE_MS + 1)) as AskState.Failed).reason)
        val unknown = AskMachine.reduce(w, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.UNKNOWN), NOW + 85_000))
        assertIs<AskState.Waiting>(AskMachine.reduce(unknown, AskEvent.Tick(NOW + 100_000)), "an unknown status still counts as a sign of life")
    }

    @Test
    fun failuresMapToCopy() {
        val w = AskMachine.reduce(sending(), AskEvent.Sent("q1", true, NOW))
        val asleep = AskMachine.reduce(w, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.FAILED, failure = AskFailure.MAC_ASLEEP), NOW)) as AskState.Failed
        assertEquals("Mac asleep · ask later?", asleep.message)
        assertTrue(asleep.canAskLater)
        val queued = AskMachine.failure("q", AskFailure.MAC_ASLEEP, null, queuedForLater = true, now = NOW)
        assertEquals(false, queued.canAskLater)
        assertEquals("AI resting until 9:30 PM", AskMachine.failure(null, AskFailure.USAGE_LIMITED, NOW + 2 * HOUR, false, NOW).message)
        assertEquals("AI resting for now", AskMachine.failure(null, AskFailure.USAGE_LIMITED, null, false, NOW).message)
        for (f in AskFailure.entries) assertTrue(AskMachine.failure(null, f, null, false, NOW).message.isNotBlank())
    }

    @Test
    fun guardsAndPreflight() {
        val s = sending()
        assertEquals(s, AskMachine.reduce(s, AskEvent.StartListening), "one question at a time")
        assertEquals(AskState.Idle("Didn't catch that"), AskMachine.reduce(AskState.Listening, AskEvent.Heard(" ", "q2", NOW)))
        assertEquals(AskState.Idle(null), AskMachine.reduce(AskState.Listening, AskEvent.VoiceCancelled))
        val answered = AskState.Answered("q0", "x", AskReply(), null)
        assertEquals(answered, AskMachine.reduce(answered, AskEvent.Reply(AskReply(requestId = "q0", status = AskStatus.ANSWER), NOW)), "late replies after an answer do nothing")
        assertEquals(AskFailure.NOT_SET_UP, AskMachine.preflight(MacDto(HubState.NOT_SET_UP), NOW)!!.reason)
        assertEquals(AskFailure.USAGE_LIMITED, AskMachine.preflight(MacDto(HubState.USAGE_LIMITED, until = NOW + HOUR), NOW)!!.reason)
        assertNull(AskMachine.preflight(MacDto(HubState.USAGE_LIMITED, until = NOW - 1), NOW), "limit passed: try")
        assertNull(AskMachine.preflight(MacDto(HubState.MAC_UNREACHABLE), NOW), "asleep still sends: the phone can queue it")
        assertNull(AskMachine.preflight(null, NOW))
        assertEquals("Home Wi-Fi", AskMachine.initial(MacDto(HubState.CONNECTED_LAN), NOW).hint)
    }

    @Test
    fun affordMachine() {
        var s = AffordMachine.ask("a1", "Earbuds", 12_999_00, NOW)
        assertEquals(s, AffordMachine.sent(s, "a1", true))
        assertIs<AffordState.Failed>(AffordMachine.sent(s, "a1", false))
        assertEquals(s, AffordMachine.reply(s, AffordReply(requestId = "zz")))
        assertEquals(s, AffordMachine.tick(s, NOW + 5_000))
        assertIs<AffordState.Failed>(AffordMachine.tick(s, NOW + 13_000))
        assertIs<AffordState.Failed>(AffordMachine.reply(s, AffordReply(requestId = "a1", ok = false)))
        s = AffordMachine.reply(s, AffordReply(requestId = "a1", lane = WatchLane.BUY_NOW, item = "Earbuds"))
        assertIs<AffordState.Answer>(s)
    }
}

class ListModelsTest {
    private val f = WatchFormat.IST
    private val names = Categories.defaults.associate { it.id to it.name }
    private val recent = RecentDto(items = listOf(
        TxnDto("t1", WatchDirection.DEBIT, 118_00, "CAMPUS CANTEEN", Categories.FOOD, "Food & drinks", account = "Slice", time = NOW - 10 * HOUR + 13 * MIN, status = WatchTxnStatus.CONFIRMED),
        TxnDto("t2", WatchDirection.CREDIT, 500_00, "Asha Verma", Categories.PEOPLE, "People", time = NOW - 11 * HOUR, status = WatchTxnStatus.CONFIRMED),
        TxnDto("t3", WatchDirection.DEBIT, 1_299_00, "Flipkart", Categories.SHOPPING, "Shopping", time = NOW - 50 * HOUR, status = WatchTxnStatus.FAILED),
        TxnDto("t4", WatchDirection.DEBIT, 76_00, "SBI", null, null, time = NOW - 26 * HOUR, status = WatchTxnStatus.PENDING, needsReview = true),
    ))

    @Test
    fun recentGroupsByDayWithTotals() {
        val lines = RecentModel.lines(recent, emptyList(), NOW, f, names, todaySpent = 194_00)
        assertEquals(RecentLine.Header("Today · ₹194"), lines[0])
        val r1 = lines[1] as RecentLine.Row
        assertEquals("Campus Canteen", r1.payee)
        assertEquals("CC", r1.monogram)
        assertEquals("9:43", r1.time)
        assertEquals("₹118", r1.amount)
        assertEquals("9:43 AM · Food & drinks · Slice", r1.detail)
        val credit = lines[2] as RecentLine.Row
        assertEquals("+₹500", credit.amount); assertTrue(credit.credit)
        assertEquals(RecentLine.Header("Yesterday · ₹76"), lines[3])
        val review = lines[4] as RecentLine.Row
        assertEquals("SBI", review.payee, "short all-caps names stay")
        assertEquals("needs review", review.tag)
        assertTrue(review.detail.contains("Needs a category"))
        assertEquals(RecentLine.Header("Fri · no spend"), lines[5], "failed payments are not spending")
        val failed = lines[6] as RecentLine.Row
        assertTrue(failed.struck); assertEquals("DECLINED", failed.tag); assertEquals("Fri", failed.time)
    }

    @Test
    fun emptyAndNoTodayRows() {
        assertEquals(listOf(RecentLine.Header("Today · ₹0"), RecentLine.Empty("No payments today.")), RecentModel.lines(null, emptyList(), NOW, f))
        val old = RecentDto(items = recent.items.drop(2))
        val lines = RecentModel.lines(old, emptyList(), NOW, f)
        assertEquals(RecentLine.Header("Today · ₹0"), lines[0])
        assertIs<RecentLine.Empty>(lines[1])
    }

    @Test
    fun queuedQuickAddsShowOnTopUntilThePhoneListsThem() {
        val req = QuickAddRequest(clientId = "c1", amount = 30_00, category = Categories.FOOD, note = "Chai", createdAt = NOW - MIN)
        var q = QuickAddQueue().enqueue(req, NOW - MIN).release(NOW)
        val lines = RecentModel.lines(recent, q.items, NOW, f, names)
        val top = lines[1] as RecentLine.Row
        assertEquals("Chai", top.payee); assertTrue(top.waiting); assertEquals("Not synced yet", top.tag)
        q = q.onReply(QuickAddReply(clientId = "c1", status = QuickAddStatus.SAVED, txnId = "t9"), NOW)
        val confirmed = RecentModel.lines(recent, q.items, NOW, f, names)[1] as RecentLine.Row
        assertEquals(false, confirmed.waiting, "confirmed but not yet in the phone's list: shown, not waiting")
        val withRow = recent.copy(items = listOf(TxnDto("t9", WatchDirection.DEBIT, 30_00, "Chai", time = NOW - MIN, status = WatchTxnStatus.CONFIRMED)) + recent.items)
        val after = RecentModel.lines(withRow, q.items, NOW, f, names).filterIsInstance<RecentLine.Row>()
        assertEquals(1, after.count { it.payee == "Chai" }, "no duplicate once the phone lists it")
        val rejected = q.onReply(QuickAddReply(clientId = "c1", status = QuickAddStatus.REJECTED), NOW)
        assertTrue(RecentModel.lines(recent, rejected.items, NOW, f).filterIsInstance<RecentLine.Row>().none { it.payee == "Chai" })
    }

    @Test
    fun namesAndMonograms() {
        assertEquals("Chai Point Corner", RecentModel.titleCase("CHAI  POINT corner"))
        assertEquals("•", RecentModel.monogram("—"))
        assertEquals("FL", RecentModel.monogram("Flipkart"))
        assertEquals("RJ", RecentModel.monogram("Reliance Jio"))
    }

    @Test
    fun goalsWishesAndAfford() {
        val dto = GoalsDto(
            goals = listOf(GoalDto("g1", "Laptop fund", target = 90_000_00, saved = 33_655_00, percent = 37, targetDate = "2027-05-01")),
            wishes = listOf(
                WishDto("w1", "Earbuds", 12_999_00, lane = WatchLane.BUY_NOW, reason = "Fits."),
                WishDto("w2", "Smart glasses", 44_300_00, lane = WatchLane.PLAN, dailySetAside = 260_00, readyBy = "2027-05-18", reason = "Set aside"),
                WishDto("w3", "Keyboard", 6_500_00, lane = WatchLane.SOMEDAY, reason = "At ₹2 a day left over, ₹6,500 is about 120 months away."),
                WishDto("w4", "Lamp", 900_00, lane = WatchLane.SOMEDAY, reason = "about 20 months away"),
            ),
        )
        val g = GoalsModel.goals(dto, f).single()
        assertEquals("₹33,655 of ₹90,000", g.detail)
        assertEquals("by 1 May", g.dateLine)
        assertEquals(0.37f, g.fraction)
        val w = GoalsModel.wishes(dto, f)
        assertEquals("Buy now", w[0].laneText)
        assertEquals("₹260 a day → yours by 18 May", w[1].note)
        assertEquals("Years away at today's pace", w[2].note)
        assertEquals("Someday", w[3].note)
        val ui = GoalsModel.afford(AffordReply(requestId = "a", item = "Smart glasses", price = 44_300_00, lane = WatchLane.PLAN, dailySetAside = 259_59, readyBy = "2027-05-18", safeAfter = 208_84, reason = "r"), f)
        assertEquals("Smart glasses · ₹44,300", ui.title)
        assertEquals("₹260 a day → yours by 18 May", ui.headline)
        assertEquals("Today's room → ₹209", ui.roomLine)
        assertEquals("₹5,000 short", GoalsModel.afford(AffordReply(lane = WatchLane.SOMEDAY, shortfall = 5_000_00), f).headline)
        assertEquals("Yes. It fits.", GoalsModel.afford(AffordReply(lane = WatchLane.BUY_NOW), f).headline)
    }
}

class GlanceModelsTest {
    private val dto = TodayDto(date = "2026-12-20", safeToSpend = 484_59, spent = 194_00, left = 290_59, captureState = CaptureDto(WatchCaptureMode.ON), macState = MacDto(HubState.CONNECTED_LAN), asOf = NOW)

    @Test
    fun complication() {
        val c = ComplicationModel.of(dto, NOW)
        assertEquals("₹290", c.text); assertEquals("left", c.title)
        assertEquals(290.59f, c.value, 0.001f); assertEquals(0f, c.min); assertEquals(484.59f, c.max, 0.001f)
        val over = ComplicationModel.of(dto.copy(left = -62_00), NOW)
        assertEquals("${M}₹62", over.text); assertEquals("over", over.title); assertEquals(0f, over.value); assertTrue(over.over)
        assertEquals("old", ComplicationModel.of(dto, NOW + 6 * HOUR).title)
        assertEquals("₹–", ComplicationModel.of(null, NOW).text)
        val zero = ComplicationModel.of(dto.copy(safeToSpend = 0, left = 0), NOW)
        assertTrue(zero.max > zero.min, "range never collapses")
        assertEquals("₹240", ComplicationModel.of(dto, NOW, pendingSpent = 50_00).text)
    }

    @Test
    fun tile() {
        val t = TileModel.of(dto, NOW, true)
        assertEquals("₹290", t.centre); assertEquals("left today", t.caption)
        assertEquals("Capturing", t.captureLine); assertTrue(t.askVisible)
        val paused = TileModel.of(dto.copy(captureState = CaptureDto(WatchCaptureMode.PAUSED, NOW + HOUR)), NOW, true)
        assertTrue(paused.paused); assertEquals("Paused · tap to resume", paused.captureLine)
        assertEquals(false, TileModel.of(dto.copy(macState = MacDto(HubState.NOT_SET_UP)), NOW, true).askVisible)
        val loading = TileModel.of(null, NOW, false)
        assertTrue(loading.loading); assertEquals(false, loading.askVisible)
        val over = TileModel.of(dto.copy(left = -62_00), NOW, true)
        assertEquals("${M}₹62", over.centre); assertEquals("over today", over.caption)
        assertNotNull(TileModel.of(dto, NOW + 3 * HOUR, false).stale)
    }
}
