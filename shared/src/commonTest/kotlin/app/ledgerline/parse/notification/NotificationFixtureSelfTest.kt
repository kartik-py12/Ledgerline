package app.ledgerline.parse.notification

import kotlin.test.Test
import kotlin.test.assertEquals

class NotificationFixtureSelfTest {
    @Test
    fun everyBundledFixturePasses() {
        val failures = NotificationParser().engine.selfTest()
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
    }
}
