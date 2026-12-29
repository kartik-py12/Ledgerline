package app.ledgerline.parse.notification

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs the fixtures embedded in each bundled notification template, positives and negatives. */
class NotificationFixtureSelfTest {
    private val engine = NotificationParser().engine

    private fun check(id: String) {
        assertTrue(engine.templates.any { it.id == id }, "no template $id")
        val failures = engine.selfTest(id)
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
    }

    @Test fun sbiUpi() = check("sms.sbi.upi")
    @Test fun bankTransferCredit() = check("sms.bank.transfer_credit")
    @Test fun sbiCard() = check("sms.sbi.card")
    @Test fun mandate() = check("sms.mandate_debit")
    @Test fun sliceSms() = check("sms.slice")
    @Test fun sliceApp() = check("app.slice")
    @Test fun gpay() = check("app.gpay")
    @Test fun phonePe() = check("app.phonepe")
    @Test fun paytm() = check("app.paytm")
    @Test fun genericSms() = check("sms.generic")
    @Test fun upiReversal() = check("sms.upi.reversal")
    @Test fun allTemplatesCovered() = assertEquals(11, engine.templates.size)
    @Test fun everyTemplateHasANegative() {
        val withNeg = engine.templates.filter { t -> t.fixtures.any { it.expect.outcome == "NO_MATCH" } }.map { it.id }
        assertEquals(engine.templates.map { it.id }, withNeg)
    }
}
