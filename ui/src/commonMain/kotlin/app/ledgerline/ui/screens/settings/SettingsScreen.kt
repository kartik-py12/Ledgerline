package app.ledgerline.ui.screens.settings

import app.ledgerline.ui.screens.forms.FormActions
import app.ledgerline.ui.screens.forms.FormHost
import app.ledgerline.ui.screens.forms.FormSheet
import app.ledgerline.ui.screens.forms.FormState

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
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
import androidx.compose.ui.unit.dp
import app.ledgerline.core.money.Schedule
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.G
import app.ledgerline.ui.components.Glyph
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.Sheet
import app.ledgerline.ui.components.Toggle
import app.ledgerline.ui.data.ForgetReceipt
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.HubStatus
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.Chips
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space
import kotlinx.coroutines.CoroutineScope

/** One settings row: a value on the right, a toggle, or a chevron. */
data class SettingRow(val key: String, val title: String, val value: String? = null, val toggle: Boolean? = null, val danger: Boolean = false, val chevron: Boolean = true)
data class SettingGroup(val title: String, val rows: List<SettingRow>)

enum class SettingsSheet { None, TurnOffMac, Receipt }

data class SettingsUiState(
    val groups: List<SettingGroup>, val sheet: SettingsSheet, val receipt: ForgetReceipt?, val macName: String, val form: FormState? = null, val toast: String? = null,
    /** Mac AI is off but the Mac hasn't confirmed deleting its copy yet. */
    val forgetPending: Boolean = false,
)

interface SettingsActions : FormActions {
    fun back() {}
    fun open(key: String) {}
    fun toggle(key: String, on: Boolean) {}
    fun closeSheet() {}
    fun confirmTurnOff() {}
}

class SettingsPresenter(repo: LedgerRepository, scope: CoroutineScope) :
    Presenter<SettingsUiState>(repo, scope, SettingsUiState(emptyList(), SettingsSheet.None, null, "")), SettingsActions {
    private var sheet = SettingsSheet.None
    private var toast: String? = null
    val forms = FormHost(repo, scope, ::refresh) { toast = it }
    override fun editForm(f: FormState) = forms.editForm(f)
    override fun saveForm() = forms.saveForm()
    override fun closeForm() = forms.closeForm()
    fun clearToast() { toast = null; refresh() }

    override fun errorState(e: Throwable) = SettingsUiState(emptyList(), SettingsSheet.None, null, "")

    override fun build(): SettingsUiState {
        val inputs = repo.inputs()
        val s = repo.settings()
        val hub = repo.hub()
        val income = inputs.incomes.firstOrNull()
        val incomeText = income?.let { i ->
            Fmt.whole(i.amountPaise) + when (val sc = i.schedule) {
                is Schedule.Monthly -> " on the ${ordinal(sc.dayOfMonth)}"
                is Schedule.Weekly -> " weekly"
                is Schedule.Fortnightly -> " every 2 weeks"
                else -> ""
            }
        } ?: "Not set"
        val macOn = hub.state != HubState.OFF && hub.state != HubState.NOT_SET_UP
        val groups = listOf(
            SettingGroup("Money", listOf(
                SettingRow("income", "Income", incomeText),
                SettingRow("buffer", "Safety buffer", Fmt.whole(inputs.settings.safetyBufferPaise)),
                SettingRow("bills", "Bills and autopay", if (inputs.bills.isEmpty()) "None yet" else "${inputs.bills.size}"),
                SettingRow("accounts", "Accounts", "${repo.accounts().count { !it.archived }}"),
                SettingRow("budgets", "Category budgets", "${inputs.categories.count { (it.monthlyBudgetPaise ?: 0) > 0 }}"),
            )),
            SettingGroup("Capture", listOf(
                SettingRow("capture", "Capture status", Chips.capture(repo.capture(), repo.now()).text),
                SettingRow("quiet", "Quiet apps", "${repo.capture().state.quietApps.size}"),
                SettingRow("gmail", "Gmail", if (repo.permissions().any { it.permission.name == "GMAIL" && it.granted }) "Connected" else "Not connected"),
                SettingRow("permissions", "Permissions", "${repo.permissions().count { it.granted }} of ${repo.permissions().size} on"),
            )),
            SettingGroup("Nightly balance check", buildList {
                add(SettingRow("check", "Remind me every night", toggle = s.balanceCheck, chevron = false))
                val muted = repo.permissions().any { it.permission.name == "POST_NOTIFICATIONS" && !it.granted }
                if (s.balanceCheck) add(SettingRow("checktime", "Time", Fmt.clock(s.balanceCheckMinute) + if (muted) " · notifications are off" else ""))
            }),
            SettingGroup("Mac AI", buildList {
                add(SettingRow("mac", "Status", Chips.hub(hub)?.text ?: when {
                    hub.state == HubState.OFF && hub.forgetPending -> "Off · waiting to delete the Mac's copy"
                    hub.state == HubState.OFF -> "Off"
                    else -> "Not set up"
                }))
                add(SettingRow("relay", "Relay", toggle = s.relayAllowed, chevron = false))
                add(SettingRow("voice", "Voice", if (hub.state == HubState.DEGRADED_VOICE) "On this phone" else "Deepgram on Mac"))
                add(SettingRow("speak", "Speak answers", toggle = s.speakAnswers, chevron = false))
                when {
                    macOn -> add(SettingRow("turnoff", "Turn off Mac AI", danger = true, chevron = false))
                    hub.state == HubState.OFF -> add(SettingRow("turnon", "Turn on Mac AI", chevron = false))
                    else -> add(SettingRow("pair", "Pair with your Mac"))
                }
            }),
            SettingGroup("Watch", listOf(SettingRow("watch", "Galaxy Watch7", if (s.watchConnected) "Connected · synced ${Fmt.time(repo.now())}" else "Not connected"))),
            SettingGroup("Display", listOf(SettingRow("motion", "Reduce motion", toggle = s.reducedMotion, chevron = false), SettingRow("lock", "App lock", toggle = s.appLock, chevron = false))),
            SettingGroup("Data", listOf(
                SettingRow("export", "Export backup"),
                SettingRow("rebuild", "Rebuild ledger from evidence"),
                SettingRow("about", "About and licences", "v0.1"),
            )),
        )
        return SettingsUiState(groups, sheet, hub.receipt, hub.macName, forms.state, toast, forgetPending = hub.state == HubState.OFF && hub.forgetPending)
    }

    private fun ordinal(n: Int) = "$n" + when { n in 11..13 -> "th"; n % 10 == 1 -> "st"; n % 10 == 2 -> "nd"; n % 10 == 3 -> "rd"; else -> "th" }

    override fun open(key: String) {
        when (key) {
            "turnoff" -> { sheet = SettingsSheet.TurnOffMac; refresh() }
            "turnon" -> { repo.turnOnMacAi(); toast = "Mac AI is on. Your Mac gets a fresh copy on the next sync."; refresh() }
            "income" -> forms.openIncome()
        }
    }
    override fun closeSheet() { sheet = SettingsSheet.None; refresh() }
    override fun toggle(key: String, on: Boolean) {
        val s = repo.settings()
        repo.updateSettings(when (key) { "relay" -> s.copy(relayAllowed = on); "speak" -> s.copy(speakAnswers = on); "motion" -> s.copy(reducedMotion = on); "lock" -> s.copy(appLock = on); "check" -> s.copy(balanceCheck = on); else -> s })
    }
    fun setCheckTime(minuteOfDay: Int) { repo.updateSettings(repo.settings().copy(balanceCheckMinute = minuteOfDay)); refresh() }
    override fun confirmTurnOff() {
        // The hub wipes Ledgerline's folder (WRISTLINE_APP_DATA) and replies ledger.forgotten; the fake answers at once.
        repo.turnOffMacAi()
        sheet = SettingsSheet.Receipt
        refresh()
    }
}

