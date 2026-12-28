package app.ledgerline.parse.health

import app.ledgerline.core.Source
import app.ledgerline.parse.screen.IgnoreReason
import app.ledgerline.parse.screen.ScreenResult
import app.ledgerline.parse.text.TextResult
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CaptureHealthTest {
    private val t = 1_798_436_700_000L
    private val rule = "phonepe.payment_result"

    private fun HealthState.n(o: Outcome, k: Int) = (1..k).fold(this) { s, i -> s.record(Source.ACCESSIBILITY, rule, o, t + i) }

    @Test fun lastSeenPerSource() {
        val s = HealthState().record(Source.NOTIFICATION, null, Outcome.IGNORED, t)
        assertEquals(t, s.report(t).lastSeen["NOTIFICATION"])
        assertEquals(1, s.sources["NOTIFICATION"]!!.events)
    }

    @Test fun matchRate() {
        val s = HealthState().n(Outcome.MATCHED, 3).n(Outcome.EXTRACTION_FAILED, 1)
        assertEquals(0.75, s.report(t).matchRate[rule])
    }

    @Test fun oneOddScreenIsNotLayoutChange() {
        val s = HealthState().n(Outcome.MATCHED, 6).n(Outcome.EXTRACTION_FAILED, 1)
        assertFalse(rule in s.report(t).layoutChanged)
    }

    @Test fun threeMissesInARowIsLayoutChange() {
        val s = HealthState().n(Outcome.MATCHED, 9).n(Outcome.EXTRACTION_FAILED, 2).n(Outcome.RESCUED, 1)
        assertTrue(rule in s.report(t).layoutChanged)
    }

    @Test fun recoveryClearsFlag() {
        val s = HealthState().n(Outcome.EXTRACTION_FAILED, 3).n(Outcome.MATCHED, 10)
        assertFalse(rule in s.report(t).layoutChanged)
    }

    @Test fun rescueCountsAgainstAppRule() {
        val m = ScreenResult.Matched(dummyParsed(), "generic.upi_result", rescuedFrom = rule, dedupeKey = "k")
        val s = HealthState().recordScreen(m, t)
        assertEquals(1, s.rules[rule]!!.rescued)
        assertEquals(1, s.sources["ACCESSIBILITY"]!!.evidence)
    }

    @Test fun rejectionsDoNotHurtRate() {
        val s = HealthState().recordText(Source.NOTIFICATION, TextResult.Rejected(app.ledgerline.parse.text.RejectReason.OTP), t)
            .recordScreen(ScreenResult.Ignored(IgnoreReason.SENSITIVE_SCREEN), t)
        assertTrue(s.rules.isEmpty())
    }

    @Test fun unparsedTemplateFlagged() {
        val s = (1..3).fold(HealthState()) { st, i -> st.recordText(Source.GMAIL, TextResult.Unparsed("email.sbi.alert"), t + i) }
        assertTrue("email.sbi.alert" in s.report(t).layoutChanged)
    }

    @Test fun staleSources() {
        val s = HealthState().record(Source.NOTIFICATION, null, Outcome.IGNORED, t - 4 * 86_400_000L)
            .record(Source.GMAIL, null, Outcome.IGNORED, t)
        val stale = s.report(t).staleSources
        assertTrue("NOTIFICATION" in stale && "ACCESSIBILITY" in stale)
        assertFalse("GMAIL" in stale || "MANUAL" in stale)
    }

    @Test fun serializesRoundTrip() {
        val s = HealthState().n(Outcome.MATCHED, 2)
        val json = Json.encodeToString(HealthState.serializer(), s)
        assertEquals(s, Json.decodeFromString(HealthState.serializer(), json))
    }

    private fun dummyParsed() = app.ledgerline.parse.ParsedEvidence(
        app.ledgerline.core.Evidence("ev", Source.ACCESSIBILITY, "r", app.ledgerline.core.Direction.DEBIT, 100, accountHint = null,
            counterpartyRaw = null, vpa = null, utr = null, occurredAt = t, seenAt = t, parserVersion = "a11y/x@1"), 0.55, "generic.upi_result")
}
