package app.ledgerline.db

import kotlin.test.Test
import kotlin.test.assertEquals

class LedgerDbSmokeTest {
    @Test
    fun schemaCreatesAndRoundTrips() {
        val driver = createInMemoryLedgerDriver()
        val db = LedgerDb(driver)
        db.metaQueries.putMeta("schema", "scaffold")
        assertEquals("scaffold", db.metaQueries.getMeta("schema").executeAsOne())
        driver.close()
    }
}
