package app.ledgerline.ui.screens.bills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import app.ledgerline.core.money.Schedule
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.EmptyLine
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.Stamp
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.components.initials
import app.ledgerline.ui.components.screenScroll
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.screens.forms.FormActions
import app.ledgerline.ui.screens.forms.FormHost
import app.ledgerline.ui.screens.forms.FormSheet
import app.ledgerline.ui.screens.forms.FormState
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space
import kotlinx.coroutines.CoroutineScope

/** One bill or autopay as the list draws it. */
data class BillRow(val id: String, val name: String, val amountPaise: Long, val line: String, val autopay: Boolean)

sealed interface BillsUiState {
    data object Loading : BillsUiState
    data class Content(
        val rows: List<BillRow>,
        /** Due before the next income: what today's number already holds back. */
        val beforeIncomePaise: Long,
        val incomeLabel: String?,
        val form: FormState? = null,
        val toast: String? = null,
    ) : BillsUiState
}

interface BillsActions : FormActions {
    fun back() {}
    fun addBill() {}
    fun editBill(id: String) {}
}

/** Bills and autopay (Settings › Bills): every regular payment that is set aside before today's number. */
class BillsPresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<BillsUiState>(repo, scope, BillsUiState.Loading), BillsActions {
    private var toast: String? = null
    val forms = FormHost(repo, scope, ::refresh) { toast = it }

    override fun errorState(e: Throwable) = BillsUiState.Content(emptyList(), 0, null, forms.state, e.message)

    override fun build(): BillsUiState {
        val today = repo.today()
        val accounts = repo.accounts().associateBy { it.id }
        val rows = repo.inputs().bills.filter { it.active }.map { b ->
            val next = b.schedule.next(today.date)
            val every = when (val s = b.schedule) {
                is Schedule.Monthly -> "Monthly on the ${ordinal(s.dayOfMonth)}"
                is Schedule.Weekly -> "Weekly"
                is Schedule.Fortnightly -> "Every 2 weeks"
                is Schedule.Yearly -> "Yearly"
                is Schedule.Once -> "Once"
            }
            val parts = listOfNotNull(every, next?.let { "next ${Fmt.shortDate(it)}" }, b.accountId?.let { accounts[it]?.name?.substringBefore(' ') }, if (b.autopay) "autopay" else null)
            BillRow(b.id, b.name, b.amountPaise, parts.joinToString(" · "), b.autopay)
        }.sortedBy { r -> repo.inputs().bills.first { it.id == r.id }.schedule.next(today.date) ?: today.date }
        return BillsUiState.Content(rows, today.billsBeforeIncomePaise, today.nextIncome?.let { Fmt.shortDate(it.date) }, forms.state, toast)
    }

    override fun addBill() = forms.openBill()
    override fun editBill(id: String) = forms.openBill(id)
    override fun editForm(f: FormState) = forms.editForm(f)
    override fun saveForm() = forms.saveForm()
    override fun deleteForm() = forms.deleteForm()
    override fun closeForm() = forms.closeForm()
    fun clearToast() { toast = null; refresh() }

    private fun ordinal(n: Int) = "$n" + when { n in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }
}

@Composable
fun BillsScreen(state: BillsUiState, actions: BillsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(screenScroll())) {
            Header("Bills and autopay", onBack = actions::back) { TextAction("+ Add", actions::addBill) }
            when (state) {
                BillsUiState.Loading -> { Spacer(Modifier.height(30.dp)); Rule(); repeat(4) { EmptyLine(height = 72.dp) } }
                is BillsUiState.Content -> {
                    Spacer(Modifier.height(16.dp))
                    if (state.rows.isEmpty()) {
                        EmptyState("No bills yet", "Add rent, phone, subscriptions and autopays. I hold their money back before working out what's safe to spend.", action = "Add a bill", onAction = actions::addBill, primary = true)
                    } else {
                        Text(
                            if (state.incomeLabel != null) "${Fmt.whole(state.beforeIncomePaise)} is due before ${state.incomeLabel}, and already set aside in today's number."
                            else "${Fmt.whole(state.beforeIncomePaise)} is due before month end, and already set aside in today's number.",
                            style = t.body.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin),
                        )
                        Spacer(Modifier.height(20.dp))
                        Caps("Every month and week")
                        Spacer(Modifier.height(4.dp))
                        Rule()
                        state.rows.forEach { r ->
                            Row(Modifier.fillMaxWidth().clickable { actions.editBill(r.id) }.heightIn(min = 72.dp).padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                                Stamp(initials(r.name))
                                Spacer(Modifier.width(12.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(r.name, style = t.subtitle)
                                    Text(r.line, style = t.label, maxLines = 2)
                                }
                                Spacer(Modifier.width(8.dp))
                                Text(Fmt.money(r.amountPaise), style = t.num)
                            }
                            Rule()
                        }
                    }
                    Spacer(Modifier.height(40.dp))
                }
            }
        }
        FormSheet((state as? BillsUiState.Content)?.form, actions)
    }
}
