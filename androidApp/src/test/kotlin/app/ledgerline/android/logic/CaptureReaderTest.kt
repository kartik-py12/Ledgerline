package app.ledgerline.android.logic

import app.ledgerline.android.data.PrefsReadQueueStore
import app.ledgerline.android.data.SecurePrefs
import app.ledgerline.android.data.SecurePrefsTest
import app.ledgerline.core.Account
import app.ledgerline.core.category.Categories
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.LedgerIn
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.email.EmailMessage
import app.ledgerline.parse.reader.ReaderRedactor
import app.ledgerline.parse.reader.RedactedText
import app.ledgerline.parse.reader.UnreadText
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic texts only. */
class CaptureReaderTest {
    private var now = IstTime.parseIso("2026-12-30T12:10")!!
    private val store = MemoryReadQueueStore()
    private val sent = mutableListOf<Pair<String, String>>()
    private val applied = mutableListOf<String>()
    private var on = true
    private var reply: (UnreadText) -> ReadReply = { ReadReply.Items(emptyList()) }

    private fun reader(store: ReadQueueStore = this.store, max: Int = 300) = CaptureReader(
        // submit() starts a drain of its own; a finished scope keeps the test in charge of when.
        CoroutineScope(Job().apply { cancel() } + Dispatchers.Default), store, { now }, { on },
        ask = { u, r -> sent += u.id to r.text; reply(u) }, apply = { u, _, _ -> applied += u.id }, max = max,
    )

    private fun text(n: Int, body: String = "Paid ₹$n to TEST SHOP (shop$n@okaxis)") = UnreadText.screen("com.example.pay", body, now)!!

    @Test fun aTextIsSentRedactedAndLeavesTheQueueOnceApplied() = runBlocking {
        val r = reader()
        r.submit(text(25)); r.submit(text(25))
        assertEquals(1, store.ids().size)
        r.drain()
        assertEquals(1, sent.size)
        assertFalse(sent.single().second.contains("okaxis"))
        assertEquals(1, applied.size)
        assertTrue(store.ids().isEmpty())
        assertEquals(CaptureReader.Status(), r.status.value)
    }

    @Test fun nothingIsLostWhileTheMacIsAwayOrAfterARestart() = runBlocking {
        val blobs = SecurePrefsTest.MapBlobs()
        val sealer = SecurePrefsTest.FlakySealer()
        val disk = PrefsReadQueueStore(SecurePrefs(blobs, sealer))
        reply = { ReadReply.Failed("mac_unreachable") }
        reader(disk).run { submit(text(1)); submit(text(2)); repeat(10) { drain() } }
        assertFalse("only sealed values on disk", blobs.map.values.any { "TEST SHOP" in it || "TEST SHOP" in String(java.util.Base64.getDecoder().decode(it)) })
        assertEquals("stops at the first refusal instead of trying the rest", 10, sent.size)

        val again = reader(PrefsReadQueueStore(SecurePrefs(blobs, sealer)))
        // The Keystore is busy: nothing is dropped, and the new text joins the others later.
        sealer.failures = 1
        again.submit(text(3))
        reply = { ReadReply.Items(emptyList()) }
        again.drain()
        assertEquals(3, applied.size)
        assertEquals(setOf(text(1).id, text(2).id, text(3).id), applied.toSet())
        assertTrue(blobs.map.keys.none { it.startsWith("reader.item.") })
    }

    @Test fun aLimitWaitsUntilItEndsAndDoesNotCountAsATry() = runBlocking {
        val r = reader()
        r.submit(text(1))
        reply = { ReadReply.Failed("usage_limited", now + 60_000) }
        repeat(10) { r.drain() }
        assertEquals("no knocking before the limit ends", 1, sent.size)
        assertEquals("usage_limited", r.status.value.stopped)
        assertTrue(CaptureReader.note(r.status.value)!!.contains("usage limit"))
        now += 61_000
        reply = { ReadReply.Items(emptyList()) }
        r.drain()
        assertEquals(1, applied.size)
        assertNull(CaptureReader.note(r.status.value))
    }

    @Test fun aTextThatCanNeverBeReadIsGivenUpOnAndSaidSo() = runBlocking {
        val r = reader()
        r.submit(text(1)); r.submit(text(2))
        reply = { if (it.id == text(1).id) ReadReply.Failed("no_answer") else ReadReply.Items(emptyList()) }
        repeat(5) { r.drain() }
        assertTrue(store.ids().isEmpty())
        assertEquals("one bad text doesn't hold up the others", listOf(text(2).id), applied)
        assertEquals(1, r.status.value.givenUp)
        assertEquals("1 message couldn't be read. Check your bank app for a missing payment.", CaptureReader.note(r.status.value))
    }

