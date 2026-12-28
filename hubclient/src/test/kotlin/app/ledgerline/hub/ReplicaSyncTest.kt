package app.ledgerline.hub

import app.ledgerline.hub.replica.MemoryReplicaStateStore
import app.ledgerline.hub.replica.Minimiser
import app.ledgerline.hub.replica.ReplicaAccount
import app.ledgerline.hub.replica.ReplicaGoal
import app.ledgerline.hub.replica.ReplicaPlan
import app.ledgerline.hub.replica.ReplicaSnapshot
import app.ledgerline.hub.replica.ReplicaSyncEngine
import app.ledgerline.hub.replica.ReplicaTransaction
import app.ledgerline.hub.replica.ReplicaWish
import app.ledgerline.hub.replica.SyncOutcome
import app.ledgerline.hub.replica.SyncTransport
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplicaSyncTest {
    private val base = 1_766_900_000_000L // 2025-12-28, synthetic

    private fun txn(i: Int, amount: Long = 10_000L + i, merchant: String = "Chai Point") =
        ReplicaTransaction(id = "t$i", ts = base + i * 61_234L, amountPaise = amount, direction = "debit", accountAlias = "Slice", category = "food", merchant = merchant, method = "upi")

    private fun snap(n: Int, plan: Boolean = true) = ReplicaSnapshot(
        transactions = (1..n).map { txn(it) },
        goals = listOf(ReplicaGoal("g1", "Goa trip", 1_500_000, 400_000, reason = "Friends' trip in March")),
        wishes = listOf(ReplicaWish("w1", "Smart glasses (synthetic)", 3_000_000, wantLevel = 4, link = "https://shop.example.com/glasses")),
        accounts = listOf(ReplicaAccount("a1", "SBI", "bank", 4_200_000)),
        plan = if (plan) ReplicaPlan(base, 80_000, 20_000, 15_000, 900_000, 200_000, streakDays = 4) else null,
    )

    private class Transport(val replica: FakeReplica) : SyncTransport {
        val sent = mutableListOf<JsonObject>()
        var failAfterOps: Int? = null
        override suspend fun exchange(message: JsonObject): LedgerIn.SyncState {
            sent += message
            if (message["t"]!!.jsonPrimitive.content == "ledger.ops") {
                failAfterOps?.let { if (replica.opsMessages >= it) error("disconnected") }
            }
            val r = replica.handle(message)
            return LedgerIn.decode("ledger.sync.state", r) as LedgerIn.SyncState
        }
        fun types() = sent.map { it["t"]!!.jsonPrimitive.content }
    }

    @Test fun firstSyncIsASnapshotThenDeltasOnlyCarryChanges() = runBlocking {
        val store = MemoryReplicaStateStore()
        val engine = ReplicaSyncEngine(store, now = { base })
        val fake = FakeReplica()
        val t = Transport(fake)

        val first = engine.sync(snap(20), t) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.SNAPSHOT, first.mode)
        assertEquals(23, first.opsSent) // 20 txns + goal + wish + account
        assertEquals(23L, fake.haveSeq)
        assertEquals(23L, store.state.ackedSeq)
        assertTrue(first.planAccepted)
        assertEquals(23, fake.rows.size)

        // Nothing changed: begin + end only, plan refreshed.
        t.sent.clear()
        val idle = engine.sync(snap(20), t) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.NOTHING_NEW, idle.mode)
        assertEquals(listOf("ledger.sync.begin", "ledger.sync.end"), t.types())

        // One edited, two new, one removed.
        t.sent.clear()
        val s2 = snap(22).let { s -> s.copy(transactions = s.transactions.filterNot { it.id == "t5" }.map { if (it.id == "t3") it.copy(category = "travel") else it }) }
        val d = engine.sync(s2, t) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.DELTA, d.mode)
        assertEquals(4, d.opsSent)
        assertEquals(27L, fake.haveSeq)
        assertNull(fake.rows["transaction/t5"])
        assertEquals("travel", fake.rows["transaction/t3"]!!["category"]!!.jsonPrimitive.content)
        assertEquals(24, fake.rows.size)
        assertEquals(1, fake.snapshots)
    }

    @Test fun macLostItsCopyFallsBackToASnapshot() = runBlocking {
        val store = MemoryReplicaStateStore()
        val engine = ReplicaSyncEngine(store, now = { base })
        val fake = FakeReplica()
        val t = Transport(fake)
        engine.sync(snap(5), t)
        fake.wipe()
        val r = engine.sync(snap(6), t) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.SNAPSHOT, r.mode)
        assertEquals(9, fake.rows.size)
        assertEquals(2, fake.snapshots)
    }

    @Test fun droppedConnectionMidDeltaResumesWithoutRepeatingOrLosing() = runBlocking {
        val store = MemoryReplicaStateStore()
        val engine = ReplicaSyncEngine(store, now = { base }, maxBatchBytes = 1_500) // a few ops per batch
        val fake = FakeReplica()
        val t = Transport(fake)
        engine.sync(snap(3), t)
        val opsBefore = fake.opsMessages
        t.failAfterOps = opsBefore + 2 // two batches get through, then the socket drops
        val big = snap(40)
        val failed = runCatching { engine.sync(big, t) }
        assertTrue(failed.isFailure)
        val acked = store.state.ackedSeq
        assertTrue("some batches were committed", acked > 6L)
        assertEquals(fake.haveSeq, acked)

        t.failAfterOps = null
        val r = engine.sync(big, t) as SyncOutcome.Done
        assertEquals(SyncOutcome.Mode.DELTA, r.mode)
        assertEquals(43, fake.rows.size)
        assertEquals(1, fake.snapshots) // no second snapshot was needed
        assertEquals((3 + 3 + 37).toLong(), fake.haveSeq) // every op got exactly one seq
    }

    @Test fun snapshotSplitsIntoBatchesUnderTheSizeCap() = runBlocking {
        val engine = ReplicaSyncEngine(MemoryReplicaStateStore(), now = { base }, maxBatchBytes = 4_000)
        val fake = FakeReplica()
        val t = Transport(fake)
        engine.sync(snap(200), t)
        val opsMsgs = t.sent.filter { it["t"]!!.jsonPrimitive.content == "ledger.ops" }
        assertTrue(opsMsgs.size > 5)
        opsMsgs.forEach { assertTrue(it.toString().length < 4_200) }
        assertEquals(203, fake.rows.size)
    }

    @Test fun schemaMismatchIsReportedNotRetried() = runBlocking {
        val engine = ReplicaSyncEngine(MemoryReplicaStateStore(), now = { base })
        val t = object : SyncTransport {
            override suspend fun exchange(message: JsonObject) = LedgerIn.SyncState(null, ok = false, haveSeq = 0, error = "schema_unsupported")
        }
        assertTrue(engine.sync(snap(1), t) is SyncOutcome.SchemaUnsupported)
    }

    @Test fun afterForgetTheNextSyncReEnablesWithASnapshot() = runBlocking {
        val store = MemoryReplicaStateStore()
        val engine = ReplicaSyncEngine(store, now = { base })
        val fake = FakeReplica()
        val t = Transport(fake)
        engine.sync(snap(2), t)
        engine.markForgotten()
        fake.wipe()
        t.sent.clear()
        engine.sync(snap(2), t)
        val begin = t.sent.first()
        assertEquals("true", begin["enable"]!!.jsonPrimitive.content)
        assertEquals("true", begin["snapshot"]!!.jsonPrimitive.content)
        assertFalse(store.state.needsEnable)
    }

    @Test fun nothingIdentifierShapedLeavesThePhone() = runBlocking {
        val fake = FakeReplica()
        val t = Transport(fake)
        val nasty = ReplicaSnapshot(
            transactions = listOf(
                txn(1, merchant = "chai.wala@okaxis"),
                txn(2, merchant = "Ref 123456789012 Asha Verma"),
                txn(3, merchant = "A/c XX1234 debit"),
                txn(4, merchant = "Rent\u202e  to\nlandlord"),
            ).map { it.copy(tags = listOf("upi 9876543210", "ok")) },
            goals = listOf(ReplicaGoal("g1", "Bike", 100, reason = "pay to bike.shop@okhdfcbank")),
        )
        ReplicaSyncEngine(MemoryReplicaStateStore(), now = { base }).sync(nasty, t)
        val all = fake.rows.values.joinToString("\n") { it.toString() }
        assertFalse(all, all.contains("@okaxis"))
        assertFalse(all, all.contains("123456789012"))
        assertFalse(all, all.contains("XX1234"))
        assertFalse(all, all.contains("9876543210"))
        assertFalse(all, all.contains("bike.shop@"))
        assertFalse(all, all.contains("\u202e"))
        assertEquals(0, fake.forbiddenSeen)
        assertEquals("Rent to landlord", fake.rows["transaction/t4"]!!["merchant"]!!.jsonPrimitive.content)
        // Minute precision, as the worker enforces too.
        fake.rows.filterKeys { it.startsWith("transaction/") }.values.forEach {
            assertEquals(0L, it["ts"]!!.jsonPrimitive.content.toLong() % 60_000)
        }
    }

    @Test fun minimiserRefusesForbiddenKeys() {
        val bad = kotlinx.serialization.json.buildJsonObject {
            put("id", kotlinx.serialization.json.JsonPrimitive("x"))
            put("nested", kotlinx.serialization.json.buildJsonObject { put("utr", kotlinx.serialization.json.JsonPrimitive("1")) })
        }
        assertTrue(runCatching { Minimiser.assertClean(bad) }.isFailure)
        assertEquals("ok", Minimiser.line("  ok  ", 10))
        assertEquals("abcdefghi…", Minimiser.line("abcdefghijklmnop", 10))
        assertNull(Minimiser.clean(ReplicaWish("w", "x", 1, link = "http://plain.example.com")).link)
    }
}
