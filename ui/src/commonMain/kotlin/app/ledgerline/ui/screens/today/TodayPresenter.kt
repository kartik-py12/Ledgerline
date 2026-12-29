package app.ledgerline.ui.screens.today

import app.ledgerline.core.TxnStatus

import app.ledgerline.core.TxnFields

import app.ledgerline.ui.screens.forms.FormActions
import app.ledgerline.ui.screens.forms.FormHost
import app.ledgerline.ui.screens.forms.FormState

import app.ledgerline.core.CategoryKind
import app.ledgerline.core.Direction
import app.ledgerline.core.MoneyFormat
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.money.WinKind
import app.ledgerline.core.time.firstOfMonth
import app.ledgerline.core.time.plusDays
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.ChipModel
import app.ledgerline.ui.state.Chips
import app.ledgerline.ui.state.PauseInfo
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.state.RowContext
import app.ledgerline.ui.state.RowModel
import kotlinx.coroutines.CoroutineScope

data class TodayHeader(
    /** "SUNDAY 20 DECEMBER". */
    val dateCaps: String,
    val capture: ChipModel,
    val hub: ChipModel?,
    val monogram: String,
    val paused: PauseInfo?,
    /** A source Android turned off ("Notifications"), for the degraded banner. */
    val degradedSource: String?,
)

/** A line of the "How we got ₹484.59" table. */
data class HowLine(val label: String, val paise: Long, val op: String, val note: String? = null, val total: Boolean = false)

/**
 * A pending payment old enough to ask about (TodayView.pendingToCheck): "₹450 to Swiggy is still
 * pending. Did it go through?" with two answers right on Today.
 */
data class PendingCheck(val txnId: String, val text: String)

/** Just-arrived payment: the row gets a lime wash and the note shows under the tape for 6 s. */
data class Arrival(val txnId: String, val note: String)

enum class TodaySheet { None, HowWeGot, SaveBreakdown, Profile }

sealed interface TodayUiState {
    data object Loading : TodayUiState
    data class Error(val message: String) : TodayUiState

    /** Set up, but no income known and no payments: ask for the income date. */
    data class Empty(val header: TodayHeader, val form: FormState? = null, val toast: String? = null) : TodayUiState

    data class Content(
        val header: TodayHeader,
        val safePaise: Long,
        val spentPaise: Long,
        val leftPaise: Long,
        val overspent: Boolean,
        val heroCopy: String,
        val tickEveryPaise: Long,
        val savePaise: Long,
        val savedPaise: Long,
        val saveMet: Boolean,
        val saveBreakdown: List<Pair<String, Long>>,
        val streakDays: Int,
        val notes: List<String>,
        val rows: List<RowModel>,
        val monthName: String,
        val monthOutPaise: Long,
        val monthNote: String?,
        val howWeGot: List<HowLine>,
        val tomorrowRoomPaise: Long?,
        /** Under the save row when the next set-aside lands a round number: "Tomorrow makes 10". */
        val nextMilestone: String? = null,
        /** The over-spend sentence (also the arrival note when a payment tips the day over). */
        val overNote: String? = null,
        /** The newest pending payment to ask about, with how many more wait. */
        val pendingCheck: PendingCheck? = null,
        /** "You have ₹12,680 right now", above the how-we-got table (which starts at the start of today). */
        val spendableNowPaise: Long = 0,
        val arrival: Arrival? = null,
        val sheet: TodaySheet = TodaySheet.None,
        val toast: String? = null,
    ) : TodayUiState
}

interface TodayActions : FormActions {
    fun openSheet(sheet: TodaySheet) {}
    fun setAsideNow() {}
    fun resumeCapture() {}
    fun dismissArrival() {}
    fun retry() {}
    fun openRow(txnId: String) {}
    fun seeAll() {}
    fun openInsights() {}
    fun openCapture() {}
    fun openAccounts() {}
    fun openSettings() {}
    fun openMacSettings() {}
    fun fixPermissions() {}
    fun addIncome() {}
    fun addPayment() {}
    /** The owner's answer to "Did this go through?" on a pending payment. */
    fun answerPending(txnId: String, wentThrough: Boolean) {}
}

class TodayPresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<TodayUiState>(repo, scope, TodayUiState.Loading), TodayActions {
    private var known: Set<String>? = null
    private var arrival: Arrival? = null
    private var sheet = TodaySheet.None
    private var toast: String? = null
    val forms = FormHost(repo, scope, ::refresh) { toast = it }
    override fun addIncome() = forms.openIncome()
    override fun editForm(f: FormState) = forms.editForm(f)
    override fun saveForm() = forms.saveForm()
    override fun closeForm() = forms.closeForm()

