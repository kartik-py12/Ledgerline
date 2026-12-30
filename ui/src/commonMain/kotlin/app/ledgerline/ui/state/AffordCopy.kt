package app.ledgerline.ui.state

import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Lane
import app.ledgerline.core.time.daysTo
import app.ledgerline.core.time.plusDays
import app.ledgerline.ui.Fmt
import kotlinx.datetime.LocalDate

/**
 * The words for a planner answer, shared by Goals (wishlist and "Can I afford this?") and Ask, so every
 * screen quotes the same figures. Room is always stated against Today's hero number, never the
 * planner's own per-day figure (which is worked out after today's spending and after Buy-now items).
 */
object AffordCopy {
    fun verdict(l: Lane): String = when (l) { Lane.BUY_NOW -> "BUY NOW"; Lane.PLAN -> "PLAN FOR IT"; Lane.SOMEDAY -> "SOMEDAY" }

    /** "₹260 a day → yours by 18 May". */
    fun planLine(a: AffordAnswer): String? =
        if (a.lane == Lane.PLAN && a.dailySetAsidePaise != null && a.readyBy != null) "${Fmt.whole(a.dailySetAsidePaise!!)} a day → yours by ${Fmt.shortDate(a.readyBy!!)}" else null

    /** What setting aside does to the day's room, against Today's number. */
    fun roomLine(daily: Long, todaySafePaise: Long): String {
        val after = (todaySafePaise - daily).coerceAtLeast(0)
        return "From tomorrow about ${Fmt.whole(after)} a day to spend, instead of ${Fmt.money(todaySafePaise)}."
    }

    /**
     * The reason under an item. [standalone] is the planner's answer for this item alone at the full
     * saving pace; [ahead] the plan that comes first on the wishlist (Someday items wait for it).
     */
    fun reason(a: AffordAnswer, todaySafePaise: Long, today: LocalDate, standalone: AffordAnswer? = null, ahead: AffordAnswer? = null, aheadName: String? = null): String = when (a.lane) {
        Lane.BUY_NOW -> a.reason
        Lane.PLAN -> "Set aside ${Fmt.whole(a.dailySetAsidePaise ?: 0)} a day and it's yours by ${a.readyBy?.let(Fmt::shortDate)}. " +
            roomLine(a.dailySetAsidePaise ?: 0, todaySafePaise)
        Lane.SOMEDAY -> someday(standalone, today, ahead, aheadName)
    }

    /** Never a raw "20 months": say what unlocks it and when (design.md 7, review finding 25). */
    private fun someday(standalone: AffordAnswer?, today: LocalDate, ahead: AffordAnswer?, aheadName: String?): String {
        val aheadDate = ahead?.readyBy
        if (standalone != null && standalone.lane == Lane.PLAN && standalone.readyBy != null) {
            val days = today.daysTo(standalone.readyBy!!)
            val daily = Fmt.whole(standalone.dailySetAsidePaise ?: 0)
            return if (aheadDate != null && aheadName != null) {
                val by = aheadDate.plusDays(days)
                "After the ${aheadName.lowercase()} (${Fmt.shortDate(aheadDate)}) this moves up. Then about $daily a day goes here: yours by ${Fmt.shortDate(by)}${if (by.year != today.year) " ${by.year}" else ""}."
            } else "About $daily a day gets it by ${Fmt.shortDate(standalone.readyBy!!)}."
        }
        if (standalone != null && standalone.lane == Lane.BUY_NOW) return "Fits once the plans ahead of it are done."
        return if (aheadName != null) "Waits for the ${aheadName.lowercase()}. More than six months away even at your full saving pace."
        else "More than six months away at today's saving pace. A bigger set-aside or a trimmed category brings it closer."
    }
}
