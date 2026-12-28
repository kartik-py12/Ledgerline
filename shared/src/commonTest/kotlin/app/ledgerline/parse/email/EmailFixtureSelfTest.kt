package app.ledgerline.parse.email

import kotlin.test.Test
import kotlin.test.assertEquals

class EmailFixtureSelfTest {
    @Test
    fun everyBundledFixturePasses() {
        val failures = EmailParser().engine.selfTest()
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
    }
}
