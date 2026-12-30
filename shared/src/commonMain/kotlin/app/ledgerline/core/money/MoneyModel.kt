package app.ledgerline.core.money

import app.ledgerline.core.Account
import app.ledgerline.core.Category
import app.ledgerline.core.CategoryKind
import app.ledgerline.core.Direction
import app.ledgerline.core.MoneyFormat
import app.ledgerline.core.Transaction
import app.ledgerline.core.category.Categories
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.GoalContribution
import app.ledgerline.core.goals.Goals
import app.ledgerline.core.time.Days
import app.ledgerline.core.time.daysTo
import app.ledgerline.core.time.firstOfMonth
import app.ledgerline.core.time.lengthOfMonth
import app.ledgerline.core.time.plusDays
import app.ledgerline.core.time.plusMonths
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.serialization.Serializable

@Serializable
data class MoneySettings(
    /** Never planned away: safe-to-spend keeps this much in the spendable accounts. */
    val safetyBufferPaise: Long = 2_000_00,
    val zone: String = Days.DEFAULT_ZONE,
    /** Transactions with no account count against this one (null: they move no balance). */
    val defaultAccountId: String? = null,
    /**
     * True when goal savings sit inside the spendable accounts as envelopes (so they are subtracted
     * from free cash); false when contributions are real transfers out to a non-spendable account.
     */
    val goalsEarmarkedInSpendable: Boolean = true,
    /** Days of history used for the savings pace. */
    val paceLookbackDays: Int = 30,
    /** Bills due up to this many days ago that show no payment yet still count as due. */
    val overdueGraceDays: Int = 3,
)

/** Everything the money model reads. All lists may be in any order. */
data class MoneyInputs(
    val accounts: List<Account>,
    val transactions: List<Transaction>,
    val bills: List<Bill> = emptyList(),
    val incomes: List<Income> = emptyList(),
    val goals: List<Goal> = emptyList(),
    val contributions: List<GoalContribution> = emptyList(),
    val categories: List<Category> = Categories.defaults,
    val settings: MoneySettings = MoneySettings(),
)

@Serializable
enum class WinKind { NO_SPEND_DAY, CATEGORY_UNDER_BUDGET, GOAL_MILESTONE }

/** A small, specific, true piece of good news. */
@Serializable
data class SmallWin(val kind: WinKind, val message: String, val date: LocalDate, val refId: String? = null)

@Serializable
data class GoalDaily(val goalId: String, val name: String, val dailyPaise: Long)

/** The "today" card: what the phone, watch tile and complication show. */
@Serializable
data class TodayView(
    val date: LocalDate,
    /** How much can be spent today and still cover bills, the buffer and goal set-asides until next income. */
    val safeToSpendTodayPaise: Long,
    val spentTodayPaise: Long,
    /** safeToSpend - spent; negative when over. */
    val leftTodayPaise: Long,
    /** Today's goal set-aside target (sum of dated goals' daily need). */
    val saveTodayPaise: Long,
    val savedTodayPaise: Long,
    val saveBreakdown: List<GoalDaily>,
    val spendableBalancePaise: Long,
    val balanceAtDayStartPaise: Long,
    val earmarkedPaise: Long,
    val bufferPaise: Long,
    val nextIncome: IncomeDue?,
    /** Days the allowance must last, today included (until next income, else month end). */
    val daysLeft: Int,
    /** Bills still unpaid right now that fall before next income (for display). */
    val billsBeforeIncome: List<BillDue>,
    /** Bills reserved in today's allowance (unpaid at the start of today). */
    val billsBeforeIncomePaise: Long,
    /** Money free after bills, buffer, earmarks and goal set-asides until next income (may be negative). */
    val freeCashPaise: Long,
    val streakDays: Int,
    val wins: List<SmallWin>,
) {
    val overspent: Boolean get() = leftTodayPaise < 0

    /** Free cash after what was spent so far today; what a purchase right now competes with. */
    val freeCashNowPaise: Long get() = freeCashPaise - spentTodayPaise
    val saveMet: Boolean get() = saveTodayPaise > 0 && savedTodayPaise >= saveTodayPaise
}

/** Savings pace: what has been left over per day on average lately. */
@Serializable
data class SavingsPace(val perDayPaise: Long, val basisDays: Int)

/**
 * The money model. Every figure for "today" is computed from the state at the start of the local
 * day, so paying a bill or spending during the day never moves today's allowance; it only moves
 * spent and left.
 */
class MoneyModel(zone: TimeZone = TimeZone.of(Days.DEFAULT_ZONE)) {
    val days = Days(zone)

