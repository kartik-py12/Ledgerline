package app.ledgerline.capture

import app.ledgerline.capture.core.EnabledServices
import app.ledgerline.capture.tile.TileText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BankModeTest {
    private val pkg = "app.ledgerline"
    private val cls = "app.ledgerline.capture.a11y.LedgerlineAccessibilityService"
    private val other = "com.example.reader/.ReaderService"

    @Test fun otherServicesStayWhenOursComesAndGoes() {
        val both = EnabledServices.with(other, pkg, cls)
        assertEquals("$other:$pkg/$cls", both)
        assertEquals("already on: unchanged", both, EnabledServices.with(both, pkg, cls))
        assertEquals(other, EnabledServices.without(both, pkg, cls))
        assertEquals("", EnabledServices.without("$pkg/$cls", pkg, cls))
        assertEquals("$pkg/$cls", EnabledServices.with(null, pkg, cls))
    }

    @Test fun theShortNameIsOursAndALookalikeIsNot() {
        assertTrue(EnabledServices.has("$pkg/.capture.a11y.LedgerlineAccessibilityService", pkg, cls))
        assertEquals("", EnabledServices.without("$pkg/.capture.a11y.LedgerlineAccessibilityService", pkg, cls))
        assertFalse(EnabledServices.has("$pkg.debug/$cls", pkg, cls))
        assertFalse(EnabledServices.has(null, pkg, cls))
    }

    @Test fun theTileSaysWhatATapDoes() {
        assertEquals(TileText(false, "Bank mode", "Off"), TileText.bank(readingOn = true, canSwitch = true))
        assertEquals(TileText(true, "Bank mode on", "Tap to read screens again"), TileText.bank(readingOn = false, canSwitch = true))
        assertEquals(TileText(true, "Bank mode on", "Tap, then turn Ledgerline on"), TileText.bank(readingOn = false, canSwitch = false))
    }
}
