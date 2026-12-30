package app.ledgerline.core

import app.ledgerline.core.category.Categories
import app.ledgerline.core.category.CategoryRules
import app.ledgerline.core.category.RuleKind
import app.ledgerline.core.category.RuleOrigin
import app.ledgerline.core.category.SeedRules
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CategoryRulesTest {
    private val rules = CategoryRules()
    private fun cat(cp: String?, vpa: String? = null, d: Direction = Direction.DEBIT) = rules.categorize(d, cp, vpa)

    @Test
    fun seedMerchantsByName() {
        assertEquals(Categories.FOOD, cat("SWIGGY"))
        assertEquals(Categories.FOOD, cat("Zomato Ltd"))
        assertEquals(Categories.TRANSPORT, cat("Uber India Systems Pvt Ltd"))
        assertEquals(Categories.TRANSPORT, cat("OLA CABS"))
        assertEquals(Categories.GROCERIES, cat("Blinkit"))
        assertEquals(Categories.GROCERIES, cat("ZEPTO MARKETPLACE PRIVATE LIMITED"))
        assertEquals(Categories.SHOPPING, cat("Amazon Pay India"))
        assertEquals(Categories.SHOPPING, cat("Flipkart Internet"))
        assertEquals(Categories.TRAVEL, cat("IRCTC"))
        assertEquals(Categories.BILLS, cat("Reliance Jio Infocomm"))
        assertEquals(Categories.BILLS, cat("Bharti Airtel Ltd"))
        assertEquals(Categories.SUBSCRIPTIONS, cat("NETFLIX.COM"))
        assertEquals(Categories.ENTERTAINMENT, cat("Book My Show"))
        assertEquals(Categories.ENTERTAINMENT, cat("BOOKMYSHOW"))
    }

    @Test
    fun seedMerchantsByVpa() {
        assertEquals(Categories.FOOD, cat(null, "swiggy.stores@axb"))
        assertEquals(Categories.TRANSPORT, cat(null, "olacabs@ybl"))
        assertEquals(Categories.TRAVEL, cat(null, "irctc.ipay@sbi"))
        assertEquals(Categories.SHOPPING, cat(null, "amazonpay@apl"))
        assertEquals(Categories.BILLS, cat(null, "jioprepaid@hdfcbank"))
    }

    @Test
    fun specificSubBrandBeatsParent() {
        assertEquals(Categories.GROCERIES, cat("Swiggy Instamart"))
        assertEquals(Categories.GROCERIES, cat(null, "instamart@icici"))
        assertEquals(Categories.GROCERIES, cat("JioMart"))
        assertEquals(Categories.SUBSCRIPTIONS, cat("Amazon Prime"))
        assertEquals(Categories.GROCERIES, cat("Amazon Fresh"))
    }

    @Test
    fun shortKeywordsNeedAWholeToken() {
        assertNull(cat("Coca Cola Kiosk"))   // "ola" inside "cola" must not match
        assertNull(cat("Kolkata Biryani"))
        assertNull(cat("Rajiorama"))         // "jio" inside a word
        assertNull(cat("Superman Store"))
    }

    @Test
    fun incomeAndRefundSeedsApplyToCreditsOnly() {
        assertEquals(Categories.INCOME, cat("Stipend Dec", d = Direction.CREDIT))
        assertNull(cat("Stipend Dec", d = Direction.DEBIT))
        assertEquals(Categories.REFUND, cat("Amazon refund", d = Direction.CREDIT))
        assertNull(cat("Swiggy", d = Direction.CREDIT))
    }

    @Test
    fun unknownMerchantHasNoCategory() {
        assertNull(cat("Chai Wala", "chai.wala@okaxis"))
        assertNull(cat(null, null))
        assertNull(cat("", ""))
    }

    @Test
    fun learnedVpaRuleWins() {
        val learned = rules.learn(Direction.DEBIT, "Chai Wala", "chai.wala@okaxis", Categories.FOOD, at = 1)
        assertEquals(Categories.FOOD, learned.categorize(Direction.DEBIT, "Anything", "Chai.Wala@OKAXIS"))
        assertEquals(RuleKind.VPA, learned.explain(Direction.DEBIT, "Anything", "chai.wala@okaxis")!!.kind)
    }

    @Test
    fun learnedNameRuleAppliesWhenVpaUnknown() {
        val learned = rules.learn(Direction.DEBIT, "CHAI WALA STORE", "chai.wala@okaxis", Categories.FOOD)
        assertEquals(Categories.FOOD, learned.categorize(Direction.DEBIT, "Chai Wala Store", null))
        assertEquals(Categories.FOOD, learned.categorize(Direction.DEBIT, "chai-wala store pvt ltd", null))
        assertNull(learned.categorize(Direction.DEBIT, "Chai Corner", null))
    }

    @Test
    fun vpaRuleBeatsNameRule() {
        val r = rules
            .learn(Direction.DEBIT, "Asha Verma", null, Categories.PEOPLE)
            .learn(Direction.DEBIT, null, "asha.rent@okhdfc", Categories.RENT)
        assertEquals(Categories.RENT, r.categorize(Direction.DEBIT, "Asha Verma", "asha.rent@okhdfc"))
        assertEquals(Categories.PEOPLE, r.categorize(Direction.DEBIT, "Asha Verma", "asha.verma@okicici"))
    }

    @Test
    fun learnedRuleOverridesSeed() {
        val r = rules.learn(Direction.DEBIT, "Swiggy", null, Categories.GROCERIES)
        assertEquals(Categories.GROCERIES, r.categorize(Direction.DEBIT, "SWIGGY", null))
        assertEquals(Categories.FOOD, r.categorize(Direction.DEBIT, "Swiggy Limited Bangalore", null)) // different name, seed still applies
    }

    @Test
    fun learningIsDirectionSpecific() {
        val r = rules.learn(Direction.DEBIT, "Asha Verma", "asha.verma@okicici", Categories.FOOD)
        assertNull(r.categorize(Direction.CREDIT, "Asha Verma", "asha.verma@okicici"))
    }

    @Test
    fun relearningMovesCategoryAndCountsHits() {
        val r1 = rules.learn(Direction.DEBIT, "Kirana", "kirana.store@paytm", Categories.FOOD, 1)
        val r2 = r1.learn(Direction.DEBIT, "Kirana", "kirana.store@paytm", Categories.FOOD, 2)
        assertEquals(2, r2.learned().first { it.kind == RuleKind.VPA }.hits)
        val r3 = r2.learn(Direction.DEBIT, "Kirana", "kirana.store@paytm", Categories.GROCERIES, 3)
        assertEquals(Categories.GROCERIES, r3.categorize(Direction.DEBIT, null, "kirana.store@paytm"))
        assertEquals(1, r3.learned().first { it.kind == RuleKind.VPA }.hits)
        assertEquals(2, r3.learned().size)
        assertEquals(1, r1.learned().first { it.kind == RuleKind.VPA }.hits) // immutable
    }

    @Test
    fun forgetRemovesRule() {
        val r = rules.learn(Direction.DEBIT, null, "kirana.store@paytm", Categories.FOOD)
        val id = r.learned().single().id
        assertNull(r.forget(id).categorize(Direction.DEBIT, null, "kirana.store@paytm"))
    }

    @Test
    fun learningWithNothingToKeyOnIsANoop() {
        val r = rules.learn(Direction.DEBIT, "  ", null, Categories.FOOD)
        assertEquals(rules.rules, r.rules)
    }

    @Test
    fun ledgerUsesRulesAndLearnsFromEdits() {
        var book = CategoryRules()
        val l = Ledger(testAccounts, categorizer = book)
        l.ingest(ev("a", cp = "SWIGGY", vpa = "swiggy@icici"))
        l.ingest(ev("b", at = T0 + DAY, cp = "Chai Wala", vpa = "chai.wala@okaxis"))
        assertEquals(Categories.FOOD, l.transactionForEvidence("a")!!.categoryId)
        assertNull(l.transactionForEvidence("b")!!.categoryId)

        val t = l.transactionForEvidence("b")!!
        l.edit(t.id, mapOf(TxnFields.CATEGORY to Categories.FOOD))
        book = book.learnFrom(t, Categories.FOOD, at = T0)
        l.ingest(ev("c", at = T0 + 2 * DAY, cp = "chai wala", vpa = "chai.wala@okaxis"))
        assertNull(l.transactionForEvidence("c")!!.categoryId) // ledger still holds the old book
        l.recategorize(book)
        assertEquals(Categories.FOOD, l.transactionForEvidence("c")!!.categoryId)
    }

    @Test
    fun seedRuleIdsAreUniqueAndSeedsHaveNoHits() {
        val ids = SeedRules.rules.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(SeedRules.rules.all { it.origin == RuleOrigin.SEED && it.hits == 0 })
        assertTrue(SeedRules.rules.all { Categories.byId(it.categoryId) != null })
    }

    @Test
    fun withLearnedRestoresFromStorage() {
        val r = rules.learn(Direction.DEBIT, "Kirana", "kirana.store@paytm", Categories.GROCERIES)
        val restored = CategoryRules.withLearned(r.learned())
        assertEquals(r.categorize(Direction.DEBIT, "Kirana", null), restored.categorize(Direction.DEBIT, "Kirana", null))
    }
}
