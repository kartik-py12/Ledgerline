package app.ledgerline.ui.screens.onboarding

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import app.ledgerline.core.AccountKind
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.HighlightText
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.components.HighlightNumber
import app.ledgerline.ui.components.Tape
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.screens.forms.FormActions
import app.ledgerline.ui.screens.forms.FormHost
import app.ledgerline.ui.screens.forms.FormRules
import app.ledgerline.ui.screens.forms.FormSheet
import app.ledgerline.ui.screens.forms.FormState
import app.ledgerline.ui.screens.forms.IncomeFields
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** First-run steps. [progress] lights that many of the [SEGMENTS] bar segments; Done keeps the bar full. */
enum class OnboardingStep(val progress: Int) { Welcome(1), Income(2), Accounts(3), Accessibility(4), Notifications(5), Battery(6), Gmail(7), Pair(8), Done(8) }

const val SEGMENTS = 8

enum class PairPhase { Waiting, Paired }

/** An account as the Accounts step lists it. */
data class SetupAccount(val id: String, val name: String, val line: String)

data class OnboardingUiState(
    val step: OnboardingStep,
    val granted: Set<Permission> = emptySet(),
    /** The owner came back from system settings without turning it on. */
    val denied: Boolean = false,
    /** The Income step's fields (the same form as Settings › Income). */
    val income: FormState.Income? = null,
    val accounts: List<SetupAccount> = emptyList(),
    /** The account sheet on the Accounts step. */
    val form: FormState? = null,
    val pairCode: String = "482 913",
    val pair: PairPhase = PairPhase.Waiting,
    val macName: String = "Kartik's MacBook Air",
)

interface OnboardingActions : FormActions {
    fun next() {}
    fun skip() {}
    fun openSystemSettings(p: Permission) {}
    fun continueAnyway() {}
    fun editIncome(f: FormState.Income) {}
    fun addAccount() {}
    fun editAccount(id: String) {}
    fun copy(text: String) {}
}

/**
 * First-run flow. Income and Accounts write the owner's money facts through [repo] (the same forms as
 * Settings and Accounts), so a real install has a number on Today when setup ends. The Android app calls
 * [onPermissionResult] when the owner returns from system settings; granted steps auto-advance after
 * 600 ms (the host waits, then calls [next]).
 */
class OnboardingPresenter(
    start: OnboardingStep = OnboardingStep.Welcome,
    private val openSettings: (Permission) -> Unit = {},
    private val repo: LedgerRepository? = null,
    /** Runs the ledger writes; the app passes its composition scope (previews and tests run them at once). */
    scope: CoroutineScope = CoroutineScope(Dispatchers.Unconfined),
) : OnboardingActions {
    private var step = start
    private var granted = emptySet<Permission>()
    private var denied = false
    private var pair = PairPhase.Waiting
    private var macName = "Kartik's MacBook Air"
    private val incomeHost: FormHost? = repo?.let { FormHost(it, scope, ::publish) }
    private val accountHost: FormHost? = repo?.let { FormHost(it, scope, ::publish) }
    private val _state = MutableStateFlow(OnboardingUiState(start))
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    init { enter(start) }

    private fun publish() {
        val r = repo
        _state.value = OnboardingUiState(
            step, granted, denied,
            income = incomeHost?.state as? FormState.Income,
            accounts = r?.accounts().orEmpty().filterNot { it.archived }.map { a ->
                val bal = r?.balances()?.get(a.id) ?: 0L
                SetupAccount(a.id, a.name, listOfNotNull(FormRules.kindLabel(a.kind.name.lowercase()).takeIf { it != a.name }, a.last4?.let { "XX$it" }, if (a.kind == AccountKind.CARD) "${Fmt.whole(-bal)} due" else Fmt.whole(bal), "Set aside".takeIf { !a.spendable && a.kind != AccountKind.CARD }).joinToString(" · "))
            },
            form = accountHost?.state,
            pair = pair, macName = macName,
        )
    }

    private fun enter(s: OnboardingStep) {
        step = s
        denied = false
        if (s == OnboardingStep.Income) incomeHost?.openIncome()
        publish()
    }

    override fun next() {
        if (step == OnboardingStep.Income && incomeHost != null) {
            // "Add" saves the income; a field error (typed or from the ledger) keeps the step open with the
            // message under the field, and the step moves on once the ledger has it.
            val at = step
            incomeHost.saveForm { if (step == at) advance() }
            return
        }
        advance()
    }

    private fun advance() {
        enter(OnboardingStep.entries.getOrNull(step.ordinal + 1) ?: OnboardingStep.Done)
    }

    override fun skip() { enter(OnboardingStep.Done) }
    override fun continueAnyway() = next()
    override fun openSystemSettings(p: Permission) = openSettings(p)
    override fun editIncome(f: FormState.Income) { incomeHost?.editForm(f) }
    override fun addAccount() { accountHost?.openAccount() }
    override fun editAccount(id: String) { accountHost?.openAccount(id) }
    override fun editForm(f: FormState) { accountHost?.editForm(f) }
    override fun saveForm() { accountHost?.saveForm() }
    override fun deleteForm() { accountHost?.deleteForm() }
    override fun closeForm() { accountHost?.closeForm() }

    fun onPermissionResult(p: Permission, ok: Boolean) {
        if (ok) { granted = granted + p; denied = false } else { granted = granted - p; denied = true }
        publish()
    }

    fun onPaired(name: String) { pair = PairPhase.Paired; macName = name; publish() }
}

