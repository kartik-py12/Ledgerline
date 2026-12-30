package app.ledgerline.android.system

import app.ledgerline.net.InvitePreviewView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Review finding 5 (invites): the words of the confirmation an invite link now needs, and which links count as invites. */
class LinkConfirmTest {
    @Test fun onlyServerShapedTokensAreInvites() {
        assertEquals("Abc_def-0123456789xyzQ", InviteText.code("Abc_def-0123456789xyzQ"))
        assertNull(InviteText.code("short"))
        assertNull(InviteText.code("has space in it 0123456789"))
        assertNull(InviteText.code("../../etc/passwd-0123456789"))
        assertNull(InviteText.code(null))
    }

    @Test fun theConfirmationNamesWhoInvitedAndWhatTheySee() {
        val p = InvitePreviewView(kind = "group", inviterName = "Asha Verma", groupName = "Flat", valid = true)
        assertEquals("Join \"Flat\"?", InviteText.title(p))
        assertTrue(InviteText.message(p).startsWith("Invited by Asha Verma."))
        assertTrue(InviteText.message(p).contains("Google account"))
        assertEquals("Join a shared group?", InviteText.title(null))
        assertEquals("Add Ravi Nair as a friend?", InviteText.title(InvitePreviewView(kind = "friend", inviterName = "Ravi Nair", valid = true)))
    }
}
