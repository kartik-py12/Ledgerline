package app.ledgerline.core.money

import app.ledgerline.core.Names
import app.ledgerline.core.Transaction
import app.ledgerline.core.Direction
import app.ledgerline.core.time.daysTo
import app.ledgerline.core.time.firstOfMonth
import app.ledgerline.core.time.plusDays
import app.ledgerline.core.time.plusMonths
import app.ledgerline.core.time.withDayClamped
import app.ledgerline.core.category.Categories
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber
import kotlinx.datetime.number
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** When something recurs. Day numbers past a month's end clamp to its last day (31 -> 28 Feb). */
@Serializable
sealed interface Schedule {
    @Serializable @SerialName("monthly")
    data class Monthly(val dayOfMonth: Int) : Schedule {
        init { require(dayOfMonth in 1..31) }
    }

    /** [isoDayOfWeek]: 1 = Monday .. 7 = Sunday. */
    @Serializable @SerialName("weekly")
    data class Weekly(val isoDayOfWeek: Int) : Schedule {
        init { require(isoDayOfWeek in 1..7) }
    }

    @Serializable @SerialName("yearly")
    data class Yearly(val month: Int, val dayOfMonth: Int) : Schedule {
        init { require(month in 1..12 && dayOfMonth in 1..31) }
    }

    /** Every 14 days on [anchor]'s rhythm, before and after it (a fortnightly stipend or wage). */
    @Serializable @SerialName("fortnightly")
    data class Fortnightly(val anchor: LocalDate) : Schedule

    @Serializable @SerialName("once")
    data class Once(val date: LocalDate) : Schedule

    /** First occurrence on or after [from]. Null when none (a past one-off). */
    fun next(from: LocalDate): LocalDate? = when (this) {
        is Monthly -> {
            val here = from.withDayClamped(dayOfMonth)
            if (here >= from) here else from.firstOfMonth().plusMonths(1).withDayClamped(dayOfMonth)
        }
        is Weekly -> from.plusDays(((isoDayOfWeek - from.dayOfWeek.isoDayNumber) + 7) % 7)
        is Yearly -> {
            fun inYear(y: Int) = LocalDate(y, month, 1).withDayClamped(dayOfMonth)
            val here = inYear(from.year)
            if (here >= from) here else inYear(from.year + 1)
        }
        is Fortnightly -> {
            val off = ((anchor.daysTo(from) % 14) + 14) % 14
            if (off == 0) from else from.plusDays(14 - off)
        }
        is Once -> if (date >= from) date else null
    }

    /** Every occurrence in [from, untilExclusive). */
    fun occurrences(from: LocalDate, untilExclusive: LocalDate): List<LocalDate> {
        val out = ArrayList<LocalDate>()
        var d = next(from)
        while (d != null && d < untilExclusive) {
            out.add(d)
            d = next(d.plusDays(1))
        }
        return out
    }

    /** Average occurrences per 30 days, for monthly figures. */
    val per30Days: Double get() = when (this) {
        is Monthly -> 1.0
        is Weekly -> 30.0 / 7.0
        is Fortnightly -> 30.0 / 14.0
        is Yearly -> 30.0 / 365.0
        is Once -> 0.0
    }
}

/** A bill, EMI or autopay mandate the owner expects to pay. */
@Serializable
data class Bill(
    val id: String,
    val name: String,
    val amountPaise: Long,
    val schedule: Schedule,
    val accountId: String? = null,
    val categoryId: String? = Categories.BILLS,
    val payeeName: String? = null,
    val payeeVpa: String? = null,
    val autopay: Boolean = false,
    val active: Boolean = true,
    /** Variable bills (electricity) match payments within this fraction of [amountPaise]. */
    val amountTolerance: Double = 0.1,
) {
    /** Whether [t] looks like a payment of this bill (amount within tolerance and payee agrees). */
    fun isPaidBy(t: Transaction): Boolean {
        if (t.direction != Direction.DEBIT || !t.countsInTotals) return false
        val slack = maxOf(100L, (amountPaise * amountTolerance).toLong())
        if (t.amountPaise < amountPaise - slack || t.amountPaise > amountPaise + slack) return false
        val bv = Names.normaliseVpa(payeeVpa)
        val tv = Names.normaliseVpa(t.vpa)
        if (bv != null && tv != null) return bv == tv
        val bn = Names.normalise(payeeName ?: name)
        val tn = Names.normalise(t.counterparty).ifEmpty { Names.vpaName(tv) }
        return bn.isNotEmpty() && tn.isNotEmpty() && Names.similarity(bn, tn) >= 0.6
    }
}

/** Expected income such as a stipend or salary. */
@Serializable
data class Income(
    val id: String,
    val name: String,
    val amountPaise: Long,
    val schedule: Schedule,
    val accountId: String? = null,
    val payerName: String? = null,
    val active: Boolean = true,
)

/** One upcoming bill occurrence. */
@Serializable
data class BillDue(val billId: String, val name: String, val amountPaise: Long, val dueDate: LocalDate, val autopay: Boolean)

/** The next expected income. */
@Serializable
data class IncomeDue(val incomeId: String, val name: String, val amountPaise: Long, val date: LocalDate)

internal fun LocalDate.daysUntilAtLeastOne(other: LocalDate): Int = maxOf(1, this.daysTo(other))

internal fun LocalDate.monthNumber(): Int = month.number
