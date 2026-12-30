package app.ledgerline.capture

import app.ledgerline.capture.core.CaptureProcessor
import app.ledgerline.capture.core.CaptureStore
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.MemoryCaptureStore
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.health.HealthState
import app.ledgerline.parse.screen.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review finding 18: health bookkeeping wrote the whole HealthState to SharedPreferences on every
 * screen evaluation (every half second while a UPI app with a timer or carousel was open), counted
 * re-renders of one result screen many times, and evaluated every content event.
 */
class HealthDebounceTest {
    private val now = IstTime.parseIso("2026-12-28T10:45")!!
    private val phonepe = "com.phonepe.app"
    private fun screen(vararg t: String) = ScreenNode(children = t.map { ScreenNode(text = it) })
    private val home = screen("Scan any QR", "Pay contacts", "Offers for you")
    private val success = screen("Transaction Successful", "Paid to", "Ravi Kumar", "₹2,000", "UTR: 412345678903")

    private class CountingStore(private val inner: MemoryCaptureStore = MemoryCaptureStore()) : CaptureStore by inner {
        var healthWrites = 0
        override fun updateHealth(f: (HealthState) -> HealthState) { healthWrites++; inner.updateHealth(f) }
    }

    @Test fun aBusyScreenWritesHealthAtMostEveryThirtySeconds() {
        val store = CountingStore()
        val p = CaptureProcessor(store, EvidenceSink { }, screenGapMs = 0)
        repeat(40) { p.onScreen(phonepe, home, now + it * 500L) } // 20 s of carousel ticks
        assertTrue("writes: ${store.healthWrites}", store.healthWrites <= 1)
        p.flushHealth()
        assertEquals(40, store.health().sources.values.sumOf { it.events })
    }

    @Test fun aCaptureIsWrittenAtOnceAndReRendersCountOnce() {
        val store = CountingStore()
        val p = CaptureProcessor(store, EvidenceSink { }, screenGapMs = 0)
        p.onScreen(phonepe, home, now)
        p.onScreen(phonepe, success, now + 1_000)
        assertEquals("a capture flushes", 1, store.healthWrites)
        assertEquals(1, store.health().rules["phonepe.payment_result"]!!.matched)
        repeat(5) { p.onScreen(phonepe, success, now + 2_000 + it * 700L) }
        p.flushHealth()
        assertEquals("re-renders of one sighting", 1, store.health().rules["phonepe.payment_result"]!!.matched)
    }

    @Test fun screensOfOnePackageAreSpacedButNeverDropped() {
        val p = CaptureProcessor(MemoryCaptureStore(), EvidenceSink { }, screenGapMs = 1_500)
        assertEquals(0, p.screenDelay(phonepe, now))
        p.onScreen(phonepe, home, now)
        assertEquals(1_100, p.screenDelay(phonepe, now + 400))
        assertEquals(0, p.screenDelay(phonepe, now + 1_500))
        assertEquals("other apps are not held back", 0, p.screenDelay("net.one97.paytm", now + 400))
    }
}
