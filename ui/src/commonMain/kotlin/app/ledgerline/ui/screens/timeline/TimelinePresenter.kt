package app.ledgerline.ui.screens.timeline

import app.ledgerline.core.Direction
import app.ledgerline.core.Transaction
import app.ledgerline.core.TxnFields
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.doubtful
import app.ledgerline.core.money.MoneyModel
import app.ledgerline.core.time.daysTo
import app.ledgerline.core.time.plusDays
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.Chips
import app.ledgerline.ui.state.DayGroup
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.state.RowContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.datetime.LocalDate

enum class TimelineFilter(val label: String) { All("All"), Out("Out"), In("In"), NeedsReview("Needs review") }

/** One side of the "Maybe the same?" card. */
data class ReviewLine(val title: String, val detail: String, val amountPaise: Long, val evidenceId: String)

data class ReviewCard(val txnId: String, val explanation: String, val lines: List<ReviewLine>, /** One sighting the reader wasn't sure of: "is this right?", not "one or two?". */ val unsure: Boolean = false)

/** A list item: a month divider, a day header with its rows, or a capture-paused line. */
sealed interface TimelineItem {
    data class Month(val name: String, val outPaise: Long) : TimelineItem
    data class Day(val group: DayGroup) : TimelineItem
}

sealed interface TimelineUiState {
    data object Loading : TimelineUiState
    data class Error(val message: String) : TimelineUiState

    /** No payments at all yet. */
    data object Empty : TimelineUiState

    data class Content(
        val filter: TimelineFilter,
        val reviewCount: Int,
        val accounts: List<Pair<String, String>>,
        val account: String?,
        val review: ReviewCard?,
        val items: List<TimelineItem>,
        val pausedLine: String?,
        val query: String?,
        val toast: String? = null,
        val categoryFilter: String? = null,
        /** The toast carries "Undo" (8 s): the last review decision can be taken back. */
        val toastUndo: Boolean = false,
        /** Payments matching the search, for the count under the field. */
        val matchCount: Int? = null,
    ) : TimelineUiState
}

interface TimelineActions {
    fun setFilter(f: TimelineFilter) {}
    fun setAccount(id: String?) {}
    fun samePayment(txnId: String) {}
    fun twoPayments(evidenceId: String) {}
    fun rightAsRead(txnId: String) {}
    fun notAPayment(txnId: String) {}
    fun decideLater() {}
    fun openRow(txnId: String) {}
    fun search(q: String?) {}
    fun checkCapture() {}
    fun undo() {}
}

class TimelinePresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<TimelineUiState>(repo, scope, TimelineUiState.Loading), TimelineActions {
    private var filter = TimelineFilter.All
    private var account: String? = null
    private var query: String? = null
    private var toast: String? = null
    private var deferred = setOf<String>()
    /** "Same payment" is held until its toast ends, so Undo can take it back (a confirm has no inverse). */
    private var pendingConfirm: String? = null
    /** "Two payments" writes at once; Undo puts the evidence back with [LedgerRepository.unseparate]. */
    private var lastSeparated: String? = null
    var categoryFilter: String? = null
        set(v) { field = v; refresh() }

    override fun errorState(e: Throwable) = TimelineUiState.Error(e.message ?: "Couldn't read the timeline")

    override fun build(): TimelineUiState {
        val all = repo.transactions()
        if (all.isEmpty()) return TimelineUiState.Empty
        val ctx = RowContext(repo)
        val reviewTxns = all.filter { it.needsReview && it.id != pendingConfirm }
        val reviewTxn = reviewTxns.firstOrNull { it.id !in deferred }
        val review = if (reviewTxn != null && query == null && (filter == TimelineFilter.All || filter == TimelineFilter.NeedsReview)) reviewCard(reviewTxn, ctx) else null
        val q = query?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val shown = all.filter { t ->
            when (filter) {
                TimelineFilter.All -> true
                // Own transfers (a wallet top-up from your bank) are neither money in nor money out.
                TimelineFilter.Out -> t.direction == Direction.DEBIT && !ctx.isOwnTransfer(t)
                TimelineFilter.In -> t.direction == Direction.CREDIT && !ctx.isOwnTransfer(t)
                TimelineFilter.NeedsReview -> t.needsReview && t.id != pendingConfirm
            } && (account == null || t.accountId == account) && (categoryFilter == null || t.categoryId == categoryFilter) && (q == null || matches(t, q, ctx))
        }
        val today = repo.today().date
        val byDay = shown.groupBy { Fmt.date(it.occurredAt) }
        val items = ArrayList<TimelineItem>()
        val showEmptyDays = filter == TimelineFilter.All && account == null && q == null && categoryFilter == null
        val first = (if (showEmptyDays) all else shown).minOfOrNull { Fmt.date(it.occurredAt) } ?: today
        var d = today
        var currentMonth = today.month
        while (d >= first) {
            if (d.month != currentMonth) {
                val monthTotal = all.filter { Fmt.date(it.occurredAt).let { x -> x.month == d.month && x.year == d.year } && it.direction == Direction.DEBIT && ctx.isDayToDay(it) }.sumOf { it.amountPaise }
                items += TimelineItem.Month(MoneyModel.monthName(d), monthTotal)
                currentMonth = d.month
            }
            val txns = byDay[d].orEmpty().sortedByDescending { it.occurredAt }
            val spent = txns.filter { ctx.isDayToDay(it) }.sumOf { it.amountPaise }
            val inflow = txns.filter { it.direction == Direction.CREDIT && it.countsInTotals && !ctx.isOwnTransfer(it) }.sumOf { it.amountPaise }
            if (txns.isNotEmpty() || (showEmptyDays && d < today)) {
                val noSpend = spent == 0L && txns.none { it.direction == Direction.DEBIT && it.countsInTotals }
                items += TimelineItem.Day(DayGroup(d, dayLabel(d, today), spent, inflow, ctx.rows(txns), noSpend))
            }
            d = d.plusDays(-1)
        }
        val now = repo.now()
        val pause = Chips.pause(repo.capture(), now)
        return TimelineUiState.Content(
            filter = filter,
            reviewCount = reviewTxns.size,
            accounts = repo.accounts().filter { a -> all.any { it.accountId == a.id } }.map { it.id to (ctx.accountShort(it.id) ?: it.name) },
            account = account,
            review = review,
            items = items,
            pausedLine = pause?.until?.let { "Capture paused ${Fmt.time(now)} – ${Fmt.time(it)}" },
            query = query,
            toast = toast,
            categoryFilter = categoryFilter?.let { id -> ctx.categories[id]?.name },
            toastUndo = toast != null && (pendingConfirm != null || lastSeparated != null),
            matchCount = if (q != null) byDay.values.sumOf { ctx.foldTransfers(it).size } else null,
        )
    }

