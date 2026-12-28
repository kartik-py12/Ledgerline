package app.ledgerline.parse.screen

import kotlin.test.Test
import kotlin.test.assertEquals

class ScreenFixtureSelfTest {
    @Test
    fun everyBundledFixturePasses() {
        val failures = RuleEngine.bundled().selfTest()
        assertEquals(emptyList(), failures, failures.joinToString("\n"))
    }
}
