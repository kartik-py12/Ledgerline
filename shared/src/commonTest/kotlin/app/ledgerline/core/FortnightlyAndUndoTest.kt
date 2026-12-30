package app.ledgerline.core

import app.ledgerline.core.money.Schedule
import app.ledgerline.core.store.AccountDraft
import app.ledgerline.core.store.BillDraft
import app.ledgerline.core.store.Cadence
import app.ledgerline.core.store.IncomeDraft
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.store.SaveResult
import app.ledgerline.parse.common.IstTime
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A fortnightly cadence (an income or bill every 14 days) as a real schedule, and taking back a
 * manual entry (quick-add Undo).
 */
class FortnightlyAndUndoTest {
    private fun day(y: Int, m: Int, d: Int) = LocalDate(y, m, d)
    private val now = IstTime.parseIso("2026-12-28T10:45")!!

    @Test
    fun fortnightlyRecursEveryFourteenDaysBothSidesOfItsAnchor() {
        val s = Schedule.Fortnightly(day(2027, 1, 8))
        assertEquals(day(2027, 1, 8), s.next(day(2027, 1, 8)))
        assertEquals(day(2027, 1, 8), s.next(day(2026, 12, 26)), "the day after the previous payday")
        assertEquals(day(2026, 12, 25), s.next(day(2026, 12, 25)), "14 days before the anchor is a payday too")
        assertEquals(day(2027, 1, 22), s.next(day(2027, 1, 9)))
        assertEquals(day(2027, 3, 5), s.next(day(2027, 2, 20)))
        assertEquals(listOf(day(2027, 1, 8), day(2027, 1, 22), day(2027, 2, 5)), s.occurrences(day(2027, 1, 1), day(2027, 2, 6)))
        assertEquals(26, s.occurrences(day(2027, 1, 8), day(2028, 1, 7)).size)
        assertEquals(30.0 / 14.0, s.per30Days)
    }

    @Test
    fun aFortnightlyIncomeComesBackAfterTheFirstPaydayWithoutBeingSetAgain() {
        val b = LedgerBook(InMemoryLedgerStore())
        b.addAccount(AccountDraft("SBI Savings", AccountKind.BANK, 10_000_00, "1234"), now).getOrThrow()
        b.setIncome(IncomeDraft(12_000_00, Cadence.FORTNIGHTLY, day(2027, 1, 1)), now).getOrThrow()
        assertEquals(day(2027, 1, 1), b.today(now).nextIncome?.date)
        // A year on, the next payday is still on the same 14-day rhythm (no run of one-off dates to run out).
        val later = IstTime.parseIso("2027-12-20T10:00")!!
        val next = assertNotNull(b.today(later).nextIncome).date
        assertEquals(0, day(2027, 1, 1).daysUntilTest(next) % 14)
    }

    @Test
    fun aFortnightlyBillCountsTwiceAMonthNotFourTimes() {
        val b = LedgerBook(InMemoryLedgerStore())
        b.addAccount(AccountDraft("SBI Savings", AccountKind.BANK, 10_000_00, "1234"), now).getOrThrow()
        val bill = b.addBill(BillDraft("Tiffin", 1_000_00, Cadence.FORTNIGHTLY, day(2027, 1, 2)), now).getOrThrow()
        assertEquals(2, bill.schedule.occurrences(day(2027, 1, 1), day(2027, 1, 29)).size)
    }

    @Test
    fun undoOfAQuickAddRemovesThePaymentAndMatchesARebuild() {
        val b = LedgerBook(InMemoryLedgerStore())
        b.ingest(ev("manual_1", Source.MANUAL, at = now, amount = 250_00, cp = "chai"))
        val id = b.ledger.transactionForEvidence("manual_1")!!.id
        b.ledger.drainChanges()
        assertIs<SaveResult.Ok<Unit>>(b.removeManual(id))
        assertNull(b.ledger.transaction(id))
        assertTrue(b.ledger.transactions().isEmpty())
        assertEquals(0, b.today(now + MIN).spentTodayPaise)
        assertTrue(b.store.transactions().isEmpty(), "the stored table follows")
        // Asking again is refused, not a crash.
        assertIs<SaveResult.Invalid>(b.removeManual(id))
    }

    @Test
    fun undoAfterCaptureSawTheSamePaymentKeepsTheCapturedOneUnderTheSameId() {
        val b = LedgerBook(InMemoryLedgerStore())
        b.ingest(ev("manual_1", Source.MANUAL, at = now, amount = 250_00, cp = "Chai Point"))
        val id = b.ledger.transactionForEvidence("manual_1")!!.id
        b.ingest(ev("notif_1", Source.NOTIFICATION, at = now + MIN, amount = 250_00, cp = "Chai Point", vpa = "chai.point@okaxis"))
        assertEquals(id, b.ledger.transactionForEvidence("notif_1")?.id, "the sighting joined the typed payment")
        assertIs<SaveResult.Ok<Unit>>(b.removeManual(id))
        val t = assertNotNull(b.ledger.transaction(id), "the captured payment keeps its id")
        assertEquals(listOf("notif_1"), t.evidenceIds)
        assertEquals(listOf(t), b.store.transactions())
        val reopened = LedgerBook(b.store)
        assertEquals(b.ledger.transactions(), reopened.ledger.transactions())
    }

    @Test
    fun capturedPaymentsCantBeRemoved() {
        val b = LedgerBook(InMemoryLedgerStore())
        b.ingest(ev("notif_1", Source.NOTIFICATION, at = now, amount = 250_00, cp = "Chai Point"))
        val id = b.ledger.transactions().single().id
        val r = assertIs<SaveResult.Invalid>(b.removeManual(id))
        assertEquals("txnId", r.problems.single().field)
        assertEquals(1, b.ledger.transactions().size)
    }

    private fun LocalDate.daysUntilTest(o: LocalDate): Int = (o.toEpochDays() - toEpochDays()).toInt()
}