@Composable
fun OnboardingScreen(s: OnboardingUiState, actions: OnboardingActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().padding(horizontal = Space.margin)) {
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(SEGMENTS) { i -> Box(Modifier.weight(1f).height(4.dp).background(if (i < s.step.progress) c.ink else c.rule)) }
            }
            Spacer(Modifier.width(14.dp))
            if (s.step != OnboardingStep.Done) TextAction("Skip", actions::skip, color = c.ink2) else Spacer(Modifier.width(40.dp))
        }
        Spacer(Modifier.height(48.dp))
        Column(Modifier.weight(1f)) {
            when (s.step) {
                OnboardingStep.Welcome -> {
                    Text("LEDGERLINE", style = t.caps)
                    Spacer(Modifier.height(14.dp))
                    Text("Know what's safe to spend, every day.", style = t.display.copy(fontSize = t.display.fontSize * 1.1f, lineHeight = t.display.lineHeight * 1.1f))
                    Spacer(Modifier.height(16.dp))
                    Text("Ledgerline reads your payments on this phone and works out today's number. Nothing leaves the phone unless you connect your Mac.", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(36.dp))
                    MiniToday()
                }
                OnboardingStep.Income -> {
                    Text("When does money come in?", style = t.display)
                    Spacer(Modifier.height(12.dp))
                    Text("Your stipend or salary. I plan each day's room until the next one lands.", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(18.dp))
                    val f = s.income
                    if (f != null) Column(Modifier.bleed()) { IncomeFields(f, object : FormActions { override fun editForm(f: FormState) { if (f is FormState.Income) actions.editIncome(f) } }) }
                    else Text("Add it later in Settings › Income.", style = t.label)
                }
                OnboardingStep.Accounts -> {
                    Text("Where does your money sit?", style = t.display)
                    Spacer(Modifier.height(12.dp))
                    Text("Add the accounts you pay from, with today's balance. The last 4 digits help me match bank messages.", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(18.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
                    s.accounts.forEach { a ->
                        Row(Modifier.fillMaxWidth().clickable { actions.editAccount(a.id) }.padding(vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).background(c.lime)); Spacer(Modifier.width(10.dp))
                            Column(Modifier.weight(1f)) { Text(a.name, style = t.subtitle); Text(a.line, style = t.label) }
                        }
                        Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
                    }
                    Spacer(Modifier.height(12.dp))
                    LButton(if (s.accounts.isEmpty()) "Add an account" else "Add another", actions::addAccount, kind = ButtonKind.Outline, compact = true)
                    if (s.accounts.isEmpty()) { Spacer(Modifier.height(10.dp)); Text("Slice, a bank account, a wallet, cash: each one you add makes today's number truer.", style = t.label) }
                }
                OnboardingStep.Accessibility -> PermissionStep(
                    s, Permission.ACCESSIBILITY, "Let me read payment screens",
                    "When a UPI or bank app shows a payment, I read the amount and payee from the screen. If the app hides its text I read a picture of that screen here on the phone and drop it at once. Never passwords, never other apps.",
                    listOf("Slice", "PhonePe", "Google Pay", "Paytm", "BHIM"), null, "Open accessibility settings", actions,
                )
                OnboardingStep.Notifications -> PermissionStep(
                    s, Permission.NOTIFICATIONS, "Let me see bank pings",
                    "Bank and UPI notifications confirm what the screen saw, and catch payments made outside the apps, like autopay and card swipes.",
                    emptyList(), null, "Open notification access", actions,
                )
                OnboardingStep.Battery -> PermissionStep(
                    s, Permission.BATTERY, "Keep me awake",
                    "Samsung puts apps to sleep. Add Ledgerline to Never sleeping apps so no payment is missed.",
                    emptyList(), listOf("Settings › Battery › Background usage limits", "Never sleeping apps", "Add Ledgerline"), "Open battery settings", actions,
                )
                OnboardingStep.Gmail -> {
                    Text("Catch up from bank emails", style = t.display)
                    Spacer(Modifier.height(12.dp))
                    Text("Optional. I read only bank and card alert emails, read only, to fill gaps and match payments by UTR.", style = t.body.copy(color = c.ink2))
                }
                OnboardingStep.Pair -> {
                    Text("Pair with your Mac", style = t.display)
                    Spacer(Modifier.height(12.dp))
                    Text("Optional. Your Mac runs the assistant for spoken answers and written insights. On the Mac run:", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(12.dp))
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.paper2).padding(start = 14.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("wristline pair", style = t.numS.copy(color = c.ink), modifier = Modifier.weight(1f).padding(vertical = 14.dp))
                        TextAction("Copy", { actions.copy("wristline pair") })
                    }
                    Spacer(Modifier.height(16.dp))
                    Text("Then type this code on the Mac:", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(8.dp))
                    Text(s.pairCode, style = t.numL.copy(fontSize = t.numL.fontSize * 1.4f, lineHeight = t.numL.lineHeight * 1.4f))
                    Spacer(Modifier.height(16.dp))
                    if (s.pair == PairPhase.Paired) Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.size(10.dp).background(c.lime)); Spacer(Modifier.width(10.dp)); Text("Paired with ${s.macName}", style = t.body)
                    } else Text("Waiting for your Mac…", style = t.label)
                }
                OnboardingStep.Done -> {
                    HighlightText("You're set.", t.display.copy(fontSize = t.display.fontSize * 1.1f))
                    Spacer(Modifier.height(16.dp))
                    Text("Make a payment and watch it land here.", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(24.dp))
                    val total = listOf(Permission.ACCESSIBILITY, Permission.NOTIFICATIONS, Permission.BATTERY)
                    total.forEach { p ->
                        Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Box(Modifier.size(10.dp).let { if (p in s.granted) it.background(c.lime) else it.border(1.5.dp, c.rule2) }); Spacer(Modifier.width(10.dp))
                            Text(when (p) { Permission.ACCESSIBILITY -> "Screen reading"; Permission.NOTIFICATIONS -> "Bank notifications"; else -> "Never sleeping" } + if (p in s.granted) "" else " · off", style = t.body)
                        }
                    }
                }
            }
        }
        when (s.step) {
            OnboardingStep.Welcome -> LButton("Start", actions::next, Modifier.fillMaxWidth())
            OnboardingStep.Income -> LButton(if (s.income != null) "Add income" else "Next", actions::next, Modifier.fillMaxWidth())
            OnboardingStep.Accounts -> LButton(if (s.accounts.isEmpty()) "Not now" else "Continue", actions::next, Modifier.fillMaxWidth(), kind = if (s.accounts.isEmpty()) ButtonKind.Outline else ButtonKind.Primary)
            OnboardingStep.Gmail -> { LButton("Connect Gmail", actions::next, Modifier.fillMaxWidth()); Spacer(Modifier.height(8.dp)); LButton("Not now", actions::next, Modifier.fillMaxWidth(), kind = ButtonKind.Outline) }
            OnboardingStep.Pair -> LButton(if (s.pair == PairPhase.Paired) "Continue" else "Not now", actions::next, Modifier.fillMaxWidth(), kind = if (s.pair == PairPhase.Paired) ButtonKind.Primary else ButtonKind.Outline)
            OnboardingStep.Done -> LButton("Go to Today", actions::next, Modifier.fillMaxWidth())
            OnboardingStep.Accessibility, OnboardingStep.Notifications, OnboardingStep.Battery -> {
                val perm = when (s.step) { OnboardingStep.Accessibility -> Permission.ACCESSIBILITY; OnboardingStep.Notifications -> Permission.NOTIFICATIONS; else -> Permission.BATTERY }
                val label = when (s.step) { OnboardingStep.Accessibility -> "Open accessibility settings"; OnboardingStep.Notifications -> "Open notification access"; else -> "Open battery settings" }
                when {
                    perm in s.granted -> LButton("Continue", actions::next, Modifier.fillMaxWidth())
                    s.denied -> {}
                    else -> LButton(label, { actions.openSystemSettings(perm) }, Modifier.fillMaxWidth())
                }
            }
        }
        Spacer(Modifier.height(20.dp))
    }
    FormSheet(s.form, actions)
    }
}

