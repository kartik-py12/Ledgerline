package app.ledgerline.ui.screens.accounts

import androidx.compose.foundation.clickable
import app.ledgerline.ui.screens.forms.FormActions
import app.ledgerline.ui.screens.forms.FormHost
import app.ledgerline.ui.screens.forms.FormSheet
import app.ledgerline.ui.screens.forms.FormState

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.ledgerline.core.AccountKind
import app.ledgerline.core.Source
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.EmptyLine
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.HighlightNumber
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.Stamp
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.state.RowContext
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space
import kotlinx.coroutines.CoroutineScope

data class AccountRow(
    val id: String,
    val stamp: String,
    val name: String,
    val line: String,
    val balancePaise: Long?,
    val spendable: Boolean,
    /** A card: its balance is what is owed. */
    val due: Boolean,
    /** Source letter to: seen in the last 7 days (true) / seen before (false) / never (absent). */
    val coverage: Map<Char, Boolean>,
    val note: String?,
)

sealed interface AccountsUiState {
    data object Loading : AccountsUiState
    data class Empty(val form: FormState? = null, val toast: String? = null) : AccountsUiState
    data class Content(
        val spendablePaise: Long,
        val rows: List<AccountRow>,
        val cashTracked: Boolean,
        val mismatch: String?,
        val footer: String,
        val form: FormState? = null,
        val toast: String? = null,
    ) : AccountsUiState
}

interface AccountsActions : FormActions {
    fun back() {}
    fun addAccount() {}
    fun editAccount(id: String) {}
    fun addCash() {}
    fun fixBalance() {}
}

class AccountsPresenter(repo: LedgerRepository, scope: CoroutineScope, private val mismatch: String? = null) :
    Presenter<AccountsUiState>(repo, scope, AccountsUiState.Loading), AccountsActions {
    private var toast: String? = null
    val forms = FormHost(repo, scope, ::refresh) { toast = it }
    override fun errorState(e: Throwable) = AccountsUiState.Empty(forms.state)

    override fun addAccount() = forms.openAccount()
    override fun editAccount(id: String) = forms.openAccount(id)
    override fun addCash() = forms.openAccount(kind = "cash", name = "Cash")
    override fun fixBalance() = forms.openBalance(repo.balanceGaps().keys.singleOrNull())
    override fun editForm(f: FormState) = forms.editForm(f)
    override fun saveForm() = forms.saveForm()
    override fun deleteForm() = forms.deleteForm()
    override fun closeForm() = forms.closeForm()
    fun clearToast() { toast = null; refresh() }

    override fun build(): AccountsUiState {
        val accounts = repo.accounts().filterNot { it.archived }
        if (accounts.isEmpty()) return AccountsUiState.Empty(forms.state, toast)
        val balances = repo.balances()
        val checks = repo.balanceChecks()
        val now = repo.now()
        val txns = repo.transactions()
        val rows = accounts.map { a ->
            val ev = txns.filter { it.accountId == a.id }.flatMap { repo.evidenceOf(it.id) }
            val cov = HashMap<Char, Boolean>()
            for (e in ev) {
                if (e.source == Source.MANUAL) continue
                val l = RowContext.letter(e.source)
                cov[l] = (cov[l] ?: false) || now - e.seenAt < 7 * 86_400_000L
            }
            val words = listOfNotNull(
                if ('S' in cov) "${a.name.substringBefore(' ')} app" else null,
                if ('N' in cov) "notifications" else null,
                if ('E' in cov) "email" else null,
                if ('B' in cov) "statement" else null,
            )
            AccountRow(
                a.id, if (a.kind == AccountKind.CASH) "₹" else a.name.split(' ').let { w -> if (w.size > 1) (w[0].take(1) + w[1].take(1)) else a.name.take(2) }.uppercase(),
                a.name,
                listOfNotNull(a.last4?.let { "XX$it" }, words.joinToString(", ").ifEmpty { null },
                    checks[a.id]?.let { "balance read ${Fmt.shortDate(Fmt.date(it.at))}, ${Fmt.time(it.at)}" }).joinToString(" · "),
                balances[a.id], a.spendable, a.kind == AccountKind.CARD, cov,
                when {
                    a.kind == AccountKind.CARD -> "Card dues · not counted as spendable"
                    !a.spendable -> "Set aside · not counted as spendable"
                    a.kind == AccountKind.CASH -> "Cash · add spends by voice or quick add"
                    'B' !in cov -> "No statement link"
                    else -> null
                },
            )
        }
        val lastStatement = txns.flatMap { repo.evidenceOf(it.id) }.filter { it.source == Source.ACCOUNT_AGGREGATOR && it.seenAt <= now }.maxByOrNull { it.seenAt }
        val footer = "Balances are worked out from opening balance + every payment seen, and set right when I read one in the bank's own app." +
            (lastStatement?.let { " Last checked against a statement: ${it.accountHint?.let { h -> if (h.contains("5678")) "SBI" else "Slice" } ?: ""} ${Fmt.shortDate(Fmt.date(it.seenAt))}." } ?: "")
        return AccountsUiState.Content(
            spendablePaise = accounts.filter { it.spendable }.sumOf { balances[it.id] ?: 0 },
            rows = rows,
            cashTracked = accounts.any { it.kind == AccountKind.CASH },
            mismatch = mismatch ?: gapLine(accounts.associate { it.id to it.name }),
            footer = footer,
            form = forms.state,
            toast = toast,
        )
    }

    /** The bank's app and the payments seen don't agree: a payment may never have reached the ledger. */
    private fun gapLine(names: Map<String, String>): String? {
        val gaps = repo.balanceGaps().filterKeys { it in names }
        if (gaps.isEmpty()) return null
        return "Something may be missing. " + gaps.entries.joinToString(" ") { (id, gap) ->
            "${names[id]} holds ${Fmt.money(kotlin.math.abs(gap))} ${if (gap < 0) "less" else "more"} than the payments I saw add up to."
        }
    }
}

