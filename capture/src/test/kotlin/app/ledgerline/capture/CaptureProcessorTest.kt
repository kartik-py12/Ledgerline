package app.ledgerline.capture

import app.ledgerline.capture.core.CaptureProcessor
import app.ledgerline.capture.core.CaptureState
import app.ledgerline.capture.core.EvidenceSink
import app.ledgerline.capture.core.MemoryCaptureStore
import app.ledgerline.capture.core.ScreenDeduper
import app.ledgerline.parse.ParsedEvidence
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.notification.NotificationText
import app.ledgerline.parse.screen.ScreenNode
import app.ledgerline.parse.screen.ScreenResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureProcessorTest {
    private val now = IstTime.parseIso("2026-12-28T10:45")!!
    private val got = mutableListOf<ParsedEvidence>()
    private val store = MemoryCaptureStore()
    private val p = CaptureProcessor(store, EvidenceSink { got += it })
    private val phonepe = "com.phonepe.app"

    private fun screen(vararg t: String) = ScreenNode(children = t.map { ScreenNode(text = it) })
    private val success = screen("Transaction Successful", "Paid to", "Ravi Kumar", "₹2,000", "UTR: 412345678903")

    @Test fun resultScreenReachesSink() {
        val r = p.onScreen(phonepe, success, now)
        assertTrue(r is ScreenResult.Matched)
        assertEquals(1, got.size)
        assertEquals(1, store.state().countToday(now))
        assertEquals(1, store.health().rules["phonepe.payment_result"]!!.matched)
    }

    @Test fun reRenderedScreenEmittedOnce() {
        repeat(5) { p.onScreen(phonepe, success, now + it * 1000L) }
        assertEquals(1, got.size)
        assertEquals(1, store.state().countToday(now))
    }

    @Test fun pausedReadsNothing() {
        store.updateState { it.pausedFor(now) }
        assertNull(p.onScreen(phonepe, success, now + 1000))
        assertTrue(got.isEmpty())
        assertTrue(store.health().sources.isEmpty())
    }

    @Test fun quietAppReadsNothing() {
        store.updateState { it.withQuiet(phonepe, true) }
        assertNull(p.onScreen(phonepe, success, now))
    }

    @Test fun nonAllowlistedPackageReadsNothing() = assertNull(p.onScreen("com.whatsapp", success, now))

    @Test fun notificationReachesSink() {
        val r = p.onNotification(NotificationText("com.samsung.android.messaging", "AD-SBIUPI",
            "Dear UPI user A/C X1234 debited by 150.0 on date 28Dec26 trf to CHAI WALA Refno 412345678901. -SBI", postedAt = now), now)
        assertTrue(r is app.ledgerline.parse.text.TextResult.Matched)
        assertEquals(15_000L, got.single().evidence.amountPaise)
    }

    @Test fun otpNotificationNothingStored() {
        p.onNotification(NotificationText("com.samsung.android.messaging", "AD-SBIOTP", "482913 is your OTP for Rs 150. -SBI", postedAt = now), now)
        assertTrue(got.isEmpty())
        assertEquals(0, store.state().countToday(now))
        assertTrue(!store.health().toString().contains("482913"))
    }

    @Test fun onlyPaymentAppTextsWithAnAmountGoToTheReader() {
        val unread = mutableListOf<app.ledgerline.parse.reader.UnreadText>()
        val p2 = CaptureProcessor(store, EvidenceSink { got += it }, unread = { unread += it })
        fun post(pkg: String, text: String) = p2.onNotification(NotificationText(pkg, "Hello", text, postedAt = now), now)
        post("indwin.c3.shareapp", "₹25 is on its way to TEST SHOP")
        post("indwin.c3.shareapp", "Your weekly summary is here")
        post("indwin.c3.shareapp", "482913 is your OTP for ₹25")
        post("com.samsung.android.messaging", "I'll pay you ₹25 tomorrow")
        store.updateState { it.pausedFor(now) }
        post("indwin.c3.shareapp", "₹26 is on its way to TEST SHOP")
        assertEquals(listOf("indwin.c3.shareapp"), unread.map { it.app })
        assertTrue(got.isEmpty())
    }

    @Test fun overridesApplied() {
        val custom = """{"id":"phonepe.payment_result","app":"phonepe","version":9,"packages":["com.phonepe.app"],
            "successMarkers":["Woohoo"],"fields":{"amount":[{"regex":"(₹[0-9,]+)"}],"payee":[{"regex":"^To (.+)$"}]}}"""
        val p2 = CaptureProcessor(MemoryCaptureStore(overrides = listOf(custom)), EvidenceSink { got += it })
        p2.onScreen(phonepe, screen("Woohoo", "₹5", "To Chai Wala", "UPI"), now)
        assertEquals("a11y/phonepe.payment_result@9", got.single().evidence.parserVersion)
    }

    @Test fun screenPackagesIncludeGenericFallbackApps() =
        assertTrue("com.dreamplug.androidapp" in p.screenPackages && phonepe in p.screenPackages)

    @Test fun deduperForgetsAfterTtl() {
        val d = ScreenDeduper(ttlMs = 1000)
        assertTrue(d.shouldEmit("k", 0)); assertTrue(!d.shouldEmit("k", 500)); assertTrue(d.shouldEmit("k", 2000))
    }

    @Test fun deduperBounded() {
        val d = ScreenDeduper(ttlMs = 1_000_000, maxKeys = 3)
        listOf("a", "b", "c", "d").forEach { d.shouldEmit(it, 0) }
        assertTrue(d.shouldEmit("a", 1))
    }

    @Test fun failedPaymentNotCountedButStillSubmitted() {
        p.onScreen(phonepe, screen("Transaction Failed", "₹750"), now)
        assertEquals(1, got.size)
        assertEquals(0, store.state().countToday(now))
    }

    @Test fun stateDefaultsRunning() = assertTrue(CaptureState().allows(phonepe, now))
}
