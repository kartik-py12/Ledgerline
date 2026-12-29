package app.ledgerline.android.logic

import app.ledgerline.core.CaptureMode
import app.ledgerline.core.sample.SampleData
import app.ledgerline.sync.TodayDto
import app.ledgerline.sync.WatchCaptureMode
import app.ledgerline.sync.WatchCodec
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.time.Instant
import app.ledgerline.capture.core.CaptureState as CaptureModuleState

/**
 * Review finding 19 and item 22: the capture module's switch is the one capture state, the UI's
 * view of it round-trips (a quiet app can always be unquieted), and a pause that runs out, or a new
 * day, is pushed to the watch and the tile without anyone touching the switch.
 */
class CaptureModelTest {
    private val month = SampleData.month()
    private val rig = TestRig(month.book(), month.now)

    @After fun tearDown() = rig.close()

    @Test fun aQuietPackageWithCapitalsCanBeUnquietedThroughTheUi() {
        val s = CaptureModuleState().withQuiet("com.Example.UpiPay", true)
        val shown = CaptureMapping.toCore(s, 0).quietApps.single()
        // The UI hands back what it showed.
        assertTrue(s.withQuiet(shown, false).quietPackages.isEmpty())
        assertTrue("case-insensitive removal", s.withQuiet("com.example.upipay", false).quietPackages.isEmpty())
    }

    /** A switch paused until [until] whose clock the test moves; counts tile refreshes. */
    private class TimedCapture(@Volatile var clock: Long, private val until: Long) : CaptureControl {
        val tiles = java.util.concurrent.atomic.AtomicInteger()
        override fun state(now: Long) = app.ledgerline.core.CaptureState(mode = if (now < until) CaptureMode.PausedUntil(until) else CaptureMode.On)
        override fun pause(minutes: Int) {}
        override fun resume() {}
        override fun onChange(listener: () -> Unit) {}
        override fun refreshTile() { tiles.incrementAndGet() }
    }

    @Test fun aPauseThatRunsOutIsPushedToTheWatchAndTheTile() = runBlocking {
        val start = month.now
        val capture = TimedCapture(start, until = start + 50)
        val puts = java.util.concurrent.CopyOnWriteArrayList<Pair<String, ByteArray>>()
        val c = AppController(rig.scope, rig.writer, rig.hub, ReplicaMapper(ByteArray(32) { 3 }), { p, b -> puts += p to b }, capture,
            now = { capture.clock }, debounceMs = 0, pauseSlackMs = 20)
        c.start()
        rig.until("paused on the watch") { last(puts)?.captureState?.mode == WatchCaptureMode.PAUSED }
        capture.clock = start + 60 // the pause has run out; nobody touched the switch
        rig.until("the watch shows capture on again") { last(puts)?.captureState?.mode == WatchCaptureMode.ON }
        rig.until("the tile was asked to redraw") { capture.tiles.get() == 1 }
    }

    @Test fun theNextDayIsAFewSecondsAfterIstMidnight() {
        val at = month.now
        val wait = rig.controller.msUntilNextDay(at)
        val then = Instant.fromEpochMilliseconds(at + wait).toLocalDateTime(TimeZone.of("Asia/Kolkata"))
        assertEquals(0, then.hour)
        assertEquals(0, then.minute)
        assertEquals(5, then.second)
        assertTrue(wait <= 86_400_000L + 5_000)
    }

    @Test fun aRevokedPairingSaysPairAgainNotAssistantStopped() {
        assertEquals(HubBridge.REVOKED_TEXT, HubBridge.failureText("revoked"))
        assertEquals(app.ledgerline.sync.AskFailure.REVOKED, HubBridge.failure("revoked"))
        assertEquals(app.ledgerline.sync.AskFailure.AGENT_ERROR, HubBridge.failure("agent_error"))
    }

    private fun last(puts: List<Pair<String, ByteArray>>): TodayDto? =
        puts.lastOrNull { it.first == WatchPaths.TODAY }?.let { WatchCodec.decode(TodayDto.serializer(), it.second) }

    @Test fun thePhonesAskTimeoutIsTheWatchContractsDeadline() {
        assertEquals(app.ledgerline.sync.WatchPaths.ASK_PHONE_DEADLINE_MS, app.ledgerline.hub.LedgerlineHubClient.DEFAULT_ASK_TIMEOUT_MS)
        assertEquals(180_000L, app.ledgerline.sync.WatchPaths.ASK_PHONE_DEADLINE_MS)
    }

    @Test fun phoneAndWatchScrubPayeesTheSameWay() {
        for (raw in listOf("BEACH SHACK chai.wala@okaxis", "Rent A/c XX1234 Ref 612345678901", "ravi.k@okicici", "UTR 612345678901", "SBI Card")) {
            assertEquals(raw, app.ledgerline.sync.PayeeScrub.payee(raw)?.let(app.ledgerline.core.Names::display), Payees.scrub(raw))
        }
    }
}
