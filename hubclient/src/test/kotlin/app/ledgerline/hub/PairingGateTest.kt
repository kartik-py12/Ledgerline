package app.ledgerline.hub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review finding 5: what the phone does with a `wristline://pair` link before anything is dialled. */
class PairingGateTest {
    private val now = 1_766_900_000_000L
    private fun link(addr: String, exp: Long = now / 1000 + 300) = "wristline://pair?v=1&id=c0ffee42&addr=$addr&s=AbCdEfGhIjKlMnOpQrStUv&exp=$exp"

    @Test fun aHomeWiFiLinkAsksTheOwnerWithTheMacsId() {
        val r = PairingGate.review(link("192.168.1.20:47821"), current = null, relayAllowed = false, aiOff = false, now = now) as PairReview.Confirm
        assertEquals("c0ffee42", r.bridgeId)
        assertEquals("Pair with this Mac?", r.title)
        assertTrue(r.message.contains("c0ffee42"))
        assertTrue(r.message.contains("192.168.1.20"))
    }

    @Test fun replacingAPairedMacSaysSo() {
        val r = PairingGate.review(link("mac.local:47821"), PairedMac("Old MacBook", "a1b2c3d4"), relayAllowed = false, aiOff = false, now = now) as PairReview.Confirm
        assertEquals("Replace Old MacBook?", r.title)
        assertTrue(r.message.contains("forget this phone"))
        val same = PairingGate.review(link("mac.local:47821"), PairedMac("Asha's Mac", "c0ffee42"), false, false, now) as PairReview.Confirm
        assertTrue(same.sameMac)
        assertEquals("Pair again with Asha's Mac?", same.title)
    }

    @Test fun macAiThatIsOffStaysOffUnlessChosen() {
        val r = PairingGate.review(link("10.0.0.5:47821"), null, false, aiOff = true, now = now) as PairReview.Confirm
        assertTrue(r.message.contains("stays off"))
        val on = PairingGate.review(link("10.0.0.5:47821"), null, false, aiOff = false, now = now) as PairReview.Confirm
        assertFalse(on.message.contains("stays off"))
    }

    @Test fun tailscaleOnlyWithTheRelaySwitchAndPublicNever() {
        assertEquals(PairReview.Refused(PairingGate.NOT_HOME), PairingGate.review(link("100.101.1.2:47821"), null, relayAllowed = false, aiOff = false, now = now))
        assertTrue(PairingGate.review(link("100.101.1.2:47821"), null, relayAllowed = true, aiOff = false, now = now) is PairReview.Confirm)
        assertEquals(PairReview.Refused(PairingGate.NOT_HOME), PairingGate.review(link("evil.example.com:47821"), null, false, false, now))
        assertEquals(PairReview.Refused(app.ledgerline.hub.protocol.HostPolicy.NOT_LOCAL), PairingGate.review(link("8.8.8.8:47821"), null, relayAllowed = true, aiOff = false, now = now))
        assertEquals(PairReview.Refused(PairingGate.NOT_HOME), PairingGate.review(link("127.0.0.1:47821"), null, false, false, now))
    }

    @Test fun expiredAndForeignLinksAreRefused() {
        assertEquals(PairReview.Refused(PairingGate.EXPIRED), PairingGate.review(link("192.168.1.20:47821", exp = 1_000), null, false, false, now))
        assertTrue(PairingGate.review("https://example.com/pair", null, false, false, now) is PairReview.Refused)
    }
}
