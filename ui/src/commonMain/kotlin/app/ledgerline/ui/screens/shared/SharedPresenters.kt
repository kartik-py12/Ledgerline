package app.ledgerline.ui.screens.shared

import app.ledgerline.core.Direction
import app.ledgerline.core.Names
import app.ledgerline.core.split.Splits
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.data.UpiRequest
import app.ledgerline.ui.state.Presenter
import kotlinx.coroutines.CoroutineScope

/** The owner's own UPI ID for reminders (a placeholder until settings hold the real one). */
const val MY_UPI_PLACEHOLDER = "kartik.demo@okaxis"

data class GroupSummaryRow(val id: String, val name: String, val people: Int, val spentPaise: Long, val netPaise: Long)

sealed interface SharedUiState {
    data object Loading : SharedUiState
    data object Empty : SharedUiState
    data class Content(val netPaise: Long, val groups: List<GroupSummaryRow>) : SharedUiState
}

interface SharedActions {
    fun openGroup(id: String) {}
    fun newGroup() {}
}

class SharedPresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<SharedUiState>(repo, scope, SharedUiState.Loading), SharedActions {
    override fun errorState(e: Throwable) = SharedUiState.Empty
    override fun build(): SharedUiState {
        val groups = repo.groups()
        if (groups.isEmpty()) return SharedUiState.Empty
        val rows = groups.map { g -> GroupSummaryRow(g.group.id, g.group.name, g.group.members.size, g.summary.totalSpentPaise, g.summary.balances["me"] ?: 0) }
        return SharedUiState.Content(Splits.netFor("me", groups.map { it.summary }), rows)
    }
}

data class MemberLine(val id: String, val name: String, val text: String, val netPaise: Long, val isMe: Boolean)

/** A suggested settle-up payment; [mine] when the owner is the payer (then "Pay with UPI"). */
data class TransferRow(val from: String, val to: String, val fromName: String, val toName: String, val amountPaise: Long, val mine: Boolean, val toMe: Boolean)

data class ExpenseLine(val title: String, val detail: String, val amountPaise: Long)

enum class SettlePhase { Ready, Returned, Seen, Done }

data class SettleSheet(val transfer: TransferRow, val amountText: String, val phase: SettlePhase, val seenLine: String? = null)

sealed interface GroupUiState {
    data object Loading : GroupUiState
    data class NotFound(val id: String) : GroupUiState
    data class Content(
        val id: String,
        val name: String,
        val members: List<MemberLine>,
        val transfers: List<TransferRow>,
        val expenses: List<ExpenseLine>,
        val settle: SettleSheet? = null,
        val remindText: String? = null,
        val toast: String? = null,
    ) : GroupUiState
}

interface GroupActions {
    fun back() {}
    fun openSettle(t: TransferRow) {}
    fun closeSheet() {}
    fun editAmount(text: String) {}
    fun payWithUpi() {}
    fun markSettled(cash: Boolean = false) {}
    fun notThrough() {}
    fun remind(t: TransferRow) {}
    fun addExpense() {}
}

/**
 * Group detail and settle up. [launchUpi] hands a [UpiRequest] to the platform (Android: an
 * `ACTION_VIEW` on the `upi://pay` link through the system chooser) and returns whether an app took
 * it; [share] opens the share sheet for reminders. Ledgerline never moves money itself.
 */
