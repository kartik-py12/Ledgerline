package app.ledgerline.ui.screens.capture

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.ledgerline.core.CaptureMode
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.Chip
import app.ledgerline.ui.components.DotStyle
import app.ledgerline.ui.components.G
import app.ledgerline.ui.components.Glyph
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.HighlightText
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.Sheet
import app.ledgerline.ui.components.StatusDot
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.Chips
import app.ledgerline.ui.state.Presenter
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space
import kotlinx.coroutines.CoroutineScope

enum class PauseChoice(val label: String, val millis: Long?) { Min30("30 min", 30 * 60_000L), Hour1("1 hour", 60 * 60_000L), UntilResume("Until I resume", null) }

data class SourceRow(val name: String, val detail: String, val status: String, val dot: DotStyle, val action: String?)
data class QuietApp(val pkg: String, val label: String)

/** Apps the owner can mark quiet (never read). Package names match capture's screen rules. */
val KnownApps = listOf(
    QuietApp("indwin.c3.shareapp", "Slice"), QuietApp("com.phonepe.app", "PhonePe"),
    QuietApp("com.google.android.apps.nbu.paisa.user", "Google Pay"), QuietApp("net.one97.paytm", "Paytm"),
    QuietApp("in.org.npci.upiapp", "BHIM"),
    QuietApp("com.dreamplug.androidapp", "CRED"), QuietApp("com.mobikwik_new", "MobiKwik"),
)

sealed interface CaptureUiState {
    data object Loading : CaptureUiState
    data class Content(
        val capturing: Boolean,
        val stateWord: String,
        val summary: String,
        val pausedUntil: String?,
        val choice: PauseChoice,
        val sources: List<SourceRow>,
        val alerts: List<String>,
        val quiet: List<QuietApp>,
        val toast: String? = null,
        /** Capturing, but a required source is off: the hero says "Partly capturing" with a hollow stroke. */
        val partial: Boolean = false,
        /** Bank mode is on (screen reading off by the owner). Null: screen reading was never on, nothing to switch. */
        val bankMode: Boolean? = null,
        val quietSheet: Boolean = false,
        val quietChoices: List<QuietApp> = emptyList(),
    ) : CaptureUiState
}

interface CaptureActions {
    fun back() {}
    fun choose(c: PauseChoice) {}
    fun pause() {}
    fun resume() {}
    fun fixSource(name: String) {}
    fun addQuietApp() {}
    fun closeQuietSheet() {}
    fun makeQuiet(pkg: String) {}
    fun removeQuiet(pkg: String) {}
    fun addTile() {}
    fun addBankTile() {}
    fun bankMode(on: Boolean) {}
}

class CapturePresenter(repo: LedgerRepository, scope: CoroutineScope) : Presenter<CaptureUiState>(repo, scope, CaptureUiState.Loading), CaptureActions {
    private var choice = PauseChoice.Min30
    private var toast: String? = null
    private var quietSheet = false
    override fun errorState(e: Throwable) = CaptureUiState.Loading

