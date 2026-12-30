package app.ledgerline.hub

import app.ledgerline.hub.protocol.ConnState
import app.ledgerline.hub.protocol.HostPort
import app.ledgerline.hub.protocol.RevokeResult
import app.ledgerline.hub.protocol.Timings
import app.ledgerline.hub.protocol.str
import app.ledgerline.hub.replica.MemoryReplicaStateStore
import app.ledgerline.hub.replica.ReplicaAccount
import app.ledgerline.hub.replica.ReplicaPlan
import app.ledgerline.hub.replica.ReplicaSnapshot
import app.ledgerline.hub.replica.ReplicaTransaction
import app.ledgerline.hub.replica.SyncOutcome
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LedgerlineHubClientTest {
    private lateinit var hub: FakeHub
    private lateinit var scope: CoroutineScope
    private val creds = MemoryCredentialStore()
    private val replica = MemoryReplicaStateStore()
    @Volatile private var settings = HubSettings()
    private val fast = Timings(pingIntervalMs = 300, silenceTimeoutMs = 2_000, handshakeTimeoutMs = 3_000,
        requestTimeoutMs = 3_000, backoffInitialMs = 50, backoffMaxMs = 200, tickMs = 50)

    @Before fun setUp() {
        hub = FakeHub().apply { start() }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After fun tearDown() {
        scope.cancel()
        hub.close()
    }

    private fun client(
        discovery: HubDiscovery = HubDiscovery.NONE,
        whatIf: WhatIfResponder = WhatIfResponder { amount, _ -> WhatIfResult(amount, "PLAN", dailySetAsidePaise = 25_000, byDate = 1_780_000_000_000) },
        revokeSender: suspend (app.ledgerline.hub.protocol.PendingRevoke) -> RevokeResult = { RevokeResult.UNREACHABLE },
    ) = LedgerlineHubClient(
        scope = scope, credentials = creds, replicaState = replica, settings = { settings }, discovery = discovery,
        whatIf = whatIf, deviceName = "Galaxy S23 (test)", timings = fast, lingerMs = 60_000, connectTimeoutMs = 5_000,
        askTimeoutMs = 5_000, syncReplyTimeoutMs = 3_000, revokeSender = revokeSender,
        // The fake hub listens on loopback; the real rule (home Wi-Fi only) is tested in PairingGateTest.
        pairAddressCheck = { _, _ -> null },
    )

    private suspend fun LedgerlineHubClient.awaitState(s: HubUiState, ms: Long = 5_000) = withTimeout(ms) { status.first { it.state == s } }

    private fun pair(c: LedgerlineHubClient) = runBlocking {
        val r = c.pairWithQr(hub.qrText())
        assertTrue("$r", r is PairResult.Paired)
        assertEquals(hub.name, (r as PairResult.Paired).macName)
    }

    @Test fun qrPairingNegotiatesLedgerlineAndShowsTheWorkerState() = runBlocking {
        val c = client()
        assertEquals(HubUiState.NOT_SET_UP, c.status.value.state)
        pair(c)
        val stored = creds.credentials!!
        assertEquals(hub.bridgeId, stored.bridgeId)
        assertEquals("ledgerline", hub.devices[stored.deviceId]!!.second)
        val st = c.awaitState(HubUiState.CONNECTED_LAN)
        assertTrue(st.live)
        assertEquals("On home Wi-Fi", st.phone)
        // hub.hello went first, with the app range and no ledger message before it.
        val firstApp = hub.received.first { it.str("t") != "ping" }
        assertEquals("hub.hello", firstApp.str("t"))
        assertEquals("[1,1]", firstApp["apps"]!!.jsonObject["ledgerline"].toString())
    }

    @Test fun readsOneTextAndReportsWhyWhenItCannot() = runBlocking {
        val c = client()
        assertEquals("not_set_up", (c.readCapture("c1", "screen", "a.b", "Paid ₹5", 1) as LedgerIn.CaptureReadFailed).code)
        pair(c)
        hub.readAnswer = buildJsonObject { put("t", "capture.read.result"); put("items", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("amount", "₹5") }) }) }
        val ok = c.readCapture("c1", "screen", "a.b", "Paid ₹5", 7) as LedgerIn.CaptureRead
        assertEquals("₹5", ok.items.single().str("amount"))
        val sent = hub.received.last { it.str("t") == "capture.read" }
        assertEquals(listOf("c1", "screen", "a.b", "Paid ₹5"), listOf("id", "kind", "app", "text").map { sent.str(it) })
        hub.readAnswer = buildJsonObject { put("t", "capture.read.failed"); put("code", "usage_limited"); put("until", 9_000) }
        assertEquals(LedgerIn.CaptureReadFailed("c1", "usage_limited", 9_000), c.readCapture("c1", "screen", "a.b", "x", 1))
        // A phone paired before the reader existed lacks its scope: the hub answers with an error.
        hub.readAnswer = buildJsonObject { put("t", "error"); put("code", "forbidden"); put("message", "no scope") }
        assertEquals("forbidden", (c.readCapture("c1", "screen", "a.b", "x", 1) as LedgerIn.CaptureReadFailed).code)
        hub.readAnswer = null
        assertEquals("timeout", (c.readCapture("c1", "screen", "a.b", "x", 1, timeoutMs = 200) as LedgerIn.CaptureReadFailed).code)
    }

    @Test fun listensUntilToldToFinishAndSpeaksWithTheMacsVoice() = runBlocking {
        val c = client()
        assertEquals("not paired", null, c.openSpeech("multi"))
        pair(c)
        val s = c.openSpeech("multi")!!
        assertTrue(s.send(ByteArray(3200)))
        assertEquals(Heard("how much", false), withTimeout(3_000) { s.heard.receive() })
        delay(300) // a pause does not end it
        assertTrue(!s.heard.isClosedForReceive)
        s.finish()
        assertEquals(Heard("how much on food", true), withTimeout(3_000) { s.heard.receive() })
        assertTrue(withTimeout(3_000) { s.heard.receiveCatching() }.isClosed)

        val audio = withTimeout(3_000) { c.speak("Hello").toList() }
        assertEquals(listOf(4, 4), audio.map { it.pcm16le.size })
        assertEquals(24_000, audio.first().sampleRate)
        assertEquals("Hello", hub.received.last { it.str("t") == "tts.start" }.str("text"))
        hub.ttsError = "cut short"
        assertEquals("cut short", runCatching { c.speak("Hello").toList() }.exceptionOrNull()?.message)

        hub.voice = false
        assertEquals("no key: the phone listens itself", null, c.openSpeech("multi"))
        assertEquals("No Deepgram key", runCatching { c.speak("Hello").toList() }.exceptionOrNull()?.message)
    }

    @Test fun expiredOrForeignQrIsRefusedWithoutDialling() = runBlocking {
        val c = client()
        val r = c.pairWithQr(hub.qrText(exp = 1_000))
        assertTrue(r is PairResult.Failed)
        assertTrue((c.pairWithQr("https://example.com/not-a-pairing-code") as PairResult.Failed).reason.isNotBlank())
        assertTrue(hub.connections.isEmpty())
    }

    @Test fun pairedForAnotherAppIsForgotten() = runBlocking {
        hub.pairApp = "wristline"
        val c = client()
        val r = c.pairWithQr(hub.qrText())
        assertTrue("$r", r is PairResult.Failed)
        assertNull(creds.credentials)
        c.awaitState(HubUiState.REVOKED) // status is recomputed on its own collector, a moment after the result
        Unit
    }

    @Test fun versionMismatchFromTheHubIsShownAndNotRetried() = runBlocking {
        hub.helloError = "version_mismatch"
        val c = client()
        val r = c.pairWithQr(hub.qrText())
        assertTrue(r is PairResult.Failed)
        c.awaitState(HubUiState.VERSION_MISMATCH)
        assertFalse(c.ensureConnected(500))
    }

    @Test fun askStreamsQueuedProgressAnswerAndAnswersTheWhatIfFromThePhonePlanner() = runBlocking {
        val c = client()
        pair(c)
        val events = c.ask("Can I afford the smart glasses?", AskMode.VOICE, AskFrom.WATCH).toList()
        assertTrue(events[0] is AskEvent.Queued)
        assertTrue(events.any { it is AskEvent.Progress && it.stage == "thinking" })
        val a = events.last() as AskEvent.Answered
        assertEquals("Food this week", a.answer.display.title)
        assertEquals(234_000L, a.answer.display.numbers.single().paise)
        val sent = hub.received.first { it.str("t") == "ledger.ask" }
        assertEquals("watch", sent.str("from"))
        assertEquals("voice", sent.str("mode"))
        // plan.whatIf.result went back with the phone's planner numbers.
        withTimeout(3_000) { while (hub.whatIfResults.isEmpty()) kotlinx.coroutines.delay(10) }
        val wi = hub.whatIfResults.single()
        assertEquals("wi-1", wi.str("id"))
        assertEquals("PLAN", wi["result"]!!.jsonObject["lane"]!!.jsonPrimitive.content)
    }

    @Test fun askWhenNotPairedOrAwayFailsFastWithAPhoneSideCode() = runBlocking {
        val c = client()
        assertEquals("not_set_up", (c.ask("hi").toList().single() as AskEvent.Failed).code)
        pair(c)
        c.disconnect()
        hub.close() // Mac asleep
        settings = HubSettings(onHomeNetwork = false, relayAllowed = false)
        val f = c.ask("hi").toList().single() as AskEvent.Failed
        assertEquals("away_lan_only", f.code)
    }

    @Test fun unansweredAskTimesOutAndCancelsOnTheMac() = runBlocking {
        hub.answerAsks = false
        val c = client()
        pair(c)
        val f = c.ask("slow one").toList().last() as AskEvent.Failed
        assertEquals("timeout", f.code)
        withTimeout(2_000) { while (hub.received.none { it.str("t") == "ledger.ask.cancel" }) kotlinx.coroutines.delay(10) }
    }

    @Test fun syncOverTheHubThenDeltaThenForgetAndReEnable() = runBlocking {
        val c = client()
        pair(c)
        val snap = ReplicaSnapshot(
            transactions = (1..30).map { ReplicaTransaction("t$it", 1_766_900_000_000 + it * 90_000L, 1000L * it, "debit", accountAlias = "Slice", merchant = "Shop $it") },
            accounts = listOf(ReplicaAccount("a1", "SBI", balancePaise = 5_000_000)),
            plan = ReplicaPlan(1_766_900_000_000, 50_000, 10_000, 2_000, 400_000, 100_000),
        )
        val first = c.sync(snap) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.SNAPSHOT, first.mode)
        assertEquals(31, hub.replica.rows.size)
        assertNotNull(hub.replica.plan)

        val second = c.sync(snap.copy(transactions = snap.transactions + ReplicaTransaction("t99", 1_766_999_000_000, 4200, "credit"))) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.DELTA, second.mode)
        assertEquals(1, second.opsSent)
        assertEquals(32, hub.replica.rows.size)

        val receipt = c.turnOffMacAi()!!
        assertEquals(7, receipt.files)
        assertTrue(replica.state.needsEnable)
        assertEquals(0, hub.replica.rows.size)

        val again = c.sync(snap) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.SNAPSHOT, again.mode)
        assertFalse(hub.off)
        assertEquals(31, hub.replica.rows.size)
    }

    @Test fun insightsArriveOnConnectAndAckRemovesDismissedOnes() = runBlocking {
        hub.insights += buildJsonObject {
            put("id", "i1"); put("kind", "weekly"); put("title", "Food is up 30%"); put("body", "Mostly late-night orders."); put("createdAt", 2)
            put("numbers", kotlinx.serialization.json.buildJsonArray { add(buildJsonObject { put("label", "Food"); put("paise", 450000); put("source", "r1") }) })
        }
        hub.insights += buildJsonObject { put("id", "i0"); put("title", "Older"); put("createdAt", 1); put("unknownFutureField", JsonPrimitive(true)) }
        val c = client()
        pair(c)
        val cards = withTimeout(3_000) { c.insights.first { it.size == 2 } }
        assertEquals(listOf("i1", "i0"), cards.map { it.id })
        assertEquals(450_000L, cards[0].numbers[0].paise)
        c.ackInsights(listOf("i1"), InsightAction.DISMISS)
        assertEquals(listOf("i0"), c.insights.value.map { it.id })
        assertEquals(2, c.refreshInsights()!!.size)
        assertEquals("how much on food", c.agentLog()!!.entries.single().text)
    }

    @Test fun usageLimitedStateCarriesTheUntilLabel() = runBlocking {
        val c = client()
        pair(c)
        c.awaitState(HubUiState.CONNECTED_LAN)
        hub.awaitLive().pushState("usage_limited", until = 1_766_910_000_000)
        val st = c.awaitState(HubUiState.USAGE_LIMITED)
        assertEquals(1_766_910_000_000, st.until)
        assertEquals("Resting till 4:30 PM", st.watch)
        assertEquals("AI resting until 4:30 PM", st.phone)
    }

    @Test fun relayedConnectionOfALanOnlyAppShowsAwayAndStopsRedialling() = runBlocking {
        val c = client()
        pair(c)
        c.disconnect()
        hub.relayed = true
        assertFalse(c.ensureConnected(3_000))
        c.awaitState(HubUiState.AWAY_LAN_ONLY)
        val conns = hub.connections.size
        Thread.sleep(600)
        assertEquals(conns, hub.connections.size)
    }

    @Test fun discoveryRedirectsToTheMacsNewAddress() = runBlocking {
        val c0 = client()
        pair(c0)
        c0.disconnect()
        // The phone remembered a dead address; mDNS finds the Mac (by its id) somewhere else.
        creds.credentials = creds.credentials!!.copy(host = "127.0.0.1", port = 1)
        var asked: String? = null
        val c = client(discovery = HubDiscovery { id, _ -> asked = id; HostPort(hub.host, hub.port) })
        assertTrue(c.ensureConnected())
        assertEquals(hub.bridgeId, asked)
        assertEquals(hub.port, creds.credentials!!.port)
    }

    @Test fun macForgettingThePhoneShowsRevokedAndWipesTheCredential() = runBlocking {
        val c = client()
        pair(c)
        c.disconnect()
        hub.devices.clear() // `wristline unpair <id>` on the Mac
        assertFalse(c.ensureConnected(3_000))
        c.awaitState(HubUiState.REVOKED)
        assertNull(creds.credentials)
    }

    @Test fun unpairWhileConnectedTellsTheMacAndOfflineKeepsARevokeToken() = runBlocking {
        val c = client()
        pair(c)
        val id = creds.credentials!!.deviceId
        assertTrue(c.unpair())
        assertFalse(hub.devices.containsKey(id))
        assertTrue(creds.revokes.isEmpty())
        assertEquals(HubUiState.NOT_SET_UP, c.status.value.state)

        // Pair again, then unpair while the Mac is unreachable: only a revoke token stays.
        hub.qrSecret = "ZyXwVuTsRqPoNmLkJiHgFe"
        pair(c)
        c.disconnect()
        val c2 = client(revokeSender = { p -> app.ledgerline.hub.protocol.Revoke.send(p, timeoutMs = 2_000) })
        assertFalse(c2.unpair())
        val pending = creds.revokes.single()
        assertNull(creds.credentials)
        assertTrue(c2.retryPendingRevoke())
        assertTrue(hub.revoked.contains(pending.deviceId))
        assertTrue(creds.revokes.isEmpty())
    }

    @Test fun relayIsNeverDialledForLedgerlineUnlessTheOwnerAllowsIt() = runBlocking {
        val c = client()
        pair(c)
        c.disconnect()
        // The Mac announced a relay earlier (only happens if the owner opted in on the Mac too).
        creds.credentials = creds.credentials!!.copy(host = "127.0.0.1", port = 1, relayUrl = "ws://${hub.host}:${hub.port}")
        settings = HubSettings(relayAllowed = false)
        val before = hub.connections.size
        assertFalse(c.ensureConnected(1_500))
        assertEquals(before, hub.connections.size)
        c.disconnect()
        settings = HubSettings(relayAllowed = true)
        // With the switch on, the relay route is tried after the LAN address fails.
        assertTrue(client().ensureConnected(5_000))
        assertTrue(hub.connections.any { it.channel != null && it.welcomed })
    }
}
