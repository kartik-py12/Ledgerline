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
 * Review findings 16 and 17: one payee minimiser for the Mac, the watch and the notification. Friends
 * never reach the Mac by name (a stable pseudonym instead), and the watch gets scrubbed payees and
 * opaque ids, never ledger ids derived from a UTR.
 */
class PayeesTest {
    private val now = 1_798_436_700_000L
    private val mapper = ReplicaMapper(ByteArray(32) { 5 })
    private fun txn(cp: String?, vpa: String?, cat: String?, dir: Direction = Direction.DEBIT) =
        Transaction("txn_1", dir, 500_00, null, cp, vpa, cat, now, null, TxnStatus.CONFIRMED, 0.7, listOf("e1"), false)
    private fun cat(id: String?) = Categories.defaults.firstOrNull { it.id == id }

    @Test fun friendsGoToTheMacAsAStablePseudonym() {
        val asha = txn("Asha Verma", "asha.verma@okicici", Categories.PEOPLE)
        val a = Payees.forMac(asha, cat(asha.categoryId), mapper::opaqueTxnId)
        assertNull(a.merchant)
        assertTrue(a.personLabel!!.matches(Regex("Person [0-9a-f]{4}")))
        assertEquals("stable across syncs", a, Payees.forMac(asha.copy(id = "txn_2"), cat(asha.categoryId), mapper::opaqueTxnId))
        // The same friend paying back gets the same label.
        assertEquals(a.personLabel, Payees.forMac(txn("ASHA VERMA", "asha.verma@okicici", null, Direction.CREDIT), null, mapper::opaqueTxnId).personLabel)
        // Uncategorised UPI to a personal-looking name: a person too.
        assertNull(Payees.forMac(txn("Ravi Nair", "ravi.nair@okhdfcbank", null), null, mapper::opaqueTxnId).merchant)
        // A bare UPI id: no name to show, and a person label, not the handle.
        val bare = Payees.forMac(txn("ravi.k@okicici", "ravi.k@okicici", null), null, mapper::opaqueTxnId)
        assertNull(bare.merchant); assertTrue(bare.personLabel!!.startsWith("Person "))
    }

    @Test fun businessesKeepTheirNames() {
        assertEquals(Payees.ForMac("Chai Point", null), Payees.forMac(txn("CHAI POINT", "chaipoint@okaxis", Categories.FOOD), cat(Categories.FOOD), mapper::opaqueTxnId))
        assertEquals("Campus Canteen", Payees.forMac(txn("Campus Canteen", "campus.canteen@okaxis", null), null, mapper::opaqueTxnId).merchant)
        assertEquals("Fresh Mart", Payees.forMac(txn("Fresh Mart", "paytmqr28100505@paytm", null), null, mapper::opaqueTxnId).merchant)
        assertEquals("Netflix", Payees.forMac(txn("Netflix", null, null), null, mapper::opaqueTxnId).merchant)
    }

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

    @Test fun theReplicaNeverCarriesAFriendsName() {
        val snap = mapper.map(book(), now).snapshot
        val json = snap.toString() // every field of every row
        assertFalse(json, json.contains("Asha") || json.contains("Verma", ignoreCase = true))
        assertFalse(json.contains("612345678901"))
        assertTrue(snap.transactions.any { it.personLabel?.startsWith("Person ") == true })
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