    override fun build(): CaptureUiState {
        val now = repo.now()
        val cap = repo.capture()
        val mode = cap.state.effectiveMode(now)
        val capturing = mode == CaptureMode.On
        val lastPayment = repo.transactions().filter { it.occurredAt <= now }.maxOfOrNull { it.occurredAt }
        // One source list for the chip, this screen and Accounts' coverage grid (CaptureStatus.sources).
        val sources = cap.sources.map { s ->
            val name = when (s.key) {
                "ACCESSIBILITY" -> "Screen reading (accessibility)"
                "NOTIFICATION" -> "Notifications"
                "GMAIL" -> "Gmail"
                "ACCOUNT_AGGREGATOR" -> "Bank statements"
                else -> Chips.sourceName(s.key)
            }
            val detail = when (s.key) {
                "ACCESSIBILITY" -> "Slice, PhonePe, Google Pay, Paytm, BHIM"
                "NOTIFICATION" -> "Bank and UPI app pings · last ${Fmt.ago(s.lastSeenAt, now)}"
                "GMAIL" -> "Bank alert emails · checked ${s.lastSeenAt?.let { Fmt.time(it) } ?: "never"}"
                else -> "Statement lines · last ${s.lastSeenAt?.let { Fmt.shortDate(Fmt.date(it)) } ?: "never"}"
            }
            val required = s.key in Chips.required
            when {
                !s.permissionGranted && s.key == "ACCESSIBILITY" && cap.bankMode -> SourceRow(name, "Off: bank mode is on", "Off", DotStyle.Hollow, null)
                !s.permissionGranted && required -> SourceRow(name, "Off: Android turned it off after an update", "Off", DotStyle.Tangerine, "Fix")
                !s.permissionGranted -> SourceRow(name, "Not connected", "", DotStyle.Hollow, if (s.key == "GMAIL") "Set up" else null)
                !capturing -> SourceRow(name, detail, "Paused", DotStyle.Hollow, null)
                s.stale -> SourceRow(name, "Nothing seen ${Fmt.ago(s.lastSeenAt, now)}", "Quiet", DotStyle.TangerineRing, "Check")
                else -> SourceRow(name, detail, "On", DotStyle.Credit, null)
            }
        }
        val alerts = cap.ruleAlerts.map { "${it.app}'s payment screen may have changed: ${it.misses} of the last ${it.window} weren't read cleanly. I'm using the general reader meanwhile." } + listOfNotNull(cap.note)
        val quiet = cap.state.quietApps.sorted().map { QuietApp(it, appLabel(it)) }
        val connected = Chips.connected(cap)
        val off = Chips.degraded(cap)
        val last = "last payment seen ${lastPayment?.let { Fmt.time(it) } ?: "never"}"
        val summary = when {
            mode is CaptureMode.PausedUntil -> "Nothing is read until ${Fmt.time(mode.untilMillis)}"
            mode == CaptureMode.Off -> "Nothing is read until you resume"
            off != null -> "${Chips.healthyCount(cap)} of ${cap.sources.size} sources on · ${Chips.sourceName(off).lowercase()} off"
            else -> "${Chips.healthyCount(cap)} of ${cap.sources.size} sources on · $last"
        }
        return CaptureUiState.Content(
            capturing = capturing,
            stateWord = when {
                mode is CaptureMode.PausedUntil -> "Paused"
                mode == CaptureMode.Off -> "Off"
                off != null || connected.isEmpty() -> "Partly capturing"
                else -> "Capturing"
            },
            summary = summary,
            pausedUntil = Chips.pause(cap, now)?.label,
            choice = choice,
            sources = sources,
            alerts = alerts,
            quiet = quiet,
            toast = toast,
            partial = capturing && off != null,
            bankMode = when { cap.bankMode -> true; cap.sources.any { it.key == "ACCESSIBILITY" && it.permissionGranted } -> false; else -> null },
            quietSheet = quietSheet,
            quietChoices = if (quietSheet) KnownApps.filter { it.pkg !in cap.state.quietApps } else emptyList(),
        )
    }

    private fun appLabel(pkg: String) = KnownApps.firstOrNull { it.pkg == pkg }?.label ?: pkg.substringAfterLast('.').replaceFirstChar { c -> c.uppercase() }

    override fun choose(c: PauseChoice) { choice = c; refresh() }
    override fun pause() {
        repo.pauseCapture(choice.millis ?: (365L * 86_400_000L))
        toast = "Capture paused"
        refresh()
    }
    override fun resume() { repo.resumeCapture(); toast = "Capture is on again"; refresh() }
    override fun removeQuiet(pkg: String) { repo.setQuiet(pkg, false); toast = "${appLabel(pkg)} is read again"; refresh() }
    override fun addQuietApp() { quietSheet = true; refresh() }
    fun clearToast() { toast = null; refresh() }
    override fun closeQuietSheet() { quietSheet = false; refresh() }
    override fun makeQuiet(pkg: String) {
        repo.setQuiet(pkg, true); quietSheet = false
        toast = "${appLabel(pkg)} won't be read"; refresh()
    }
}

