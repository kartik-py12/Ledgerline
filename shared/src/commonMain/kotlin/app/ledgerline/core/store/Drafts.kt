package app.ledgerline.core.store

import app.ledgerline.core.AccountKind
import kotlinx.datetime.LocalDate

/** The outcome of a validated write on [LedgerBook]: the saved value, or what the owner must fix. */
sealed interface SaveResult<out T> {
    data class Ok<T>(val value: T) : SaveResult<T>

    /** Nothing was written. Each problem names the field (as in the draft) and says what is wrong. */
    data class Invalid(val problems: List<Problem>) : SaveResult<Nothing> {
        init { require(problems.isNotEmpty()) }
        val message: String get() = problems.joinToString(" ") { it.message }
    }

    /** The saved value, or null when invalid. */
    fun valueOrNull(): T? = (this as? Ok<T>)?.value

    /** The saved value; throws [IllegalArgumentException] with the problems when invalid. */
    fun getOrThrow(): T = when (this) {
        is Ok -> value
        is Invalid -> throw IllegalArgumentException(message)
    }
}

data class Problem(val field: String, val message: String)

/** How often an income or a bill comes. The day comes from the next date. */
enum class Cadence { MONTHLY, FORTNIGHTLY, WEEKLY, YEARLY, ONCE }

/**
 * An account as the owner describes it.
 * @param balancePaise what is in it right now; for a [AccountKind.CARD], what the owner owes on it now
 *   (a positive number; stored as a negative balance).
 * @param last4 the last four digits the bank's messages show ("XX1234"), if any.
 * @param aliases other words messages use for it ("slice", "yono").
 * @param spendable null: cards are not spendable, everything else is.
 */
data class AccountDraft(
    val name: String,
    val kind: AccountKind,
    val balancePaise: Long,
    val last4: String? = null,
    val aliases: List<String> = emptyList(),
    val spendable: Boolean? = null,
    /** The owner states the balance as of now, so it counts even when it equals the one worked out here. */
    val balanceStated: Boolean = false,
)

/** Expected income. [nextDate] is when it next lands; the cadence's day is taken from it. */
data class IncomeDraft(
    val amountPaise: Long,
    val cadence: Cadence,
    val nextDate: LocalDate,
    val name: String = "Income",
    val accountId: String? = null,
    val payerName: String? = null,
)

/** A bill, EMI or autopay. [nextDueDate] is the next due date; the cadence's day is taken from it. */
data class BillDraft(
    val name: String,
    val amountPaise: Long,
    val cadence: Cadence,
    val nextDueDate: LocalDate,
    val autopay: Boolean = false,
    val payeeName: String? = null,
    val payeeVpa: String? = null,
    val accountId: String? = null,
    val categoryId: String? = null,
    /** Variable bills (electricity): payments within this fraction of the amount count. */
    val amountTolerance: Double = 0.1,
)

data class GoalDraft(
    val name: String,
    val targetPaise: Long,
    val targetDate: LocalDate? = null,
    /** 1 = most important .. 5. */
    val priority: Int = 3,
    val reason: String? = null,
    val emoji: String? = null,
)

data class WishDraft(
    val name: String,
    val pricePaise: Long,
    /** 1 (meh) .. 5 (really want). */
    val wantLevel: Int = 3,
    val link: String? = null,
    val goalId: String? = null,
)
