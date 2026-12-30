package app.ledgerline.ui.screens.detail

import app.ledgerline.core.Direction
import app.ledgerline.core.Source
import app.ledgerline.core.TxnFields
import app.ledgerline.core.TxnStatus
import app.ledgerline.core.doubtful
import app.ledgerline.core.split.Splits
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.state.RowContext
import app.ledgerline.ui.state.RowModel
import kotlinx.coroutines.CoroutineScope

data class Fact(val label: String, val value: String, val mono: Boolean = false, val action: String? = null, val tone: FactTone = FactTone.Normal)
enum class FactTone { Normal, Alert, Credit }

/** One line of "How we know": a sighting, in the words the owner understands, never raw text. */
data class EvidenceLine(val evidenceId: String, val time: String, val source: String, val excerpt: String, val delta: String?, val failed: Boolean)

data class GoalOption(val id: String, val name: String, val percent: Int, val saved: Long, val target: Long)
data class CategoryOption(val id: String, val name: String, val selected: Boolean)

enum class DetailSheet { None, Category, AddToGoal, Split, Separate, Note }

sealed interface TxnDetailUiState {
    data object Loading : TxnDetailUiState
    data class NotFound(val txnId: String) : TxnDetailUiState
    data class Content(
        val row: RowModel,
        val subtitle: String?,
        val statusCaps: String?,
        val facts: List<Fact>,
        val evidence: List<EvidenceLine>,
        val reviewNote: String?,
        /** The question is "is this right?", not "one payment or two?". */
        val reviewUnsure: Boolean = false,
        val reversedNote: String?,
        /** Still pending and old enough to ask: "Did this go through?" (TodayView.pendingToCheck). */
        val pendingAsk: String? = null,
        val categories: List<CategoryOption>,
        val goals: List<GoalOption>,
        /** The goal this payment is counted toward, if any (the sheet offers to take it off). */
        val onGoal: String? = null,
        val groupName: String?,
        val groupMembers: List<String>,
        /** The group "Split this" shares with (the first group for now). */
        val groupId: String? = null,
        val counterpartyVpa: String?,
        val sheet: DetailSheet = DetailSheet.None,
        val separateTarget: EvidenceLine? = null,
        val note: String?,
        val toast: String? = null,
        val editing: Boolean = false,
    ) : TxnDetailUiState
}

interface TxnDetailActions {
    fun back() {}
    fun openSheet(sheet: DetailSheet) {}
    fun pickCategory(id: String) {}
    fun addToGoal(goalId: String) {}
    fun removeFromGoal() {}
    fun separate(evidenceId: String) {}
    fun askSeparate(evidenceId: String) {}
    fun samePayment() {}
    fun notAPayment() {}
    fun saveSplit(groupId: String) {}
    fun saveNote(text: String) {}
    fun toggleEdit() {}
    fun copy(text: String) {}
    /** The owner's answer to "Did this go through?". */
    fun answerPending(wentThrough: Boolean) {}
}

