package app.ledgerline.core

import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.notification.NotificationParser
import app.ledgerline.parse.notification.NotificationText
import app.ledgerline.parse.screen.RuleEngine
import app.ledgerline.parse.screen.ScreenResult
import app.ledgerline.parse.text.TextResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Review finding 3: the same payment seen twice by the same observer (a re-posted notification, a
 * re-read screen) must stay one transaction, while two real payments stay two.
 */
class ResightingTest {
    private val t0 = IstTime.parseIso("2026-12-28T10:45")!!
    private val cardSms = "Rs.1,299.00 spent on your SBI Credit Card ending 4321 at MEGA MART on 28/12/26. Trxn. not done by you? Report it in the SBI Card app."

    private fun smsEvidence(p: NotificationParser, postedAt: Long, whenMillis: Long?): Evidence {
        val pkg = p.engine.smsPackagesView.first()
        val r = p.parse(NotificationText(pkg, "VM-SBICRD", cardSms, postedAt = postedAt, whenMillis = whenMillis))
        return (r as TextResult.Matched).items.single().evidence
    }

    @Test
    fun smsRepostedTwoMinutesLaterWithTheSameWhenIsADuplicate() {
        val p = NotificationParser()
        val l = Ledger()
        val a = smsEvidence(p, t0, whenMillis = t0 - 3_000)
        val b = smsEvidence(p, t0 + 2 * MIN, whenMillis = t0 - 3_000)
        assertEquals(a.sourceRef, b.sourceRef, "an update or re-post keeps the app's own time")
        l.ingest(a)
        assertIs<IngestResult.Duplicate>(l.ingest(b))
        assertEquals(1, l.transactions().size)
    }

    @Test
    fun smsRepostedWithoutWhenStillCountsOnceAndAsks() {
        // The reviewer's probe: posted 10:45, re-posted 10:47, no Notification.when known.
        val p = NotificationParser()
        val l = Ledger()
        l.ingest(smsEvidence(p, t0, whenMillis = null))
        val r = l.ingest(smsEvidence(p, t0 + 2 * MIN, whenMillis = null))
        assertIs<IngestResult.AttachedNeedsReview>(r)
        assertEquals(1, l.transactions().size)
        assertEquals(1_299_00, l.transactions().single().amountPaise)
        assertTrue(l.transactions().single().needsReview)
    }

    @Test
    fun twoSeparateIdenticalSmsWithTheirOwnTimesStayTwoWhenFarApart() {
        val p = NotificationParser()
        val l = Ledger()
        l.ingest(smsEvidence(p, t0, whenMillis = t0))
        l.ingest(smsEvidence(p, t0 + 3 * HOUR, whenMillis = t0 + 3 * HOUR))
        assertEquals(2, l.transactions().size)
    }

    @Test
    fun everyPendingScreenReReadElevenMinutesLaterCountsOnce() {
        val eng = RuleEngine.bundled()
        var checked = 0
        for (r in eng.rules) for (f in r.fixtures) {
            if (f.expect.outcome != "MATCH") continue
            val pkg = f.packageName ?: r.packages.first()
            val x = eng.evaluate(pkg, f.root, t0) as? ScreenResult.Matched ?: continue
            val ev = x.parsed.evidence
            if (ev.utr != null || ev.status == TxnStatus.FAILED || ev.occurredAt != t0) continue
            val y = (eng.evaluate(pkg, f.root, t0 + 11 * MIN) as ScreenResult.Matched).parsed.evidence
            for (order in listOf(listOf(ev, y), listOf(y, ev))) {
                val l = Ledger()
                order.forEach { l.ingest(it) }
                assertEquals(1, l.transactions().size, "${r.id}/${f.name} re-read became two payments")
                assertEquals(ev.amountPaise, l.transactions().filter { it.countsInTotals }.sumOf { it.amountPaise })
            }
            checked++
        }
        assertTrue(checked > 0, "no pending fixtures without a UTR to check")
    }

