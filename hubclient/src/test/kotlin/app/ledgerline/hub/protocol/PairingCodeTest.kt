// Vendored from Wristline (MIT), wear/protocol tests at bb7f4c4. See hubclient/NOTICE.md.
package app.ledgerline.hub.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PairingCodeTest {
    @Test fun formatsWithSpace() {
        assertEquals("4821 7730", PairingCode("48217730").display)
        assertEquals("00000042", String(PairingCode("00000042").secretBytes()))
    }

    @Test fun generatesEightDigits() {
        val seen = HashSet<String>()
        repeat(2000) {
            val c = PairingCode.generate()
            assertEquals(8, c.digits.length)
            assertTrue(c.digits.all(Char::isDigit))
            seen += c.digits
        }
        assertTrue(seen.size > 1990) // collisions in 10^8 space are vanishingly rare
    }

    @Test(expected = IllegalArgumentException::class) fun rejectsBadCode() { PairingCode("1234 567") }
}
