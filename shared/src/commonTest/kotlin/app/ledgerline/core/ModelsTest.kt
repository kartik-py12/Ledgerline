package app.ledgerline.core

import app.ledgerline.core.goals.Goal
import app.ledgerline.core.money.Bill
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.split.SplitMethod
import kotlinx.datetime.LocalDate
import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ModelsTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun captureStatePauseExpiresAndQuietListIsCaseInsensitive() {
        val s = CaptureState().pause(T0, 30 * MIN)
        assertFalse(s.isCapturing("com.phonepe.app", T0 + 29 * MIN))
        assertTrue(s.isCapturing("com.phonepe.app", T0 + 30 * MIN))
        assertEquals(CaptureMode.On, s.effectiveMode(T0 + 31 * MIN))
        val q = CaptureState().quiet("Com.Example.Bank")
        assertFalse(q.isCapturing("com.example.bank", T0))
        assertTrue(q.isCapturing(null, T0))
        assertTrue(q.unquiet("COM.EXAMPLE.BANK").isCapturing("com.example.bank", T0))
        assertFalse(CaptureState().turnOff().isCapturing("x", T0))
        assertTrue(CaptureState().turnOff().resume().isCapturing("x", T0))
        assertFailsWith<IllegalArgumentException> { CaptureState().pause(T0, 0) }
    }

    @Test
    fun captureStateSerializes() {
        val s = CaptureState(CaptureMode.PausedUntil(T0), setOf("a", "b"))
        val text = json.encodeToString(CaptureState.serializer(), s)
        assertTrue(text.contains("\"paused\""))
        assertEquals(s, json.decodeFromString(CaptureState.serializer(), text))
        assertEquals(CaptureState(CaptureMode.Off), json.decodeFromString(CaptureState.serializer(), json.encodeToString(CaptureState.serializer(), CaptureState(CaptureMode.Off))))
    }

    @Test
    fun evidenceAndTransactionSerializeAndIgnoreUnknownFields() {
        val e = ev("e1", Source.GMAIL, utr = "412345678901", cp = "Kirana", vpa = "kirana@paytm")
        val text = json.encodeToString(Evidence.serializer(), e)
        assertEquals(e, json.decodeFromString(Evidence.serializer(), text))
        val withExtra = text.dropLast(1) + ",\"futureField\":42}"
        assertEquals(e, json.decodeFromString(Evidence.serializer(), withExtra))
        val t = ledgerOf(e).transactions().single()
        assertEquals(t, json.decodeFromString(Transaction.serializer(), json.encodeToString(Transaction.serializer(), t)))
    }

    @Test
    fun domainTypesSerialize() {
        val b = Bill("b", "Rent", 8_000_00, Schedule.Monthly(5), payeeVpa = "x@y")
        assertEquals(b, json.decodeFromString(Bill.serializer(), json.encodeToString(Bill.serializer(), b)))
        val g = Goal("g", "Laptop", 1, targetDate = LocalDate(2027, 1, 2))
        assertTrue(json.encodeToString(Goal.serializer(), g).contains("2027-01-02"))
        val m: SplitMethod = SplitMethod.Percent(mapOf("a" to 10_000L))
        assertEquals(m, json.decodeFromString(SplitMethod.serializer(), json.encodeToString(SplitMethod.serializer(), m)))
    }

    @Test
    fun countsInTotalsOnlyForConfirmedAndPending() {
        val t = ledgerOf(ev("e")).transactions().single()
        assertTrue(t.countsInTotals)
        assertTrue(t.copy(status = TxnStatus.PENDING).countsInTotals)
        assertFalse(t.copy(status = TxnStatus.FAILED).countsInTotals)
        assertFalse(t.copy(status = TxnStatus.REVERSED).countsInTotals)
    }

    @Test
    fun namesNormaliseAndCompare() {
        assertEquals("chai wala store", Names.normalise("CHAI-WALA STORE PVT. LTD."))
        assertEquals("kirana", Names.normalise("UPI/412345678901/KIRANA"))
        assertEquals("", Names.normalise(null))
        assertEquals("chai wala", Names.vpaName("chai.wala@okaxis"))
        assertEquals("chai.wala@okaxis", Names.normaliseVpa("  Chai.Wala@OKAXIS "))
        assertNull(Names.normaliseVpa("not a vpa"))
        assertEquals("412345678901", Names.normaliseUtr("4123 4567-8901"))
        assertNull(Names.normaliseUtr("123"))
        assertEquals(1.0, Names.similarity("chai wala", "chaiwala"))
        assertTrue(Names.similarity("chai wala store", "chai wala") >= 0.99)
        assertTrue(Names.similarity("swiggy", "zomato") < 0.2)
        assertEquals(0.0, Names.similarity("", "x"))
        assertEquals("Chai Wala Store", Names.display("CHAI WALA STORE"))
    }

    @Test
    fun accountResolverMatchesHints() {
        val r = AccountResolver(testAccounts + Account("acc_hdfc", "HDFC", last4 = "9999", archived = true))
        assertEquals("acc_slice", r.resolve("slice"))
        assertEquals("acc_slice", r.resolve("XX1234"))
        assertEquals("acc_sbi", r.resolve("A/c *5678"))
        assertEquals("acc_sbi", r.resolve("Your SBI a/c"))
        assertEquals("acc_sbi", r.resolve("yono"))
        assertNull(r.resolve("XX9999")) // archived
        assertNull(r.resolve("Axis Bank"))
        assertNull(r.resolve(null))
        val dup = AccountResolver(testAccounts + Account("acc_other", "Other", last4 = "1234"))
        assertNull(dup.resolve("XX1234")) // ambiguous last4
    }

    @Test
    fun matchConfigWindows() {
        val c = MatchConfig()
        assertEquals(10 * MIN, c.windowFor(Source.NOTIFICATION))
        assertEquals(10 * MIN, c.windowFor(Source.ACCESSIBILITY))
        assertEquals(60 * MIN, c.windowFor(Source.GMAIL))
        assertEquals(3 * DAY, c.windowFor(Source.ACCOUNT_AGGREGATOR))
        assertEquals(5 * DAY, c.maxWindowMs)
    }
}