/** Lets shared form fields (which carry the 20dp margin themselves) span the step's padded column. */
private fun Modifier.bleed(): Modifier = this.layout { m, c ->
    val pad = Space.margin.roundToPx()
    val p = m.measure(c.copy(minWidth = 0, maxWidth = c.maxWidth + 2 * pad))
    layout(c.maxWidth, p.height) { p.place(-pad, 0) }
}

/** A still, small Today: the payoff, shown on the welcome step (not interactive). */
@Composable
private fun MiniToday() {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxWidth().border(1.dp, c.rule, RoundedCornerShape(12.dp)).padding(18.dp).semantics(mergeDescendants = true) { contentDescription = "Example: safe to spend today, 484 rupees 59 paise" }) {
        Text("SAFE TO SPEND TODAY", style = t.caps)
        Spacer(Modifier.height(8.dp))
        HighlightNumber(484_59, t.display)
        Spacer(Modifier.height(12.dp))
        Tape(194_00, 484_59, 50_00, planLabel = "₹484.59")
        Row { Text("Spent ", style = t.label); Text("₹194", style = t.numS.copy(color = c.ink)); Spacer(Modifier.weight(1f)); Text("₹290.59", style = t.numS.copy(color = c.ink)); Text(" left", style = t.label) }
    }
}

