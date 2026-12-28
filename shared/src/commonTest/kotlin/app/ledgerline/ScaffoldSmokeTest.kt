package app.ledgerline

import kotlin.test.Test
import kotlin.test.assertEquals

class ScaffoldSmokeTest {
    @Test
    fun appIdsMatchTheSpec() {
        assertEquals("app.ledgerline", Ledgerline.APP_ID)
        // Same applicationId on phone and watch, or the Data Layer connects nothing.
        assertEquals("app.ledgerline", Ledgerline.WEAR_APP_ID)
        assertEquals("app.ledgerline.wear", Ledgerline.WEAR_NAMESPACE)
    }
}
