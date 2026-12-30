package app.ledgerline.sync

import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.IngestResult
import app.ledgerline.core.Source
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.sample.SampleData
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Review findings 9 and 17 (kotlin-review.md): the watch prunes its optimistic quick adds by the ids
 * the phone says /today reflects (one clock: the phone's ledger), and the watch never gets raw
 * identifiers in a payee.
 */
class WatchAckAndPrivacyTest {
    private val month = SampleData.month()
    private val now = month.now

    private fun todayBytes(book: app.ledgerline.core.store.LedgerBook, at: Long): String {
        val dto = WatchMapper.today(
            book.today(at), month.captureState, at,
            reflectedQuickAdds = WatchMapper.reflectedQuickAdds(book.ledger.evidence(), at),
        )
        // What AppController.publishWatch hashes: the bytes with asOf removed.
        return WatchCodec.encodeToday(dto).decodeToString().replace(Regex("\"asOf\":\\d+"), "")
    }

    @Test
    fun quickAddMergingIntoACapturedPaymentStillChangesTodaysBytes() {
        val book = month.book()
        // The SMS for a ₹50 chai arrives first...
        val sms = Evidence(
            "ev_sms_chai", Source.NOTIFICATION, "sms:chai-1", Direction.DEBIT, 50_00, accountHint = null,
            counterpartyRaw = "CHAI WALA", vpa = null, utr = null, occurredAt = now - 60_000, seenAt = now - 60_000,
            app = "sbi_upi", parserVersion = "test",
        )
        book.ingest(sms)
        val before = todayBytes(book, now)
        val spentBefore = book.today(now).spentTodayPaise
        // ...then the owner logs it on the watch: it attaches to the same transaction.
        val req = QuickAddRequest(clientId = "wq-chai", amount = 50_00, createdAt = now)
        val r = book.ingest(WatchMapper.quickAddEvidence(req, now + 1_000))
        assertTrue(r is IngestResult.Attached || r is IngestResult.AttachedNeedsReview, "merged into the SMS payment: $r")
        assertEquals(spentBefore, book.today(now + 2_000).spentTodayPaise, "totals unchanged by the merge")
        val after = todayBytes(book, now + 2_000)
        assertNotEquals(before, after, "the phone's hash skip must not swallow the /today that acknowledges the quick add")
        val dto = WatchCodec.decode(TodayDto.serializer(), WatchCodec.encodeToday(
            WatchMapper.today(book.today(now + 2_000), month.captureState, now + 2_000, reflectedQuickAdds = WatchMapper.reflectedQuickAdds(book.ledger.evidence(), now + 2_000)),
        ))
        assertEquals(listOf("wq-chai"), dto.reflectedQuickAdds)
    }

    @Test
    fun reflectedQuickAddsAreRecentWatchEvidenceNewestFirstAndCapped() {
        fun ev(id: String, seenAt: Long) = WatchMapper.quickAddEvidence(QuickAddRequest(clientId = id, amount = 10_00, createdAt = seenAt), seenAt)
        val phone = ev("x", now).copy(id = "ev_phone", sourceRef = "ledgerline:1") // a phone quick add, not the watch's
        val list = listOf(ev("old", now - WatchMapper.QUICK_ADD_ACK_WINDOW_MS - 1), ev("a", now - 3_000), ev("b", now - 1_000), phone)
        assertEquals(listOf("b", "a"), WatchMapper.reflectedQuickAdds(list, now))
        val many = (1..80).map { ev("c$it", now - it * 1_000L) }
        val ids = WatchMapper.reflectedQuickAdds(many, now)
        assertEquals(WatchMapper.QUICK_ADD_ACK_MAX, ids.size)
        assertEquals("c1", ids.first())
    }

    @Test
    fun oldPhonesSendNoAckListAndTheWatchCanTellTheDifference() {
        val old = """{"v":1,"date":"2026-12-20","left":100,"asOf":5}""".encodeToByteArray()
        assertNull(WatchCodec.decode(TodayDto.serializer(), old).reflectedQuickAdds, "absent = phone doesn't acknowledge by id")
        val none = WatchCodec.decode(TodayDto.serializer(), WatchCodec.encodeToday(TodayDto(asOf = 5, reflectedQuickAdds = emptyList())))
        assertEquals(emptyList(), none.reflectedQuickAdds, "an empty list survives the wire (it is not the default)")
    }

    // ---- payee scrub (finding 17) ------------------------------------------------------------

    @Test
    fun payeeNamesLoseIdentifiers() {
        assertEquals("BEACH SHACK", PayeeScrub.payee("BEACH SHACK chai.wala@okaxis"))
        assertNull(PayeeScrub.payee("ravi.k@okicici"), "a bare VPA leaves nothing to show")
        assertEquals("Rent", PayeeScrub.payee("Rent A/c XX1234 Ref 612345678901"))
        assertEquals("SBI Card", PayeeScrub.payee("SBI Card **4321"))
        assertEquals("Campus Canteen", PayeeScrub.payee("  Campus\u200b  Canteen "))
        assertNull(PayeeScrub.payee("UTR 612345678901"))
        assertNull(PayeeScrub.payee(null))
        val long = PayeeScrub.payee("A".repeat(60))!!
        assertEquals(40, long.length)
        assertTrue(long.endsWith("…"))
    }

    @Test
    fun theBridgedPaymentNotificationTitleIsScrubbedToo() {
        // The title bridges to the watch as notification content; it gets the same scrub as Recent rows.
        assertEquals("₹40 · CHAI WALA", PaymentNotificationContract.title(40_00, "CHAI WALA chai.wala@okaxis"))
        assertEquals("₹40", PaymentNotificationContract.title(40_00, "ravi.k@okicici"))
        assertEquals("₹40 · Rent", PaymentNotificationContract.title(40_00, "Rent A/c XX1234"))
    }

    @Test
    fun watchRowsCarryTheScrubbedPayeeAndTheIdTheCallerChose() {
        val t = Transaction(
            "txn_ev_123", Direction.DEBIT, 40_00, null, "CHAI WALA chai.wala@okaxis", "chai.wala@okaxis", null, now,
            "612345678901", TxnStatus.CONFIRMED, 0.9, listOf("e"), false,
        )
        val row = WatchMapper.txn(t)
        assertEquals("CHAI WALA", row.counterparty)
        assertFalse(WatchCodec.encodeRecent(RecentDto(items = listOf(row))).decodeToString().contains("okaxis"))
        val opaque = WatchMapper.recent(listOf(t), now, idOf = { "t_" + it.length })
        assertEquals("t_10", opaque.items.single().id)
        val r = assertIs<TxnDto>(opaque.items.single())
        assertEquals(40_00, r.amount)
    }
}
