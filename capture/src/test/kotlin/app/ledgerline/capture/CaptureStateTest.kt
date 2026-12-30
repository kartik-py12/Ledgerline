package app.ledgerline.capture

import app.ledgerline.capture.core.CaptureState
import app.ledgerline.capture.tile.TileText
import app.ledgerline.parse.common.IstTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptureStateTest {
    private val now = IstTime.parseIso("2026-12-28T10:45")!!

    @Test fun pauseLastsThirtyMinutes() {
        val s = CaptureState().pausedFor(now)
        assertTrue(s.isPaused(now + 29 * 60_000L))
        assertFalse(s.isPaused(now + 30 * 60_000L))
    }

    @Test fun pausedBlocksEverything() = assertFalse(CaptureState().pausedFor(now).allows("com.phonepe.app", now + 1))

    @Test fun resumeClearsPause() = assertTrue(CaptureState().pausedFor(now).resumed().allows("com.phonepe.app", now))

    @Test fun quietListBlocksOneApp() {
        val s = CaptureState().withQuiet("net.one97.paytm", true)
        assertFalse(s.allows("net.one97.paytm", now))
        assertTrue(s.allows("com.phonepe.app", now))
        assertTrue(s.withQuiet("net.one97.paytm", false).allows("net.one97.paytm", now))
    }

    @Test fun pauseClamped() {
        val s = CaptureState().pausedFor(now, 100_000)
        assertEquals(now + 24 * 60 * 60_000L, s.pausedUntil)
    }

    @Test fun todayCountRollsOverAtIstMidnight() {
        val late = IstTime.parseIso("2026-12-28T23:59")!!
        val s = CaptureState().countedOne(late).countedOne(late)
        assertEquals(2, s.countToday(late))
        val next = IstTime.parseIso("2026-12-29T00:01")!!
        assertEquals(0, s.countToday(next))
        assertEquals(1, s.countedOne(next).countToday(next))
    }

    @Test fun tileTextCapturing() = assertEquals(TileText(true, "Ledgerline", "Capturing · 3 today"), TileText.of(false, null, 3))

    @Test fun tileTextPaused() =
        assertEquals(TileText(false, "Ledgerline paused", "Until 11:15 · 1 today"), TileText.of(true, now + 30 * 60_000L, 1))
}
