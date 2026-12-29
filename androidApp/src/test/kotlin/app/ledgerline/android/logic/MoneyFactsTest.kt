package app.ledgerline.android.logic

import app.ledgerline.core.AccountKind
import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.money.Schedule
import app.ledgerline.core.store.InMemoryLedgerStore
import app.ledgerline.core.store.LedgerBook
import app.ledgerline.hub.ForgetReceipt
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The money facts the owner types in, over the real writer and LedgerBook (review finding 1's app
 * half: the UI's forms now have somewhere to write). Starts from an empty book, like a first run.
 */
class MoneyFactsTest {
    private val now = 1_798_436_700_000L // 28 Dec 2026, IST
    private val store = InMemoryLedgerStore()
    private var turnOff: MacAiSwitch = MacAiSwitch { null }
    private val rig by lazy { TestRig(LedgerBook(store), now, withSharing = false, macAi = { turnOff.turnOff() }) }

    @After fun tearDown() = rig.close()

    private fun start() = runBlocking { rig.start() }
    private fun settle() = runBlocking { rig.writer.read { }; rig.repo.reload() }

    @Test fun aFirstRunWithAnAccountAndAnIncomeHasMoneyToSpend() {
        start()
        assertEquals(0L, rig.repo.today().safeToSpendTodayPaise)
        rig.repo.addAccount("SBI Savings", "bank", 30_000_00, "1234")
        rig.repo.setIncome(25_000_00, "monthly", "2027-01-01")
        settle()
        val acc = rig.repo.accounts().single()
        assertEquals("SBI Savings", acc.name)
        assertEquals("1234", acc.last4)
        assertEquals(now, acc.openingAt)
        assertTrue(acc.spendable)
        assertEquals(30_000_00L, rig.repo.balances()[acc.id])
        assertEquals(Schedule.Monthly(1), store.incomes().single().schedule)
        assertTrue("safe-to-spend is no longer stuck at 0", rig.repo.today().safeToSpendTodayPaise > 0)
    }

    @Test fun cardsAreNotSpendableAndDeletingArchives() {
        start()
        rig.repo.addAccount("SBI Card", "card", -3_240_00, "9012")
        settle()
        val card = rig.repo.accounts().single()
        assertEquals(AccountKind.CARD, card.kind)
        assertFalse(card.spendable)
        rig.repo.updateAccount(card.id, "SBI Card Elite", "card", -3_000_00, "9012")
        settle()
        val updated = store.accounts().single()
        assertEquals("SBI Card Elite", updated.name)
        assertEquals("openingAt is kept", card.openingAt, updated.openingAt)
        rig.repo.deleteAccount(card.id)
        settle()
        assertTrue(store.accounts().single().archived)
    }

    @Test fun billsAddUpdateAndRemove() {
        start()
        rig.repo.addBill("Broadband", 799_00, "monthly", "2027-01-05", null)
        settle()
        val b = store.bills().single()
        assertEquals(Schedule.Monthly(5), b.schedule)
        rig.repo.updateBill(b.id, "Broadband 200 Mbps", 999_00, "monthly", "2027-01-07", null)
        settle()
        assertEquals(999_00L, store.bills().single().amountPaise)
        assertEquals(Schedule.Monthly(7), store.bills().single().schedule)
        rig.repo.removeBill(b.id)
        settle()
        assertTrue(store.bills().isEmpty())
    }

    @Test fun aBiweeklyIncomeIsARunOfDatesAndReplacesTheOldOne() {
        start()
        rig.repo.setIncome(25_000_00, "monthly", "2027-01-01")
        rig.repo.setIncome(12_000_00, "biweekly", "2027-01-08")
        settle()
        val incomes = store.incomes()
        assertEquals(MoneyFactsAdapters.BIWEEKLY_RUNS, incomes.size)
        assertTrue(incomes.all { it.amountPaise == 12_000_00L })
        val dates = incomes.map { (it.schedule as Schedule.Once).date }.sorted()
        assertEquals(LocalDate(2027, 1, 8), dates.first())
        assertEquals(LocalDate(2027, 1, 22), dates[1])
    }

    @Test fun goalsAndWishesKeepWhatIsSavedAndBoughtWishesLeaveThePlan() {
        start()
        rig.repo.addGoal("Goa trip", 30_000_00, "2027-02-14", "Beach with the flat")
        rig.repo.addGoal("Laptop", 80_000_00, null, " ")
        settle()
        val goa = store.goals().first { it.name == "Goa trip" }
        val laptop = store.goals().first { it.name == "Laptop" }
        assertEquals(1, goa.priority)
        assertEquals(2, laptop.priority)
        assertNull("a blank reason is no reason", laptop.reason)
        rig.repo.contribute(goa.id, 5_000_00)
        settle()
        rig.repo.updateGoal(goa.id, "Goa trip (4 days)", 32_000_00, "2027-02-20", "Beach")
        settle()
        val g2 = store.goals().first { it.id == goa.id }
        assertEquals(5_000_00L, g2.savedPaise)
        assertEquals(LocalDate(2027, 2, 20), g2.targetDate)

        rig.repo.addWish("Smart glasses", 44_300_00, 4, laptop.id, "https://shop.test/glasses")
        settle()
        val w = store.wishes().single()
        assertEquals(1, rig.repo.wishPlans().size)
        rig.repo.updateWish(w.id, "Smart glasses Gen 3", 41_600_00, 5, null, null)
        settle()
        assertEquals(41_600_00L, store.wishes().single().pricePaise)
        assertNull(store.wishes().single().goalId)
        rig.repo.markWishBought(w.id)
        settle()
        assertNotNull(store.wishes().single().boughtTxnId)
        assertTrue(rig.repo.wishPlans().isEmpty())
    }

    @Test fun badInputIsRefusedBeforeAnythingIsWritten() {
        start()
        fun refused(what: String, f: () -> Unit) = try { f(); fail("$what should be refused") } catch (e: IllegalArgumentException) { }
        refused("kind") { rig.repo.addAccount("X", "crypto", 0, null) }
        refused("last4") { rig.repo.addAccount("X", "bank", 0, "12a4") }
        refused("schedule") { rig.repo.addBill("Rent", 1, "daily", "2027-01-01", null) }
        refused("date") { rig.repo.addBill("Rent", 1, "monthly", "1 Jan", null) }
        refused("want") { rig.repo.addWish("Shoes", 1, 9, null, null) }
        refused("price") { rig.repo.addWish("Shoes", 0, 3, null, null) }
        settle()
        assertTrue(store.accounts().isEmpty() && store.bills().isEmpty() && store.wishes().isEmpty())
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
        rig.until("still off") { rig.env.aiOff }
    }
}
