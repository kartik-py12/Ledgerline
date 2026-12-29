package app.ledgerline.hub

import app.ledgerline.hub.protocol.B64
import app.ledgerline.hub.protocol.HostPort
import app.ledgerline.hub.protocol.PendingRevoke
import app.ledgerline.hub.protocol.Revoke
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Review findings 5, 6 and 20 against the fake hub:
 *  - a pairing link to an address outside the home network is refused without dialling;
 *  - pairing again keeps every pending revoke and queues one for the pairing it replaces;
 *  - "Turn off Mac AI" while the Mac can't be reached keeps the forget pending and delivers it
 *    first on the next connection, even with Mac AI off.
 */
class PairingAndForgetTest {
    private lateinit var hub: FakeHub
    private lateinit var scope: CoroutineScope
    private val creds = MemoryCredentialStore()
    private val replica = MemoryReplicaStateStore()
    @Volatile private var settings = HubSettings()
    private val fast = Timings(pingIntervalMs = 300, silenceTimeoutMs = 2_000, handshakeTimeoutMs = 3_000,
        requestTimeoutMs = 3_000, backoffInitialMs = 50, backoffMaxMs = 200, tickMs = 50)

    @Before fun setUp() { hub = FakeHub().apply { start() }; scope = CoroutineScope(SupervisorJob() + Dispatchers.Default) }
    @After fun tearDown() { scope.cancel(); hub.close() }

    private fun client(
        pairCheck: (HostPort, Boolean) -> String? = { _, _ -> null },
        revokeSender: suspend (PendingRevoke) -> RevokeResult = { RevokeResult.UNREACHABLE },
    ) = LedgerlineHubClient(
        scope = scope, credentials = creds, replicaState = replica, settings = { settings }, timings = fast,
        lingerMs = 60_000, connectTimeoutMs = 3_000, askTimeoutMs = 5_000, syncReplyTimeoutMs = 3_000,
        revokeSender = revokeSender, pairAddressCheck = pairCheck,
    )

    private val snap = ReplicaSnapshot(
        transactions = listOf(ReplicaTransaction("t1", 1_766_900_000_000, 12_000, "debit", merchant = "Chai Wala")),
        accounts = listOf(ReplicaAccount("a1", "SBI", balancePaise = 5_000_000)),
        plan = ReplicaPlan(1_766_900_000_000, 50_000, 10_000, 2_000, 400_000, 100_000),
    )

    @Test fun aLinkOutsideTheHomeNetworkIsRefusedWithoutDialling() = runBlocking {
        val c = client(pairCheck = PairingGate::addressProblem) // the real rule: 127.0.0.1 is not home Wi-Fi
        val r = c.pairWithQr(hub.qrText())
        assertTrue("$r", r is PairResult.Failed)
        assertEquals(PairingGate.NOT_HOME, (r as PairResult.Failed).reason)
        assertTrue(hub.connections.isEmpty())
        assertNull(creds.credentials)
    }

    @Test fun pairingAgainKeepsPendingRevokesAndQueuesTheReplacedOne() = runBlocking {
        // An earlier unpair of another Mac that hasn't confirmed yet (its token must survive).
        val other = PendingRevoke("a1b2c3d4", "Old Mac", "dev-old", B64.encode(ByteArray(32) { 1 }), "127.0.0.1", 1)
        creds.revokes = listOf(other)
        val c = client(revokeSender = { p -> if (p.bridgeId == other.bridgeId) RevokeResult.UNREACHABLE else Revoke.send(p, timeoutMs = 2_000) })
        assertTrue(c.pairWithQr(hub.qrText()) is PairResult.Paired)
        assertEquals(listOf(other), creds.revokes)
        val first = creds.credentials!!.deviceId

        hub.qrSecret = "ZyXwVuTsRqPoNmLkJiHgFe"
        assertTrue(c.pairWithQr(hub.qrText()) is PairResult.Paired)
        assertTrue(creds.credentials!!.deviceId != first)
        // The replaced pairing is revoked on the Mac; the unreachable one stays pending.
        withTimeout(5_000) { while (!hub.revoked.contains(first)) delay(20) }
        withTimeout(5_000) { while (creds.revokes.any { it.deviceId == first }) delay(20) }
        assertEquals(listOf(other), creds.revokes)
        assertEquals(c.pairedMac, PairedMac(hub.name, hub.bridgeId))
    }

    @Test fun turningOffAwayFromHomeDeletesTheMacsCopyOnTheNextConnection() = runBlocking {
        val c = client()
        assertTrue(c.pairWithQr(hub.qrText()) is PairResult.Paired)
        assertTrue(c.sync(snap) is SyncOutcome.Done)
        assertEquals(2, hub.replica.rows.size)
        c.disconnect()

        // Away from home: the Mac's address doesn't answer.
        val home = creds.credentials!!
        creds.credentials = home.copy(host = "127.0.0.1", port = 1)
        settings = HubSettings(aiOff = true) // the repository persists "off" first
        assertNull(c.turnOffMacAi())
        assertTrue(c.forgetPending.value)
        assertEquals(home.bridgeId, creds.forget)
        assertEquals("the Mac still has its copy", 2, hub.replica.rows.size)

        // Back home: Mac AI stays off, but the forget is delivered, and nothing else is sent.
        creds.credentials = home
        val before = hub.received.size
        val receipt = c.flushPendingForget()
        assertNotNull(receipt)
        assertFalse(c.forgetPending.value)
        assertNull(creds.forget)
        assertEquals(0, hub.replica.rows.size)
        val sent = hub.received.drop(before).map { it.str("t") }.filter { it != "ping" && it != "hub.hello" }
        assertEquals(listOf("ledger.forget"), sent)
        assertFalse("off: no sync afterwards", c.ensureConnected(500))
    }

    @Test fun anOwedForgetGoesFirstWhenTheConnectionOpens() = runBlocking {
        val c = client()
        assertTrue(c.pairWithQr(hub.qrText()) is PairResult.Paired)
        assertTrue(c.sync(snap) is SyncOutcome.Done)
        c.disconnect()
        creds.forget = creds.credentials!!.bridgeId // owed from an earlier run (process died before it was sent)
        val before = hub.received.size
        assertTrue(c.ensureConnected())
        val sent = hub.received.drop(before).map { it.str("t") }.filter { it != "ping" }
        assertEquals("hub.hello", sent.first())
        assertEquals("ledger.forget", sent[1])
        assertNull(creds.forget)
    }
}
