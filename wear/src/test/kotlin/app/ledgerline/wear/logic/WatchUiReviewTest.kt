package app.ledgerline.wear.logic

import app.ledgerline.core.category.Categories
import app.ledgerline.sync.AccountChoiceDto
import app.ledgerline.sync.AffordReply
import app.ledgerline.sync.GoalDto
import app.ledgerline.sync.GoalsDto
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.TxnDto
import app.ledgerline.sync.WatchDirection
import app.ledgerline.sync.WatchLane
import app.ledgerline.sync.WatchTxnStatus
import app.ledgerline.sync.WishDto
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Watch items of ui-review.md (findings 4, 5, 28, 29, 33) on the pure models the faces draw. */
class WatchUiReviewTest {
    private val f = WatchFormat.IST
    private val now = 1_797_775_200_000L // 20 Dec 2026, 19:30 IST

    // ---- finding 4: the over-budget ring empties --------------------------------------------

    @Test
    fun overBudgetRingIsTheEmptyTrackPlusATangerineArc() {
        val over = RingModel.arcs(leftFraction = 0f, overFraction = 0.12f)
        assertEquals(listOf(RingArc(RingArc.Role.TRACK, 360f), RingArc(RingArc.Role.OVER, 360f * 0.12f)), over)
        assertTrue(over.none { it.role == RingArc.Role.LEFT }, "no lime when over: a full lime ring reads 'plenty left'")
        assertEquals(listOf(RingArc(RingArc.Role.TRACK, 360f), RingArc(RingArc.Role.LEFT, 180f)), RingModel.arcs(0.5f, 0f))
        assertEquals(listOf(RingArc(RingArc.Role.TRACK, 360f)), RingModel.arcs(0f, 0f), "nothing left, not over: the bare track")
        assertEquals(360f, RingModel.arcs(0f, 3f)[1].sweepDeg, "overspend past a whole day caps at one turn")
    }

    @Test
    fun overHeroUsesTheRealMinus() {
        val ui = TodayModel.of(TodayDto(date = "2026-12-20", safeToSpend = 484_59, spent = 544_00, left = -59_41, asOf = now), now, true, fmt = f)
        assertEquals("\u2212", ui.hero.sign)
        assertEquals("\u2212₹59.41", ui.hero.text)
        assertEquals(0f, ui.leftFraction)
    }

    // ---- finding 5: no truncated lists ------------------------------------------------------

    @Test
    fun goalLinesUseWholeRupeesWithThePercentForTheArcAndTheDateApart() {
        val g = GoalsModel.goal(GoalDto("g2", "Goa trip", target = 15_000_00, saved = 8_039_13, percent = 53, targetDate = "2027-03-01"), f)
        assertEquals("₹8,039 of ₹15,000", g.detail, "saved rounds down, no paise on a goal")
        assertEquals("by 1 Mar", g.dateLine)
        assertEquals("53%", g.percentText)
        assertNull(GoalsModel.goal(GoalDto("g3", "Emergency fund", target = 50_000_00, saved = 12_000_00, percent = 24), f).dateLine)
    }

    @Test
    fun wishesComeBuyNowFirstInWholeRupees() {
        val dto = GoalsDto(wishes = listOf(
            WishDto("w1", "Smart glasses", 44_300_00, lane = WatchLane.PLAN, dailySetAside = 259_59, readyBy = "2027-05-18"),
            WishDto("w2", "Keyboard", 6_500_00, lane = WatchLane.SOMEDAY),
            WishDto("w3", "Noise-cancelling earbuds", 2_999_50, lane = WatchLane.BUY_NOW),
            WishDto("w4", "Desk lamp", 900_00, lane = WatchLane.PLAN, dailySetAside = 30_00, readyBy = "2027-01-20"),
        ))
        val w = GoalsModel.wishes(dto, f)
        assertEquals(listOf("w3", "w1", "w4", "w2"), w.map { it.id }, "Buy now, then Plan, then Someday; most wanted first within a lane")
        assertEquals("₹3,000", w[0].priceText)
        assertEquals("BUY NOW", w[0].stamp)
        assertEquals("₹260 a day → yours by 18 May", w[1].note, "the same rounding as the phone's planner")
        assertEquals(listOf("w3", "w1", "w4", "w2"), GoalsModel.orderedWishes(dto.wishes).map { it.id }, "the Wear list taps the same order")
    }

