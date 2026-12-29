package app.ledgerline.core

import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** Review finding 12: a transaction keeps its id across merges, dedup swaps, splits and rebuilds. */
class StableIdTest {

    @Test
    fun aMergeWithAnEarlierSeenSightingKeepsTheId() {
        // The notification is seen first; the screen read arrives later but says it was seen earlier
        // (a backfill). The old anchor rule renamed the payment to txn_a.
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, app = "gpay", cp = "Kirana", seen = T0 + 10 * SEC))
        val id = l.transactions().single().id
        assertEquals("txn_n", id)
        l.ingest(ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", seen = T0))
        assertEquals(listOf(id), l.transactions().map { it.id })
    }

    @Test
    fun aDedupSwapKeepsTheId() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n-late", Source.NOTIFICATION, app = "gpay", cp = "Kirana", ref = "same", seen = T0 + 30 * SEC))
        val id = l.transactions().single().id
        // The same (source, sourceRef) seen earlier by another copy replaces the stored copy.
        l.ingest(ev("n-early", Source.NOTIFICATION, app = "gpay", cp = "Kirana", ref = "same", seen = T0))
        assertEquals(listOf("n-early"), l.transactions().single().evidenceIds)
        assertEquals(id, l.transactions().single().id)
        val rebuilt = Ledger.rebuild(l.evidence(), testAccounts, identities = l.identities())
        assertEquals(id, rebuilt.transactions().single().id)
    }

    @Test
    fun aSplitKeepsTheIdWithTheFounderAndAMergedAwayIdStillResolves() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala"))
        l.ingest(ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 4 * MIN, cp = "Chai Wala"))
        val id = l.transactions().single().id
        l.ingest(ev("g1", Source.GMAIL, at = T0 + 10 * SEC, seen = T0 + 50 * MIN, utr = "400000000001"))
        l.ingest(ev("g2", Source.GMAIL, at = T0 + 4 * MIN + 10 * SEC, seen = T0 + 51 * MIN, utr = "400000000002"))
        assertEquals(id, l.transactionForEvidence("a1")!!.id)
        assertNotEquals(id, l.transactionForEvidence("n2")!!.id)
        // Two separate rows that a later sighting joins: the earlier-seen one's id wins, the other resolves to it.
        val m = Ledger(testAccounts)
        m.ingest(ev("x", Source.ACCESSIBILITY, app = "phonepe", cp = "Kirana", at = T0))
        m.ingest(ev("y", Source.NOTIFICATION, app = "phonepe", cp = "Kirana", at = T0 + 15 * MIN))
        assertEquals(setOf("txn_x", "txn_y"), m.transactions().map { it.id }.toSet())
        m.ingest(ev("z", Source.GMAIL, cp = "kirana@ybl", at = T0 + 8 * MIN, seen = T0 + 40 * MIN))
        assertEquals(listOf("txn_x"), m.transactions().map { it.id })
        assertEquals("txn_x", m.resolve("txn_y")!!.id)
        assertNull(m.resolve("txn_nope"))
    }

    @Test
    fun theBookPersistsIdsSoReopeningKeepsThem() {
        val store = InMemoryLedgerStore()
        val book = LedgerBook(store)
        book.ingest(ev("n", Source.NOTIFICATION, app = "gpay", cp = "Kirana", seen = T0 + 10 * SEC))
        book.ingest(ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", seen = T0))
        val id = book.ledger.transactions().single().id
        assertEquals("txn_n", id)
        assertEquals(listOf("n"), store.txnIdentities().map { it.evidenceId })
        val reopened = LedgerBook(store)
        assertEquals(id, reopened.ledger.transactions().single().id)
        assertEquals(id, store.transactions().single().id)
    }
}
