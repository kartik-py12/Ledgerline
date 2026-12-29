package app.ledgerline.wear.logic

import app.ledgerline.sync.AskFailure
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.WatchPaths
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Review finding 21 (kotlin-review.md): the watch gave up after 45 s of silence while the phone and
 * hub wait 180 s, dropped the real answer as late, and never told the phone to stop the Mac.
 */
class AskTimeoutTest {
    private val t0 = 1_766_000_000_000L

    private fun waiting(): AskState {
        val s = AskMachine.reduce(AskState.Idle(null), AskEvent.Heard("Can I buy the glasses?", "q1", t0))
        return AskMachine.reduce(s, AskEvent.Sent("q1", true, t0 + 500))
    }

    @Test
    fun theWatchOutwaitsThePhonesOwnDeadline() {
        assertTrue(AskMachine.ANSWER_DEADLINE_MS > WatchPaths.ASK_PHONE_DEADLINE_MS, "the phone's failed+timeout must reach the watch first")
        // A web-search answer: one progress event, then 2 minutes of quiet, then the answer.
        var s = AskMachine.reduce(waiting(), AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.PROGRESS, stage = "searching"), t0 + 3_000))
        s = AskMachine.reduce(s, AskEvent.Tick(t0 + 50_000))
        assertIs<AskState.Waiting>(s, "45 s of quiet is not a timeout any more")
        assertEquals("Still working on your Mac", (s as AskState.Waiting).line, "the owner sees it is slow, not stuck")
        s = AskMachine.reduce(s, AskEvent.Tick(t0 + 170_000))
        s = AskMachine.reduce(s, AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.ANSWER, speech = "₹260 a day gets them by 18 May."), t0 + 175_000))
        assertIs<AskState.Answered>(s, "the real answer is shown, not dropped as late")
    }

    @Test
    fun givingUpLocallyNamesTheAskToCancel() {
        val s = AskMachine.reduce(waiting(), AskEvent.Tick(t0 + AskMachine.ANSWER_DEADLINE_MS + 1))
        val f = assertIs<AskState.Failed>(s)
        assertEquals(AskFailure.TIMEOUT, f.reason)
        assertEquals("q1", f.abandonedRequestId, "the screen sends /ledgerline/ask/cancel for it")
        val stuck = AskMachine.reduce(AskState.Idle(null), AskEvent.Heard("hi", "q2", t0))
        assertEquals("q2", (AskMachine.reduce(stuck, AskEvent.Tick(t0 + AskMachine.SEND_TIMEOUT_MS + 1)) as AskState.Failed).abandonedRequestId)
    }

    @Test
    fun aFailureFromThePhoneNeedsNoCancel() {
        val s = AskMachine.reduce(waiting(), AskEvent.Reply(AskReply(requestId = "q1", status = AskStatus.FAILED, failure = AskFailure.TIMEOUT), t0 + 181_000))
        assertNull((s as AskState.Failed).abandonedRequestId, "the phone already cancelled it on the Mac")
    }

    @Test
    fun restingStatesAreNotErrorsAndDontOfferAPointlessRetry() {
        val asleep = AskMachine.failure("q", AskFailure.MAC_ASLEEP, null, false, t0)
        assertFalse(asleep.alert); assertFalse(asleep.canRetry); assertTrue(asleep.offersLocal); assertTrue(asleep.canAskLater)
        val resting = AskMachine.failure(null, AskFailure.USAGE_LIMITED, t0 + 3_600_000, false, t0)
        assertFalse(resting.alert); assertFalse(resting.canRetry); assertTrue(resting.offersLocal)
        val limit = AskMachine.failure(null, AskFailure.BUDGET_PAUSED, null, false, t0)
        assertFalse(limit.alert); assertFalse(limit.canRetry); assertTrue(limit.offersLocal)
        val timeout = AskMachine.failure("q", AskFailure.TIMEOUT, null, false, t0)
        assertTrue(timeout.alert); assertTrue(timeout.canRetry)
        val busy = AskMachine.failure("q", AskFailure.BUSY, null, false, t0)
        assertFalse(busy.alert); assertTrue(busy.canRetry)
        val auth = AskMachine.failure(null, AskFailure.AUTH_NEEDED, null, false, t0)
        assertTrue(auth.alert); assertFalse(auth.canRetry, "nothing changes until it is fixed on the Mac")
    }
}
