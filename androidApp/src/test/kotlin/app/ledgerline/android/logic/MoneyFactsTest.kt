package app.ledgerline.android.logic

import app.ledgerline.core.AccountKind
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.store.AccountDraft
import app.ledgerline.core.store.BillDraft
import app.ledgerline.core.store.Cadence
import app.ledgerline.core.store.GoalDraft
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.IncomeDraft
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.core.store.SaveResult
import app.ledgerline.core.store.WishDraft
import app.ledgerline.hub.ForgetReceipt
import app.ledgerline.ui.data.DataState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The money facts the owner types in, over the real writer and core's validated LedgerBook writes.
 * Starts from an empty book, like a first run.
 */
class MoneyFactsTest {
    private val now = 1_798_436_700_000L // 28 Dec 2026, IST
    private val store = InMemoryLedgerStore()
    private var turnOff: MacAiSwitch = MacAiSwitch { null }
    private val rig by lazy { TestRig(LedgerBook(store), now, withSharing = false, macAi = { turnOff.turnOff() }) }

    @After fun tearDown() = rig.close()

    private fun start() = runBlocking { rig.start() }
    private fun settle() = runBlocking { rig.writer.read { }; rig.repo.reload() }
    private fun <T> ok(r: SaveResult<T>): T = (r as? SaveResult.Ok)?.value ?: throw AssertionError("refused: $r")

    @Test fun aFirstRunWithAnAccountAndAnIncomeHasMoneyToSpend() = runBlocking {
        rig.start()
        assertEquals(0L, rig.repo.today().safeToSpendTodayPaise)
        val acc = ok(rig.repo.addAccount(AccountDraft("SBI Savings", AccountKind.BANK, 30_000_00, "1234")))
        ok(rig.repo.setIncome(IncomeDraft(25_000_00, Cadence.MONTHLY, LocalDate(2027, 1, 1))))
        settle()
        assertEquals("1234", rig.repo.accounts().single().last4)
        assertEquals(now, acc.openingAt)
        assertTrue(acc.spendable)
        assertEquals(30_000_00L, rig.repo.balances()[acc.id])
        assertEquals(Schedule.Monthly(1), store.incomes().single().schedule)
        assertTrue("safe-to-spend is no longer stuck at 0", rig.repo.today().safeToSpendTodayPaise > 0)
    }

    @Test fun cardsAreNotSpendableAndAnUnusedOneIsDeleted() = runBlocking {
        rig.start()
        val card = ok(rig.repo.addAccount(AccountDraft("SBI Card", AccountKind.CARD, 3_240_00, "9012")))
        assertEquals(AccountKind.CARD, card.kind)
        assertFalse(card.spendable)
        assertEquals("what is owed is stored as a negative balance", -3_240_00L, card.openingBalancePaise)
        ok(rig.repo.updateAccount(card.id, AccountDraft("SBI Card Elite", AccountKind.CARD, 3_240_00, "9012")))
        assertEquals("SBI Card Elite", store.accounts().single().name)
        ok(rig.repo.deleteAccount(card.id))
        assertTrue(store.accounts().isEmpty())
    }

    @Test fun billsAddUpdateAndRemove() = runBlocking {
        rig.start()
        val b = ok(rig.repo.addBill(BillDraft("Broadband", 799_00, Cadence.MONTHLY, LocalDate(2027, 1, 5))))
        assertEquals(Schedule.Monthly(5), b.schedule)
        ok(rig.repo.updateBill(b.id, BillDraft("Broadband 200 Mbps", 999_00, Cadence.MONTHLY, LocalDate(2027, 1, 7))))
        assertEquals(999_00L, store.bills().single().amountPaise)
        assertEquals(Schedule.Monthly(7), store.bills().single().schedule)
        ok(rig.repo.removeBill(b.id))
        assertTrue(store.bills().isEmpty())
    }

    @Test fun aFortnightlyIncomeIsOneScheduleAndReplacesTheOldOne() = runBlocking {
        rig.start()
        ok(rig.repo.setIncome(IncomeDraft(25_000_00, Cadence.MONTHLY, LocalDate(2027, 1, 1))))
        ok(rig.repo.setIncome(IncomeDraft(12_000_00, Cadence.FORTNIGHTLY, LocalDate(2027, 1, 8))))
        val i = store.incomes().single()
        assertEquals(12_000_00L, i.amountPaise)
        assertEquals(Schedule.Fortnightly(LocalDate(2027, 1, 8)), i.schedule)
    }