    override fun errorState(e: Throwable) = TodayUiState.Error(e.message ?: "Couldn't open your ledger")

    override fun build(): TodayUiState {
        val now = repo.now()
        val today = repo.today()
        val ctx = RowContext(repo)
        val capture = repo.capture()
        val date = today.date
        val header = TodayHeader(
            dateCaps = "${Fmt.weekday(date)} ${date.day} ${MoneyModel.monthName(date)}".uppercase(),
            capture = Chips.capture(capture, now),
            hub = Chips.hub(repo.hub()),
            monogram = "K",
            paused = Chips.pause(capture, now),
            degradedSource = Chips.degraded(capture)?.let(Chips::sourceName),
        )
        val all = repo.transactions()
        if (all.isEmpty() && repo.inputs().incomes.isEmpty()) return TodayUiState.Empty(header, forms.state, toast)

        val dayStart = repo.model.days.startOf(date)
        val todays = all.filter { it.occurredAt >= dayStart && it.occurredAt < repo.model.days.endOf(date) }.sortedByDescending { it.occurredAt }
        val rows = todays.map { ctx.row(it) }

        // Arrival detection: a new counted debit since the last build while the screen is up.
        val ids = todays.map { it.id }.toSet()
        val prev = known
        if (prev != null) {
            val fresh = todays.firstOrNull { it.id !in prev && it.direction == Direction.DEBIT && ctx.isDayToDay(it) }
            if (fresh != null) {
                val name = ctx.displayName(fresh)
                arrival = Arrival(fresh.id, if (today.leftTodayPaise >= 0) "${Fmt.money(fresh.amountPaise)} at $name. Still ${Fmt.money(today.leftTodayPaise)} for today." else overNote(today))
            }
        }
        known = ids

        val income = today.nextIncome
        val heroCopy = buildString {
            append("Bills, your ${Fmt.whole(today.bufferPaise)} buffer and today's savings are already set aside. ")
            append(if (income != null) "${today.daysLeft} days to the ${income.name.lowercase()}." else "${today.daysLeft} days until month end.")
        }
        val notes = notes(today, now)
        val monthStart = date.firstOfMonth()
        val monthDebits = all.filter { it.direction == Direction.DEBIT && it.countsInTotals && it.occurredAt >= repo.model.days.startOf(monthStart) && it.occurredAt < repo.model.days.endOf(date) }
            .filter { t -> ctx.categories[t.categoryId]?.kind.let { it != CategoryKind.TRANSFER && it != CategoryKind.SAVING } && t.goalId == null }
        val rent = monthDebits.filter { it.categoryId == app.ledgerline.core.category.Categories.RENT }.sumOf { it.amountPaise }
        val until = income?.let { Fmt.shortDate(it.date) } ?: "month end"
        val setAside = today.balanceAtDayStartPaise - today.billsBeforeIncomePaise - today.bufferPaise - today.freeCashPaise - today.earmarkedPaise
        val billNames = today.billsBeforeIncome.joinToString(", ") { it.name.substringBefore(' ') }
        val how = listOf(
            HowLine("At start of today", today.balanceAtDayStartPaise, ""),
            HowLine("Bills before $until" + if (billNames.isNotEmpty()) " ($billNames)" else "", today.billsBeforeIncomePaise, "−"),
            HowLine("Safety buffer", today.bufferPaise, "−"),
            HowLine("Savings set-asides to $until", setAside, "−", if (today.saveTodayPaise > 0) "${Fmt.money(today.saveTodayPaise)} × ${today.daysLeft}" else null),
        ) + (if (today.earmarkedPaise > 0) listOf(HowLine("Already saved in goals", today.earmarkedPaise, "−")) else emptyList()) + listOf(
            HowLine("Free until $until", today.freeCashPaise, "=", total = true),
            HowLine("Over ${today.daysLeft} days", today.safeToSpendTodayPaise, "÷", total = true),
        )
        return TodayUiState.Content(
            header = header,
            safePaise = today.safeToSpendTodayPaise,
            spentPaise = today.spentTodayPaise,
            leftPaise = today.leftTodayPaise,
            overspent = today.overspent,
            heroCopy = heroCopy,
            tickEveryPaise = if (today.safeToSpendTodayPaise > 2_000_00) 250_00 else 50_00,
            savePaise = today.saveTodayPaise,
            savedPaise = today.savedTodayPaise,
            saveMet = today.saveMet,
            saveBreakdown = today.saveBreakdown.map { it.name to it.dailyPaise },
            streakDays = today.streakDays,
            notes = notes,
            rows = rows,
            monthName = MoneyModel.monthName(date),
            monthOutPaise = monthDebits.sumOf { it.amountPaise },
            monthNote = if (rent > 0) "Rent ${Fmt.whole(rent)} is in there." else null,
            howWeGot = how,
            tomorrowRoomPaise = if (today.overspent) tomorrowRoom(today) else null,
            nextMilestone = nextMilestone(today),
            overNote = if (today.overspent) overNote(today) else null,
            pendingCheck = pendingCheck(today),
            spendableNowPaise = today.spendableBalancePaise,
            arrival = arrival,
            sheet = sheet,
            toast = toast,
        )
    }

