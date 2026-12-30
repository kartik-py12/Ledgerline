package app.ledgerline.ui.screens.today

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

/** Just-arrived payment: the row gets a lime wash and the note shows under the tape for 6 s. */
data class Arrival(val txnId: String, val note: String)

enum class TodaySheet { None, HowWeGot, SaveBreakdown, Profile }

sealed interface TodayUiState {
    data object Loading : TodayUiState
    data class Error(val message: String) : TodayUiState

    /** Set up, but no income known and no payments: ask for the income date. */
    data class Empty(val header: TodayHeader) : TodayUiState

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
        val arrival: Arrival? = null,
        val sheet: TodaySheet = TodaySheet.None,
        val toast: String? = null,
    ) : TodayUiState
}

interface TodayActions {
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
}

class TodayPresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<TodayUiState>(repo, scope, TodayUiState.Loading), TodayActions {
    private var known: Set<String>? = null
    private var arrival: Arrival? = null
    private var sheet = TodaySheet.None
    private var toast: String? = null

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
        if (all.isEmpty() && repo.inputs().incomes.isEmpty()) return TodayUiState.Empty(header)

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
                arrival = Arrival(fresh.id, arrivalNote(fresh.amountPaise, name, today.leftTodayPaise, tomorrowRoom(today)))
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
            HowLine("Spendable now", today.spendableBalancePaise, ""),
            HowLine("At start of today", today.balanceAtDayStartPaise, ""),
            HowLine("Bills before $until" + if (billNames.isNotEmpty()) " ($billNames)" else "", today.billsBeforeIncomePaise, "−"),
            HowLine("Safety buffer", today.bufferPaise, "−"),
            HowLine("Savings set-asides to $until", setAside, "−", if (today.saveTodayPaise > 0) "${Fmt.money(today.saveTodayPaise)} × ${today.daysLeft}" else null),
        ) + (if (today.earmarkedPaise > 0) listOf(HowLine("Already saved in goals", today.earmarkedPaise, "−")) else emptyList()) + listOf(
            HowLine("Free until $until", today.freeCashPaise, "=", total = true),
            HowLine("÷ ${today.daysLeft} days", today.safeToSpendTodayPaise, "", total = true),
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

    private fun arrivalNote(amount: Long, name: String, left: Long, tomorrow: Long): String =
        if (left >= 0) "${Fmt.money(amount)} at $name. Still ${Fmt.money(left)} for today."
        else "${Fmt.money(-left)} over today. Tomorrow's room is ${Fmt.money(tomorrow)} to make up for it."

    private fun notes(t: app.ledgerline.core.money.TodayView, now: Long): List<String> {
        val out = ArrayList<String>()
        val hour = ((now - repo.model.days.startOf(t.date)) / 3_600_000L).toInt()
        if (t.saveMet) out += "Saved ${Fmt.money(t.savedTodayPaise)} today: ${t.streakDays} days in a row."
        else if (t.saveTodayPaise > 0 && hour >= 21) {
            val toGo = t.saveTodayPaise - t.savedTodayPaise
            out += "${Fmt.money(toGo)} to set aside before midnight keeps your ${t.streakDays}-day run going."
        }
        val order = listOf(WinKind.GOAL_MILESTONE, WinKind.NO_SPEND_DAY, WinKind.CATEGORY_UNDER_BUDGET)
        for (k in order) for (w in t.wins.filter { it.kind == k }) out += w.message.substringBefore(" That's")
        return out.distinct().take(2)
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
