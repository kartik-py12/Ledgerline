package app.ledgerline.ui

import app.ledgerline.ui.data.FakeRepository
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.HubStatus
import app.ledgerline.ui.data.QuickAdd
import app.ledgerline.ui.data.UpiRequest
import app.ledgerline.ui.screens.ask.AskBlock
import app.ledgerline.ui.screens.ask.AskMessage
import app.ledgerline.ui.screens.ask.AskPhase
import app.ledgerline.ui.screens.ask.AskPresenter
import app.ledgerline.ui.state.Chips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class AskPresenterTest {
    @Test fun answerFlowGoesThroughStagesAndSpeaksOnce() = runTest {
        val r = FakeRepository(stageDelayMillis = 1_000)
        val spoken = ArrayList<String>()
        val p = AskPresenter(r, CoroutineScope(StandardTestDispatcher(testScheduler)), { spoken += it })
        p.send("Can I buy the smart glasses right now?")
        assertIs<AskPhase.Thinking>(p.state.value.phase)
        runCurrent()
        assertEquals("Reading your ledger", (p.state.value.phase as AskPhase.Thinking).line)
        testScheduler.advanceTimeBy(1_001); runCurrent()
        assertEquals("Checking prices", (p.state.value.phase as AskPhase.Thinking).line)
        advanceUntilIdle()
        assertEquals(AskPhase.Idle, p.state.value.phase)
        val answer = assertIs<AskMessage.Answer>(p.state.value.messages.last())
        assertTrue(answer.outcome.numbers.isNotEmpty())
        assertEquals(1, spoken.size)
        assertTrue(p.state.value.speaking)
    }

    @Test fun quickAddNeedsNoMac() = runTest {
        val r = FakeRepository(hub = HubStatus(HubState.MAC_UNREACHABLE))
        val before = r.transactions().size
        val p = AskPresenter(r, CoroutineScope(StandardTestDispatcher(testScheduler)))
        p.send("250 chai from Slice")
        advanceUntilIdle()
        val added = assertIs<AskMessage.Added>(p.state.value.messages.last())
        assertEquals(250_00, added.outcome.amountPaise)
        assertEquals("Slice", added.outcome.account)
        assertEquals(before + 1, r.transactions().size)
    }

    @Test fun awayFromHomeHoldsTheQuestion() = runTest {
        val p = AskPresenter(FakeRepository(hub = HubStatus(HubState.AWAY_LAN_ONLY)), CoroutineScope(StandardTestDispatcher(testScheduler)))
        p.send("How's food this month?")
        advanceUntilIdle()
        assertIs<AskMessage.Held>(p.state.value.messages.last())
        assertTrue(p.state.value.queueOffered)
    }

    @Test fun listeningThenDoneSendsTheTranscript() = runTest {
        val p = AskPresenter(FakeRepository(hub = HubStatus(HubState.DEGRADED_VOICE)), CoroutineScope(StandardTestDispatcher(testScheduler)))
        p.startListening()
        val l = assertIs<AskPhase.Listening>(p.state.value.phase)
        assertTrue(l.onDevice, "degraded voice listens on the phone")
        p.onSpeech("How's food", "this month", List(24) { 0.5f })
        p.stopListening()
        assertEquals("How's food this month", (p.state.value.messages.first() as AskMessage.Question).text)
    }

    @Test fun whatWasHeardStaysWhenListeningBreaks() = runTest {
        val p = AskPresenter(FakeRepository(hub = HubStatus(HubState.CONNECTED_LAN)), CoroutineScope(StandardTestDispatcher(testScheduler)))
        p.startListening()
        p.onSpeech("How much did I", "spend", List(24) { 0.5f })
        p.listeningFailed()
        assertEquals("How much did I spend", p.state.value.input)
        assertTrue(p.state.value.messages.isEmpty(), "nothing is sent by itself")
    }

    @Test fun everyHubStateHasAConsistentAskArea() {
        val blocking = setOf(HubState.NOT_SET_UP, HubState.MAC_UNREACHABLE, HubState.USAGE_LIMITED, HubState.BUDGET_PAUSED,
            HubState.AUTH_NEEDED, HubState.VERSION_MISMATCH, HubState.AGENT_ERROR, HubState.REVOKED, HubState.OFF)
        for (st in HubState.entries) {
            val s = AskPresenter(FakeRepository(hub = HubStatus(st)), CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).state.value
            if (st in blocking) assertNotNull(s.block, "$st blocks asking") else assertNull(s.block, "$st lets you ask")
            assertEquals(Chips.hub(HubStatus(st)), s.chip)
        }
        val cmd = AskPresenter(FakeRepository(hub = HubStatus(HubState.AUTH_NEEDED)), CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined)).state.value.block
        assertEquals("wristline ledger account", (cmd as AskBlock.Command).command)
    }
}

class ModelsTest {
    @Test fun hubChipsFollowTheSpecTable() {
        assertNull(Chips.hub(HubStatus(HubState.NOT_SET_UP)))
        assertNull(Chips.hub(HubStatus(HubState.REVOKED)))
        assertEquals("On home Wi-Fi", Chips.hub(HubStatus(HubState.CONNECTED_LAN))?.text)
        assertEquals("Via your relay", Chips.hub(HubStatus(HubState.CONNECTED_RELAY))?.text)
        assertEquals("Syncing 42 changes", Chips.hub(HubStatus(HubState.SYNCING, pendingChanges = 42))?.text)
        assertEquals("Fix on Mac", Chips.hub(HubStatus(HubState.AUTH_NEEDED))?.text)
        for (s in HubState.entries) assertEquals(s, HubState.fromWire(s.wire))
    }

    @Test fun quickAddParses() {
        assertEquals(QuickAdd.Parsed(250_00, "Chai", "Slice"), QuickAdd.parse("250 chai from Slice"))
        assertEquals(QuickAdd.Parsed(1_200_50, "Groceries", "SBI"), QuickAdd.parse("₹1,200.50 groceries on SBI"))
        assertEquals(QuickAdd.Parsed(40_00, "Auto", null), QuickAdd.parse("rs 40 auto"))
        assertNull(QuickAdd.parse("Can I buy the smart glasses?"))
        assertNull(QuickAdd.parse("how much did 250 chai cost"))
        assertNull(QuickAdd.parse("hello there"))
    }

    @Test fun upiDeepLinkEncodes() {
        val link = UpiRequest("ravi.nair@okaxis", "Ravi Nair", 360_50, "Flat 3B & co").deepLink()
        assertEquals("upi://pay?pa=ravi.nair@okaxis&pn=Ravi%20Nair&am=360.50&cu=INR&tn=Flat%203B%20%26%20co", link)
    }

    @Test fun formatting() {
        assertEquals("9:43 AM", Fmt.time(app.ledgerline.core.sample.SampleData.days.at(app.ledgerline.core.sample.SampleData.TODAY, 9, 43)))
        assertEquals("12:05 PM", Fmt.time(app.ledgerline.core.sample.SampleData.days.at(app.ledgerline.core.sample.SampleData.TODAY, 12, 5)))
        assertEquals("Sun 20 Dec", Fmt.dayDate(app.ledgerline.core.sample.SampleData.TODAY))
        assertEquals("CC", app.ledgerline.ui.components.initials("Campus Canteen"))
        assertEquals("SW", app.ledgerline.ui.components.initials("Swiggy"))
        assertEquals(("₹484" to ".59"), app.ledgerline.ui.components.splitPaise("₹484.59"))
        assertEquals("Campus Canteen", app.ledgerline.ui.state.RowContext.titleCase("CAMPUS CANTEEN"))
    }
}