    private fun dayLabel(d: LocalDate, today: LocalDate): String = when (d.daysTo(today)) {
        0 -> "Today"
        1 -> "Yesterday"
        else -> Fmt.dayDate(d)
    }

    private fun matches(t: Transaction, q: String, ctx: RowContext): Boolean {
        val digits = q.filter { it.isDigit() }
        return ctx.displayName(t).lowercase().contains(q) || (t.vpa?.lowercase()?.contains(q) ?: false) ||
            (t.note?.lowercase()?.contains(q) ?: false) || (digits.isNotEmpty() && (t.amountPaise / 100).toString() == digits)
    }

    private fun reviewCard(t: Transaction, ctx: RowContext): ReviewCard {
        val ev = repo.evidenceOf(t.id).sortedBy { it.occurredAt }
        val lines = ev.map { e ->
            val who = e.counterpartyRaw?.let { RowContext.titleCase(it) } ?: "No payee"
            val app = e.app?.let { appName(it) }
            val detail = listOfNotNull("${Fmt.shortDate(Fmt.date(e.occurredAt))}, ${Fmt.time(e.occurredAt)}", app, RowContext.sourceWord(e.source).lowercase().let { if (it == "screen") "screen read" else it }).joinToString(" · ")
            ReviewLine(who, detail, e.amountPaise, e.id)
        }
        if (ev.isNotEmpty() && ev.all { it.doubtful }) {
            return ReviewCard(t.id, "I read ${Fmt.money(t.amountPaise)} but wasn't sure of it. Check it against your app.", lines.take(1), unsure = true)
        }
        val minutes = if (ev.size >= 2) (ev.last().occurredAt - ev.first().occurredAt) / 60_000 else 0
        val kinds = ev.map { if (it.source.name == "ACCESSIBILITY") "a screen read" else if (it.source.name == "NOTIFICATION") "a bank ping" else "an ${RowContext.sourceWord(it.source).lowercase()}" }
        val explanation = "${kinds.joinToString(" and ").replaceFirstChar { it.uppercase() }}, $minutes minutes apart, same ${Fmt.money(t.amountPaise)}."
        return ReviewCard(t.id, explanation, lines)
    }

    private fun appName(a: String) = when (a.lowercase()) {
        "gpay" -> "Google Pay"; "phonepe" -> "PhonePe"; "sbi", "yono" -> "SBI"; "slice" -> "Slice"; "paytm" -> "Paytm"
        else -> a.replaceFirstChar { it.uppercase() }
    }

    override fun setFilter(f: TimelineFilter) { filter = f; refresh() }
    override fun setAccount(id: String?) { account = id; refresh() }
    override fun search(q: String?) { query = q; refresh() }
    override fun decideLater() { (state.value as? TimelineUiState.Content)?.review?.let { deferred = deferred + it.txnId }; refresh() }

    override fun samePayment(txnId: String) {
        commitPending()
        val t = repo.transaction(txnId)
        pendingConfirm = txnId
        toast = "Kept as one ${t?.let { Fmt.money(it.amountPaise) } ?: ""} payment"
        refresh()
    }

    override fun rightAsRead(txnId: String) {
        samePayment(txnId)
        toast = "Kept"
        refresh()
    }

    override fun notAPayment(txnId: String) {
        commitPending()
        repo.edit(txnId, mapOf(TxnFields.STATUS to TxnStatus.FAILED.name))
        repo.confirm(txnId)
        toast = "Marked as not a payment. It isn't counted."
        refresh()
    }

    override fun twoPayments(evidenceId: String) {
        commitPending()
        repo.separate(evidenceId)
        lastSeparated = evidenceId
        toast = "Split into two payments"
        refresh()
    }

    override fun undo() {
        lastSeparated?.let { repo.unseparate(it) }
        pendingConfirm = null
        lastSeparated = null
        toast = null
        refresh()
    }

    /** Writes a held "Same payment" (the toast ended, or another decision came). */
    private fun commitPending() {
        pendingConfirm?.let { repo.confirm(it) }
        pendingConfirm = null
        lastSeparated = null
    }

    /** The toast ended: the decision stands. */
    fun clearToast() { commitPending(); toast = null; refresh() }
}
