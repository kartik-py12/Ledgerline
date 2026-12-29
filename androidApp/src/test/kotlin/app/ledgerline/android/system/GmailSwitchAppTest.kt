package app.ledgerline.android.system

import app.ledgerline.capture.core.CaptureState
import app.ledgerline.capture.core.GmailSwitch
import app.ledgerline.capture.core.MemoryCaptureStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Review finding 2, app side: the capture screen's Gmail row reads the same switch the sync worker
 * reads, shows "needs sign-in" after Gmail refused the token, and an owner who connected Gmail before
 * the fix keeps it on after the one-time move of the old app flag.
 */
class GmailSwitchAppTest {
    private fun row(store: MemoryCaptureStore, authorised: Boolean = true) =
        store.state().let { CaptureGmail(it.gmailEnabled, it.gmailAuthNeeded) }.granted(authorised)

    @Test fun theRowFollowsTheCaptureSwitch() {
        val st = MemoryCaptureStore(CaptureState())
        assertFalse(row(st))
        GmailSwitch.connect(st)
        assertTrue(row(st))
        assertFalse("not authorised in Play services yet", row(st, authorised = false))
    }

    @Test fun aRefusedTokenTurnsTheRowOffUntilTheOwnerSignsInAgain() {
        val st = MemoryCaptureStore(CaptureState()).also(GmailSwitch::connect)
        GmailSwitch.authNeeded(st)
        assertFalse(row(st))
        GmailSwitch.connect(st)
        assertTrue(row(st))
    }

    @Test fun theOldAppFlagMovesOverOnce() {
        val st = MemoryCaptureStore(CaptureState())
        GmailSwitch.migrateLegacy(st, legacyOn = true)
        assertTrue(GmailSwitch.isOn(st))
        val off = MemoryCaptureStore(CaptureState())
        GmailSwitch.migrateLegacy(off, legacyOn = false)
        assertFalse(GmailSwitch.isOn(off))
    }
}
