package app.ledgerline.wear.logic

import app.ledgerline.core.time.Days
import app.ledgerline.sync.CaptureDto
import app.ledgerline.sync.HubState
import app.ledgerline.sync.MacDto
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchCaptureMode
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 20 Dec 2026 19:30 IST, the sample "now". */
val NOW: Long = Days.IST.at(LocalDate(2026, 12, 20), 19, 30)
const val MIN: Long = 60_000L
const val HOUR: Long = 60 * MIN
val M = WatchFormat.MINUS

class WatchFormatTest {
    private val f = WatchFormat.IST

    @Test
    fun heroSplitsPaise() {
        assertEquals(WatchFormat.HeroParts("", "₹290", ".59"), f.hero(290_59))
        assertEquals(WatchFormat.HeroParts("", "₹1,10,000", ""), f.hero(1_10_000_00))
        assertEquals(WatchFormat.HeroParts(M, "₹62", ""), f.hero(-62_00))
        assertEquals(WatchFormat.HeroParts("", "₹0", ".05"), f.hero(5))
        assertEquals("₹290.59", f.hero(290_59).text)
    }

    @Test
    fun amountsAndCompact() {
        assertEquals("₹118", f.amount(118_00))
        assertEquals("₹12.50", f.amount(12_50))
        assertEquals("${M}₹40", f.amount(-40_00))
        assertEquals("₹290", f.floorRupees(290_99))
        assertEquals("${M}₹62", f.floorRupees(-62_40))
        assertEquals("₹290", f.compact(290_59))
        assertEquals("₹9,999", f.compact(9_999_99))
        assertEquals("₹12.6k", f.compact(12_690_00))
        assertEquals("₹10k", f.compact(10_000_00))
        assertEquals("₹1.2L", f.compact(1_23_456_00))
        assertEquals("₹2Cr", f.compact(2_00_00_000_00))
        assertEquals("${M}₹62", f.compact(-62_00))
        assertTrue(f.compact(99_999_99).length <= 6)
    }

    @Test
    fun timesInIst() {
        assertEquals("7:30 PM", f.time12(NOW))
        assertEquals("12:05 AM", f.time12(Days.IST.at(LocalDate(2026, 12, 20), 0, 5)))
        assertEquals("12:00 PM", f.time12(Days.IST.at(LocalDate(2026, 12, 20), 12, 0)))
        assertEquals("9:43", f.timeShort(Days.IST.at(LocalDate(2026, 12, 20), 9, 43)))
    }

    @Test
    fun dayLabels() {
        assertEquals("Today", f.dayLabel(NOW - HOUR, NOW))
        assertEquals("Yesterday", f.dayLabel(NOW - 24 * HOUR, NOW))
        assertEquals("Fri", f.dayLabel(NOW - 48 * HOUR, NOW))
        assertEquals("10 Dec", f.dayLabel(NOW - 10 * 24 * HOUR, NOW))
        assertEquals("18 May", f.shortDateIso("2027-05-18"))
        assertEquals("soon", f.shortDateIso("soon"))
        assertNull(f.shortDateIso(null))
    }

    @Test
    fun asOfAndUntil() {
        assertEquals("as of 7:30 PM", f.asOf(NOW, NOW + HOUR))
        assertEquals("as of 20 Dec", f.asOf(NOW, NOW + 24 * HOUR))
        assertEquals("until 8:30 PM", f.until(NOW + HOUR, NOW))
        assertEquals("until tomorrow 8:30 AM", f.until(NOW + 13 * HOUR, NOW))
        assertEquals("until 23 Dec", f.until(NOW + 72 * HOUR, NOW))
        assertEquals("290 rupees 59 paise", f.spoken(290_59))
        assertEquals("minus 62 rupees", f.spoken(-62_00))
    }
}

class TodayModelTest {
    private val dto = TodayDto(
        date = "2026-12-20", safeToSpend = 484_59, spent = 194_00, left = 290_59, saveToday = 421_57, savedToday = 421_57,
        streak = 9, captureState = CaptureDto(WatchCaptureMode.ON), macState = MacDto(HubState.CONNECTED_LAN), asOf = NOW,
    )

    @Test
    fun normalRingShowsWhatIsLeft() {
        val ui = TodayModel.of(dto, NOW, phoneReachable = true)
        assertEquals(TodayUi.State.NORMAL, ui.state)
        assertEquals(0.5997f, ui.leftFraction, 0.001f)
        assertEquals(0f, ui.overFraction)
        assertEquals("₹290", ui.hero.rupees)
        assertEquals(".59", ui.hero.paise)
        assertEquals("left of ₹484.59", ui.heroCaption)
        assertEquals("Saved ₹421.57 · 9 days", ui.savedLine)
        assertNull(ui.staleLabel)
        assertEquals("Capturing", ui.capture.word)
        assertTrue(ui.contentDescription.startsWith("Safe to spend today, 290 rupees 59 paise left"))
    }