@Composable
fun CaptureScreen(state: CaptureUiState, actions: CaptureActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
        Header("Capture", onBack = actions::back)
        if (state !is CaptureUiState.Content) return@Column
        Spacer(Modifier.height(22.dp))
        Box(Modifier.padding(horizontal = Space.margin + 4.dp)) {
            HighlightText(state.stateWord, t.display.copy(fontSize = t.display.fontSize * 1.25f), stroke = if (state.capturing && !state.partial) c.lime else c.tangerine, hollow = state.partial)
        }
        Spacer(Modifier.height(6.dp))
        Text(state.summary, style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
        Spacer(Modifier.height(28.dp))
        Caps("Pause")
        Spacer(Modifier.height(10.dp))
        if (state.capturing) {
            Row(Modifier.padding(horizontal = Space.margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PauseChoice.entries.forEach { ch -> Chip(ch.label, ch == state.choice, { actions.choose(ch) }) }
            }
            Spacer(Modifier.height(12.dp))
            LButton("Pause capture", actions::pause, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
        } else {
            Text(state.pausedUntil ?: "Paused", style = t.subtitle, modifier = Modifier.padding(horizontal = Space.margin))
            Spacer(Modifier.height(12.dp))
            LButton("Resume now", actions::resume, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
        }
        Spacer(Modifier.height(8.dp))
        Text("While paused, nothing on screen or in notifications is read. Bank emails catch up later.", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
        if (state.bankMode != null) {
            Spacer(Modifier.height(32.dp))
            Caps("Bank mode", trailing = "+ Add tile", onTrailing = actions::addBankTile)
            Spacer(Modifier.height(10.dp))
            Text(
                if (state.bankMode) "Screen reading is off. Payments made now are picked up from notifications and email. Turn it back on when you're done."
                else "Some bank apps won't open while an app can read the screen. This turns screen reading off completely until you turn it on again.",
                style = t.label.copy(color = c.ink), modifier = Modifier.padding(horizontal = Space.margin),
            )
            Spacer(Modifier.height(12.dp))
            LButton(if (state.bankMode) "Turn screen reading on" else "Turn on bank mode", { actions.bankMode(!state.bankMode) }, Modifier.fillMaxWidth().padding(horizontal = Space.margin), kind = if (state.bankMode) ButtonKind.Primary else ButtonKind.Outline)
        }
        Spacer(Modifier.height(32.dp))
        Caps("Sources")
        Spacer(Modifier.height(6.dp))
        Rule()
        state.sources.forEach { s ->
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                StatusDot(s.dot)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(s.name, style = t.subtitle.copy(fontSize = t.body.fontSize))
                    Text(s.detail, style = t.label.copy(color = if (s.dot == DotStyle.Tangerine) c.tangerineInk else c.ink2), maxLines = 2)
                }
                Spacer(Modifier.width(8.dp))
                if (s.action != null) LButton(s.action, { actions.fixSource(s.name) }, kind = ButtonKind.Outline, compact = true)
                else Text(s.status, style = t.label.copy(color = c.ink, fontWeight = FontWeight.SemiBold))
            }
            Rule()
        }
        if (state.alerts.isNotEmpty()) {
            Spacer(Modifier.height(14.dp))
            state.alerts.forEach { a ->
                Row(Modifier.padding(horizontal = Space.margin, vertical = 6.dp)) {
                    Box(Modifier.padding(top = 6.dp).size(10.dp).background(c.tangerine)); Spacer(Modifier.width(10.dp))
                    Text(a, style = t.label.copy(color = c.ink))
                }
            }
        }
        Spacer(Modifier.height(32.dp))
        Caps("Quiet apps", trailing = "+ Add app", onTrailing = actions::addQuietApp)
        Spacer(Modifier.height(4.dp))
        Rule()
        state.quiet.forEach { q ->
            Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(q.label, style = t.body); Text(q.pkg, style = t.numS) }
                TextAction("Remove", { actions.removeQuiet(q.pkg) }, color = c.ink2, flushEnd = true)
            }
            Rule()
        }
        Spacer(Modifier.height(8.dp))
        Text("Ledgerline never reads password fields or apps on this list.", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
        Spacer(Modifier.height(32.dp))
        Caps("Quick Settings tile")
        Spacer(Modifier.height(12.dp))
        Row(Modifier.padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
            TilePreview(state.capturing)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f)) {
                Text("Add it to Quick Settings to pause in one tap.", style = t.label.copy(color = c.ink))
                Spacer(Modifier.height(8.dp))
                LButton("Add tile", actions::addTile, kind = ButtonKind.Outline, compact = true)
            }
        }
        Spacer(Modifier.height(48.dp))
    }
    if (state is CaptureUiState.Content && state.quietSheet) Sheet(actions::closeQuietSheet, title = "Keep an app quiet") {
        Text("Ledgerline never reads a quiet app's screens or notifications.", style = t.body.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin))
        Spacer(Modifier.height(10.dp))
        Rule()
        if (state.quietChoices.isEmpty()) Text("Every payment app on the list is already quiet.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin, vertical = 16.dp))
        state.quietChoices.forEach { q ->
            Row(Modifier.fillMaxWidth().clickable { actions.makeQuiet(q.pkg) }.heightIn(min = 56.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) { Text(q.label, style = t.body); Text(q.pkg, style = t.numS) }
                Text("Make quiet", style = t.label.copy(color = c.ink, fontWeight = FontWeight.SemiBold))
            }
            Rule()
        }
    }
    }
}

/** A 2x1 Quick Settings tile mock: paper2, r2, round icon well, label and state. */
@Composable
fun TilePreview(capturing: Boolean, modifier: Modifier = Modifier) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(
        modifier.width(176.dp).height(72.dp).clip(RoundedCornerShape(20.dp)).background(if (capturing) c.ink else c.paper2)
            .border(1.dp, if (capturing) c.ink else c.rule2, RoundedCornerShape(20.dp)).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(40.dp).clip(CircleShape).background(if (capturing) c.lime else c.sheet), contentAlignment = Alignment.Center) {
            Glyph(if (capturing) G.Pause else G.Play, size = 20.dp, color = c.ink, stroke = 2.2f)
        }
        Spacer(Modifier.width(10.dp))
        Column {
            Text("Ledgerline", style = t.label.copy(color = if (capturing) c.paper else c.ink, fontWeight = FontWeight.SemiBold))
            Text(if (capturing) "Capturing" else "Paused", style = t.label.copy(color = if (capturing) c.lime else c.tangerineInk))
        }
    }
}
