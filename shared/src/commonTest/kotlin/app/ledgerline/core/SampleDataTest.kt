package app.ledgerline.core

import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.money.WinKind
import app.ledgerline.core.sample.SampleData
import app.ledgerline.core.split.Splits
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class SampleDataTest {
    private val month = SampleData.month()
    private val book = month.book()
    private val txns = book.ledger.transactions()

    @Test
    fun isDeterministic() {
        val again = SampleData.month()
        assertEquals(month, again)
        assertEquals(txns, again.book().ledger.transactions())
        assertEquals(book.today(month.now), again.book().today(month.now))
    }

    @Test
    fun allEvidenceIsSyntheticAndIngested() {
        assertEquals(month.evidence.size, book.ledger.evidence().size)
        assertTrue(month.evidence.all { it.parserVersion == "sample-1" })
        assertTrue(month.evidence.mapNotNull { it.utr }.all { it.length == 12 && it.startsWith("6345") })
        assertTrue(month.accounts.all { it.last4 in setOf("1234", "5678", "9012") })
        assertTrue(txns.size in 60..140, "got ${txns.size} transactions")
        assertTrue(txns.all { it.occurredAt <= month.now })
    }

    @Test
    fun noEvidenceIsDatedAfterNow() {
        // Review: a bank-statement line for a 20 Dec payment was dated 21 Dec 09:00, after "now" (20 Dec 19:30).
        val late = month.evidence.filter { it.occurredAt > month.now || it.seenAt > month.now }
        assertTrue(late.isEmpty(), "evidence after now: ${late.map { it.id }}")
    }

    @Test
    fun rebuildEqualsTheIncrementalBook() {
        val rebuilt = Ledger.rebuild(month.evidence.shuffledWith(3), book.store.accounts(), book.ledger.edits(), emptySet(), categorizer = book.rules)
        assertEquals(book.ledger.fingerprint(), rebuilt.fingerprint())
    }

    @Test
    fun coversTheStoryCases() {
        val failed = txns.filter { it.status == TxnStatus.FAILED }
        assertEquals(1, failed.size)
        assertEquals(129_900, failed.single().amountPaise)
        assertEquals("Card declined, retried", failed.single().note)
        assertEquals(1, txns.count { it.status == TxnStatus.REVERSED })
        val stipend = txns.single { it.direction == Direction.CREDIT && it.amountPaise == 25_000_00L }
        assertEquals(Categories.INCOME, stipend.categoryId)
        assertEquals("acc_sbi", stipend.accountId)
        assertEquals(1.0, stipend.confidence)
        val dinner = txns.single { it.amountPaise == 2_400_00L }
        assertEquals("exp_dinner", dinner.splitId)
        assertEquals(Categories.REFUND, txns.single { it.counterparty == "Amazon refund" }.categoryId)
        assertTrue(txns.count { it.needsReview } >= 1)
        assertTrue(txns.any { it.categoryId == Categories.FOOD })
        assertTrue(txns.any { it.categoryId == Categories.TRANSPORT })
        assertTrue(txns.any { it.categoryId == Categories.GROCERIES })
        assertTrue(txns.any { it.categoryId == Categories.SUBSCRIPTIONS })
        assertTrue(txns.any { it.confidence == 0.7 } && txns.any { it.confidence == 0.9 } && txns.any { it.confidence == 1.0 })
    }

    @Test
    fun learnedRulesCategoriseRepeatShops() {
        val chai = txns.filter { it.vpa == "chai.corner@okaxis" }
        assertTrue(chai.size > 3)
        assertTrue(chai.all { it.categoryId == Categories.FOOD })
    }

    @Test
    fun todayLooksHealthy() {
        val v = book.today(month.now)
        assertEquals(month.today, v.date)
        assertTrue(v.safeToSpendTodayPaise in 300_00..1_500_00, "safe-to-spend ${v.safeToSpendTodayPaise}")
        assertTrue(v.spentTodayPaise > 0)
        assertTrue(v.saveTodayPaise > 0)
        assertTrue(v.saveMet)
        assertEquals(9, v.streakDays)
        assertEquals(12, v.daysLeft)
        assertTrue(v.billsBeforeIncome.isEmpty()) // Jio was paid this morning...
        assertEquals(349_00, v.billsBeforeIncomePaise) // ...but stays reserved in today's allowance
        assertTrue(v.wins.any { it.kind == WinKind.NO_SPEND_DAY }, "wins: ${v.wins}")
        assertTrue(v.wins.any { it.kind == WinKind.GOAL_MILESTONE }, "wins: ${v.wins}")
    }

    @Test
    fun wishlistHasEveryLane() {
        val plans = book.wishlistPlan(month.now)
        assertEquals(5, plans.size)
        val lanes = plans.map { it.answer.lane }.toSet()
        assertTrue(Lane.BUY_NOW in lanes && Lane.PLAN in lanes && Lane.SOMEDAY in lanes, "lanes: ${plans.map { it.wish.name to it.answer }}")
    }

    @Test
    fun splitGroupSettles() {
        val s = Splits.settleUp(month.group, month.expenses, month.settlements)
        assertEquals(0L, s.balances.values.sum())
        assertEquals(mapOf("me" to 1_080_00L, "asha" to 0L, "ravi" to -360_00L, "neha" to -720_00L), s.balances)
    }
}

/** The one sample every preview reads: the card's dues are kept aside and the day still has room. */
class SampleFixturesTest {
    private val month = app.ledgerline.core.sample.SampleData.month()
    private val book = month.book()

    @Test
    fun theCardIsKeptAsideAndTodayStillHasRoom() {
        val v = book.today(month.now)
        assertEquals(1_240_00, v.cardDuesPaise)
        assertTrue(v.safeToSpendTodayPaise > v.spentTodayPaise, "the sample day is not overspent: $v")
    }

    @Test
    fun theWishlistCarriesTheMacsPriceCheck() {
        val w = book.store.wishes().single { it.id == app.ledgerline.core.sample.SampleData.PRICE_CHECK_WISH }
        assertEquals(app.ledgerline.core.sample.SampleData.PRICE_CHECK_PAISE, w.pricePaise)
        assertTrue(app.ledgerline.core.sample.SampleData.PRICE_CHECK_AT < month.now)
        assertTrue(app.ledgerline.core.sample.SampleData.AI_RESUMES_AT > month.now)
    }
}