@Composable
fun AccountsScreen(state: AccountsUiState, actions: AccountsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
        Header("Accounts", onBack = actions::back) { if (state !is AccountsUiState.Loading) TextAction("+ Add", actions::addAccount) }
        when (state) {
            AccountsUiState.Loading -> { Spacer(Modifier.height(30.dp)); Rule(); repeat(4) { EmptyLine(height = 76.dp) } }
            is AccountsUiState.Empty -> EmptyState("No accounts yet", "Add the accounts you pay from. I only need a name and the last 4 digits to match payments.", action = "Add an account", onAction = actions::addAccount, primary = true)
            is AccountsUiState.Content -> {
                Spacer(Modifier.height(20.dp))
                Text("SPENDABLE NOW", style = t.caps, modifier = Modifier.padding(horizontal = Space.margin))
                Spacer(Modifier.height(6.dp))
                Box(Modifier.padding(horizontal = Space.margin)) { HighlightNumber(state.spendablePaise, t.display, showPaise = false) }
                Spacer(Modifier.height(20.dp))
                if (state.mismatch != null) {
                    Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(2.dp).background(c.tangerine))
                    Row(Modifier.padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(state.mismatch, style = t.body, modifier = Modifier.weight(1f))
                        TextAction("Check", actions::fixBalance)
                    }
                }
                Rule()
                state.rows.forEach { r ->
                    Row(Modifier.fillMaxWidth().clickable { actions.editAccount(r.id) }.heightIn(min = 76.dp).padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Stamp(r.stamp, mono = r.stamp == "₹")
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.name, style = t.subtitle)
                            Text(r.line, style = t.label, maxLines = 2)
                            if (r.note != null) Text(r.note, style = t.label.copy(color = c.ink2))
                        }
                        Spacer(Modifier.width(8.dp))
                        r.balancePaise?.let { b ->
                            if (!r.due) Text(Fmt.whole(b), style = if (r.spendable) t.num else t.num.copy(color = c.ink2))
                            else Column(horizontalAlignment = Alignment.End) { Text(Fmt.whole(-b), style = t.num.copy(color = c.ink2)); Text("due", style = t.label) }
                        }
                    }
                    Rule()
                }
                if (!state.cashTracked) {
                    Row(Modifier.fillMaxWidth().heightIn(min = 76.dp).padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Stamp("₹", mono = true)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) { Text("Cash", style = t.subtitle); Text("Not tracked yet", style = t.label) }
                        TextAction("Add", actions::addCash)
                    }
                    Rule()
                }
                Spacer(Modifier.height(32.dp))
                Caps("Source coverage")
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin)) {
                    Spacer(Modifier.weight(1f))
                    listOf('S', 'N', 'E', 'B').forEach { Text(it.toString(), style = t.numS, modifier = Modifier.width(32.dp), textAlign = TextAlign.Center) }
                }
                state.rows.filter { it.stamp != "₹" }.forEach { r ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(r.name, style = t.body, modifier = Modifier.weight(1f))
                        listOf('S', 'N', 'E', 'B').forEach { l ->
                            Box(Modifier.width(32.dp), contentAlignment = Alignment.Center) {
                                val seen = r.coverage[l]
                                Box(Modifier.size(14.dp).let { m -> if (seen == true) m.background(c.ink) else if (seen == false) m.background(c.ink3) else m.border(1.5.dp, c.rule2) })
                            }
                        }
                    }
                    Rule()
                }
                Spacer(Modifier.height(10.dp))
                Text("■ seen in the last 7 days   □ never", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
                Spacer(Modifier.height(8.dp))
                Text(state.footer, style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
                Spacer(Modifier.height(8.dp))
                Row(Modifier.padding(horizontal = Space.margin)) { TextAction("Fix a balance", actions::fixBalance, flushEnd = false, flushStart = true) }
                Spacer(Modifier.height(40.dp))
            }
        }
    }
    FormSheet(when (state) { is AccountsUiState.Content -> state.form; is AccountsUiState.Empty -> state.form; else -> null }, actions)
    }
}

