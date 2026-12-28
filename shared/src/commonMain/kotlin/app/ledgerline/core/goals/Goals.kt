package app.ledgerline.core.goals

import app.ledgerline.core.time.daysTo
import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** Something the owner is saving toward. [savedPaise] is the current total set aside. */
@Serializable
data class Goal(
    val id: String,
    val name: String,
    val targetPaise: Long,
    val savedPaise: Long = 0,
    val targetDate: LocalDate? = null,
    /** 1 = most important. */
    val priority: Int = 3,
    /** Why it matters, in the owner's words ("so I can stop borrowing a laptop"). */
    val reason: String? = null,
    val emoji: String? = null,
    val createdAt: Long = 0,
    val archived: Boolean = false,
) {
    val remainingPaise: Long get() = maxOf(0L, targetPaise - savedPaise)
    val isFunded: Boolean get() = savedPaise >= targetPaise

    /** Progress in whole percent, 0..100. */
    val percent: Int get() = if (targetPaise <= 0) 100 else ((savedPaise.coerceAtLeast(0) * 100) / targetPaise).toInt().coerceAtMost(100)
}

/** A thing the owner would like to buy. [wantLevel] 1 (meh) .. 5 (really want). */
@Serializable
data class Wish(
    val id: String,
    val name: String,
    val pricePaise: Long,
    val link: String? = null,
    val wantLevel: Int = 3,
    val goalId: String? = null,
    val addedAt: Long = 0,
    /** Set when bought; bought wishes drop out of planning. */
    val boughtTxnId: String? = null,
) {
    init { require(wantLevel in 1..5) { "wantLevel must be 1..5" } }
}

/** Money put into (positive) or taken out of (negative) a goal. */
@Serializable
data class GoalContribution(
    val id: String,
    val goalId: String,
    val amountPaise: Long,
    val at: Long,
    val txnId: String? = null,
    val note: String? = null,
)

object Goals {
    /** Applies a contribution to its goal; returns the goal unchanged if it is for another goal. */
    fun apply(goal: Goal, c: GoalContribution): Goal =
        if (c.goalId != goal.id) goal else goal.copy(savedPaise = goal.savedPaise + c.amountPaise)

    /** The goal's saved amount as it was just before [atMillis], undoing later contributions. */
    fun savedAsOf(goal: Goal, contributions: List<GoalContribution>, atMillis: Long): Long =
        goal.savedPaise - contributions.filter { it.goalId == goal.id && it.at >= atMillis }.sumOf { it.amountPaise }

    /**
     * Daily amount needed to reach a dated goal on time, from [saved] on [today]. Undated or funded
     * goals need 0. A target date today or past asks for the whole remainder today.
     */
    fun dailyNeed(goal: Goal, saved: Long, today: LocalDate): Long {
        val date = goal.targetDate ?: return 0
        if (goal.archived) return 0
        val remaining = goal.targetPaise - saved
        if (remaining <= 0) return 0
        val days = maxOf(1, today.daysTo(date))
        return ceilDiv(remaining, days.toLong())
    }

    fun ceilDiv(a: Long, b: Long): Long {
        require(b > 0)
        return if (a <= 0) -((-a) / b) else (a + b - 1) / b
    }
}
