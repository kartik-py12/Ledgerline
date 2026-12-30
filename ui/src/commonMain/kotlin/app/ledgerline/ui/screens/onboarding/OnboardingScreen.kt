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
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.HighlightText
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.data.Permission
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class OnboardingStep(val progress: Int) { Welcome(1), Income(2), Accessibility(3), Notifications(4), Battery(5), Gmail(6), Pair(6), Done(6) }

enum class PairPhase { Waiting, Paired }

data class OnboardingUiState(
    val step: OnboardingStep,
    val granted: Set<Permission> = emptySet(),
    /** The owner came back from system settings without turning it on. */
    val denied: Boolean = false,
    val incomeAmount: String = "25,000",
    val incomeDay: String = "1",
    val pairCode: String = "482 913",
    val pair: PairPhase = PairPhase.Waiting,
    val macName: String = "Kartik's MacBook Air",
)

interface OnboardingActions {
    fun next() {}
    fun skip() {}
    fun openSystemSettings(p: Permission) {}
    fun continueAnyway() {}
    fun editIncome(amount: String, day: String) {}
}

/**
 * First-run flow. The Android app calls [onPermissionResult] when the owner returns from the system
 * settings screen; granted steps auto-advance after 600 ms (the host waits, then calls [next]).
 */
class OnboardingPresenter(start: OnboardingStep = OnboardingStep.Welcome, private val openSettings: (Permission) -> Unit = {}) : OnboardingActions {
    private val _state = MutableStateFlow(OnboardingUiState(start))
    val state: StateFlow<OnboardingUiState> = _state.asStateFlow()

    override fun next() {
        val s = _state.value
        val nextStep = OnboardingStep.entries.getOrNull(s.step.ordinal + 1) ?: OnboardingStep.Done
        _state.value = s.copy(step = nextStep, denied = false)
    }

    override fun skip() { _state.value = _state.value.copy(step = OnboardingStep.Done, denied = false) }
    override fun continueAnyway() = next()
    override fun openSystemSettings(p: Permission) = openSettings(p)
    override fun editIncome(amount: String, day: String) { _state.value = _state.value.copy(incomeAmount = amount, incomeDay = day) }

    fun onPermissionResult(p: Permission, granted: Boolean) {
        val s = _state.value
        _state.value = if (granted) s.copy(granted = s.granted + p, denied = false) else s.copy(granted = s.granted - p, denied = true)
    }

    fun onPaired(macName: String) { _state.value = _state.value.copy(pair = PairPhase.Paired, macName = macName) }
}

@Composable
fun OnboardingScreen(s: OnboardingUiState, actions: OnboardingActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxSize().padding(horizontal = Space.margin)) {
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(6) { i -> Box(Modifier.weight(1f).height(4.dp).background(if (i < s.step.progress) c.ink else c.rule)) }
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
                }
                OnboardingStep.Income -> {
                    Text("When does money come in?", style = t.display)
                    Spacer(Modifier.height(12.dp))
                    Text("Your stipend or salary. I plan each day's room until the next one lands.", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(24.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        InputBox("₹", s.incomeAmount, { actions.editIncome(it, s.incomeDay) }, Modifier.weight(1.4f))
                        InputBox("on the", s.incomeDay, { actions.editIncome(s.incomeAmount, it) }, Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text("₹${s.incomeAmount} on the ${s.incomeDay}${suffix(s.incomeDay)} of each month", style = t.label)
                }
                OnboardingStep.Accessibility -> PermissionStep(
                    s, Permission.ACCESSIBILITY, "Let me read payment screens",
                    "When a UPI or bank app shows a payment, I read the amount and payee from the screen. Never passwords, never other apps.",
                    listOf("Slice", "PhonePe", "Google Pay", "Paytm", "YONO SBI", "BHIM"), null, "Open accessibility settings", actions,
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
                    Text("Optional. I read only bank and card alert emails (read-only), to fill gaps and match payments by UTR.", style = t.body.copy(color = c.ink2))
                }
                OnboardingStep.Pair -> {
                    Text("Pair with your Mac", style = t.display)
                    Spacer(Modifier.height(12.dp))
                    Text("Optional. Your Mac runs the assistant for spoken answers and written insights. On the Mac run wristline pair and type this code:", style = t.body.copy(color = c.ink2))
                    Spacer(Modifier.height(24.dp))
                    Text(s.pairCode, style = t.numL.copy(fontSize = t.numL.fontSize * 1.4f))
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
            OnboardingStep.Income -> LButton("Add", actions::next, Modifier.fillMaxWidth())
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
}

private fun suffix(d: String) = when (d.toIntOrNull()) { 1, 21, 31 -> "st"; 2, 22 -> "nd"; 3, 23 -> "rd"; else -> "th" }

@Composable
private fun InputBox(prefix: String, value: String, onChange: (String) -> Unit, modifier: Modifier) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(modifier.height(56.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, c.rule2, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(prefix, style = t.label)
        Spacer(Modifier.width(8.dp))
        BasicTextField(value, onChange, textStyle = t.num, singleLine = true, cursorBrush = SolidColor(c.ink), modifier = Modifier.weight(1f))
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