class TxnDetailPresenter(repo: LedgerRepository, scope: CoroutineScope, val txnId: String) :
    Presenter<TxnDetailUiState>(repo, scope, TxnDetailUiState.Loading), TxnDetailActions {
    private var sheet = DetailSheet.None
    private var separateTarget: String? = null
    private var toast: String? = null
    private var editing = false
    private var currentId = txnId

    override fun errorState(e: Throwable) = TxnDetailUiState.NotFound(currentId)

    override fun build(): TxnDetailUiState {
        val t = repo.transaction(currentId) ?: return TxnDetailUiState.NotFound(currentId)
        val ctx = RowContext(repo)
        val row = ctx.row(t)
        val ev = repo.evidenceOf(t.id).sortedBy { it.seenAt }
        val first = ev.firstOrNull()?.occurredAt ?: t.occurredAt
        val account = ctx.accounts[t.accountId]
        val cat = ctx.categories[t.categoryId]
        val group = t.splitId?.let { sid -> ctx.groups.firstOrNull { g -> g.expenses.any { it.id == sid } } }
        val expense = group?.expenses?.firstOrNull { it.id == t.splitId }
        val facts = buildList {
            add(Fact("When", "${Fmt.dayDate(Fmt.date(t.occurredAt))}, ${Fmt.time(t.occurredAt)}"))
            add(Fact("Category", cat?.name ?: if (t.direction == Direction.CREDIT) "Received" else "Needs a category", action = "Change",
                tone = if (cat == null && t.direction == Direction.DEBIT) FactTone.Alert else FactTone.Normal))
            add(Fact("Account", listOfNotNull(account?.name, account?.last4?.let { "XX$it" }).joinToString(" · ").ifEmpty { "Not known yet" }))
            repo.transferPeer(t.id)?.let(repo::transaction)?.let { o ->
                val name = ctx.accounts[o.accountId]?.name ?: "your other account"
                add(Fact(if (t.direction == Direction.DEBIT) "Sent to" else "Came from", "$name, ${Fmt.time(o.occurredAt)}\nOne transfer between your own accounts"))
            }
            t.utr?.let { add(Fact("UTR", it, mono = true, action = "Copy")) }
            add(Fact("Status", when (t.status) {
                TxnStatus.CONFIRMED -> if (t.needsReview) "Needs a look" else "Confirmed"
                TxnStatus.PENDING -> "Pending"
                TxnStatus.FAILED -> "Declined · not counted"
                TxnStatus.REVERSED -> "Reversed · not counted"
            }, tone = if (t.status == TxnStatus.FAILED || t.status == TxnStatus.REVERSED || t.needsReview) FactTone.Alert else FactTone.Normal))
            val ways = ev.map { it.source }.distinct().size
            val level = when { t.needsReview -> "needs a look"; t.confidence >= 0.99 -> "locked by UTR"; t.confidence >= 0.85 -> "high"; else -> "medium" }
            add(Fact("Confidence", "Seen $ways ${if (ways == 1) "way" else "ways"} · $level"))
            if (expense != null && group != null) {
                val share = Splits.allocate(expense.totalPaise, expense.members, expense.method).firstOrNull { it.memberId == "me" }?.paise ?: 0
                add(Fact("Split", "${group.group.name}\nyour share ${Fmt.whole(share)}\n${expense.members.size - 1} others owe ${Fmt.whole(expense.totalPaise - share)}"))
            }
            t.goalId?.let { gid -> repo.goals().firstOrNull { it.id == gid }?.let { add(Fact("Goal", it.name)) } }
            t.note?.let { add(Fact("Note", it)) }
        }
        val lines = ev.map { e ->
            val showDay = Fmt.date(e.occurredAt) != Fmt.date(t.occurredAt)
            val time = (if (showDay) Fmt.shortDate(Fmt.date(e.occurredAt)) + "\n" else "") + Fmt.time(e.occurredAt)
            val d = (e.occurredAt - first) / 1000
            val delta = when { e == ev.first() -> null; d < 60 -> "+${d}s"; d < 3600 -> "+${d / 60}m"; d < 86_400 -> "+${d / 3600}h"; else -> "+${d / 86_400}d" }
            EvidenceLine(e.id, time, RowContext.sourceWord(e.source), excerpt(e, row.title), delta, e.status == TxnStatus.FAILED)
        }
        val unsure = t.needsReview && ev.isNotEmpty() && ev.all { it.doubtful }
        val reviewNote = if (unsure) "I wasn't sure when I read this. Check it against your app." else if (t.needsReview) "This may be the same as another ${Fmt.money(t.amountPaise)} payment." else null
        val reversed = if (t.status == TxnStatus.REVERSED) ev.filter { it.status == TxnStatus.REVERSED }.maxOfOrNull { it.occurredAt }?.let {
            "Money came back on ${Fmt.shortDate(Fmt.date(it))}" + if (t.utr != null) " (same UTR)." else "."
        } else null
        return TxnDetailUiState.Content(
            row = row,
            subtitle = t.vpa,
            statusCaps = when (t.status) { TxnStatus.FAILED -> "Declined · not counted"; TxnStatus.REVERSED -> "Reversed · not counted"; else -> null },
            facts = facts,
            evidence = lines,
            reviewNote = reviewNote,
            reviewUnsure = unsure,
            reversedNote = reversed,
            pendingAsk = if (t.status == TxnStatus.PENDING && t.id in repo.today().pendingToCheck)
                "Still pending since ${Fmt.time(t.occurredAt)}${if (Fmt.date(t.occurredAt) != repo.today().date) ", ${Fmt.shortDate(Fmt.date(t.occurredAt))}" else ""}. Did this go through?" else null,
            categories = repo.categories().filter { it.kind.name == (if (t.direction == Direction.DEBIT) "SPEND" else "INCOME") || it.kind.name == "TRANSFER" }
                .map { CategoryOption(it.id, it.name, it.id == t.categoryId) },
            goals = repo.goals().map { GoalOption(it.id, it.name, it.percent, it.savedPaise, it.targetPaise) },
            onGoal = t.goalId?.let { g -> repo.goals().firstOrNull { it.id == g }?.name },
            groupName = ctx.groups.firstOrNull()?.group?.name,
            groupMembers = ctx.groups.firstOrNull()?.group?.members?.map { if (it.isMe) "You" else it.name } ?: emptyList(),
            groupId = ctx.groups.firstOrNull()?.group?.id,
            counterpartyVpa = t.vpa,
            sheet = sheet,
            separateTarget = lines.firstOrNull { it.evidenceId == separateTarget },
            note = t.note,
            toast = toast,
            editing = editing,
        )
    }

    private fun excerpt(e: app.ledgerline.core.Evidence, payee: String): String {
        val app = e.app?.let { a -> when (a.lowercase()) { "gpay" -> "Google Pay"; "phonepe" -> "PhonePe"; "yono", "sbi" -> "SBI"; else -> a.replaceFirstChar { it.uppercase() } } }
        val amt = Fmt.money(e.amountPaise)
        return when (e.source) {
            Source.ACCESSIBILITY -> "${app ?: "UPI app"} payment screen"
            Source.NOTIFICATION -> "${app ?: "Bank"} · $amt" + (e.counterpartyRaw?.let { " · ${RowContext.titleCase(it).take(18)}" } ?: "")
            Source.GMAIL -> "Bank alert email · $amt" + (e.utr?.let { " · UTR" } ?: "")
            Source.ACCOUNT_AGGREGATOR -> "Statement line" + (e.utr?.let { " · UTR match" } ?: "")
            Source.MANUAL -> "Added by you · $payee"
        } + if (e.status == TxnStatus.FAILED) " · declined" else if (e.status == TxnStatus.REVERSED) " · reversed" else ""
    }

    private fun mutate(f: () -> Unit) { f(); refresh() }

    override fun openSheet(sheet: DetailSheet) = mutate { this.sheet = sheet }
    override fun askSeparate(evidenceId: String) = mutate { separateTarget = evidenceId; sheet = DetailSheet.Separate }
    override fun pickCategory(id: String) { repo.edit(currentId, mapOf(TxnFields.CATEGORY to id)); sheet = DetailSheet.None; toast = "Category saved. Future payments here will follow."; refresh() }
    override fun addToGoal(goalId: String) {
        repo.addToGoal(currentId, goalId)
        sheet = DetailSheet.None
        toast = "Added to ${repo.goals().firstOrNull { it.id == goalId }?.name ?: "goal"}"
        refresh()
    }
    override fun removeFromGoal() {
        val name = repo.transaction(currentId)?.goalId?.let { g -> repo.goals().firstOrNull { it.id == g }?.name }
        repo.removeFromGoal(currentId)
        sheet = DetailSheet.None
        toast = "Taken off ${name ?: "the goal"}"
        refresh()
    }
    override fun separate(evidenceId: String) {
        repo.separate(evidenceId)
        sheet = DetailSheet.None
        // The anchor may have moved to the other piece; follow whichever transaction still has an evidence of ours.
        if (repo.transaction(currentId) == null) repo.transactions().firstOrNull { t -> repo.evidenceOf(t.id).any { it.id != evidenceId && it.amountPaise > 0 } }?.let { currentId = it.id }
        toast = "Split into two payments"
        refresh()
    }
    override fun samePayment() { repo.confirm(currentId); toast = "Kept as one payment"; refresh() }
    override fun notAPayment() {
        repo.edit(currentId, mapOf(TxnFields.STATUS to TxnStatus.FAILED.name))
        repo.confirm(currentId)
        toast = "Marked as not a payment. It isn't counted."
        refresh()
    }
    override fun saveSplit(groupId: String) { repo.shareToGroup(currentId, groupId); sheet = DetailSheet.None; toast = "Split saved"; refresh() }
    override fun saveNote(text: String) { repo.edit(currentId, mapOf(TxnFields.NOTE to text.ifBlank { null })); sheet = DetailSheet.None; refresh() }
    override fun toggleEdit() = mutate { editing = !editing }
    override fun answerPending(wentThrough: Boolean) {
        repo.edit(currentId, mapOf(TxnFields.STATUS to if (wentThrough) TxnStatus.CONFIRMED.name else TxnStatus.FAILED.name))
        toast = if (wentThrough) "Counted as paid" else "Marked as not gone through. It isn't counted."
        refresh()
    }
}
