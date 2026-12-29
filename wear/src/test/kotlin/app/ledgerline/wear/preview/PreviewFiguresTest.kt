package app.ledgerline.wear.preview

import app.ledgerline.core.Direction
import app.ledgerline.core.Evidence
import app.ledgerline.core.Source
import app.ledgerline.core.sample.SampleData
import app.ledgerline.core.time.plusDays
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * ui-review.md finding 2 (watch side): the watch previews show the same facts as the phone renders,
 * because both are computed from the same SampleData month at the same moment, never typed in.
 */
class PreviewFiguresTest {
    private val d = PreviewData

    @Test
    fun overBudgetFigureIsThePhonesTodayOverFigure() {
        // The phone's "today-over" render: a ₹350 Swiggy payment one minute after NOW (PreviewCatalog).
        val book = SampleData.month().book()
        val at = SampleData.NOW + 60_000L
        book.ingest(Evidence("preview-Swiggy-$at", Source.ACCESSIBILITY, "a11y:slice:preview:$at", Direction.DEBIT, 350_00, "INR", null, "SWIGGY", "swiggy.sample@ybl", null, at, at, app = "slice", parserVersion = "preview"))
        val phone = book.today(at)
        assertTrue(phone.leftTodayPaise < 0, "the phone fixture is over budget")
        assertEquals(phone.leftTodayPaise, d.overToday.left)
        assertEquals(phone.safeToSpendTodayPaise, d.overToday.safeToSpend)
    }

    @Test
    fun yesterdaysDigestSaysWhatTheLedgerSays() {
        val spent = d.yesterday.spentTodayPaise
        val digest = d.yesterdayDigest
        assertEquals("Yesterday", digest.title)
        if (spent == 0L) {
            assertTrue(digest.body.startsWith("No spend"), digest.body)
            assertFalse(digest.body.contains("spent,"), digest.body)
        } else {
            assertTrue(digest.body.contains(d.fmt.amount(spent)), digest.body)
        }
    }

    @Test
    fun usageLimitResumesWhenThePhonesAskSheetSays() {
        // ui/.../PreviewCatalog.hub(): resumeAt = tomorrow 4:30 PM.
        assertEquals(SampleData.days.at(SampleData.TODAY.plusDays(1), 16, 30), d.hubResumeAt)
    }
}