class GroupPresenter(
    repo: LedgerRepository,
    scope: CoroutineScope,
    val groupId: String,
    private val launchUpi: (UpiRequest) -> Boolean = { false },
    private val share: (String) -> Unit = {},
) : Presenter<GroupUiState>(repo, scope, GroupUiState.Loading), GroupActions {
    private var settle: SettleSheet? = null
    private var launchedAt: Long? = null
    private var toast: String? = null

    override fun errorState(e: Throwable) = GroupUiState.NotFound(groupId)

    override fun build(): GroupUiState {
        val g = repo.groups().firstOrNull { it.group.id == groupId } ?: return GroupUiState.NotFound(groupId)
        val names = g.group.members.associate { it.id to (if (it.isMe) "You" else it.name) }
        val first = g.group.members.associate { it.id to (if (it.isMe) "you" else it.name.substringBefore(' ')) }
        val members = g.group.members.sortedBy { it.isMe }.map { m ->
            val bal = g.summary.balances[m.id] ?: 0
            val text = when {
                m.isMe -> if (bal > 0) "+${Fmt.whole(bal)}" else if (bal == 0L) "settled" else "you owe ${Fmt.whole(-bal)}"
                bal == 0L -> "settled"
                bal < 0 -> owesText(g.summary.transfers, m.id, first)
                else -> "is owed ${Fmt.whole(bal)}"
            }
            MemberLine(m.id, names.getValue(m.id), text, bal, m.isMe)
        }
        val transfers = g.summary.transfers.map { tr ->
            TransferRow(tr.from, tr.to, first.getValue(tr.from).replaceFirstChar { it.uppercase() }, first.getValue(tr.to), tr.amountPaise, tr.from == "me", tr.to == "me")
        }
        val expenses = g.expenses.sortedByDescending { it.at }.map { e ->
            val payer = e.paidBy.keys.first()
            ExpenseLine(e.description, "${Fmt.shortDate(Fmt.date(e.at))} · ${if (payer == "me") "you paid" else "${first.getValue(payer)} paid"} ${Fmt.whole(e.totalPaise)} · split ${e.members.size} ways", e.totalPaise)
        }
        // Auto-detect the UPI payment once the owner is back from the UPI app.
        val s = settle
        if (s != null && s.phase == SettlePhase.Returned && launchedAt != null) {
            val vpa = g.vpas[s.transfer.to]
            val seen = repo.transactions().firstOrNull { t ->
                t.direction == Direction.DEBIT && t.countsInTotals && t.amountPaise == (parseAmount(s.amountText) ?: s.transfer.amountPaise) &&
                    t.occurredAt >= launchedAt!! && t.occurredAt - launchedAt!! <= 10 * 60_000L &&
                    (Names.normaliseVpa(t.vpa) == Names.normaliseVpa(vpa) || Names.similarity(Names.normalise(t.counterparty), Names.normalise(names[s.transfer.to])) >= 0.6)
            }
            if (seen != null) {
                repo.recordSettlement(groupId, s.transfer.from, s.transfer.to, seen.amountPaise)
                settle = s.copy(phase = SettlePhase.Seen, seenLine = "Seen: ${Fmt.money(seen.amountPaise)} to ${names[s.transfer.to]}, ${Fmt.time(seen.occurredAt)}. Marked settled.")
                toast = "${names[s.transfer.to]?.substringBefore(' ')} is settled"
                launchedAt = null
                return build()
            }
        }
        return GroupUiState.Content(g.group.id, g.group.name, members, transfers, expenses, settle, null, toast)
    }

    private fun owesText(transfers: List<app.ledgerline.core.split.Transfer>, id: String, first: Map<String, String>): String =
        transfers.filter { it.from == id }.joinToString(", ") { "owes ${first.getValue(it.to)} ${Fmt.whole(it.amountPaise)}" }.ifEmpty { "owes" }

    fun upiRequestFor(t: TransferRow, amountPaise: Long): UpiRequest? {
        val g = repo.groups().firstOrNull { it.group.id == groupId } ?: return null
        val vpa = g.vpas[t.to] ?: return null
        val name = g.group.members.first { it.id == t.to }.name
        return UpiRequest(vpa, name, amountPaise, g.group.name.take(30))
    }

    override fun openSettle(t: TransferRow) { settle = SettleSheet(t, (t.amountPaise / 100).toString(), SettlePhase.Ready); refresh() }
    override fun closeSheet() { settle = null; refresh() }
    override fun editAmount(text: String) { settle = settle?.copy(amountText = text); refresh() }

    override fun payWithUpi() {
        val s = settle ?: return
        val amount = parseAmount(s.amountText) ?: return
        val req = upiRequestFor(s.transfer, amount) ?: return
        launchedAt = repo.now()
        launchUpi(req)
        settle = s.copy(phase = SettlePhase.Returned)
        refresh()
    }

    override fun markSettled(cash: Boolean) {
        val s = settle ?: return
        val amount = parseAmount(s.amountText) ?: s.transfer.amountPaise
        repo.recordSettlement(groupId, s.transfer.from, s.transfer.to, amount)
        val who = if (s.transfer.mine) s.transfer.toName else s.transfer.fromName
        toast = "${who.replaceFirstChar { it.uppercase() }} is settled"
        settle = null
        launchedAt = null
        refresh()
    }

    override fun notThrough() { settle = settle?.copy(phase = SettlePhase.Ready); launchedAt = null; refresh() }

    override fun remind(t: TransferRow) {
        val g = repo.groups().firstOrNull { it.group.id == groupId } ?: return
        share("Hey, ${Fmt.whole(t.amountPaise)} for the ${g.group.name}. My UPI: $MY_UPI_PLACEHOLDER")
    }

    companion object {
        fun parseAmount(text: String): Long? {
            val clean = text.replace("₹", "").replace(",", "").trim()
            val whole = clean.substringBefore('.').toLongOrNull() ?: return null
            val frac = clean.substringAfter('.', "").take(2).padEnd(2, '0').toLongOrNull() ?: 0
            return (whole * 100 + frac).takeIf { it > 0 }
        }
    }
}