@Composable
fun SettingsScreen(state: SettingsUiState, actions: SettingsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
            Header("Settings", onBack = actions::back)
            state.groups.forEach { g ->
                Spacer(Modifier.height(26.dp))
                Caps(g.title)
                Spacer(Modifier.height(4.dp))
                Rule()
                g.rows.forEach { r ->
                    Row(
                        Modifier.fillMaxWidth().clickable { if (r.toggle != null) actions.toggle(r.key, !r.toggle) else actions.open(r.key) }.heightIn(min = 56.dp).padding(horizontal = Space.margin, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(r.title, style = t.body.copy(color = if (r.danger) c.tangerineInk else c.ink), modifier = Modifier.weight(1f))
                        if (r.value != null) Text(r.value, style = t.label, maxLines = 1)
                        if (r.toggle != null) Toggle(r.toggle, { actions.toggle(r.key, it) })
                        else if (r.chevron) { Spacer(Modifier.width(8.dp)); Glyph(G.Chevron, size = 16.dp, color = c.ink3) }
                    }
                    Rule()
                }
            }
            Spacer(Modifier.height(48.dp))
        }
        SettingsSheets(state, actions)
        FormSheet(state.form, actions)
    }
}

@Composable
private fun BoxScope.SettingsSheets(state: SettingsUiState, actions: SettingsActions) {
    val t = Ledger.type
    val c = Ledger.colors
    when (state.sheet) {
        SettingsSheet.None -> {}
        SettingsSheet.TurnOffMac -> Sheet(actions::closeSheet, title = "Turn off Mac AI?") {
            Text("This deletes Ledgerline's copy on ${state.macName} (ledger, notes, transcripts). Your phone keeps everything, and capture, goals and plans keep working.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin))
            Spacer(Modifier.height(18.dp))
            LButton("Turn off and delete", actions::confirmTurnOff, Modifier.fillMaxWidth().padding(horizontal = Space.margin), kind = app.ledgerline.ui.components.ButtonKind.Alert)
            Spacer(Modifier.height(8.dp))
            LButton("Keep it on", actions::closeSheet, Modifier.fillMaxWidth().padding(horizontal = Space.margin), kind = app.ledgerline.ui.components.ButtonKind.Outline)
        }
        SettingsSheet.Receipt -> if (state.receipt == null && state.forgetPending) Sheet(actions::closeSheet, title = "Waiting to delete the Mac's copy") {
            Text("Mac AI is off: nothing more goes to ${state.macName}. Its copy is deleted the next time it's reachable, and you'll see what was deleted here.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin))
            Spacer(Modifier.height(18.dp))
            LButton("Done", actions::closeSheet, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
        } else Sheet(actions::closeSheet, title = "Deleted from your Mac") {
            val r = state.receipt
            Row(Modifier.padding(horizontal = Space.margin), verticalAlignment = Alignment.Top) {
                Box(Modifier.padding(top = 6.dp).size(10.dp).background(c.lime)); Spacer(Modifier.width(10.dp))
                Text(if (r != null) "Deleted ${r.files} files, ${Fmt.bytes(r.bytes)} from your Mac at ${Fmt.time(r.at)}. The key that sealed them is gone too." else "Deleted.", style = t.body)
            }
            Spacer(Modifier.height(18.dp))
            LButton("Done", actions::closeSheet, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
        }
    }
}