    @Test fun newestFirstAndTheOldestMakesRoom() = runBlocking {
        val r = reader(max = 2)
        (1..3).forEach { r.submit(text(it)) }
        r.drain()
        assertEquals(listOf(text(3).id, text(2).id), applied)
        assertEquals(1, r.status.value.givenUp)
    }

    @Test fun macAiOffQueuesNothingAndDropsWhatWaits() = runBlocking {
        val r = reader()
        r.submit(text(1))
        on = false
        r.clear()
        r.submit(text(2)); r.drain()
        assertTrue(store.ids().isEmpty() && sent.isEmpty())
    }

    @Test fun aMailAndAScreenOfOnePaymentEndUpAsOnePayment() = runBlocking {
        val book = LedgerBook(InMemoryLedgerStore()).apply { upsertAccount(Account("a1", "Slice")); upsertAccount(Account("a2", "Jar", spendable = false)) }
        TestRig(book, now).use { rig ->
            var counted = 0
            val results = ReaderResults(rig.writer, countCapture = { counted++ })
            suspend fun feed(u: UnreadText, items: String) {
                val red: RedactedText = ReaderRedactor.redact(u.text)
                val msg = Json.parseToJsonElement("""{"items":$items}""") as JsonObject
                val got = HubBridge.readReply(LedgerIn.decode("capture.read.result", JsonObject(msg)))
                results.apply(u, red, (got as ReadReply.Items).items)
            }
            val at = IstTime.parseIso("2026-12-30T12:06")!!
            feed(UnreadText.of(EmailMessage("m9", "Slice <a@sliceit.com>", "Sent", "You just sent ₹25 to TEST KIRANA", internalDate = at + 4_000))!!,
                """[{"type":"payment","amount":"₹25","basis":"You just sent ₹25","direction":"out","status":"success","party":"TEST KIRANA","account":null,"accountKind":null,"sure":true}]""")
            feed(UnreadText.screen("indwin.c3.shareapp", "Paid ₹25\nTo TEST KIRANA\n30 December 26, 12:06 pm • UPI\n₹5 saved\nAdded to Round ups", at + 9_000)!!,
                """[{"type":"payment","amount":"₹25","basis":"Paid ₹25","direction":"out","status":"success","party":"TEST KIRANA","time":"30 December 26, 12:06 pm","sure":true},
                    {"type":"transfer","amount":"₹5","basis":"₹5 saved","direction":"out","status":"success","toAccount":"Round ups","toAccountKind":"pot","sure":true}, {"type":7}]""")
            val txns = rig.writer.read { it.ledger.transactions() }
            assertEquals(1, txns.count { it.categoryId != Categories.TRANSFER })
            assertEquals(3, txns.size)
            assertTrue(txns.none { it.needsReview })
            assertEquals(2, counted)
        }
    }

    @Test fun balancePagesSetTheBalanceAndShowAGap() = runBlocking {
        val since = IstTime.parseIso("2026-12-30T09:00")!!
        val book = LedgerBook(InMemoryLedgerStore()).apply {
            upsertAccount(Account("a1", "Slice", openingBalancePaise = 500_25, openingAt = since))
            upsertAccount(Account("a2", "Test Bank", last4 = "1234", openingBalancePaise = 900_00, openingAt = since))
        }
        TestRig(book, now).use { rig ->
            val read = mutableListOf<String>()
            val results = ReaderResults(rig.writer) { read += it.map { b -> b.accountId } }
            val u = UnreadText.screen("indwin.c3.shareapp", "Savings\n₹500\nTest Bank xx1234\nBalance: ₹850.00", now)!!
            val msg = Json.parseToJsonElement("""{"items":[
                {"type":"balance","amount":"₹500","basis":"₹500","account":"Savings","accountKind":"main","sure":true},
                {"type":"balance","amount":"₹850.00","basis":"Balance: ₹850.00","account":"Test Bank xx1234","accountKind":"linked","sure":true}]}""") as JsonObject
            results.apply(u, ReaderRedactor.redact(u.text), (HubBridge.readReply(LedgerIn.decode("capture.read.result", msg)) as ReadReply.Items).items)
            assertEquals(listOf("a1", "a2"), read)
            assertEquals(mapOf("a1" to 500_25L, "a2" to 850_00L), rig.writer.read { it.model.balances(it.moneyInputs(), now + 1) })
            assertEquals(mapOf("a2" to -50_00L), rig.writer.read { it.balanceGaps() })
        }
    }
}