    @Test
    fun overFillsTheRingAndAddsTangerine() {
        val ui = TodayModel.of(dto.copy(spent = 546_59, left = -62_00), NOW, true)
        assertEquals(TodayUi.State.OVER, ui.state)
        assertEquals(0f, ui.leftFraction)
        assertEquals(62_00f / 484_59f, ui.overFraction, 0.0001f)
        assertEquals("${M}₹62", ui.hero.sign + ui.hero.rupees)
        assertEquals("over today", ui.heroCaption)
        assertTrue(ui.contentDescription.startsWith("Over today by 62 rupees"))
    }

    @Test
    fun pendingQuickAddsDrainTheRingAtOnce() {
        val ui = TodayModel.of(dto, NOW, true, pendingSpent = 300_00, pendingCount = 2)
        assertEquals("₹290", TodayModel.of(dto, NOW, true).hero.rupees)
        assertTrue(ui.leftFraction < 0.01f && ui.leftFraction >= 0f)
        assertEquals("₹300 waiting for phone", ui.pendingNote)
        val over = TodayModel.of(dto, NOW, true, pendingSpent = 400_00, pendingCount = 1)
        assertEquals(TodayUi.State.OVER, over.state)
    }

    @Test
    fun staleOnlyWhenOldAndPhoneAwayOrANewDay() {
        assertNull(TodayModel.of(dto, NOW + 2 * HOUR, phoneReachable = true).staleLabel, "reachable phone with no news is fresh")
        assertNull(TodayModel.of(dto, NOW + 20 * MIN, phoneReachable = false).staleLabel)
        assertEquals("as of 7:30 PM", TodayModel.of(dto, NOW + 31 * MIN, phoneReachable = false).staleLabel)
        assertEquals("as of 20 Dec", TodayModel.of(dto, NOW + 5 * HOUR, phoneReachable = true).staleLabel, "past midnight the numbers are yesterday's")
    }

    @Test
    fun loadingAndEdgeCases() {
        val l = TodayModel.of(null, NOW, false)
        assertEquals(TodayUi.State.LOADING, l.state)
        assertEquals("Open Ledgerline on your phone", l.heroCaption)
        assertEquals(TodayUi.State.LOADING, TodayModel.of(TodayDto(), NOW, true).state)
        val zero = TodayModel.of(dto.copy(safeToSpend = 0, spent = 0, left = 0), NOW, true)
        assertEquals(0f, zero.leftFraction)
        assertEquals(TodayUi.State.NORMAL, zero.state)
        val zeroOver = TodayModel.of(dto.copy(safeToSpend = 0, spent = 50_00, left = -50_00), NOW, true)
        assertEquals(1f, zeroOver.overFraction)
        val noSave = TodayModel.of(dto.copy(saveToday = 0, savedToday = 0, streak = 0), NOW, true)
        assertNull(noSave.savedLine)
        assertEquals("Saving streak · 1 day", TodayModel.of(dto.copy(saveToday = 0, savedToday = 0, streak = 1), NOW, true).savedLine)
    }

    @Test
    fun captureAndMacStatus() {
        val paused = CaptureStatusModel.of(CaptureDto(WatchCaptureMode.PAUSED, NOW + HOUR), NOW)
        assertTrue(paused.paused)
        assertEquals("until 8:30 PM", paused.detail)
        assertFalse(CaptureStatusModel.of(CaptureDto(WatchCaptureMode.PAUSED, NOW - 1), NOW).paused, "expired pause reads as capturing")
        assertEquals("until you resume", CaptureStatusModel.of(CaptureDto(WatchCaptureMode.PAUSED, null), NOW).detail)
        assertTrue(CaptureStatusModel.of(null, NOW).unknown)
        assertTrue(CaptureStatusModel.of(CaptureDto(WatchCaptureMode.OFF), NOW).alert)

        assertFalse(MacStatusModel.of(MacDto(HubState.NOT_SET_UP), NOW).askVisible)
        assertFalse(MacStatusModel.of(MacDto(HubState.REVOKED), NOW).askVisible)
        assertEquals("Home Wi-Fi", MacStatusModel.of(MacDto(HubState.CONNECTED_LAN), NOW).label)
        assertEquals("Mac asleep", MacStatusModel.of(MacDto(HubState.MAC_UNREACHABLE), NOW).label)
        assertEquals("At home only", MacStatusModel.of(MacDto(HubState.AWAY_LAN_ONLY), NOW).label)
        val limited = MacStatusModel.of(MacDto(HubState.USAGE_LIMITED, until = NOW + 2 * HOUR), NOW)
        assertEquals("AI resting until 9:30 PM", limited.label)
        assertFalse(limited.askReady)
        assertEquals("Answering 2 first", MacStatusModel.of(MacDto(HubState.BUSY, queue = 2), NOW).label)
        assertTrue(MacStatusModel.of(MacDto(HubState.UNKNOWN), NOW).askVisible, "unknown future state keeps Ask; the phone decides")
        for (s in HubState.entries) assertNotNull(MacStatusModel.of(MacDto(s), NOW))
    }
}
