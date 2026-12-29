package app.ledgerline.parse.email

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull

class GmailSyncTest {
    private val day = 86_400_000L
    private val now = 1_798_436_700_000L
    private val cfg = GmailSyncConfig(senders = listOf("bank.example"), bootstrapDays = 30)

    @Test fun aRunThatHitsItsFetchCapKeepsTheRestForNextRun() {
        // Review finding 14: 250 new mails, 200 fetched; the historyId moved on and 50 were lost.
        val listed = (1..250).map { "m$it" }
        val s0 = GmailSyncState(historyId = "100")
        val b1 = GmailSyncPlanner.batch(s0, listed, 200)
        assertEquals(200, b1.fetch.size)
        val s1 = GmailSyncPlanner.afterSuccess(s0, b1.fetch, "200", now, rest = b1.rest)
        assertEquals("200", s1.historyId, "the rest is saved, so the historyId may move on")
        assertEquals((201..250).map { "m$it" }, s1.backlog)
        // Next run lists 3 newer mails: the backlog goes first, nothing is fetched twice.
        val b2 = GmailSyncPlanner.batch(s1, listOf("m249", "n1", "n2", "n3"), 200)
        assertEquals((201..250).map { "m$it" } + listOf("n1", "n2", "n3"), b2.fetch)
        val s2 = GmailSyncPlanner.afterSuccess(s1, b2.fetch, "210", now, rest = b2.rest)
        assertEquals(emptyList(), s2.backlog)
    }

    @Test fun aListingCutShortByThePageCapDoesNotMoveTheHistoryId() {
        val s0 = GmailSyncState(historyId = "100")
        val s1 = GmailSyncPlanner.afterSuccess(s0, listOf("a"), "500", now, listComplete = false)
        assertEquals("100", s1.historyId)
        assertEquals(listOf("a"), s1.recentIds)
    }

    @Test fun firstRunIsFullBootstrap() {
        val p = assertIs<SyncPlan.Full>(GmailSyncPlanner.plan(GmailSyncState(), now, cfg))
        assertEquals("from:(bank.example) newer_than:30d -in:chats", p.query)
    }

    @Test fun withHistoryIdIsIncremental() =
        assertEquals(SyncPlan.Incremental("12345"), GmailSyncPlanner.plan(GmailSyncState(historyId = "12345"), now, cfg))

    @Test fun expiredHistoryFallsBackToGapDays() {
        val s = GmailSyncPlanner.afterHistoryExpired(GmailSyncState(historyId = "1", lastSuccessAt = now - 2 * day - 1000))
        assertNull(s.historyId)
        val p = assertIs<SyncPlan.Full>(GmailSyncPlanner.plan(s, now, cfg))
        assertEquals("from:(bank.example) newer_than:4d -in:chats", p.query)
    }

    @Test fun gapCappedAtBootstrap() {
        val p = assertIs<SyncPlan.Full>(GmailSyncPlanner.plan(GmailSyncState(lastSuccessAt = now - 90 * day), now, cfg))
        assertEquals("from:(bank.example) newer_than:30d -in:chats", p.query)
    }

    @Test fun disabledWithoutSenders() =
        assertEquals(SyncPlan.Disabled, GmailSyncPlanner.plan(GmailSyncState(), now, GmailSyncConfig(senders = emptyList())))

    @Test fun newIdsSkipsSeenAndRepeats() =
        assertEquals(listOf("c", "d"), GmailSyncPlanner.newIds(GmailSyncState(recentIds = listOf("a", "b")), listOf("a", "c", "c", "b", "d")))

    @Test fun successKeepsLargestHistoryIdAndResetsFailures() {
        val s = GmailSyncPlanner.afterSuccess(GmailSyncState(historyId = "900", consecutiveFailures = 3), listOf("x"), "1000", now)
        assertEquals("1000", s.historyId); assertEquals(0, s.consecutiveFailures); assertEquals(now, s.lastSuccessAt)
        assertEquals("1000", GmailSyncPlanner.afterSuccess(s, emptyList(), "999", now).historyId)
    }

    @Test fun recentIdsCapped() {
        val ids = List(1500) { "m$it" }
        val s = GmailSyncPlanner.afterSuccess(GmailSyncState(), ids, null, now)
        assertEquals(GmailSyncState.MAX_RECENT, s.recentIds.size)
        assertEquals("m1499", s.recentIds.last())
    }

    @Test fun backoffDoublesAndCaps() {
        var s = GmailSyncState()
        val seen = mutableListOf<Long>()
        repeat(6) { seen += GmailSyncPlanner.backoffMinutes(s); s = GmailSyncPlanner.afterFailure(s) }
        assertEquals(listOf(15L, 30L, 60L, 120L, 240L, 240L), seen)
    }

    @Test fun historyIdComparisonIsNumeric() {
        assertEquals("10000", GmailSyncPlanner.maxHistoryId("9999", "10000"))
        assertEquals("5", GmailSyncPlanner.maxHistoryId("5", "abc"))
    }
}
