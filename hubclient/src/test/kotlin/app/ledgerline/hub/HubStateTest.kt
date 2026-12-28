package app.ledgerline.hub

import app.ledgerline.hub.protocol.ConnState
import app.ledgerline.hub.protocol.FailReason
import app.ledgerline.hub.protocol.HostPort
import app.ledgerline.hub.protocol.Wire
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HubStateTest {
    private val hp = HostPort("192.168.1.20")
    private val connected = ConnState.Connected(hp, "c0ffee42", "Mac")
    private fun d(f: HubFacts) = HubStateMachine.derive(f).state

    @Test fun everyWorkerStateNameIsKnownAndCopyMatchesTheWorker() {
        // The 19 names of hub-worker src/state.ts STATES, in order.
        val worker = listOf(
            "not_set_up", "off", "connecting", "connected_lan", "connected_relay", "away_lan_only", "mac_unreachable",
            "relay_unreachable", "syncing", "agent_starting", "busy", "usage_limited", "budget_paused", "auth_needed",
            "degraded_voice", "degraded_web", "version_mismatch", "revoked", "agent_error",
        )
        assertEquals(worker, HubUiState.entries.map { it.wire })
        assertEquals("AI resting until 4:30 PM", HubStatus.fill(HubUiState.USAGE_LIMITED.phone, "4:30 PM"))
        assertEquals("AI resting", HubStatus.fill(HubUiState.USAGE_LIMITED.phone, null))
        assertEquals("Resting", HubStatus.fill(HubUiState.USAGE_LIMITED.watch, null))
    }

    @Test fun precedence() {
        assertEquals(HubUiState.NOT_SET_UP, d(HubFacts(paired = false, conn = connected)))
        assertEquals(HubUiState.REVOKED, d(HubFacts(paired = true, revoked = true, aiOff = true)))
        assertEquals(HubUiState.OFF, d(HubFacts(paired = true, aiOff = true, conn = connected)))
        assertEquals(HubUiState.VERSION_MISMATCH, d(HubFacts(paired = true, versionMismatch = true, conn = connected)))
        assertEquals(HubUiState.CONNECTING, d(HubFacts(paired = true, conn = ConnState.Connecting(hp, 0))))
        assertEquals(HubUiState.CONNECTING, d(HubFacts(paired = true, conn = connected, welcomed = false)))
        assertEquals(HubUiState.AGENT_STARTING, d(HubFacts(paired = true, conn = connected, welcomed = true)))
        assertEquals(HubUiState.BUSY, d(HubFacts(paired = true, conn = connected, welcomed = true, agent = AgentState("busy", queue = 2))))
    }

    @Test fun hubErrorsMapAsTheWorkerApiSays() {
        assertEquals(HubUiState.AWAY_LAN_ONLY, d(HubFacts(paired = true, conn = ConnState.Idle, hubError = "policy_lan_only")))
        assertEquals(HubUiState.AGENT_STARTING, d(HubFacts(paired = true, conn = connected, hubError = "app_unavailable", hubErrorForMs = 5_000)))
        assertEquals(HubUiState.AGENT_ERROR, d(HubFacts(paired = true, conn = connected, hubError = "app_unavailable", hubErrorForMs = 90_000)))
        assertEquals(HubUiState.AGENT_ERROR, d(HubFacts(paired = true, conn = connected, hubError = "unknown_app")))
    }

    @Test fun unreachableDependsOnWhereThePhoneIs() {
        val retry = ConnState.Retrying(hp, 0, FailReason.UNREACHABLE, "Can't reach 192.168.1.20:47821")
        assertEquals(HubUiState.MAC_UNREACHABLE, d(HubFacts(paired = true, conn = retry, onHomeNetwork = true)))
        assertEquals(HubUiState.MAC_UNREACHABLE, d(HubFacts(paired = true, conn = retry, onHomeNetwork = null)))
        assertEquals(HubUiState.AWAY_LAN_ONLY, d(HubFacts(paired = true, conn = retry, onHomeNetwork = false)))
        val relayDown = ConnState.Retrying(hp, 0, FailReason.UNREACHABLE, "Can't reach relay.example.com:443 (relay)")
        assertEquals(HubUiState.RELAY_UNREACHABLE, d(HubFacts(paired = true, relayAllowed = true, conn = relayDown, onHomeNetwork = false)))
        val macOffRelay = ConnState.Retrying(hp, 0, FailReason.UNREACHABLE, "Your Mac isn't connected to the relay")
        assertEquals(HubUiState.MAC_UNREACHABLE, d(HubFacts(paired = true, relayAllowed = true, conn = macOffRelay, onHomeNetwork = false)))
        assertEquals(HubUiState.REVOKED, d(HubFacts(paired = true, conn = ConnState.Failed(FailReason.BAD_DEVICE, "x"))))
    }

    @Test fun idleKeepsTheLastStateButMarksItNotLive() {
        val last = HubStatus.of(HubUiState.CONNECTED_LAN, 1, live = true)
        val st = HubStateMachine.derive(HubFacts(paired = true, conn = ConnState.Idle, lastKnown = last))
        assertEquals(HubUiState.CONNECTED_LAN, st.state)
        assertFalse(st.live)
    }

    @Test fun decodesWorkerMessagesAndToleratesJunk() {
        val ans = LedgerIn.decode("ledger.answer", Wire.parseObject(
            """{"t":"ledger.answer","id":"a1","speech":"ok","display":{"title":"T","lines":["l"],"numbers":[{"label":"x","paise":5,"source":"r"}]},"newField":1}""",
        )) as LedgerIn.Answered
        assertEquals(5L, ans.answer.display.numbers[0].paise)
        val st = LedgerIn.decode("ledger.sync.state", Wire.parseObject("""{"t":"ledger.sync.state","haveSeq":12,"schema":1}""")) as LedgerIn.SyncState
        assertTrue(st.announce)
        assertEquals(12L, st.haveSeq)
        val failed = LedgerIn.decode("ledger.ask.failed", Wire.parseObject("""{"t":"ledger.ask.failed","id":"a","code":"usage_limited","until":1766910000000}""")) as LedgerIn.AskFailed
        assertEquals(1_766_910_000_000L, failed.until)
        val push = LedgerIn.decode("insights.push", Wire.parseObject("""{"t":"insights.push","cards":[{"id":"ok"},{"nope":true}]}""")) as LedgerIn.InsightsPush
        assertEquals(listOf("ok"), push.cards.map { it.id })
        assertTrue(LedgerIn.decode("ledger.answer", Wire.parseObject("""{"t":"ledger.answer"}""")) is LedgerIn.Other)
        val wi = LedgerOut.whatIfResult("w", WhatIfResult(100, "BUY_NOW"))
        assertNull(wi["error"])
        assertFalse(wi.toString().contains("byDate")) // nulls are left out, as the worker's zod nullish expects
        val ask = LedgerOut.ask("a", "x".repeat(900), AskMode.TEXT, AskFrom.PHONE, 1)
        assertEquals(500, (ask["text"] as kotlinx.serialization.json.JsonPrimitive).content.length)
    }
}