    private fun tomorrowRoom(t: app.ledgerline.core.money.TodayView): Long {
        val d = t.daysLeft - 1
        val free = t.freeCashNowPaise
        return if (d <= 0 || free <= 0) 0 else free / d
    }

    /** design.md 5: information plus a way forward. "₹59.41 over today. Tomorrow's room is ₹479.19 instead of ₹484.59." */
    private fun overNote(t: app.ledgerline.core.money.TodayView): String =
        "${Fmt.money(-t.leftTodayPaise)} over today. Tomorrow's room is ${Fmt.money(tomorrowRoom(t))} instead of ${Fmt.money(t.safeToSpendTodayPaise)}."

    /** "Tomorrow makes 10" when the next met day lands on a multiple of five (the tally's cross-stroke). */
    private fun nextMilestone(t: app.ledgerline.core.money.TodayView): String? {
        if (t.saveTodayPaise <= 0) return null
        val next = t.streakDays + if (t.saveMet) 1 else 0
        if (next <= 0) return null
        return when {
            t.saveMet && next % 5 == 0 -> "Tomorrow makes $next"
            !t.saveMet && (t.streakDays + 1) % 5 == 0 -> "Today makes ${t.streakDays + 1}"
            else -> null
        }
    }

    /**
     * The motivation lines under the save row. The save row already says "Done · 9 days in a row", so a
     * met day never repeats the streak here: the slots go to the next real wins (a goal milestone, a
     * no-spend day, a category under pace). Late in the evening an unmet day gets the nudge instead.
     */
    private fun notes(t: app.ledgerline.core.money.TodayView, now: Long): List<String> {
        val out = ArrayList<String>()
        val hour = ((now - repo.model.days.startOf(t.date)) / 3_600_000L).toInt()
        if (!t.saveMet && t.saveTodayPaise > 0 && hour >= 21) {
            val toGo = t.saveTodayPaise - t.savedTodayPaise
            out += "${Fmt.money(toGo)} to set aside before midnight keeps your ${t.streakDays}-day run going."
        }
        val order = listOf(WinKind.GOAL_MILESTONE, WinKind.NO_SPEND_DAY, WinKind.CATEGORY_UNDER_BUDGET)
        for (k in order) for (w in t.wins.filter { it.kind == k }) out += w.message.substringBefore(" That's")
        return out.distinct().take(2)
    }

    private fun pendingCheck(t: app.ledgerline.core.money.TodayView): PendingCheck? {
        val ids = t.pendingToCheck.filter { repo.transaction(it) != null }
        val first = ids.firstOrNull()?.let { repo.transaction(it) } ?: return null
        val name = RowContext(repo).row(first).title
        val more = if (ids.size > 1) " (${ids.size - 1} more on Timeline)" else ""
        return PendingCheck(first.id, "${Fmt.money(first.amountPaise)} to $name is still pending. Did it go through?$more")
    }

    override fun answerPending(txnId: String, wentThrough: Boolean) {
        repo.edit(txnId, mapOf(TxnFields.STATUS to if (wentThrough) TxnStatus.CONFIRMED.name else TxnStatus.FAILED.name))
        toast = if (wentThrough) "Counted as paid" else "Marked as not gone through. It isn't counted."
        refresh()
    }

    private fun mutate(f: () -> Unit) { f(); refresh() }

    override fun openSheet(sheet: TodaySheet) = mutate { this.sheet = sheet }
    override fun dismissArrival() = mutate { arrival = null }
    override fun retry() = refresh()
    override fun resumeCapture() { repo.resumeCapture(); toast = "Capture is on again"; refresh() }

    override fun setAsideNow() {
        val t = repo.today()
        val remaining = t.saveBreakdown.map { it.goalId to it.dailyPaise }
        val savedShare = t.savedTodayPaise
        var left = savedShare
        for ((goal, need) in remaining) {
            val give = maxOf(0L, need - left).also { left = maxOf(0L, left - need) }
            if (give > 0) repo.contribute(goal, give)
        }
        sheet = TodaySheet.None
        toast = "Set aside ${MoneyFormat.rupees(t.saveTodayPaise - t.savedTodayPaise)}"
        refresh()
    }

    fun clearToast() = mutate { toast = null }
}
