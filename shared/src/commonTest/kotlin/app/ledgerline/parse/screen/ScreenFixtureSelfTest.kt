package app.ledgerline.parse.screen

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Runs the fixtures embedded in each bundled screen rule (success, failure, pending, non-payment). */
class ScreenFixtureSelfTest {
    private val engine = RuleEngine.bundled()

    private fun check(id: String) {
        assertTrue(engine.rules.any { it.id == id }, "no rule $id")
        val failures = engine.selfTest(id)
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
    }

    @Test fun slice() = check("slice.payment_result")
    @Test fun paytm() = check("paytm.payment_result")
    @Test fun phonePe() = check("phonepe.payment_result")
    @Test fun googlePay() = check("gpay.payment_result")
    @Test fun yonoSbi() = check("yono.payment_result")
    @Test fun bhim() = check("bhim.payment_result")
    @Test fun genericUpi() = check("generic.upi_result")
    @Test fun everyRuleCovered() = assertEquals(7, engine.rules.size)
    @Test fun fixtureCount() = assertTrue(engine.rules.sumOf { it.fixtures.size } >= 40)
}
