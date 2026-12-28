package app.ledgerline.parse.email

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EmailFixtureSelfTest {
    private val engine = EmailParser().engine

    private fun check(id: String) {
        assertTrue(engine.templates.any { it.id == id }, "no template $id")
        val failures = engine.selfTest(id)
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
    }

    @Test fun statementLines() = check("email.statement.lines")
    @Test fun sbiAlert() = check("email.sbi.alert")
    @Test fun slice() = check("email.slice")
    @Test fun sbiCardReceipt() = check("email.sbicard.receipt")
    @Test fun upiAppReceipt() = check("email.upi_app.receipt")
    @Test fun allTemplatesCovered() = assertEquals(5, engine.templates.size)
}
