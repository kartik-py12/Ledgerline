package app.ledgerline.parse.reader

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.Direction
import app.ledgerline.core.Source
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.category.Categories
import app.ledgerline.core.doubtful
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.parse.common.IstTime
import app.ledgerline.parse.email.EmailMessage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** All names, amounts, numbers and UPI ids here are made up. */
class ReaderTest {
    private val t0 = IstTime.parseIso("2026-12-30T12:06")!!
    private val main = Account("acct_slice", "Slice", aliases = listOf("Slice savings"), openingBalancePaise = 100_000, openingAt = 0)
    private val pot = Account("acct_jar", "Jar", openingBalancePaise = 5_000, openingAt = 0, spendable = false)
    private val bank = Account("acct_sbi", "SBI", last4 = "1234", openingBalancePaise = 50_000, openingAt = 0)
    private val accounts = listOf(main, pot, bank)

    private val screenText = "Paid ₹25\nTo TEST KIRANA\n30 December 26, 12:06 pm • UPI\nView details\n₹5 saved\nAdded to Round ups\nShare\nDone"
    private fun screen(text: String = screenText, at: Long = t0 + 20_000) = UnreadText.screen("indwin.c3.shareapp", text, at)!!
    private val paid = ReadItem("payment", "₹25", "Paid ₹25", "out", "success", party = "TEST KIRANA", time = "30 December 26, 12:06 pm", sure = true)
    private val roundUp = ReadItem("transfer", "₹5", "₹5 saved", "out", "success", accountKind = "main", toAccount = "Round ups", toAccountKind = "pot", sure = true)

    private fun read(u: UnreadText, vararg items: ReadItem, accounts: List<Account> = this.accounts) =
        ReaderInterpreter(accounts).interpret(u, ReaderRedactor.redact(u.text), items.toList())

    private fun book() = LedgerBook(InMemoryLedgerStore()).also { b -> accounts.forEach { b.upsertAccount(it) } }

    @Test fun identifiersAreHiddenAndComeBack() {
        val raw = "Paid ₹1,250.50 to TEST KIRANA (test.kirana@okaxis) from A/c XX1234 on 30-12-2026 12:06\nUTR 412345678901 card 4111 1111 1111 1111, call +91 98765 43210 or 98765-43210, me@example.com\nXXXXXX123456"
        val r = ReaderRedactor.redact(ReaderRedactor.clean(raw))
        for (secret in listOf("okaxis", "412345678901", "4111", "98765", "43210", "me@example", "123456")) assertFalse(secret in r.text, "$secret in ${r.text}")
        for (kept in listOf("₹1,250.50", "TEST KIRANA", "XX1234", "30-12-2026 12:06")) assertTrue(kept in r.text, "$kept missing in ${r.text}")
        assertFalse(ReaderRedactor.leaks(r.text))
        assertEquals(ReaderRedactor.clean(raw), r.restore(r.text))
    }

    @Test fun oneTimeCodesAreHiddenButAmountsNextToThemStay() {
        val r = ReaderRedactor.redact("482913 is your OTP for ₹1500 at TEST SHOP\nNever share your UPI PIN 9071 or code 123 456")
        for (c in listOf("482913", "9071", "123 456")) assertFalse(c in r.text, "$c in ${r.text}")
        assertTrue("₹1500" in r.text)
    }

    @Test fun aPaymentAndItsRoundUpAreOnePaymentAndOneTransfer() {
        val b = book()
        val r = read(screen(), paid, roundUp)
        assertEquals(3, r.evidence.size)
        assertTrue(r.evidence.none { it.evidence.doubtful })
        r.evidence.forEach { b.ingest(it.evidence) }
        val txns = b.ledger.transactions()
        val spend = txns.single { it.categoryId != Categories.TRANSFER }
        assertEquals(2_500, spend.amountPaise)
        assertEquals("acct_slice", spend.accountId)
        assertFalse(spend.needsReview)
        assertEquals(t0, spend.occurredAt)
        assertEquals(setOf("acct_slice" to Direction.DEBIT, "acct_jar" to Direction.CREDIT), txns.filter { it.categoryId == Categories.TRANSFER }.map { it.accountId to it.direction }.toSet())
        val bal = b.model.balances(b.moneyInputs(), t0 + 60_000)
        assertEquals(100_000L - 2_500 - 500, bal["acct_slice"])
        assertEquals(5_500L, bal["acct_jar"])
    }

    @Test fun theSamePaymentFromAMailAndAScreenCountsOnce() {
        val b = book()
        val mail = UnreadText.of(EmailMessage("m1", "Slice <no-reply@alerts.sliceit.com>", "Money sent", "You just sent ₹25 to TEST KIRANA. UPI ref 412345678901", internalDate = t0 + 5_000))!!
        val fromMail = read(mail, ReadItem("payment", "₹25", "You just sent ₹25", "out", "success", party = "TEST KIRANA", reference = "[NUM1]", sure = true))
        val e = fromMail.evidence.single().evidence
        assertEquals(Source.GMAIL to "m1", e.source to e.sourceRef)
        assertEquals("412345678901", e.utr)
        (fromMail.evidence + read(screen(), paid, roundUp).evidence + read(screen(at = t0 + 90_000), paid).evidence).forEach { b.ingest(it.evidence) }
        val spend = b.ledger.transactions().filter { it.categoryId != Categories.TRANSFER }
        assertEquals(1, spend.size)
        assertEquals(2, spend.single().evidenceIds.size)
        assertFalse(spend.single().needsReview)
    }

