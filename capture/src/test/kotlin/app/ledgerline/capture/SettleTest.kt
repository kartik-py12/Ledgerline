package app.ledgerline.capture

import app.ledgerline.capture.core.Settle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettleTest {
    @Test fun aQuietScreenIsLookedAtShortlyAfterItsLastChange() {
        val s = Settle(450, 1_000)
        assertEquals(450, s.changed(0))
        assertEquals(450, s.changed(300))
        s.looked()
        assertEquals(450, s.changed(5_000))
    }

    /** Slice's result page animates for as long as it is open: an event at least every 250 ms. */
    @Test fun aScreenThatNeverStopsChangingIsStillLookedAt() {
        val s = Settle(450, 1_000)
        val looks = ArrayList<Long>()
        var due = Long.MAX_VALUE
        for (now in 0L..5_000L step 250) {
            if (now >= due) { looks += due; s.looked(); due = Long.MAX_VALUE }
            due = now + s.changed(now)
        }
        assertTrue("$looks", looks.size >= 4)
        assertTrue("$looks", looks.first() <= 1_000)
    }
}
