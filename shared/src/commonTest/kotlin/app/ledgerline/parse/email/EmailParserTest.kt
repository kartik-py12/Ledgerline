package app.ledgerline.parse.email

import app.ledgerline.core.Source
import app.ledgerline.parse.text.TextResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

class EmailParserTest {
    private val parser = EmailParser()
    private val t0 = 1_798_436_700_000L // 2026-12-28T10:35 IST

    private val sbiHtml = """
        <html><head><style>td{color:red}</style><title>Alert</title></head><body>
        <table><tr><td>Dear Customer,</td></tr>
        <tr><td>Your A/C XXXXX1234 has a debit by transfer of Rs&nbsp;4,500.00 on 28/12/26. Info: UPI/DR/412345678905/ASHA VERMA/SBIN/asha.verma@oksbi. Avl Bal Rs 10,000.00</td></tr>
        <!-- tracking --><tr><td>&copy; SBI</td></tr></table></body></html>
    """.trimIndent()

    @Test fun htmlAlertParsed() {
        val r = parser.parse(EmailMessage("18c0ffee00000001", "SBI Alerts <alerts@sbi.co.in>", "Transaction alert", bodyHtml = sbiHtml, internalDate = t0))
        val e = assertIs<TextResult.Matched>(r).items.single().evidence
        assertEquals(Source.GMAIL, e.source)
        assertEquals("18c0ffee00000001", e.sourceRef)
        assertEquals(450_000L, e.amountPaise)
        assertEquals("412345678905", e.utr)
        assertEquals("gmail/email.sbi.alert@1", e.parserVersion)
    }

    @Test fun plainPreferredOverHtml() {
        val r = parser.parse(EmailMessage("m2", "alerts@sbi.co.in", "Credit alert",
            bodyText = "Your A/C XXXXX1234 has a credit by transfer of Rs 100.00 on 28/12/26 by RAVI KUMAR.", bodyHtml = "<p>ignored</p>", internalDate = t0))
        assertEquals(10_000L, assertIs<TextResult.Matched>(r).items.single().evidence.amountPaise)
    }

    @Test fun wrongSenderNotParsedBySbiTemplate() {
        val r = parser.parse(EmailMessage("m3", "Fake Bank <alerts@sbi-security.example>", "Transaction alert",
            bodyText = "Your A/C XXXXX1234 has a debit by transfer of Rs 4,500.00 on 28/12/26.", internalDate = t0))
        assertTrue(r !is TextResult.Matched)
    }

    @Test fun statementLinesHaveDistinctRefs() {
        val r = parser.parse(EmailMessage("stmt1", "SBI <estatement@sbi.co.in>", "Account statement",
            bodyText = "26-12-26 UPI/DR/412345678901/CHAI WALA/YESB/chai.wala@okaxis 150.00 Dr\n26-12-26 NEFT-ACME TECH PVT LTD 45,000.00 Cr", internalDate = t0))
        val items = assertIs<TextResult.Matched>(r).items.map { it.evidence }
        assertEquals(listOf("stmt1#0", "stmt1#1"), items.map { it.sourceRef })
        assertEquals("ACME TECH PVT LTD", items[1].counterpartyRaw)
        assertEquals(app.ledgerline.core.Direction.CREDIT, items[1].direction)
    }

    @Test fun emptyBody() =
        assertEquals(TextResult.NoTemplate, parser.parse(EmailMessage("m4", "alerts@sbi.co.in", "x", internalDate = t0)))
}
