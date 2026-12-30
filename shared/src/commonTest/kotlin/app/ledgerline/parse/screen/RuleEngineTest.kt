package app.ledgerline.parse.screen

import app.ledgerline.core.Direction
import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleEngineTest {
    private val engine = RuleEngine.bundled()
    private val seen = RuleEngine.FIXTURE_SEEN_AT
    private val slice = "indwin.c3.shareapp"
    private val phonepe = "com.phonepe.app"

    private fun n(vararg texts: String) = ScreenNode(children = texts.map { ScreenNode(text = it) })

    private fun sliceSuccess(utr: String? = "412345678901", time: String? = "28 Dec 2026, 10:42 am") = n(
        *listOfNotNull("Payment successful", "₹250", "Paid to", "Chai Wala", "chai.wala@okaxis", time, utr?.let { "UTR $it" }).toTypedArray(),
    )

    @Test fun everyAppRuleHasSuccessFailurePendingAndNegativeFixtures() {
        for (rule in engine.rules) {
            val kinds = rule.fixtures.map { f -> f.expect.status ?: f.expect.outcome }.toSet()
            assertTrue("CONFIRMED" in kinds, "${rule.id} lacks a success fixture")
            assertTrue("FAILED" in kinds, "${rule.id} lacks a failure fixture")
            assertTrue("PENDING" in kinds, "${rule.id} lacks a pending fixture")
            assertTrue("NO_MATCH" in kinds, "${rule.id} lacks a non-payment fixture")
        }
    }

    @Test fun allowlistIsTheSixApps() = assertEquals(
        setOf("indwin.c3.shareapp", "net.one97.paytm", "com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "com.sbi.lotusintouch", "in.org.npci.upiapp"),
        engine.packages,
    )

    @Test fun evidenceShape() {
        val e = assertNotNull(engine.parse(slice, sliceSuccess(), seen))
        assertEquals(Source.ACCESSIBILITY, e.source)
        assertEquals(Direction.DEBIT, e.direction)
        assertEquals(25_000L, e.amountPaise)
        assertEquals("INR", e.currency)
        assertEquals("Chai Wala", e.counterpartyRaw)
        assertEquals("chai.wala@okaxis", e.vpa)
        assertEquals("412345678901", e.utr)
        assertEquals("Slice", e.accountHint)
        assertEquals("slice", e.app)
        assertEquals("a11y/slice.payment_result@1", e.parserVersion)
        assertEquals(seen, e.seenAt)
        assertTrue(e.id.startsWith("ev_"))
    }

    @Test fun sourceRefStableAcrossReReads() {
        val a = engine.parse(slice, sliceSuccess(), seen)!!
        val b = engine.parse(slice, sliceSuccess(), seen + 5 * 60_000L)!!
        assertEquals(a.sourceRef, b.sourceRef)
        assertEquals(a.id, b.id)
    }

    @Test fun sourceRefWithoutUtrIncludesMinute() {
        val a = engine.parse(slice, sliceSuccess(utr = null, time = null), seen)!!
        val b = engine.parse(slice, sliceSuccess(utr = null, time = null), seen + 2 * 60_000L)!!
        assertNotEquals(a.sourceRef, b.sourceRef)
        val c = engine.parse(slice, sliceSuccess(utr = null, time = null), seen + 10_000L)!!
        assertEquals(a.sourceRef, c.sourceRef)
    }

    @Test fun differentAmountDifferentRef() {
        val a = engine.parse(slice, sliceSuccess(), seen)!!
        val b = engine.parse(slice, n("Payment successful", "₹251", "Paid to", "Chai Wala", "UTR 412345678901"), seen)!!
        assertNotEquals(a.sourceRef, b.sourceRef)
    }

    @Test fun dedupeKeyHasNoTime() {
        val a = engine.evaluate(slice, sliceSuccess(utr = null, time = null), seen) as ScreenResult.Matched
        val b = engine.evaluate(slice, sliceSuccess(utr = null, time = null), seen + 3_600_000L) as ScreenResult.Matched
        assertEquals(a.dedupeKey, b.dedupeKey)
    }

    @Test fun passwordNodeMakesWholeScreenIgnored() {
        val root = ScreenNode(children = sliceSuccess().children + ScreenNode(text = "4321", isPassword = true))
        val r = engine.evaluate(slice, root, seen)
        assertEquals(ScreenResult.Ignored(IgnoreReason.SENSITIVE_SCREEN), r)
    }

    @Test fun passwordSubtreeNeverRead() {
        val secret = ScreenNode(isPassword = true, children = listOf(ScreenNode(text = "SECRET-PIN-9999")))
        val snap = ScreenSnapshot.of(ScreenNode(children = listOf(ScreenNode(text = "hello"), secret)))
        assertTrue(snap.hadPasswordNode)
        assertFalse("SECRET" in snap.text)
    }

    @Test fun pinEntryScreenIgnored() {
        val r = engine.evaluate(slice, n("Enter 4-digit UPI PIN", "₹250", "Chai Wala"), seen)
        assertEquals(ScreenResult.Ignored(IgnoreReason.SENSITIVE_SCREEN), r)
    }

    @Test fun unknownPackageWithoutUpiLabelIgnored() {
        val r = engine.evaluate("com.example.notes", n("Payment successful", "₹250"), seen)
        assertIs<ScreenResult.Ignored>(r)
    }

    @Test fun genericRescuesChangedLayoutAndFlagsIt() {
        // PhonePe redesign: new success wording the PhonePe rule does not know yet.
        val r = engine.evaluate(phonepe, n("Money Sent Successfully", "₹2,000", "Paid to", "Ravi Kumar", "UPI Ref No. 412345678903"), seen)
        val m = assertIs<ScreenResult.Matched>(r)
        assertEquals("generic.upi_result", m.ruleId)
        assertEquals("phonepe.payment_result", m.rescuedFrom)
        assertEquals(0.55, m.parsed.confidence)
        assertEquals(phonepe, m.parsed.evidence.app)
    }

    @Test fun extractionFailedWhenMarkersButNoAmount() {
        val r = engine.evaluate(phonepe, n("Transaction Successful", "Paid to", "Ravi Kumar"), seen)
        val f = assertIs<ScreenResult.ExtractionFailed>(r)
        assertEquals("phonepe.payment_result", f.ruleId)
        assertTrue("amount" in f.missing)
    }

    @Test fun failedNeedsOnlyAmount() {
        val e = engine.parse(phonepe, n("Transaction Failed", "₹750"), seen)!!
        assertEquals(TxnStatus.FAILED, e.status)
        assertNull(e.counterpartyRaw)
    }

    @Test fun rawExcerptIsShortAndHasNoSafetyFooter() {
        val e = engine.parse("net.one97.paytm", n(
            "Paid Successfully", "₹1,250", "to Asha Verma", "UPI Ref No: 412345678902",
            "Never share your UPI PIN or OTP with anyone", "Account 123456789012345",
        ), seen)!!
        val ex = assertNotNull(e.rawExcerpt)
        assertTrue(ex.length <= 200)
        assertFalse("PIN" in ex || "OTP" in ex, ex)
    }

    @Test fun contentDescriptionIsReadToo() {
        val root = ScreenNode(children = listOf(
            ScreenNode(contentDescription = "Payment successful"), ScreenNode(text = "₹250"),
            ScreenNode(text = "Paid to"), ScreenNode(text = "Chai Wala"),
        ))
        assertNotNull(engine.parse(slice, root, seen))
    }

    @Test fun hugeTreeIsCapped() {
        val wide = ScreenNode(children = List(5_000) { ScreenNode(text = "row $it") })
        assertTrue(ScreenSnapshot.of(wide).lines.size <= ScreenSnapshot.MAX_NODES)
    }

    @Test fun overrideReplacesRuleById() {
        val custom = """{"id":"slice.payment_result","app":"slice","version":2,"packages":["indwin.c3.shareapp"],
            "successMarkers":["All done"],"accountDefault":"Slice",
            "fields":{"amount":[{"regex":"(₹[0-9]+)"}],"payee":[{"regex":"^To (.+)$"}]}}"""
        val eng = RuleEngine.withOverrides(listOf(custom))
        val e = eng.parse(slice, n("All done", "₹99", "To Chai Wala", "UPI"), seen)!!
        assertEquals("a11y/slice.payment_result@2", e.parserVersion)
        assertEquals(eng.rules.size, engine.rules.size)
    }

    @Test fun badOverrideSkippedAndReported() {
        val errors = mutableListOf<String>()
        val eng = RuleEngine.withOverrides(listOf("{not json", """{"id":"x","app":"x","version":1,"packages":["p"],"successMarkers":["("]}""")) { s, _ -> errors += s }
        assertEquals(2, errors.size)
        assertEquals(engine.rules.size, eng.rules.size)
    }

    @Test fun shortJsonNamesDecode() {
        val node = RuleEngine.json.decodeFromString(ScreenNode.serializer(), """{"t":"a","id":"x:id/y","d":"b","c":"TextView","pw":false,"ch":[{"t":"c"}]}""")
        assertEquals("a", node.text); assertEquals("x:id/y", node.viewIdResourceName); assertEquals(1, node.children.size)
    }

    @Test fun viewIdSuffixMatch() {
        val snap = ScreenSnapshot.of(ScreenNode(children = listOf(ScreenNode(text = "₹5", viewIdResourceName = "com.x:id/tv_amount"))))
        assertEquals(1, snap.byViewIdSuffix("tv_amount").size)
    }

    @Test fun creditDetectedOnReceivedScreen() {
        val e = engine.parse(phonepe, n("Transaction Successful", "Received from", "Neha Gupta", "₹5,000", "UTR: 412345678913"), seen)!!
        assertEquals(Direction.CREDIT, e.direction)
    }

    @Test fun collectRequestExcludedEvenWithSuccessWords() {
        val r = engine.evaluate(phonepe, n("Ravi Kumar is requesting ₹500", "Payment Successful", "Pay"), seen)
        assertIs<ScreenResult.Ignored>(r)
    }
}
