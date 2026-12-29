package app.ledgerline.sync

import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.goals.Wish
import app.ledgerline.core.goals.WishPlan
import kotlinx.datetime.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * ui-review.md finding 5: the watch wishlist leads with what can be bought now, as the phone's lanes
 * do. The phone sends at most [WatchPaths.GOALS_MAX_WISHES] wishes, so the lane order is applied
 * before the cut, or a Buy-now wish that is not among the five most wanted never reaches the watch.
 */
class WatchGoalsOrderTest {
    private fun plan(id: String, lane: Lane, want: Int) = WishPlan(
        Wish(id, id, 1_000_00, wantLevel = want),
        AffordAnswer(id, 1_000_00, lane, "r", safeToSpendBeforePaise = 0, safeToSpendAfterPaise = 0, shortfallPaise = 0),
    )

    @Test
    fun buyNowWishesSurviveTheCutAndComeFirst() {
        // The planner's order: most wanted first.
        val plans = listOf(
            plan("p1", Lane.PLAN, 5), plan("s1", Lane.SOMEDAY, 5), plan("p2", Lane.PLAN, 4),
            plan("s2", Lane.SOMEDAY, 4), plan("p3", Lane.PLAN, 3), plan("b1", Lane.BUY_NOW, 2),
        )
        val dto = WatchMapper.goals(emptyList(), plans, LocalDate(2026, 12, 20), 0L, maxWishes = 5)
        assertEquals(listOf("b1", "p1", "p2", "p3", "s1"), dto.wishes.map { it.id })
    }
}
