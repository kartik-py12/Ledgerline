package app.ledgerline.core.goals

import app.ledgerline.core.MoneyFormat
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.SavingsPace
import app.ledgerline.core.money.TodayView
import app.ledgerline.core.time.daysTo
import app.ledgerline.core.time.plusDays
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

@Serializable
enum class Lane {
    /** Fits this period's free cash and keeps the buffer, bills and goal set-asides intact. */
    BUY_NOW,

    /** Reachable within six months with a daily set-aside: see the amount and date. */
    PLAN,

    /** More than six months away at the current savings pace (or nothing is left over yet). */
    SOMEDAY,
}

/** The answer to "can I afford this?" */
@Serializable
data class AffordAnswer(
    val itemName: String,
    val pricePaise: Long,
    val lane: Lane,
    /** One or two short, specific sentences. */
    val reason: String,
    /** PLAN: set aside this much a day. */
    val dailySetAsidePaise: Long? = null,
    /** PLAN: affordable on this date. */
    val readyBy: LocalDate? = null,
    val safeToSpendBeforePaise: Long,
    /** Safe-to-spend today after buying (BUY_NOW) or after committing the set-aside (PLAN). */
    val safeToSpendAfterPaise: Long,
    val shortfallPaise: Long,
)

@Serializable
data class WishPlan(val wish: Wish, val answer: AffordAnswer)

/**
 * Deterministic affordability planner on top of [TodayView] (free cash, days left) and the
 * [SavingsPace]. No randomness, no clock reads: give it the same inputs, get the same plan.
 */
object Planner {
    const val SOMEDAY_DAYS: Int = 180

    /**
     * @param alreadySavedPaise money already set aside for this item (e.g. its linked goal's savings),
     *   which is earmarked and so not part of free cash.
     * @param targetDate a date the owner wants it by; PLAN uses it when the pace allows.
     */
    fun canIAfford(
        itemName: String,
        pricePaise: Long,
        today: TodayView,
        pace: SavingsPace,
        alreadySavedPaise: Long = 0,
        targetDate: LocalDate? = null,
        freeCashOverridePaise: Long? = null,
        paceOverridePaise: Long? = null,
    ): AffordAnswer {
        require(pricePaise >= 0) { "price must not be negative" }
        val days = today.daysLeft.coerceAtLeast(1)
        val free = freeCashOverridePaise ?: today.freeCashNowPaise
        val perDay = paceOverridePaise ?: pace.perDayPaise
        val safeBefore = safe(free, days)
        val available = maxOf(0L, free) + maxOf(0L, alreadySavedPaise)
        val price = MoneyFormat.wholeRupees(pricePaise)
        val until = today.nextIncome?.let { "until ${MoneyModel.shortDate(it.date)}" } ?: "for the rest of the month"

        if (pricePaise <= available) {
            val fromFree = maxOf(0L, pricePaise - maxOf(0L, alreadySavedPaise))
            val after = safe(free - fromFree, days)
            val reason = if (fromFree == 0L) {
                "Your savings for it already cover $price. Today's spending room stays ${MoneyFormat.wholeRupees(safeBefore)}."
            } else {
                "Fits. After $price you'd still have ${MoneyFormat.wholeRupees(after)} a day $until, with bills and your ${MoneyFormat.wholeRupees(today.bufferPaise)} buffer covered."
            }
            return AffordAnswer(itemName, pricePaise, Lane.BUY_NOW, reason, null, null, safeBefore, after, 0)
        }

        val shortfall = pricePaise - available
        if (targetDate != null && today.date.daysTo(targetDate) >= 1) {
            val d = today.date.daysTo(targetDate)
            val daily = Goals.ceilDiv(shortfall, d.toLong())
            if (daily <= perDay) return plan(itemName, pricePaise, shortfall, daily, targetDate, free, days, safeBefore)
        }
        if (perDay <= 0) {
            return AffordAnswer(itemName, pricePaise, Lane.SOMEDAY,
                "You're ${MoneyFormat.wholeRupees(shortfall)} short and nothing has been left over lately. Park it for now.",
                null, null, safeBefore, safeBefore, shortfall)
        }
        val daysNeeded = Goals.ceilDiv(shortfall, perDay)
        if (daysNeeded > SOMEDAY_DAYS) {
            val months = Goals.ceilDiv(daysNeeded, 30)
            return AffordAnswer(itemName, pricePaise, Lane.SOMEDAY,
                "At ${MoneyFormat.wholeRupees(perDay)} a day left over, $price is about $months months away.",
                null, null, safeBefore, safeBefore, shortfall)
        }
        val daily = Goals.ceilDiv(shortfall, daysNeeded)
        return plan(itemName, pricePaise, shortfall, daily, today.date.plusDays(daysNeeded.toInt()), free, days, safeBefore)
    }

    private fun plan(name: String, price: Long, shortfall: Long, daily: Long, date: LocalDate, free: Long, days: Int, safeBefore: Long): AffordAnswer {
        val after = safe(free - daily * days, days)
        val reason = "Set aside ${MoneyFormat.wholeRupees(daily)} a day and it's yours by ${MoneyModel.shortDate(date)}. " +
            "Today's spending room would be ${MoneyFormat.wholeRupees(after)}."
        return AffordAnswer(name, price, Lane.PLAN, reason, daily, date, safeBefore, after, shortfall)
    }

    private fun safe(free: Long, days: Int): Long = if (free <= 0) 0 else free / days

    /**
     * Plans the whole wishlist: most wanted first (then cheaper, then id). BUY_NOW items use up free
     * cash and PLAN items use up savings pace, so later items see what earlier ones left.
     */
    fun planWishlist(wishes: List<Wish>, goals: List<Goal>, today: TodayView, pace: SavingsPace): List<WishPlan> {
        var free = today.freeCashNowPaise
        var perDay = pace.perDayPaise
        val out = ArrayList<WishPlan>()
        val order = wishes.filter { it.boughtTxnId == null }
            .sortedWith(compareByDescending<Wish> { it.wantLevel }.thenBy { it.pricePaise }.thenBy { it.id })
        // Savings a goal still has to give: two wishes on one goal must not both spend the same money.
        val goalLeft = HashMap<String, Long>()
        for (w in order) {
            val goal = goals.firstOrNull { it.id == w.goalId && !it.archived }
            val saved = goal?.let { g -> goalLeft.getOrPut(g.id) { maxOf(0L, g.savedPaise) } } ?: 0L
            val a = canIAfford(w.name, w.pricePaise, today, pace, saved, goal?.targetDate, free, perDay)
            val fromSavings = minOf(saved, w.pricePaise)
            when (a.lane) {
                Lane.BUY_NOW -> free -= maxOf(0L, w.pricePaise - saved)
                Lane.PLAN -> perDay -= a.dailySetAsidePaise ?: 0
                Lane.SOMEDAY -> {}
            }
            // Whatever lane it lands in, the wish claims the savings it counted on.
            if (goal != null) goalLeft[goal.id] = saved - fromSavings
            out.add(WishPlan(w, a))
        }
        return out
    }
}