    @Test fun goalsAndWishesKeepWhatIsSavedAndBoughtWishesLeaveThePlan() = runBlocking {
        rig.start()
        val goa = ok(rig.repo.addGoal(GoalDraft("Goa trip", 30_000_00, LocalDate(2027, 2, 14), 1, "Beach with the flat")))
        val laptop = ok(rig.repo.addGoal(GoalDraft("Laptop", 80_000_00, null, 2, " ")))
        assertNull("a blank reason is no reason", laptop.reason)
        rig.repo.contribute(goa.id, 5_000_00)
        settle()
        ok(rig.repo.updateGoal(goa.id, GoalDraft("Goa trip (4 days)", 32_000_00, LocalDate(2027, 2, 20), 1, "Beach")))
        val g2 = store.goals().first { it.id == goa.id }
        assertEquals(5_000_00L, g2.savedPaise)
        assertEquals(LocalDate(2027, 2, 20), g2.targetDate)

        val w = ok(rig.repo.addWish(WishDraft("Smart glasses", 44_300_00, 4, "https://shop.test/glasses", laptop.id)))
        settle()
        assertEquals(1, rig.repo.wishPlans().size)
        ok(rig.repo.updateWish(w.id, WishDraft("Smart glasses Gen 3", 41_600_00, 5)))
        assertEquals(41_600_00L, store.wishes().single().pricePaise)
        assertNull(store.wishes().single().goalId)
        ok(rig.repo.markWishBought(w.id))
        settle()
        assertNotNull(store.wishes().single().boughtTxnId)
        assertTrue(rig.repo.wishPlans().isEmpty())
    }

    @Test fun badInputIsRefusedByFieldAndNothingIsWritten() = runBlocking {
        rig.start()
        fun fields(r: SaveResult<*>) = (r as? SaveResult.Invalid)?.problems?.map { it.field }?.toSet() ?: throw AssertionError("should be refused: $r")
        assertTrue("last4" in fields(rig.repo.addAccount(AccountDraft("X", AccountKind.BANK, 0, "12a4"))))
        assertTrue("amountPaise" in fields(rig.repo.addBill(BillDraft("Rent", 0, Cadence.MONTHLY, LocalDate(2027, 1, 1)))))
        assertTrue("wantLevel" in fields(rig.repo.addWish(WishDraft("Shoes", 1, 9))))
        assertTrue("pricePaise" in fields(rig.repo.addWish(WishDraft("Shoes", 0, 3))))
        assertTrue(store.accounts().isEmpty() && store.bills().isEmpty() && store.wishes().isEmpty())
    }

    @Test fun quickAddUndoTakesBackTheTypedInPayment() = runBlocking {
        rig.start()
        assertTrue(rig.repo.quickAddUndoable)
        val out = rig.repo.ask("250 chai") { } as app.ledgerline.ui.data.AskOutcome.QuickAdded
        settle()
        assertEquals(1, rig.repo.transactions().size)
        ok(rig.repo.removeQuickAdd(out.txnId))
        settle()
        assertTrue(rig.repo.transactions().isEmpty())
        assertTrue("a second Undo is refused, not a crash", rig.repo.removeQuickAdd(out.txnId) is SaveResult.Invalid)
    }

    @Test fun unseparateLetsEvidenceMatchAgain() {
        val e1 = Evidence("e1", Source.NOTIFICATION, "n:1", Direction.DEBIT, 120_00, "INR", null, "Chai Wala", "chai.wala@okaxis", null, now - 60_000, now - 60_000, parserVersion = "t1")
        val e2 = e1.copy(id = "e2", source = Source.ACCESSIBILITY, sourceRef = "a:1", seenAt = now - 30_000)
        LedgerBook(store).ingestAll(listOf(e1, e2))
        start()
        assertEquals(1, rig.repo.transactions().size)
        rig.repo.separate("e2")
        settle()
        assertEquals(2, rig.repo.transactions().size)
        rig.repo.unseparate("e2")
        settle()
        assertEquals(1, rig.repo.transactions().size)
    }

    @Test fun turningOffMacAiIsOffAtOnceEvenBeforeTheMacAnswers() = runBlocking {
        val gate = CompletableDeferred<ForgetReceipt?>()
        var offWhenAsked: Boolean? = null
        turnOff = MacAiSwitch { offWhenAsked = rig.env.aiOff; gate.await() }
        rig.start()
        rig.repo.turnOffMacAi()
        assertTrue("persisted before the Mac is asked", rig.env.aiOff)
        rig.until("switch called") { offWhenAsked != null }
        assertEquals(true, offWhenAsked)
        gate.complete(null) // the Mac couldn't be reached: the hub client keeps the forget pending
        rig.forgetPending = true
        rig.until("still off") { rig.env.aiOff }
        assertTrue("Settings shows waiting to delete", rig.repo.hub().forgetPending)
        rig.repo.turnOnMacAi()
        assertFalse(rig.env.aiOff)
    }
}

/** A ledger that won't open is shown as "Can't open your data", writes are refused, and Try again opens it. */
class DataStateTest {
    private val now = 1_798_436_700_000L
    private var fail = true
    private val rig = TestRig(LedgerBook(InMemoryLedgerStore()), now, withSharing = false, openBook = {
        if (fail) throw IllegalStateException("locked") else LedgerBook(InMemoryLedgerStore())
    })

    @After fun tearDown() = rig.close()

    @Test fun cantOpenThenTryAgain() = runBlocking {
        rig.repo.start()
        rig.until("failed") { rig.repo.dataState() == DataState.CANT_OPEN }
        val r = rig.repo.addAccount(AccountDraft("SBI", AccountKind.BANK, 100_00))
        assertTrue("refused, not dropped or thrown", r is SaveResult.Invalid && r.problems.single().field == "form")
        fail = false
        rig.repo.retryOpenData()
        rig.until("ready") { rig.repo.dataState() == DataState.READY }
        assertTrue(rig.repo.addAccount(AccountDraft("SBI", AccountKind.BANK, 100_00)) is SaveResult.Ok)
    }
}
