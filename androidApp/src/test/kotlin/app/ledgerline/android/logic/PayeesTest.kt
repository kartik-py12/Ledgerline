package app.ledgerline.android.logic

import app.ledgerline.android.watch.WatchActions
import app.ledgerline.android.watch.WatchMessageHandler
import app.ledgerline.android.watch.WatchPayloads
import app.ledgerline.core.CaptureState
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnFields
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.category.Categories
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.AskMode
import app.ledgerline.sync.InsightsDto
import app.ledgerline.sync.MacDto
import app.ledgerline.sync.HubState
import app.ledgerline.sync.QuickAddReply
import app.ledgerline.sync.QuickAddRequest
import app.ledgerline.sync.RecentDto
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchDirection
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executors

/**
 * The Mac's copy carries everything about a payment; the watch and the notification get scrubbed payees
 * and opaque ids, never ledger ids derived from a UTR.
 */
class PayeesTest {
    private val now = 1_798_436_700_000L
    private val mapper = ReplicaMapper(ByteArray(32) { 5 })

    @Test fun oneScrubEverywhere() {
        assertEquals("Beach Shack", Payees.scrub("BEACH SHACK chai.wala@okaxis"))
        assertNull(Payees.scrub("ravi.k@okicici"))
        assertEquals("Rent", Payees.scrub("Rent A/c XX1234 Ref 612345678901"))
        assertNull(Payees.scrub("UTR 612345678901"))
        assertEquals(Payees.scrub("BEACH SHACK chai.wala@okaxis"), ReplicaMapper.merchantName("BEACH SHACK chai.wala@okaxis"))
    }

    private fun book(): LedgerBook {
        val b = LedgerBook(InMemoryLedgerStore())
        fun ev(id: String, cp: String, vpa: String, amt: Long, utr: String) =
            Evidence(id, Source.NOTIFICATION, "n:$id", Direction.DEBIT, amt, "INR", null, cp, vpa, utr, now - 3_600_000, now - 3_600_000, parserVersion = "t1")
        b.ingest(ev("e1", "Asha Verma", "asha.verma@okicici", 900_00, "612345678901"))
        b.ingest(ev("e2", "BEACH SHACK chai.wala@okaxis", "chai.wala@okaxis", 250_00, "612345678902"))
        val ashaTxn = b.ledger.transactionForEvidence("e1")!!.id
        b.edit(ashaTxn, mapOf(TxnFields.CATEGORY to Categories.PEOPLE), now)
        return b
    }

    @Test fun theMacGetsEverythingAboutAPayment() {
        val b = book()
        val asha = b.ledger.transactionForEvidence("e1")!!
        b.edit(asha.id, mapOf(TxnFields.NOTE to "Concert tickets"), now)
        val snap = mapper.map(b, now).snapshot
        val t = snap.transactions.single { it.id == mapper.opaqueTxnId(asha.id) }
        assertEquals(listOf("Asha Verma", "asha.verma@okicici", "612345678901", "Concert tickets", "People"), listOf(t.merchant, t.upiId, t.reference, t.note, t.category))
        assertEquals(listOf("NOTIFICATION"), t.seenIn)
        assertTrue(snap.categories.any { it.name == "Own transfers" && it.kind == "TRANSFER" })
    }

    @Test fun theWatchGetsOpaqueIdsAndScrubbedPayees() = runBlocking {
        val b = book()
        val p = WatchPayloads.all(b, CaptureState(), MacDto(HubState.NOT_SET_UP), InsightsDto(asOf = now), now, idOf = mapper::opaqueTxnId)
        val recent = WatchCodec.decode(RecentDto.serializer(), p.getValue(WatchPaths.RECENT))
        val ledgerIds = b.ledger.transactions().map { it.id }.toSet()
        assertTrue(recent.items.isNotEmpty())
        assertTrue(recent.items.all { it.id.startsWith("t_") && it.id !in ledgerIds })
        assertTrue(recent.items.any { it.counterparty == "Beach Shack" })
        val raw = p.values.joinToString { it.decodeToString() }
        assertFalse(raw.contains("@ok"))

        // A watch quick add is answered with the same opaque id its Recent row carries.
        val exec = Executors.newSingleThreadExecutor()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val writer = LedgerWriter({ b }, scope, exec.asCoroutineDispatcher())
            val h = WatchMessageHandler(writer, NoActions, now = { now }, idOf = mapper::opaqueTxnId)
            var reply: QuickAddReply? = null
            h.handle(WatchPaths.QUICK_ADD, WatchCodec.encode(QuickAddRequest.serializer(), QuickAddRequest(clientId = "c-9", amount = 60_00, direction = WatchDirection.DEBIT, createdAt = now - 1_000))) { _, bytes ->
                reply = WatchCodec.decode(QuickAddReply.serializer(), bytes)
            }
            val again = writer.read { WatchPayloads.all(it, CaptureState(), MacDto(HubState.NOT_SET_UP), InsightsDto(asOf = now), now, idOf = mapper::opaqueTxnId) }
            val rows = WatchCodec.decode(RecentDto.serializer(), again.getValue(WatchPaths.RECENT)).items
            assertTrue(reply!!.txnId!!.startsWith("t_"))
            assertTrue(rows.any { it.id == reply!!.txnId && it.fromWatch })
        } finally { scope.cancel(); exec.shutdownNow() }
    }

    private object NoActions : WatchActions {
        override fun pauseCapture(minutes: Int) {}
        override fun resumeCapture() {}
        override fun captureState(now: Long) = CaptureState()
        override fun ask(text: String, mode: AskMode, from: AskFrom, lang: String?, id: String): Flow<AskEvent> = emptyFlow()
        override fun cancelAsk(id: String) {}
        override suspend fun republish() {}
    }
}