@Composable
private fun androidx.compose.foundation.layout.ColumnScope.PermissionStep(
    s: OnboardingUiState, p: Permission, title: String, body: String, apps: List<String>, steps: List<String>?, button: String, actions: OnboardingActions,
) {
    val c = Ledger.colors
    val t = Ledger.type
    Text(title, style = t.display)
    Spacer(Modifier.height(12.dp))
    Text(body, style = t.body.copy(color = c.ink2))
    if (apps.isNotEmpty()) {
        Spacer(Modifier.height(24.dp))
        Text("READS", style = t.caps)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
        listOf("Amount and payee on a payment's result screen", "Which app showed it, and when", "UPI reference, to match the bank's message").forEach { line ->
            Row(Modifier.padding(vertical = 9.dp), verticalAlignment = Alignment.Top) { Box(Modifier.padding(top = 7.dp).size(8.dp).background(c.lime)); Spacer(Modifier.width(10.dp)); Text(line, style = t.body) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
        Spacer(Modifier.height(14.dp))
        Text("NEVER READS", style = t.caps)
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
        listOf("Passwords, PINs or OTP fields", "Chats, mail or any app not on the list", "Anything while capture is paused").forEach { line ->
            Row(Modifier.padding(vertical = 9.dp), verticalAlignment = Alignment.Top) { Box(Modifier.padding(top = 7.dp).size(8.dp).background(c.rule2)); Spacer(Modifier.width(10.dp)); Text(line, style = t.body) }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
        Spacer(Modifier.height(14.dp))
        Text("Apps: " + apps.joinToString(" · "), style = t.label)
    }
    if (steps != null) {
        Spacer(Modifier.height(18.dp))
        steps.forEachIndexed { i, st -> Row(Modifier.padding(vertical = 4.dp)) { Text("${i + 1}.", style = t.num, modifier = Modifier.width(28.dp)); Text(st, style = t.body) } }
    }
    Spacer(Modifier.height(28.dp))
    when {
        p in s.granted -> HighlightText("On", t.display.copy(fontSize = t.display.fontSize * 1.2f))
        s.denied -> {
            Box(Modifier.fillMaxWidth().height(2.dp).background(c.tangerine))
            Spacer(Modifier.height(10.dp))
            Text("Still off. Ledgerline works with fewer sources, but may miss payments.", style = t.body)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LButton("Try again", { actions.openSystemSettings(p) }, compact = true)
                LButton("Continue anyway", actions::continueAnyway, kind = ButtonKind.Outline, compact = true)
            }
        }
        else -> {}
    }
    Spacer(Modifier.weight(1f))
}