    @Test
    fun pendingScreenThenSuccessScreenWithUtrFromTheSameAppIsOneConfirmedPayment() {
        val p = ev("p", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala", status = TxnStatus.PENDING)
        val s = ev("s", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala", at = T0 + 40 * SEC, utr = "412345678901")
        val n = ev("n", Source.NOTIFICATION, app = "phonepe", cp = "Chai Wala", at = T0 + 45 * SEC)
        for (order in listOf(listOf(p, s, n), listOf(s, n, p), listOf(n, p, s))) {
            val l = Ledger(testAccounts)
            order.forEach { l.ingest(it) }
            val t = l.transactions().single()
            assertEquals(TxnStatus.CONFIRMED, t.status)
            assertFalse(t.needsReview, "a status that moves on is the same payment, no question needed")
        }
    }

    @Test
    fun reReadOfASuccessScreenWhoseUtrWasNotReadJoinsThePayment() {
        val l = Ledger(testAccounts)
        l.ingest(ev("s", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", utr = "412345678901"))
        l.ingest(ev("s2", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", at = T0 + 12 * MIN))
        assertEquals(1, l.transactions().size)
    }

    @Test
    fun resightingsWithADifferentPayeeOrBeyondTheWindowStayApart() {
        val a = ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana Store")
        assertEquals(2, ledgerOf(a, ev("b", Source.ACCESSIBILITY, app = "gpay", cp = "Samosa Corner", at = T0 + 5 * MIN)).transactions().size)
        assertEquals(2, ledgerOf(a, ev("c", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana Store", at = T0 + 31 * MIN)).transactions().size)
        assertEquals(2, ledgerOf(a, ev("d", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana Store", at = T0 + 5 * MIN, utr = "1".repeat(12)),
            ev("e", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana Store", at = T0 + 6 * MIN, utr = "2".repeat(12))).transactions().size)
    }

    @Test
    fun twoPaymentsThatBothObserversSawStayTwo() {
        // Re-sightings never undo the proof of two payments: both observers saw both.
        val e = listOf(
            ev("a1", Source.ACCESSIBILITY, app = "phonepe", cp = "Chai Wala"),
            ev("n1", Source.NOTIFICATION, app = "phonepe", at = T0 + 5 * SEC, cp = "Chai Wala"),
            ev("a2", Source.ACCESSIBILITY, app = "phonepe", at = T0 + 20 * MIN, cp = "Chai Wala"),
            ev("n2", Source.NOTIFICATION, app = "phonepe", at = T0 + 20 * MIN + 5 * SEC, cp = "Chai Wala"),
        )
        for (seed in 1L..6L) assertEquals(2, ledgerOf(*e.shuffledWith(seed).toTypedArray()).transactions().size)
    }

    @Test
    fun confirmingOrSeparatingAReSightingIsTheOwnersCall() {
        val l = ledgerOf(
            ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana"),
            ev("b", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", at = T0 + 3 * MIN),
        )
        val t = l.transactions().single()
        assertTrue(t.needsReview)
        assertFalse(l.confirm(t.id).needsReview)
        l.separate("b")
        assertEquals(2, l.transactions().size, "it really was two payments")
    }

    @Test
    fun twoManualEntriesNeverMergeEvenFromDifferentDevices() {
        val l = ledgerOf(
            ev("m1", Source.MANUAL, app = "ledgerline", cp = null),
            ev("m2", Source.MANUAL, app = "watch", cp = null, at = T0 + 10 * MIN),
        )
        assertEquals(2, l.transactions().size)
    }

    @Test
    fun reSightingRebuildEqualsIncremental() {
        val e = listOf(
            ev("a", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", status = TxnStatus.PENDING),
            ev("b", Source.ACCESSIBILITY, app = "gpay", cp = "Kirana", at = T0 + 3 * MIN, status = TxnStatus.PENDING),
            ev("c", Source.NOTIFICATION, app = "gpay", cp = "Kirana", at = T0 + 4 * MIN),
            ev("g", Source.GMAIL, cp = "kirana@ybl", at = T0 + 5 * MIN, utr = "498765432109"),
        )
        val ref = Ledger.rebuild(e, testAccounts).fingerprint()
        for (seed in 1L..8L) {
            val inc = ledgerOf(*e.shuffledWith(seed).toTypedArray()).fingerprint()
            assertEquals(ref.map { it.evidenceIds to it.needsReview }, inc.map { it.evidenceIds to it.needsReview }, "seed $seed")
        }
        assertEquals(1, ref.size)
    }
}

/** Review finding 11 (second half): a reversal notice is parsed as REVERSED and takes the payment out of totals. */
class ReversalTest {
    @Test
    fun aUpiReversalSmsReversesTheOriginalDebit() {
        val p = NotificationParser()
        val sms = "com.samsung.android.messaging"
        val t0 = IstTime.parseIso("2026-12-28T10:45")!!
        fun parse(body: String, at: Long) = (p.parse(NotificationText(sms, "AD-SBIUPI", body, postedAt = at, whenMillis = at)) as TextResult.Matched).items.single().evidence
        val debit = parse("Dear UPI user A/C X1234 debited by 250.0 on date 28Dec26 trf to CHAI WALA Refno 412345678933. If not u? call your bank. -SBI", t0)
        val back = parse("Rs.250.00 reversed to your A/c XX1234 for failed UPI txn Ref No 412345678933 on 28Dec26. -SBI", t0 + 2 * HOUR)
        assertEquals(TxnStatus.REVERSED, back.status)
        assertEquals(Direction.DEBIT, back.direction)
        val l = Ledger()
        l.ingest(debit); l.ingest(back)
        val t = l.transactions().single()
        assertEquals(TxnStatus.REVERSED, t.status)
        assertFalse(t.countsInTotals)
    }
}
