package app.ledgerline.core

import app.ledgerline.core.store.AccountDraft
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.reader.BalanceReading
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BalanceReadingTest {
    private val t0 = IstTime.parseIso("2026-12-30T09:00")!!
    private val h = 3_600_000L
    private val store = InMemoryLedgerStore()
    private val b = LedgerBook(store)
    private val acc = b.addAccount(AccountDraft("Test Bank", AccountKind.BANK, 1_000_50, last4 = "1234", aliases = listOf("test bank")), t0).getOrThrow().id

    private fun pay(id: String, paise: Long, at: Long) = b.ingest(Evidence(id, Source.GMAIL, id, Direction.DEBIT, paise, "INR", "Test Bank XX1234", "SHOP $id", null, null, at, at, app = "test", parserVersion = "test@1"))
    private fun read(paise: Long, at: Long, exact: Boolean = true, id: String = acc) = b.applyBalanceReading(BalanceReading(id, paise, exact, at, "test"))
    private fun balance(at: Long = t0 + 100 * h) = b.model.balances(b.moneyInputs(), at)[acc]
    private fun gap() = b.balanceGaps()[acc]

    @Test fun aRoundedReadingNeverReplacesAnExactBalanceItAgreesWith() {
        pay("p1", 25_00, t0 + h)
        for ((i, whole) in listOf(975_00L, 976_00L).withIndex()) { // cut off, or rounded up
            assertTrue(read(whole, t0 + (2 + i) * h, exact = false))
            assertEquals(975_50, balance())
        }
        assertEquals(null, gap())
        assertEquals(t0 + 3 * h, b.balanceChecks()[acc]!!.at)
    }

    @Test fun anExactReadingRefinesARoundedOneWithoutAnAlarm() {
        read(900_00, t0 + h, exact = false)
        assertEquals(900_00, balance())
        read(900_37, t0 + 2 * h)
        assertEquals(900_37, balance())
        assertEquals(-100_13, gap(), "still open, measured with the better number")
    }

    @Test fun aGapIsShownUntilTheMissingPaymentTurnsUp() {
        read(950_50, t0 + 5 * h)
        assertEquals(950_50, balance(), "the bank is right about what is there now")
        assertEquals(-50_00, gap())
        // The next night agrees with the corrected balance, but the payment is still missing.
        pay("p2", 10_00, t0 + 20 * h)
        read(940_50, t0 + 29 * h)
        assertEquals(-50_00, gap())
        // Its mail arrives late, dated before the reading: the gap closes and the balance doesn't move again.
        pay("late", 50_00, t0 + 3 * h)
        assertEquals(null, gap())
        assertEquals(940_50, balance())
        read(940_50, t0 + 53 * h)
        assertEquals(t0 + 53 * h, b.balanceChecks()[acc]!!.baseAt, "settled: the next gap is measured from here")
    }

    @Test fun anUnclearReadingCanConfirmABalanceButNeverChangeIt() {
        fun unsure(paise: Long, at: Long, exact: Boolean = true) = b.applyBalanceReading(BalanceReading(acc, paise, exact, at, "test", sure = false))
        assertFalse(unsure(21_000_50, t0 + h), "the rupee sign became a 2")
        assertEquals(null, gap()); assertTrue(b.balanceChecks().isEmpty())
        assertTrue(unsure(1_000_00, t0 + 2 * h, exact = false))
        assertEquals(1_000_50, balance())
        assertEquals(t0 + 2 * h, b.balanceChecks()[acc]!!.at)
        // It doesn't close a gap a clear reading opened.
        read(950_50, t0 + 3 * h)
        assertTrue(unsure(950_50, t0 + 4 * h))
        assertEquals(-50_00, gap())
    }

    @Test fun savingTheAccountSettlesAGap() {
        read(950_50, t0 + 5 * h)
        b.updateAccount(acc, AccountDraft("Test Bank", AccountKind.BANK, 950_50, last4 = "1234"), t0 + 6 * h).getOrThrow()
        assertEquals(null, gap())
    }

    @Test fun oldReadingsCardsAndUnknownAccountsAreIgnored() {
        read(950_50, t0 + 5 * h)
        assertFalse(read(990_00, t0 + 4 * h), "it waited in the queue behind a newer one")
        assertFalse(read(1_00, t0 - h), "before the owner typed the balance")
        val card = b.addAccount(AccountDraft("Card", AccountKind.CARD, 100_00), t0).getOrThrow().id
        assertFalse(read(50_000_00, t0 + 6 * h, id = card))
        assertFalse(read(1_00, t0 + 6 * h, id = "gone"))
        assertEquals(950_50, balance())
    }

    /** A reading at night must not take the day's spending out of today's allowance twice. */
    @Test fun aReadingAfterTodaysSpendingLeavesTodayAsItWas() {
        val morning = IstTime.parseIso("2026-12-31T10:00")!!
        val night = IstTime.parseIso("2026-12-31T23:05")!!
        pay("lunch", 100_00, morning)
        val before = b.today(night)
        assertTrue(read(900_50, night))
        assertEquals(before.copy(spendableBalancePaise = 900_50), b.today(night))
        assertTrue(read(900_80, night + 60_000), "a little interest")
        assertEquals(before.balanceAtDayStartPaise + 30, b.today(night + 120_000).balanceAtDayStartPaise)
    }

    @Test fun checksSurviveReopeningAndGoWithTheAccount() {
        read(950_50, t0 + 5 * h)
        assertEquals(-50_00, LedgerBook(store).balanceGaps()[acc])
        b.deleteAccount(acc)
        assertTrue(b.balanceChecks().isEmpty())
    }
}
