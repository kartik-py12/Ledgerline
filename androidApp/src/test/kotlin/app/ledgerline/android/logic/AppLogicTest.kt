package app.ledgerline.android.logic

import app.ledgerline.android.watch.AffordReply
import app.ledgerline.android.watch.AskReply
import app.ledgerline.android.watch.CaptureView
import app.ledgerline.android.watch.QuickAdd
import app.ledgerline.android.watch.QuickAddReply
import app.ledgerline.android.watch.WatchActions
import app.ledgerline.android.watch.WatchCodec
import app.ledgerline.android.watch.WatchHub
import app.ledgerline.android.watch.WatchMessageHandler
import app.ledgerline.android.watch.WatchPaths
import app.ledgerline.android.watch.WatchPayloads
import app.ledgerline.android.watch.WatchRecent
import app.ledgerline.android.watch.WatchToday
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.sample.SampleData
import app.ledgerline.hub.Answer
import app.ledgerline.hub.AnswerDisplay
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.AskMode
import app.ledgerline.hub.HubStatus
import app.ledgerline.hub.HubUiState
import app.ledgerline.parse.ParsedEvidence
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

class AppLogicTest {
    private val month = SampleData.month()
    private val book = month.book()
    private val now = month.now
    private val exec = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val writer = LedgerWriter({ book }, scope, exec.asCoroutineDispatcher())
    private val mapper = ReplicaMapper(ByteArray(32) { 7 })

    @After fun tearDown() { scope.cancel(); exec.shutdownNow() }

    private fun manual(i: Int, amount: Long = 12_300) = Evidence(
        id = "ev_t$i", source = Source.MANUAL, sourceRef = "test:$i", direction = Direction.DEBIT, amountPaise = amount,
        accountHint = null, counterpartyRaw = "Test Shop $i", vpa = null, utr = null, occurredAt = now - i * 3_600_000L, seenAt = now,
        parserVersion = "manual/test@1",
    )

    @Test fun writerIngestsFromManyThreadsOneAtATimeAndAnnouncesOnce() = runBlocking {
        val before = writer.read { it.ledger.transactions().size }
        val v0 = writer.version.value
        val threads = (1..8).map { t -> Thread { repeat(25) { i -> writer.submit(ParsedEvidence(manual(t * 100 + i, 1000L + t * 100 + i), 1.0, "test")) } } }
        threads.forEach { it.start() }; threads.forEach { it.join() }
        writer.submit(manual(101, 1101)) // duplicate of thread 1's first
        val after = writer.read { it.ledger.transactions().size }
        assertEquals(before + 200, after)
        withTimeout(2_000) { writer.version.first { it > v0 } }
        val s = writer.stats.value
        assertEquals(201, s.received)
        assertEquals(1, s.duplicates)
        assertEquals(0, s.failed)
        // The store was written through: a fresh book over the same store rebuilds the same rows.
        assertEquals(after, app.ledgerline.core.store.LedgerBook(book.store).ledger.transactions().size)
    }

    @Test fun replicaIsMinimisedAndCarriesThePlan() {
        val r = mapper.map(book, now)
        val s = r.snapshot
        assertTrue(s.transactions.isNotEmpty())
        val all = s.entities().values.flatMap { it.values }.joinToString("\n") + s.planJson()
        // No ledger ids, VPAs, UTR-like digit runs or masked accounts from the sample month.
        val ledgerIds = book.ledger.transactions().map { it.id }
        ledgerIds.forEach { assertFalse("leaks ledger id $it", all.contains(it)) }
        book.ledger.transactions().mapNotNull { it.vpa }.forEach { assertFalse("leaks $it", all.contains(it)) }
        book.ledger.transactions().mapNotNull { it.utr }.forEach { assertFalse("leaks $it", all.contains(it)) }
        assertFalse(all.contains("@ok"))
        // No text value carries a long digit run (numbers are amounts and times, never inside strings).
        val strings = mutableListOf<String>()
        fun walk(e: kotlinx.serialization.json.JsonElement) {
            when (e) {
                is kotlinx.serialization.json.JsonObject -> e.filterKeys { !it.endsWith("id", ignoreCase = true) }.values.forEach(::walk) // ids are opaque hex
                is kotlinx.serialization.json.JsonArray -> e.forEach(::walk)
                is kotlinx.serialization.json.JsonPrimitive -> if (e.isString) strings += e.content
            }
        }
        (s.entities().values.flatMap { it.values } + listOfNotNull(s.planJson())).forEach(::walk)
        strings.forEach { assertFalse(it, Regex("\\d{6,}").containsMatchIn(it)) }
        // Stable keyed ids that map back for insight cards.
        val t0 = s.transactions.first()
        assertEquals(t0.id, mapper.map(book, now).snapshot.transactions.first().id)
        assertTrue(r.txnIdOf[t0.id] in ledgerIds)
        s.entities().getValue("transaction").values.forEach { assertEquals(0L, it["ts"].toString().toLong() % 60_000) } // minute precision
        val plan = s.plan!!
        assertEquals(book.today(now).safeToSpendTodayPaise, plan.safeToSpendTodayPaise)
        assertEquals(s.accounts.map { it.id }.toSet(), month.accounts.filterNot { it.archived }.map { it.id }.toSet())
        assertTrue(s.wishes.all { it.lane in setOf("BUY_NOW", "PLAN", "SOMEDAY") })
    }