    @Test
    fun queuedRowsSayNotSyncedYetAndDetailBreaksByItem() {
        val req = QuickAddRequest(clientId = "c1", amount = 30_00, category = Categories.FOOD, note = "Chai", createdAt = now - 60_000)
        val q = QuickAddQueue().enqueue(req, now - 60_000).release(now)
        val row = RecentModel.lines(RecentDto(), q.items, now, f).filterIsInstance<RecentLine.Row>().single()
        assertEquals("Not synced yet", row.tag)
        assertTrue(row.waiting)
        val t = TxnDto("t1", WatchDirection.DEBIT, 118_00, "CAMPUS CANTEEN", Categories.FOOD, "Food & drinks", account = "Slice", time = now - 60_000, status = WatchTxnStatus.CONFIRMED)
        val r = RecentModel.row(t, false, now, f)
        assertEquals(listOf("7:29 PM", "Food & drinks", "Slice"), r.detailParts, "one item per line on the detail screen: no dangling '·'")
        val pending = TodayModel.of(TodayDto(date = "2026-12-20", safeToSpend = 484_59, left = 290_59, asOf = now), now, true, 30_00, 1, f)
        assertEquals("₹30 not synced yet", pending.pendingNote)
    }

    // ---- finding 28: one number format on "Can I buy it?" -----------------------------------

    @Test
    fun affordAnswerShowsOneFormatAndNoRepeatedReason() {
        val ui = GoalsModel.afford(AffordReply(
            requestId = "a", item = "Smart glasses", price = 44_300_00, lane = WatchLane.PLAN, dailySetAside = 259_59,
            readyBy = "2027-05-18", safeAfter = 208_84, reason = "Set aside ₹260 a day and it's yours by 18 May. Today's spending room would be ₹209.",
        ), f)
        assertEquals("₹260 a day → yours by 18 May", ui.headline)
        assertEquals("Today's room → ₹209", ui.roomLine)
        assertNull(ui.reason, "the reason repeats the same numbers in another format")
        val someday = GoalsModel.afford(AffordReply(lane = WatchLane.SOMEDAY, shortfall = 5_000_49, reason = "Nothing has been left over lately."), f)
        assertEquals("₹5,000 short", someday.headline)
        assertEquals("Nothing has been left over lately.", someday.reason, "Someday keeps its why")
    }

    // ---- finding 30 and kotlin-review 22: resting is not an error; a revoked pairing says so ----

    @Test
    fun aRestingMacIsAHollowDotNotAnAlert() {
        val resting = MacStatusModel.of(app.ledgerline.sync.MacDto(app.ledgerline.sync.HubState.USAGE_LIMITED, until = now + 3_600_000), now, f)
        assertEquals(MacStatus.Dot.HOLLOW, resting.dot)
        assertEquals(MacStatus.Dot.HOLLOW, MacStatusModel.of(app.ledgerline.sync.MacDto(app.ledgerline.sync.HubState.BUDGET_PAUSED), now, f).dot)
        assertEquals(MacStatus.Dot.ALERT, MacStatusModel.of(app.ledgerline.sync.MacDto(app.ledgerline.sync.HubState.AUTH_NEEDED), now, f).dot, "a fix on the Mac is a real problem")
    }

    @Test
    fun aRevokedPairingAsksToPairAgain() {
        val r = AskMachine.failure("q", app.ledgerline.sync.AskFailure.REVOKED, null, false, now, f)
        assertEquals("This Mac forgot this phone. Pair again in the phone app", r.message)
        assertTrue(r.alert)
        assertEquals(false, r.canRetry, "retrying can't work until it is paired again")
    }

    // ---- finding 29: quick add chips ---------------------------------------------------------

    @Test
    fun accountChipSaysFromAndPicksAreSmallEverydayPayees() {
        assertEquals("from Slice", QuickAddModel.accountLabel(AccountChoiceDto("acc_slice", "Slice")))
        assertEquals("from default", QuickAddModel.accountLabel(null))
        val recent = RecentDto(items = listOf(
            TxnDto("1", WatchDirection.DEBIT, 1_299_00, "Flipkart", Categories.SHOPPING, time = now - 1),
            TxnDto("2", WatchDirection.DEBIT, 2_450_00, "Reliance Digital", Categories.SHOPPING, time = now - 2),
            TxnDto("3", WatchDirection.DEBIT, 40_00, "Chai Point Corner", Categories.FOOD, time = now - 3),
            TxnDto("4", WatchDirection.DEBIT, 30_00, "CHAI POINT CORNER", Categories.FOOD, time = now - 4),
            TxnDto("5", WatchDirection.DEBIT, 60_00, "Rapido", Categories.TRANSPORT, time = now - 5),
        ))
        val picks = QuickAddModel.picks(recent)
        assertEquals(QuickAddModel.MAX_PICKS, picks.size)
        assertEquals("Chai", picks[0].label, "a repeated small payee comes first, labelled by its first word")
        assertTrue(picks.none { it.label in setOf("Flipkart", "Reliance", "Rapido") }, "no big or one-off merchants: ${picks.map { it.label }}")
    }
}