    // ---- balances ----------------------------------------------------------------------------

    /** Balance per account just before [atMillis] (opening balance plus later counted movements). */
    fun balances(inputs: MoneyInputs, atMillis: Long): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        val live = inputs.accounts.filterNot { it.archived }
        for (a in live) out[a.id] = a.openingBalancePaise
        val byId = live.associateBy { it.id }
        for (t in inputs.transactions) {
            if (!t.countsInTotals || t.occurredAt >= atMillis) continue
            val acc = byId[t.accountId ?: inputs.settings.defaultAccountId] ?: continue
            if (t.occurredAt < acc.openingAt) continue
            out[acc.id] = out.getValue(acc.id) + signed(t)
        }
        return out
    }

    fun spendableBalance(inputs: MoneyInputs, atMillis: Long): Long {
        val b = balances(inputs, atMillis)
        return inputs.accounts.filter { !it.archived && it.spendable }.sumOf { b[it.id] ?: 0L }
    }

    // ---- schedule ----------------------------------------------------------------------------

    fun nextIncome(inputs: MoneyInputs, today: LocalDate): IncomeDue? =
        inputs.incomes.filter { it.active }
            .mapNotNull { i -> i.schedule.next(today.plusDays(1))?.let { IncomeDue(i.id, i.name, i.amountPaise, it) } }
            .minWithOrNull(compareBy<IncomeDue>({ it.date }, { it.incomeId }))

    /**
     * Unpaid bill occurrences due in [from - grace, until). An occurrence is paid when a matching
     * transaction happened before [paidBeforeMillis] within 7 days before to 3 days after its due date.
     */
    fun billsDue(inputs: MoneyInputs, from: LocalDate, until: LocalDate, paidBeforeMillis: Long): List<BillDue> {
        val out = ArrayList<BillDue>()
        val start = from.plusDays(-inputs.settings.overdueGraceDays)
        val used = HashSet<String>()
        for (b in inputs.bills.filter { it.active }.sortedBy { it.id }) {
            for (d in b.schedule.occurrences(start, until)) {
                val lo = days.startOf(d.plusDays(-7))
                val hi = minOf(days.endOf(d.plusDays(3)), paidBeforeMillis)
                val payment = inputs.transactions
                    .filter { it.id !in used && it.occurredAt in lo until hi && b.isPaidBy(it) }
                    .minByOrNull { kotlin.math.abs(it.occurredAt - days.startOf(d)) }
                if (payment != null) { used.add(payment.id); continue }
                out.add(BillDue(b.id, b.name, b.amountPaise, d, b.autopay))
            }
        }
        return out.sortedWith(compareBy<BillDue>({ it.dueDate }, { it.billId }))
    }

    /** Transaction ids that are payments of a scheduled bill (so they are not day-to-day spending). */
    fun billPaymentIds(inputs: MoneyInputs): Set<String> {
        val out = HashSet<String>()
        for (t in inputs.transactions) if (inputs.bills.any { it.active && it.isPaidBy(t) }) out.add(t.id)
        return out
    }

    // ---- spending ----------------------------------------------------------------------------

    /** Whether a transaction is day-to-day spending (not a transfer, saving, goal move or bill). */
    fun isDayToDaySpend(t: Transaction, inputs: MoneyInputs, billIds: Set<String>): Boolean {
        if (t.direction != Direction.DEBIT || !t.countsInTotals) return false
        if (t.goalId != null || t.id in billIds) return false
        val kind = inputs.categories.firstOrNull { it.id == t.categoryId }?.kind ?: CategoryKind.SPEND
        return kind == CategoryKind.SPEND
    }

    fun spentOn(inputs: MoneyInputs, date: LocalDate, billIds: Set<String> = billPaymentIds(inputs)): Long {
        val lo = days.startOf(date)
        val hi = days.endOf(date)
        return inputs.transactions.filter { it.occurredAt in lo until hi && isDayToDaySpend(it, inputs, billIds) }.sumOf { it.amountPaise }
    }

    /** Spend per category in [from, untilExclusive). */
    fun spendByCategory(inputs: MoneyInputs, from: LocalDate, untilExclusive: LocalDate): Map<String?, Long> {
        val billIds = billPaymentIds(inputs)
        val lo = days.startOf(from)
        val hi = days.startOf(untilExclusive)
        return inputs.transactions.filter { it.occurredAt in lo until hi && isDayToDaySpend(it, inputs, billIds) }
            .groupBy { it.categoryId }.mapValues { (_, v) -> v.sumOf { it.amountPaise } }
    }

    // ---- goals -------------------------------------------------------------------------------

    fun saveTarget(inputs: MoneyInputs, date: LocalDate): List<GoalDaily> {
        val dayStart = days.startOf(date)
        return inputs.goals.filterNot { it.archived }.sortedWith(compareBy<Goal>({ it.priority }, { it.id })).mapNotNull { g ->
            val need = Goals.dailyNeed(g, Goals.savedAsOf(g, inputs.contributions, dayStart), date)
            if (need > 0) GoalDaily(g.id, g.name, need) else null
        }
    }

    fun savedOn(inputs: MoneyInputs, date: LocalDate): Long {
        val lo = days.startOf(date)
        val hi = days.endOf(date)
        return inputs.contributions.filter { it.at in lo until hi }.sumOf { it.amountPaise }
    }

    /**
     * Days in a row the save target was met, ending today if today is already met, else yesterday.
     * A day with a target is met when contributions reach it; a day without one (no dated goals)
     * is met when anything was put aside.
     */
    fun streak(inputs: MoneyInputs, today: LocalDate, maxDays: Int = 400): Int {
        fun met(d: LocalDate): Boolean {
            val target = saveTarget(inputs, d).sumOf { it.dailyPaise }
            val saved = savedOn(inputs, d)
            return if (target > 0) saved >= target else saved > 0
        }
        var n = 0
        var d = if (met(today)) today else today.plusDays(-1)
        while (n < maxDays && met(d)) { n++; d = d.plusDays(-1) }
        return n
    }

    // ---- today -------------------------------------------------------------------------------

    fun today(inputs: MoneyInputs, now: Long): TodayView {
        val date = days.dateOf(now)
        val dayStart = days.startOf(date)
        val s = inputs.settings
        val income = nextIncome(inputs, date)
        val horizon = income?.date ?: date.firstOfMonth().plusMonths(1)
        val daysLeft = maxOf(1, date.daysTo(horizon))
        val bills = billsDue(inputs, date, horizon, dayStart)
        val billsPaise = bills.sumOf { it.amountPaise }
        val startBalance = spendableBalance(inputs, dayStart)
        val earmarked = if (s.goalsEarmarkedInSpendable) {
            inputs.goals.filterNot { it.archived }.sumOf { maxOf(0L, Goals.savedAsOf(it, inputs.contributions, dayStart)) }
        } else 0L
        val breakdown = saveTarget(inputs, date)
        val save = breakdown.sumOf { it.dailyPaise }
        val free = startBalance - earmarked - billsPaise - s.safetyBufferPaise - save * daysLeft
        val safe = if (free <= 0) 0 else free / daysLeft
        val billIds = billPaymentIds(inputs)
        val spent = spentOn(inputs, date, billIds)
        return TodayView(
            date = date,
            safeToSpendTodayPaise = safe,
            spentTodayPaise = spent,
            leftTodayPaise = safe - spent,
            saveTodayPaise = save,
            savedTodayPaise = savedOn(inputs, date),
            saveBreakdown = breakdown,
            spendableBalancePaise = spendableBalance(inputs, now + 1),
            balanceAtDayStartPaise = startBalance,
            earmarkedPaise = earmarked,
            bufferPaise = s.safetyBufferPaise,
            nextIncome = income,
            daysLeft = daysLeft,
            billsBeforeIncome = billsDue(inputs, date, horizon, now + 1),
            billsBeforeIncomePaise = billsPaise,
            freeCashPaise = free,
            streakDays = streak(inputs, date),
            wins = wins(inputs, now),
        )
    }

    /** Average left over per day across recent complete days (credits minus debits, transfers excluded). */
    fun savingsPace(inputs: MoneyInputs, now: Long): SavingsPace {
        val today = days.dateOf(now)
        val end = days.startOf(today)
        val counted = inputs.transactions.filter { it.countsInTotals && it.occurredAt < end }
        val first = counted.minOfOrNull { it.occurredAt } ?: return SavingsPace(0, 0)
        val basis = minOf(inputs.settings.paceLookbackDays, days.dateOf(first).daysTo(today)).coerceAtLeast(1)
        val start = days.startOf(today.plusDays(-basis))
        var net = 0L
        for (t in counted) {
            if (t.occurredAt < start) continue
            val kind = inputs.categories.firstOrNull { it.id == t.categoryId }?.kind
            if (kind == CategoryKind.TRANSFER) continue
            net += signed(t)
        }
        return SavingsPace(maxOf(0L, net / basis), basis)
    }

    // ---- wins --------------------------------------------------------------------------------

    fun wins(inputs: MoneyInputs, now: Long): List<SmallWin> {
        val today = days.dateOf(now)
        val out = ArrayList<SmallWin>()
        val billIds = billPaymentIds(inputs)
        val yesterday = today.plusDays(-1)
        val hasHistory = inputs.transactions.any { it.occurredAt < days.startOf(yesterday) }
        if (hasHistory && spentOn(inputs, yesterday, billIds) == 0L) {
            var count = 0
            var d = today.firstOfMonth()
            while (d < today) { if (spentOn(inputs, d, billIds) == 0L) count++; d = d.plusDays(1) }
            val tail = if (count > 1) " That's $count no-spend days this month." else ""
            out.add(SmallWin(WinKind.NO_SPEND_DAY, "No spending yesterday.$tail", yesterday))
        }
        out.addAll(budgetWins(inputs, today))
        out.addAll(milestoneWins(inputs, now, today))
        return out
    }

    private fun budgetWins(inputs: MoneyInputs, today: LocalDate): List<SmallWin> {
        val out = ArrayList<SmallWin>()
        val budgeted = inputs.categories.filter { (it.monthlyBudgetPaise ?: 0) > 0 }
        if (budgeted.isEmpty()) return out
        val monthStart = today.firstOfMonth()
        val lastStart = monthStart.plusMonths(-1)
        val hadLastMonth = inputs.transactions.any { it.occurredAt >= days.startOf(lastStart) && it.occurredAt < days.startOf(lastStart.plusDays(7)) }
        if (today.daysTo(monthStart) > -7 && hadLastMonth) {
            // First week of a month: report last month's categories that stayed under budget
            // (only when the ledger already covered that month's first week).
            val spend = spendByCategory(inputs, lastStart, monthStart)
            for (c in budgeted) {
                val budget = c.monthlyBudgetPaise!!
                val s = spend[c.id] ?: 0L
                if (s <= budget) out.add(SmallWin(WinKind.CATEGORY_UNDER_BUDGET,
                    "${c.name} stayed ${MoneyFormat.wholeRupees(budget - s)} under its ${MoneyFormat.wholeRupees(budget)} budget in ${monthName(lastStart)}.",
                    lastStart, c.id))
            }
        } else if (today.daysTo(monthStart) <= -14) {
            // Second half of a month: categories on pace (spent no more than the elapsed share of budget).
            val spend = spendByCategory(inputs, monthStart, today.plusDays(1))
            val elapsed = -today.daysTo(monthStart) + 1
            val len = today.lengthOfMonth()
            for (c in budgeted) {
                val budget = c.monthlyBudgetPaise!!
                val s = spend[c.id] ?: 0L
                if (s * len <= budget * elapsed) out.add(SmallWin(WinKind.CATEGORY_UNDER_BUDGET,
                    "${c.name}: ${MoneyFormat.wholeRupees(s)} of ${MoneyFormat.wholeRupees(budget)} so far, under pace with ${len - elapsed} days to go.",
                    today, c.id))
            }
        }
        return out
    }

    private fun milestoneWins(inputs: MoneyInputs, now: Long, today: LocalDate): List<SmallWin> {
        val out = ArrayList<SmallWin>()
        val weekAgo = days.startOf(today.plusDays(-6))
        for (g in inputs.goals.filterNot { it.archived }.sortedBy { it.id }) {
            if (g.targetPaise <= 0) continue
            val before = Goals.savedAsOf(g, inputs.contributions, weekAgo)
            val nowSaved = Goals.savedAsOf(g, inputs.contributions, now + 1)
            val crossed = listOf(100, 75, 50, 25).firstOrNull { m -> before * 100 < g.targetPaise * m && nowSaved * 100 >= g.targetPaise * m } ?: continue
            val msg = if (crossed == 100) "${g.name} is fully funded: ${MoneyFormat.wholeRupees(g.targetPaise)}."
            else "${g.name} passed $crossed%: ${MoneyFormat.wholeRupees(nowSaved)} of ${MoneyFormat.wholeRupees(g.targetPaise)}."
            out.add(SmallWin(WinKind.GOAL_MILESTONE, msg, today, g.id))
        }
        return out
    }

    companion object {
        fun signed(t: Transaction): Long = if (t.direction == Direction.CREDIT) t.amountPaise else -t.amountPaise

        private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        fun monthName(d: LocalDate): String = MONTHS[d.monthNumber() - 1]
        fun shortDate(d: LocalDate): String = "${d.day} ${MONTHS[d.monthNumber() - 1].take(3)}"
    }
}