    @Test fun merchantNamesNeverRebuildAVpaFromItsPieces() {
        assertEquals("Beach Shack", ReplicaMapper.merchantName("BEACH SHACK chai.wala@okaxis"))
        assertEquals(null, ReplicaMapper.merchantName("ravi.k@okicici"))
        assertEquals("Rent", ReplicaMapper.merchantName("Rent A/c XX1234 Ref 612345678901"))
    }

    @Test fun whatIfUsesThePhonePlanner() {
        val small = mapper.whatIf(book, 5_000, null, now)
        assertEquals("BUY_NOW", small.lane)
        val big = mapper.whatIf(book, 50_000_000, null, now)
        assertTrue(big.lane == "PLAN" || big.lane == "SOMEDAY")
        assertEquals(book.canIAfford("x", 50_000_000, now).lane.name, big.lane)
    }

    @Test fun watchPayloadsFollowTheSpecFields() {
        val hub = HubStatus.of(HubUiState.USAGE_LIMITED, now, untilLabel = "4:30 PM", until = now + 3_600_000)
        val p = WatchPayloads.all(book, CaptureView(paused = true, pausedUntil = now + 1_800_000), hub, emptyList(), now)
        assertEquals(setOf(WatchPaths.TODAY, WatchPaths.RECENT, WatchPaths.GOALS, WatchPaths.INSIGHTS, WatchPaths.HUB), p.keys)
        val today = WatchCodec.decode(WatchToday.serializer(), p.getValue(WatchPaths.TODAY))!!
        assertEquals(book.today(now).safeToSpendTodayPaise, today.safeToSpendPaise)
        assertEquals("paused", today.captureState)
        assertEquals(1, Json.parseToJsonElement(p.getValue(WatchPaths.TODAY).decodeToString()).jsonObject["v"].toString().toInt())
        val recent = WatchCodec.decode(WatchRecent.serializer(), p.getValue(WatchPaths.RECENT))!!
        assertEquals(10, recent.txns.size)
        assertFalse(p.getValue(WatchPaths.RECENT).decodeToString().contains("@ok"))
        val h = WatchCodec.decode(WatchHub.serializer(), p.getValue(WatchPaths.HUB))!!
        assertEquals("usage_limited", h.state)
        assertEquals("Resting till 4:30 PM", h.text)
        assertFalse(h.canAsk)
    }

    private class Actions : WatchActions {
        var paused: Int? = null
        var resumed = false
        override fun pauseCapture(minutes: Int) { paused = minutes }
        override fun resumeCapture() { resumed = true }
        override fun ask(text: String, mode: AskMode, from: AskFrom, lang: String?): Flow<AskEvent> = flowOf(
            AskEvent.Queued("a", 0, 1000),
            AskEvent.Answered("a", Answer("a", speech = "You have 800 rupees left today.", display = AnswerDisplay("Left today", listOf("₹800")))),
        )
        override fun hubStatus() = HubStatus.of(HubUiState.CONNECTED_LAN, 0)
    }

    @Test fun watchMessagesQuickAddPauseAffordAsk() = runBlocking {
        val actions = Actions()
        val h = WatchMessageHandler(writer, actions, now = { now })
        val replies = mutableListOf<Pair<String, ByteArray>>()
        val before = writer.read { it.ledger.transactions().size }

        val qa = WatchCodec.encode(QuickAdd.serializer(), QuickAdd(requestId = "r-1", amountPaise = 4_500, note = "auto", categoryId = "transport"))
        h.handle(WatchPaths.QUICK_ADD, qa) { p, b -> replies += p to b }
        h.handle(WatchPaths.QUICK_ADD, qa) { p, b -> replies += p to b } // retried message: still one row
        assertEquals(before + 1, writer.read { it.ledger.transactions().size })
        val r1 = WatchCodec.decode(QuickAddReply.serializer(), replies[0].second)!!
        assertTrue(r1.ok)
        assertEquals("transport", writer.read { b -> b.ledger.transaction(r1.txnId!!)!!.categoryId })
        assertEquals("/ledgerline/quick-add/result", replies[0].first)

        h.handle(WatchPaths.PAUSE, """{"v":1,"minutes":60}""".toByteArray()) { _, _ -> }
        assertEquals(60, actions.paused)
        h.handle(WatchPaths.RESUME, ByteArray(0)) { _, _ -> }
        assertTrue(actions.resumed)

        replies.clear()
        h.handle(WatchPaths.AFFORD, """{"v":1,"requestId":"q","pricePaise":300000000,"itemName":"Smart glasses"}""".toByteArray()) { p, b -> replies += p to b }
        val af = WatchCodec.decode(AffordReply.serializer(), replies.single().second)!!
        assertNotNull(af.reason)
        assertTrue(af.lane in setOf("PLAN", "SOMEDAY"))

        replies.clear()
        h.handle(WatchPaths.ASK, """{"v":1,"requestId":"k","text":"how much left today"}""".toByteArray()) { p, b -> replies += p to b }
        val asks = replies.map { WatchCodec.decode(AskReply.serializer(), it.second)!! }
        assertEquals(listOf("queued", "answer"), asks.map { it.status })
        assertEquals("You have 800 rupees left today.", asks.last().speech)

        // Junk never crashes the handler.
        h.handle(WatchPaths.ASK, "not json".toByteArray()) { _, _ -> error("no reply expected") }
        h.handle(WatchPaths.QUICK_ADD, """{"v":1,"requestId":"x","amountPaise":-5}""".toByteArray()) { _, b ->
            assertFalse(WatchCodec.decode(QuickAddReply.serializer(), b)!!.ok)
        }
    }
}