    @Test fun aRoundUpOfTheSameAmountAsThePaymentStaysATransfer() {
        val b = book()
        val text = screenText.replace("₹25", "₹5")
        read(screen(text), paid.copy(amount = "₹5", basis = "Paid ₹5"), roundUp).evidence.forEach { b.ingest(it.evidence) }
        assertEquals(1, b.ledger.transactions().count { it.categoryId != Categories.TRANSFER })
        assertEquals(3, b.ledger.transactions().size)
    }

    @Test fun quotesThatDoNotHoldUpAreRefusedOrDoubted() {
        assertEquals(1, read(screen(), paid.copy(amount = "₹30")).refused)
        assertEquals(1, read(screen(), paid.copy(amount = "₹2")).refused, "part of a number")
        assertEquals(1, read(screen(), paid.copy(basis = "You paid")).refused)
        fun doubt(i: ReadItem, u: UnreadText = screen()) = read(u, i).evidence.single().evidence.doubtful
        assertTrue(doubt(paid.copy(sure = false)))
        assertTrue(doubt(paid.copy(party = "SOMEONE ELSE")))
        assertTrue(doubt(paid.copy(status = null)))
        assertTrue(doubt(paid.copy(time = null)), "a screen without a time may be an old payment")
        assertTrue(doubt(paid.copy(amount = "725", basis = "Paid 725"), screen(screenText.replace("₹25", "725"))), "the rupee sign can be misread as a digit")
        assertFalse(doubt(paid))
    }

    @Test fun aDoubtfulReadingAsksUntilASureOneOrTheOwnerSettlesIt() {
        val b = book()
        val shaky = read(screen(), paid.copy(sure = false)).evidence.single().evidence
        b.ingest(shaky)
        assertTrue(b.ledger.transactions().single().needsReview)
        val mail = UnreadText.of(EmailMessage("m2", "a@sliceit.com", "Paid", "Sent ₹25 to TEST KIRANA", internalDate = t0 + 5_000))!!
        b.ingest(read(mail, ReadItem("payment", "₹25", "Sent ₹25", "out", "success", party = "TEST KIRANA", sure = true)).evidence.single().evidence)
        assertFalse(b.ledger.transactions().single().needsReview)

        val c = book()
        c.ingest(shaky)
        c.confirm(c.ledger.transactions().single().id)
        assertFalse(c.ledger.transactions().single().needsReview)
        assertFalse(LedgerBook(c.store).ledger.transactions().single().needsReview, "survives a rebuild")
    }

    @Test fun aTransferWithAnUnknownEndIsAskedAbout() {
        val e = read(screen(), roundUp, accounts = listOf(main, bank)).evidence.single().evidence
        assertTrue(e.doubtful)
        assertEquals(Direction.DEBIT to "Round ups", e.direction to e.counterpartyRaw)
        assertTrue(read(screen(), roundUp.copy(status = "failed")).evidence.isEmpty())
    }

    @Test fun balancesGoToTheAccountTheyName() {
        val text = "Savings ••••9876 ₹1,234\nSBI xx1234\nBalance: ₹2,345.67\nJar ₹50\n₹3 interest earned this month"
        fun bal(amount: String, basis: String, account: String?, kind: String?, sure: Boolean = true) =
            read(screen(text), ReadItem("balance", amount, basis, account = account, accountKind = kind, sure = sure)).balances.singleOrNull()
        val own = assertNotNull(bal("₹1,234", "Savings ••••9876 ₹1,234", "Savings ••••9876", "main"))
        assertEquals(Triple("acct_slice", 123_400L, false), Triple(own.accountId, own.paise, own.exact))
        val linked = assertNotNull(bal("₹2,345.67", "Balance: ₹2,345.67", "SBI xx1234", "linked"))
        assertEquals(Triple("acct_sbi", 234_567L, true), Triple(linked.accountId, linked.paise, linked.exact))
        assertEquals("acct_jar", bal("₹50", "Jar ₹50", "Jar", "pot")?.accountId)
        assertEquals(false, bal("₹1,234", "Savings ••••9876 ₹1,234", "Savings", "main", sure = false)!!.sure, "a guess stays marked as one")
        assertEquals(false, bal("1,234", "Savings ••••9876 ₹1,234", "Savings", "main")!!.sure, "so does an amount without its rupee sign")
        assertNull(bal("₹1,234", "Savings ••••9876 ₹1,234", "Savings", "linked"), "an unknown linked account is not the app's own")
        assertEquals(0L, read(screen("Savings ₹0.00"), ReadItem("balance", "₹0.00", "Savings", accountKind = "main", sure = true)).balances.single().paise)
        val noPot = read(screen(text), ReadItem("balance", "₹50", "Jar ₹50", account = "Jar", accountKind = "pot", sure = true), accounts = listOf(main, bank))
        assertTrue(noPot.balances.isEmpty(), "a pot nobody set up never overwrites the main account")
    }

    @Test fun cardBalancesAreIgnored() {
        val card = Account("acct_card", "SBI Card", AccountKind.CARD, spendable = false)
        val u = UnreadText.of(EmailMessage("m3", "a@sbicard.com", "Statement", "Total due ₹900.00", internalDate = t0))!!
        assertTrue(read(u, ReadItem("balance", "₹900.00", "Total due", account = null, accountKind = "main", sure = true), accounts = accounts + card).balances.isEmpty())
    }

    @Test fun unreadTextsHaveStableIdsAndNeedADigit() {
        assertNull(UnreadText.screen("a.b", "Hello", t0))
        assertEquals(screen().id, screen().id)
        assertNotEquals(screen().id, screen(screenText.replace("25", "26")).id)
        assertEquals(TxnStatus.FAILED, read(screen(), paid.copy(status = "failed")).evidence.single().evidence.status)
    }
}
