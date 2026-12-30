package app.ledgerline.capture

import app.ledgerline.capture.core.CaptureProcessor
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.MemoryCaptureStore
import app.ledgerline.capture.core.PictureLine
import app.ledgerline.capture.core.PictureText
import app.ledgerline.capture.core.UnreadScreens
import app.ledgerline.capture.core.UnreadScreens.Next
import app.ledgerline.capture.core.UnreadScreens.Source
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.reader.UnreadText
import app.ledgerline.parse.screen.ScreenNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Made-up screens in the shape of a payment app that puts no text in the accessibility tree. */
class UnreadScreensTest {
    private val now = IstTime.parseIso("2026-12-30T12:06")!!
    private val slice = "indwin.c3.shareapp"
    private val store = MemoryCaptureStore()
    private val got = mutableListOf<UnreadText>()
    private val s = UnreadScreens(store, { got += it }, dailyCap = 3)
    private val result = "Paid ₹25\nTo TEST KIRANA\n30 December 26, 12:06 pm • UPI\n₹5 saved\nAdded to Round ups\nDone"

    private fun hidden(vararg extra: ScreenNode) = ScreenNode(children = listOf(ScreenNode(viewIdResourceName = "x:id/amount"), ScreenNode(contentDescription = "Back")) + extra)
    private fun source(tree: ScreenNode, typing: Boolean = false, activity: String? = "x.TransactionHostActivity"): Source {
        val res = CaptureProcessor(store, EvidenceSink { }).onScreen(slice, tree, now)
        return s.source(res, tree, typing, activity)
    }

    @Test fun aScreenWithoutTextNeedsAPictureUnlessSomethingSecretIsOnIt() {
        assertEquals(Source.PICTURE, source(hidden()))
        assertEquals(Source.NONE, source(hidden(ScreenNode(children = listOf(ScreenNode(isPassword = true))))))
        assertEquals(Source.NONE, source(hidden(), typing = true))
        assertEquals("the PIN page", Source.NONE, source(hidden(), activity = "org.npci.upi.security.pinactivitycomponent.GetCredential"))
        assertEquals(Source.NONE, source(hidden(ScreenNode(text = "Enter UPI PIN"))))
        store.updateState { it.pausedFor(now) }
        assertEquals("paused", Source.NONE, source(hidden()))
    }

    /** The shape of Slice's real result page: no text at all, but a long test label on every part. */
    @Test fun labelsForTheAppsOwnTestsAreNotText() {
        val labels = listOf(
            "transactionStatusV2Root", "transactionStatusSuccessRoot", "transactionStatusTerminalLottie_view", "terminal_branding_icon_view",
            "view_details_cta", "depositswidgetaction_list_item", "transaction_status_close_btn",
        )
        val page = ScreenNode(children = labels.map { ScreenNode(viewIdResourceName = it, contentDescription = it) })
        assertEquals(Source.PICTURE, source(page))
        assertEquals("the PIN page stays unread", Source.NONE, source(page, activity = "org.npci.upi.security.pinactivitycomponent.GetCredential"))
        assertEquals(Source.NONE, source(ScreenNode(children = page.children + ScreenNode(isPassword = true))))
    }

    @Test fun aPopupDoesNotHideWhichPageItIsOn() {
        assertEquals(listOf(true, false, false), listOf("org.npci.upi.Pin", "android.app.Dialog", "Toast").map(UnreadScreens::isActivity))
    }

    @Test fun aScreenWithTextNeverNeedsAPicture() {
        assertEquals(Source.TREE, source(ScreenNode(children = listOf(ScreenNode(text = "₹25 went to TEST KIRANA")))))
        assertEquals(Source.NONE, source(ScreenNode(children = listOf(ScreenNode(text = "Choose who to pay from your contacts, or scan any code to begin. Recent people appear here.")))))
    }

    @Test fun sentOnceWhenTwoLooksAgree() {
        assertEquals(Next.LOOK_AGAIN, s.look(slice, "", now))
        assertEquals("the animation gave way to the result", Next.LOOK_AGAIN, s.look(slice, result, now + 1_200))
        assertTrue(got.isEmpty())
        assertEquals("a letter read differently is the same screen", Next.DONE, s.look(slice, result.replace("KIRANA", "K1RANA"), now + 2_400))
        assertEquals(1, got.size)
        s.look(slice, result, now + 60_000); s.look(slice, result.replace("Done", "D0ne"), now + 61_200)
        assertEquals("opened again: not sent again", 1, got.size)
        val other = result.replace("₹25", "₹26")
        s.look(slice, other, now + 70_000); s.look(slice, other, now + 71_200)
        assertEquals(2, got.size)
    }

    @Test fun stopsLookingAtAScreenThatNeverSettlesAndSendsNothingWithoutANumber() {
        val next = (1..8).map { s.look(slice, "Offer $it$it", now + it * 1_200L) }
        assertEquals(Next.DONE, next[5])
        s.look(slice, "Payment on its way", now + 60_000); s.look(slice, "Payment on its way", now + 61_200)
        s.look(slice, "Updated 12:06 pm 87%", now + 80_000); s.look(slice, "Updated 12:06 pm 87%", now + 81_200)
        assertTrue(got.isEmpty())
    }

    @Test fun aPinPromptInThePictureOrAPauseSendsNothing() {
        repeat(3) { s.look(slice, "Enter 4-digit UPI PIN\nSending ₹25", now + it * 1_200L) }
        s.look(slice, result, now + 20_000)
        store.updateState { it.pausedFor(now + 20_500) }
        s.look(slice, result, now + 21_200)
        assertTrue(got.isEmpty())
    }

    @Test fun aDayHasACap() {
        for (i in 1..5) repeat(2) { s.look(slice, "Balance ₹$i.00", now + i * 20_000L + it * 1_200) }
        assertEquals(3, got.size)
        val tomorrow = now + 86_400_000
        repeat(2) { s.look(slice, "Balance ₹9.00", tomorrow + it * 1_200) }
        assertEquals(4, got.size)
    }

    @Test fun theNightlyCheckMayReadOnAfterTheDaysShareIsUsed() {
        for (i in 1..4) repeat(2) { s.look(slice, "Balance ₹$i.00", now + i * 20_000L + it * 1_200) }
        assertEquals(3, got.size)
        store.updateState { it.copy(balanceCheckUntil = now + 600_000) }
        repeat(2) { s.look(slice, "Balance ₹8.00", now + 200_000 + it * 1_200) }
        assertEquals(4, got.size)
        repeat(2) { s.look(slice, "Balance ₹9.00", now + 700_000 + it * 1_200) }
        assertEquals("over", 4, got.size)
    }

    @Test fun rowsKeepALabelAndItsAmountTogether() {
        val text = PictureText.join(listOf(
            PictureLine("₹1,234", 800, 402, 1000, 450), PictureLine("Savings", 40, 400, 300, 446), PictureLine("Jar", 40, 520, 200, 560),
            PictureLine("₹50", 800, 518, 900, 562), PictureLine("Balances", 40, 100, 400, 180), PictureLine(" ", 0, 0, 1, 1),
        ))
        assertEquals("Balances\nSavings ₹1,234\nJar ₹50", text)
    }
}
