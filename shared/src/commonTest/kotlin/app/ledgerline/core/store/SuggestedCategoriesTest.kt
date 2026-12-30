package app.ledgerline.core.store

import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.TxnFields
import app.ledgerline.core.category.Categories
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The assistant's categories fill blanks only: the owner and the rules come first. Made-up payments. */
class SuggestedCategoriesTest {
    private val at = 1_798_436_700_000L
    private fun pay(id: String, to: String, paise: Long, n: Int) =
        Evidence(id, Source.NOTIFICATION, "n:$id", Direction.DEBIT, paise, "INR", null, to, null, "41234567890$n", at + n * 3_600_000L, at + n * 3_600_000L, parserVersion = "t1")

    @Test fun fillsBlanksSurvivesReopeningAndYieldsToTheOwner() {
        val store = InMemoryLedgerStore()
        val b = LedgerBook(store)
        b.ingest(pay("e1", "Zyx Corner", 40_00, 1))
        b.ingest(pay("e2", "Swiggy", 300_00, 2))
        val blank = b.ledger.transactionForEvidence("e1")!!.id
        val ruled = b.ledger.transactionForEvidence("e2")!!.id
        assertNull(b.ledger.transaction(blank)!!.categoryId)

        val changed = b.suggestCategories(mapOf(blank to Categories.GROCERIES, ruled to Categories.TRAVEL, "gone" to Categories.FOOD))
        assertEquals(1, changed)
        assertEquals(Categories.GROCERIES, b.ledger.transaction(blank)!!.categoryId)
        assertEquals(Categories.FOOD, b.ledger.transaction(ruled)!!.categoryId, "a rule beats a suggestion")
        assertEquals(0, b.suggestCategories(mapOf(blank to "cat_nope")), "only the owner's categories")
        assertEquals(emptySet(), b.ledger.transaction(blank)!!.userEditedFields)

        assertEquals(Categories.GROCERIES, LedgerBook(store).ledger.transaction(blank)!!.categoryId, "kept after a restart")
        b.edit(blank, mapOf(TxnFields.CATEGORY to Categories.HEALTH), at)
        b.suggestCategories(mapOf(blank to Categories.TRAVEL))
        assertEquals(Categories.HEALTH, b.ledger.transaction(blank)!!.categoryId, "the owner's choice stays")
    }
}
