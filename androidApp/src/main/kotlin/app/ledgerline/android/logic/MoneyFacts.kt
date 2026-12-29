package app.ledgerline.android.logic

import app.ledgerline.core.Account
import app.ledgerline.core.AccountKind
import app.ledgerline.core.money.Schedule
import kotlinx.datetime.LocalDate
import kotlinx.datetime.isoDayNumber

/**
 * The money facts the owner types in (first run and the management forms), with the exact
 * signatures the shared UI's LedgerRepository declares for them. [AppLedgerRepository] implements
 * this alongside LedgerRepository: today's :ui on this branch doesn't declare them yet, and once it
 * does these same overrides satisfy both.
 *
 * Amounts are paise; dates are ISO yyyy-mm-dd in the owner's zone; schedule is "monthly" | "weekly"
 * | "biweekly" | "once", anchored on the given date; account kind is "bank" | "wallet" | "cash" | "card".
 */
interface MoneyFacts {
    fun addAccount(name: String, kind: String, openingPaise: Long, last4: String?)
    fun updateAccount(id: String, name: String, kind: String, openingPaise: Long, last4: String?)
    fun deleteAccount(id: String)
    fun setIncome(amountPaise: Long, schedule: String, nextDateIso: String)
    fun addBill(name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?)
    fun updateBill(id: String, name: String, amountPaise: Long, schedule: String, nextDateIso: String, accountId: String?)
    fun removeBill(id: String)
    fun addGoal(name: String, targetPaise: Long, dateIso: String?, reason: String?)
    fun updateGoal(id: String, name: String, targetPaise: Long, dateIso: String?, reason: String?)
    fun addWish(name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?)
    fun updateWish(id: String, name: String, pricePaise: Long, wantLevel: Int, goalId: String?, link: String?)
    fun markWishBought(id: String)
    fun unseparate(evidenceId: String)
    fun removeQuickAdd(txnId: String)
}

/**
 * Form values to core types. Each adapter below stands in for something the core API doesn't have
 * yet; they are named so they are easy to find when it does.
 */
object MoneyFactsAdapters {
    fun kind(kind: String): AccountKind =
        AccountKind.entries.firstOrNull { it.name.equals(kind.trim(), ignoreCase = true) } ?: throw IllegalArgumentException("unknown account kind $kind")

    fun date(iso: String): LocalDate = try { LocalDate.parse(iso.trim()) } catch (e: Exception) { throw IllegalArgumentException("not a date: $iso") }

    /**
     * ADAPTER (core has no fortnightly Schedule): a bill every two weeks is kept as weekly on the
     * same weekday, which counts it twice as often (safe-to-spend errs low, never high). Same as the
     * UI's FakeRepository.
     */
    fun schedule(schedule: String, next: LocalDate): Schedule = when (schedule.trim().lowercase()) {
        "monthly" -> Schedule.Monthly(next.day)
        "weekly", "biweekly" -> Schedule.Weekly(next.dayOfWeek.isoDayNumber)
        "once" -> Schedule.Once(next)
        else -> throw IllegalArgumentException("unknown schedule $schedule")
    }

    /**
     * ADAPTER (core has no fortnightly Schedule): a biweekly income is a run of one-off dates, 14
     * days apart for a year from [next], which the money model reads the same way. Same as the UI's
     * FakeRepository; the owner sets it again after a year (or core gains a fortnightly schedule).
     */
    const val BIWEEKLY_RUNS = 26

    fun biweeklyDates(next: LocalDate): List<LocalDate> = (0 until BIWEEKLY_RUNS).map { LocalDate.fromEpochDays(next.toEpochDays() + 14 * it) }

    /** The account a form describes; cards hold debt, so they are never spendable. */
    fun account(id: String, name: String, kind: AccountKind, openingPaise: Long, last4: String?, openingAt: Long, aliases: List<String>): Account {
        val n = name.trim()
        require(n.isNotEmpty()) { "an account needs a name" }
        val l4 = last4?.trim()?.takeIf { it.isNotEmpty() }
        require(l4 == null || (l4.length == 4 && l4.all { it.isDigit() })) { "last 4 must be 4 digits" }
        return Account(id, n, kind, l4, (aliases + n.lowercase()).distinct(), openingPaise, openingAt, spendable = kind != AccountKind.CARD)
    }

    /**
     * ADAPTER (Wish has no "bought by hand" field, and nothing links a wish to a payment yet): a wish
     * marked bought gets this marker in boughtTxnId, which takes it out of planning.
     */
    fun boughtMarker(now: Long) = "bought_by_hand_$now"

    fun slug(name: String) = name.lowercase().filter { it.isLetterOrDigit() }.take(16).ifEmpty { "item" }
}
