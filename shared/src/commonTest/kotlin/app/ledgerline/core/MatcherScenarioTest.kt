package app.ledgerline.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MatcherScenarioTest {

    private fun totalDebits(l: Ledger) =
        l.transactions().filter { it.countsInTotals && it.direction == Direction.DEBIT }.sumOf { it.amountPaise }

    @Test
    fun duplicateSourceRefIsDropped() {
        val l = Ledger(testAccounts)
        assertIs<IngestResult.Created>(l.ingest(ev("a", ref = "n-1")))
        val r = l.ingest(ev("b", ref = "n-1", at = T0 + 5 * SEC))
        assertIs<IngestResult.Duplicate>(r)
        assertEquals(1, l.transactions().size)
        assertEquals(1, l.evidence().size)
    }

    @Test
    fun duplicateIdIsDropped() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", ref = "x"))
        assertIs<IngestResult.Duplicate>(l.ingest(ev("a", ref = "y")))
        assertEquals(1, l.evidence().size)
    }

    @Test
    fun sameSourceRefOnDifferentSourcesIsNotADuplicate() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", Source.NOTIFICATION, ref = "1", app = "phonepe", cp = "Chai Wala"))
        val r = l.ingest(ev("b", Source.ACCESSIBILITY, ref = "1", app = "phonepe", at = T0 + 3 * SEC, cp = "Chai Wala"))
        assertIs<IngestResult.Attached>(r)
        assertEquals(1, l.transactions().size)
        assertEquals(2, l.evidence().size)
    }

    @Test
    fun screenReadAndNotificationWithSlightlyDifferentPayeeNamesMerge() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a11y", Source.ACCESSIBILITY, app = "phonepe", cp = "CHAI WALA STORE", vpa = "chai.wala@okaxis"))
        val r = l.ingest(ev("notif", Source.NOTIFICATION, app = "phonepe", at = T0 + 20 * SEC, cp = "Chai Wala"))
        assertIs<IngestResult.Attached>(r)
        val t = l.transactions().single()
        assertEquals(0.9, t.confidence)
        assertFalse(t.needsReview)
        assertEquals("chai.wala@okaxis", t.vpa)
        assertEquals("CHAI WALA STORE", t.counterparty) // screen read wins over notification text
        assertEquals(T0, t.occurredAt)
    }

    @Test
    fun singleSourceConfidenceIsPointSeven() {
        val l = ledgerOf(ev("a", cp = "Kirana"))
        assertEquals(0.7, l.transactions().single().confidence)
    }

    @Test
    fun utrFromTwoSourcesGivesFullConfidenceAndLocks() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, utr = "412345678901", cp = "Kirana", app = "phonepe"))
        val r = l.ingest(ev("g", Source.GMAIL, at = T0 + 40 * MIN, utr = "4123 4567 8901", cp = "KIRANA STORE"))
        assertEquals(IngestResult.Attached(l.transactions().single().id, locked = true), r)
        val t = l.transactions().single()
        assertEquals(1.0, t.confidence)
        assertEquals("412345678901", t.utr)
    }

    @Test
    fun utrMatchesEvenOutsideTheFuzzyWindow() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, utr = "412345678901", cp = "Kirana"))
        // A statement line 6 days later, beyond every fuzzy window, with the same UTR.
        val r = l.ingest(ev("s", Source.ACCOUNT_AGGREGATOR, at = T0 + 6 * DAY, utr = "412345678901", cp = "UPI/KIRANA"))
        assertIs<IngestResult.Attached>(r)
        assertEquals(1, l.transactions().size)
    }

    @Test
    fun differentUtrsNeverShareATransaction() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", Source.NOTIFICATION, utr = "111111111111", cp = "Kirana"))
        l.ingest(ev("b", Source.GMAIL, at = T0 + 1 * MIN, utr = "222222222222", cp = "Kirana"))
        assertEquals(2, l.transactions().size)
    }

    @Test
    fun gmailAlertFortyMinutesLaterWithoutUtrAttaches() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, cp = "Chai Wala", vpa = "chai.wala@okaxis", app = "phonepe", acct = "SBI"))
        // Bank alert email: arrives 40 min later, gives the debit time a minute after, account last4 only.
        val r = l.ingest(ev("g", Source.GMAIL, at = T0 + 1 * MIN, seen = T0 + 40 * MIN, cp = "chai.wala@okaxis", acct = "A/c XX5678"))
        assertIs<IngestResult.Attached>(r)
        val t = l.transactions().single()
        assertEquals("acc_sbi", t.accountId)
        assertEquals(T0, t.occurredAt)
    }

    @Test
    fun gmailAlertWhoseTimeIsLateStillAttachesWithinSixtyMinutes() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, cp = "Chai Wala", app = "phonepe"))
        val r = l.ingest(ev("g", Source.GMAIL, at = T0 + 40 * MIN, cp = "CHAI WALA"))
        // Same payee, 40 of 60 minutes away: lands in the auto or review band, never a new row.
        assertTrue(r is IngestResult.Attached || r is IngestResult.AttachedNeedsReview, "got $r")
        assertEquals(1, l.transactions().size)
    }

    @Test
    fun gmailAlertOutsideItsWindowCreatesNewRow() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, cp = "Chai Wala"))
        assertIs<IngestResult.Created>(l.ingest(ev("g", Source.GMAIL, at = T0 + 61 * MIN, cp = "Chai Wala")))
    }

    @Test
    fun statementLineTwoDaysLaterWithUtrAttaches() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, cp = "Kirana Store", app = "phonepe", acct = "SBI"))
        val r = l.ingest(
            ev("aa", Source.ACCOUNT_AGGREGATOR, at = T0 + 2 * DAY, utr = "498765432109", cp = "UPI/DR/498765432109/KIRANA", acct = "XX5678"),
        )
        assertTrue(r is IngestResult.Attached || r is IngestResult.AttachedNeedsReview, "got $r")
        val t = l.transactions().single()
        assertEquals("498765432109", t.utr)
        assertEquals(T0, t.occurredAt) // realtime time wins over statement posting date
        assertEquals(0.9, t.confidence)
    }

    @Test
    fun statementLineFourDaysLaterIsOutsideWindow() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, cp = "Kirana"))
        assertIs<IngestResult.Created>(l.ingest(ev("aa", Source.ACCOUNT_AGGREGATOR, at = T0 + 4 * DAY, cp = "Kirana")))
    }

    @Test
    fun twoIdenticalPaymentsFourMinutesApartSeenByBothObserversStayTwo() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala"))
        l.ingest(ev("n1", Source.NOTIFICATION, app = "phonepe", at = T0 + 5 * SEC, cp = "Chai Wala"))
        l.ingest(ev("a2", Source.ACCESSIBILITY, app = "phonepe", at = T0 + 4 * MIN, cp = "Chai Wala"))
        l.ingest(ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 4 * MIN + 5 * SEC, cp = "Chai Wala"))
        assertEquals(2, l.transactions().size)
        assertEquals(40_000, totalDebits(l))
    }

    @Test
    fun twoIdenticalPaymentsMergedThenSplitByTwoUtrs() {
        val l = Ledger(testAccounts)
        // Payment 1 seen only on screen, payment 2 only as a notification: they look like one payment.
        l.ingest(ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala"))
        val r2 = l.ingest(ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 4 * MIN, cp = "Chai Wala"))
        assertTrue(r2 is IngestResult.Attached || r2 is IngestResult.AttachedNeedsReview)
        assertEquals(1, l.transactions().size)
        assertEquals(20_000, totalDebits(l))

        // The bank's emails arrive later, each with its own UTR and the exact debit time.
        l.ingest(ev("g1", Source.GMAIL, at = T0 + 10 * SEC, seen = T0 + 50 * MIN, utr = "400000000001", cp = "chai.wala@okaxis"))
        val r = l.ingest(ev("g2", Source.GMAIL, at = T0 + 4 * MIN + 10 * SEC, seen = T0 + 51 * MIN, utr = "400000000002", cp = "chai.wala@okaxis"))
        assertIs<IngestResult.Split>(r)

        val txns = l.transactions()
        assertEquals(2, txns.size)
        assertEquals(40_000, totalDebits(l))
        val first = l.transactionForEvidence("a1")!!
        val second = l.transactionForEvidence("n2")!!
        assertEquals("400000000001", first.utr)
        assertEquals("400000000002", second.utr)
        assertEquals(listOf("a1", "g1"), first.evidenceIds)
        assertEquals(listOf("n2", "g2"), second.evidenceIds)
    }

    @Test
    fun secondUtrSplitsWhenFirstUtrAlreadyLocked() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala"))
        l.ingest(ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 4 * MIN, cp = "Chai Wala"))
        val r1 = l.ingest(ev("g1", Source.GMAIL, at = T0 + 10 * SEC, utr = "400000000001"))
        assertIs<IngestResult.Attached>(r1)
        assertEquals(1, l.transactions().size)
        assertEquals("400000000001", l.transactions().single().utr)
        val r2 = l.ingest(ev("g2", Source.GMAIL, at = T0 + 4 * MIN + 10 * SEC, utr = "400000000002"))
        assertIs<IngestResult.Split>(r2)
        assertEquals(2, l.transactions().size)
    }

    @Test
    fun creditAndDebitOfSameAmountNeverMerge() {
        val l = Ledger(testAccounts)
        l.ingest(ev("d", Source.NOTIFICATION, direction = Direction.DEBIT, cp = "Asha Verma", app = "gpay"))
        val r = l.ingest(ev("c", Source.ACCESSIBILITY, direction = Direction.CREDIT, at = T0 + 30 * SEC, cp = "Asha Verma", app = "gpay"))
        assertIs<IngestResult.Created>(r)
        assertEquals(2, l.transactions().size)
        assertEquals(setOf(Direction.DEBIT, Direction.CREDIT), l.transactions().map { it.direction }.toSet())
    }

    @Test
    fun creditAndDebitWithSameUtrStillDoNotMerge() {
        val l = Ledger(testAccounts)
        l.ingest(ev("d", direction = Direction.DEBIT, utr = "433333333333"))
        l.ingest(ev("c", Source.GMAIL, direction = Direction.CREDIT, utr = "433333333333"))
        assertEquals(2, l.transactions().size)
    }

    @Test
    fun differentAmountsNeverMerge() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", amount = 20_000, cp = "Kirana"))
        assertIs<IngestResult.Created>(l.ingest(ev("b", Source.ACCESSIBILITY, amount = 20_001, cp = "Kirana", at = T0 + SEC)))
    }

    @Test
    fun declinedCardThenSuccessfulRetry() {
        val l = Ledger(testAccounts)
        l.ingest(ev("f-n", Source.NOTIFICATION, app = "slice", cp = "Flipkart", acct = "slice", status = TxnStatus.FAILED))
        l.ingest(ev("f-g", Source.GMAIL, at = T0 + 30 * SEC, cp = "FLIPKART", acct = "XX1234", status = TxnStatus.FAILED))
        l.ingest(ev("ok-n", Source.NOTIFICATION, app = "slice", at = T0 + 2 * MIN, cp = "Flipkart", acct = "slice"))
        l.ingest(ev("ok-g", Source.GMAIL, at = T0 + 2 * MIN + 30 * SEC, cp = "FLIPKART", acct = "XX1234"))
        val txns = l.transactions()
        assertEquals(2, txns.size)
        val failed = l.transactionForEvidence("f-n")!!
        val ok = l.transactionForEvidence("ok-n")!!
        assertEquals(TxnStatus.FAILED, failed.status)
        assertEquals(listOf("f-n", "f-g"), failed.evidenceIds)
        assertEquals(TxnStatus.CONFIRMED, ok.status)
        assertEquals(listOf("ok-n", "ok-g"), ok.evidenceIds)
        assertFalse(failed.countsInTotals)
        assertEquals(20_000, totalDebits(l))
    }

    @Test
    fun failedEvidenceNeverMergesWithConfirmed() {
        val l = Ledger(testAccounts)
        l.ingest(ev("f", Source.NOTIFICATION, status = TxnStatus.FAILED, cp = "Kirana"))
        assertIs<IngestResult.Created>(l.ingest(ev("ok", Source.GMAIL, at = T0 + 10 * SEC, cp = "Kirana")))
        assertEquals(20_000, totalDebits(l))
    }

    @Test
    fun pendingThenConfirmedMergeAsConfirmed() {
        val l = Ledger(testAccounts)
        l.ingest(ev("p", Source.ACCESSIBILITY, app = "gpay", status = TxnStatus.PENDING, cp = "Kirana"))
        l.ingest(ev("c", Source.NOTIFICATION, app = "gpay", at = T0 + 30 * SEC, cp = "Kirana"))
        val t = l.transactions().single()
        assertEquals(TxnStatus.CONFIRMED, t.status)
    }

    @Test
    fun reversalMarksTheTransactionReversedAndDropsItFromTotals() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, utr = "455555555555", cp = "Zepto", app = "phonepe"))
        assertEquals(20_000, totalDebits(l))
        val r = l.ingest(ev("rev", Source.GMAIL, at = T0 + 3 * DAY, utr = "455555555555", status = TxnStatus.REVERSED, cp = "Zepto"))
        assertIs<IngestResult.Attached>(r)
        val t = l.transactions().single()
        assertEquals(TxnStatus.REVERSED, t.status)
        assertEquals(0, totalDebits(l))
    }

    @Test
    fun reversalWithoutUtrWithinFiveDaysAttaches() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", Source.NOTIFICATION, cp = "Zepto", vpa = "zepto@ybl"))
        l.ingest(ev("rev", Source.NOTIFICATION, at = T0 + 4 * DAY, status = TxnStatus.REVERSED, vpa = "zepto@ybl", app = "bank"))
        assertEquals(1, l.transactions().size)
        assertEquals(TxnStatus.REVERSED, l.transactions().single().status)
    }

    @Test
    fun refundAsSeparateCreditKeepsDebitAndAddsCredit() {
        val l = Ledger(testAccounts)
        l.ingest(ev("buy", Source.NOTIFICATION, cp = "Amazon", app = "amazon"))
        l.ingest(ev("refund", Source.GMAIL, at = T0 + 2 * DAY, direction = Direction.CREDIT, cp = "Amazon refund"))
        val txns = l.transactions()
        assertEquals(2, txns.size)
        val net = txns.filter { it.countsInTotals }.sumOf { if (it.direction == Direction.CREDIT) it.amountPaise else -it.amountPaise }
        assertEquals(0, net)
    }

    @Test
    fun conflictingAccountsNeverMerge() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", Source.NOTIFICATION, acct = "slice", cp = "Kirana"))
        assertIs<IngestResult.Created>(l.ingest(ev("b", Source.GMAIL, at = T0 + MIN, acct = "XX5678", cp = "Kirana")))
    }

    @Test
    fun differentVpasNeverAutoAttach() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", Source.ACCESSIBILITY, app = "gpay", vpa = "chai.wala@okaxis"))
        val r = l.ingest(ev("b", Source.NOTIFICATION, app = "gpay", at = T0 + 5 * MIN, vpa = "samosa.corner@ybl"))
        assertTrue(r !is IngestResult.Attached, "got $r")
    }

    @Test
    fun midScoreAttachesWithReview() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Chai Wala"))
        // Unknown counterparty on the other side, 8 minutes apart: plausible but not certain.
        val r = l.ingest(ev("b", Source.NOTIFICATION, app = "bank", at = T0 + 8 * MIN))
        assertIs<IngestResult.AttachedNeedsReview>(r)
        assertTrue(r.score >= 0.5 && r.score < 0.8)
        assertTrue(l.transactions().single().needsReview)
    }

    @Test
    fun confirmClearsReviewAndSeparateSplitsOut() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Chai Wala"))
        l.ingest(ev("b", Source.NOTIFICATION, app = "bank", at = T0 + 8 * MIN))
        val id = l.transactions().single().id
        val confirmed = l.confirm(id)
        assertFalse(confirmed.needsReview)
        assertTrue(TxnFields.REVIEWED in confirmed.userEditedFields)

        val alone = l.separate("b")
        assertEquals(listOf("b"), alone.evidenceIds)
        assertEquals(2, l.transactions().size)
        assertFalse(alone.needsReview)
        l.unseparate("b")
        assertEquals(1, l.transactions().size)
    }

    @Test
    fun userEditsWinOverRematch() {
        val l = Ledger(testAccounts, categorizer = { _, _, _ -> "cat_food" })
        l.ingest(ev("n", Source.NOTIFICATION, cp = "Chai Wala", app = "phonepe"))
        val id = l.transactions().single().id
        l.edit(id, mapOf(TxnFields.CATEGORY to "cat_travel", TxnFields.COUNTERPARTY to "Tea stall", TxnFields.NOTE to "with team"))
        // More evidence arrives and the row is re-clustered and re-materialized.
        l.ingest(ev("g", Source.GMAIL, at = T0 + 20 * MIN, utr = "466666666666", cp = "CHAI WALA STORE"))
        l.ingest(ev("aa", Source.ACCOUNT_AGGREGATOR, at = T0 + DAY, utr = "466666666666", cp = "UPI CHAI"))
        val t = l.transactions().single()
        assertEquals(id, t.id)
        assertEquals("cat_travel", t.categoryId)
        assertEquals("Tea stall", t.counterparty)
        assertEquals("with team", t.note)
        assertEquals(setOf(TxnFields.CATEGORY, TxnFields.COUNTERPARTY, TxnFields.NOTE), t.userEditedFields)
        l.recategorize { _, _, _ -> "cat_other" }
        assertEquals("cat_travel", l.transactions().single().categoryId)
    }

    @Test
    fun editClearingAFieldWithNullKeepsItEdited() {
        val l = Ledger(testAccounts, categorizer = { _, _, _ -> "cat_food" })
        l.ingest(ev("n", cp = "Chai"))
        val id = l.transactions().single().id
        val t = l.edit(id, mapOf(TxnFields.CATEGORY to null))
        assertNull(t.categoryId)
        assertTrue(TxnFields.CATEGORY in t.userEditedFields)
    }

    @Test
    fun editRejectsUnknownFields() {
        val l = ledgerOf(ev("n"))
        val id = l.transactions().single().id
        kotlin.test.assertFailsWith<IllegalArgumentException> { l.edit(id, mapOf("amountPaise" to "1")) }
    }

    @Test
    fun editsSurviveSplitBack() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala"))
        l.ingest(ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 4 * MIN, cp = "Chai Wala"))
        val merged = l.transactions().single()
        l.edit(merged.id, mapOf(TxnFields.NOTE to "breakfast"))
        l.ingest(ev("g1", Source.GMAIL, at = T0 + 10 * SEC, utr = "400000000001"))
        l.ingest(ev("g2", Source.GMAIL, at = T0 + 4 * MIN + 10 * SEC, utr = "400000000002"))
        assertEquals(2, l.transactions().size)
        // The edit was anchored to the earliest-seen evidence (a1), so it stays with that payment.
        assertEquals("breakfast", l.transactionForEvidence("a1")!!.note)
        assertNull(l.transactionForEvidence("n2")!!.note)
    }

    @Test
    fun transactionIdIsStableAcrossLaterEvidence() {
        val l = Ledger(testAccounts)
        l.ingest(ev("n", cp = "Chai", app = "phonepe"))
        val id = l.transactions().single().id
        l.ingest(ev("g", Source.GMAIL, at = T0 + 30 * MIN, cp = "Chai"))
        l.ingest(ev("aa", Source.ACCOUNT_AGGREGATOR, at = T0 + DAY, cp = "Chai"))
        assertEquals(id, l.transactions().single().id)
        assertEquals("txn_n", id)
    }

    @Test
    fun drainChangesReportsUpsertsAndRemovals() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala"))
        l.ingest(ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 4 * MIN, cp = "Chai Wala"))
        val c1 = l.drainChanges()
        assertEquals(listOf("txn_a1"), c1.upserted.map { it.id })
        assertTrue(l.drainChanges().isEmpty)
        l.ingest(ev("g1", Source.GMAIL, at = T0 + 10 * SEC, utr = "400000000001"))
        l.ingest(ev("g2", Source.GMAIL, at = T0 + 4 * MIN + 10 * SEC, utr = "400000000002"))
        val c2 = l.drainChanges()
        assertEquals(setOf("txn_a1", "txn_n2"), c2.upserted.map { it.id }.toSet())
        assertTrue(c2.removedIds.none { id -> c2.upserted.any { it.id == id } })
    }

    @Test
    fun negativeAmountIsRejected() {
        kotlin.test.assertFailsWith<IllegalArgumentException> { Ledger().ingest(ev("x", amount = -1)) }
    }

    @Test
    fun quietDifferentCurrenciesNeverMerge() {
        val l = Ledger(testAccounts)
        l.ingest(ev("a", cp = "Shop"))
        l.ingest(ev("b", Source.GMAIL, cp = "Shop").copy(currency = "USD"))
        assertEquals(2, l.transactions().size)
    }

    @Test
    fun updateAccountsRematchesHints() {
        val l = Ledger(emptyList())
        l.ingest(ev("a", Source.NOTIFICATION, acct = "slice", cp = "Kirana"))
        l.ingest(ev("b", Source.GMAIL, at = T0 + MIN, acct = "XX5678", cp = "Kirana"))
        assertEquals(1, l.transactions().size) // unknown hints are neutral
        l.updateAccounts(testAccounts)
        assertEquals(2, l.transactions().size) // now they resolve to different accounts
    }
}
