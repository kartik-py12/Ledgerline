package app.ledgerline.ui.screens.today

import app.ledgerline.ui.screens.forms.FormSheet

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.PendingCheckNote
import app.ledgerline.ui.components.EmptyLine
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.G
import app.ledgerline.ui.components.Glyph
import app.ledgerline.ui.components.HighlightNumber
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.LedgerRow
import app.ledgerline.ui.components.MarginNote
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.Sheet
import app.ledgerline.ui.components.StatusChip
import app.ledgerline.ui.components.Tag
import app.ledgerline.ui.components.Tally
import app.ledgerline.ui.components.Tape
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.components.breathe
import app.ledgerline.ui.components.highlighterStroke
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

@Composable
fun TodayScreen(state: TodayUiState, actions: TodayActions) {
    when (state) {
        TodayUiState.Loading -> TodayLoading()
        is TodayUiState.Error -> Column(Modifier.fillMaxSize().padding(top = 80.dp)) {
            EmptyState("Couldn't open your ledger", "Your data is safe on this phone. Try again, and if it keeps happening, export a backup from Settings.", action = "Try again", onAction = actions::retry, primary = true)
        }
        is TodayUiState.Empty -> TodayEmpty(state, actions)
        is TodayUiState.Content -> TodayContent(state, actions)
    }
}

@Composable
private fun HeaderBlock(h: TodayHeader, actions: TodayActions) {
    val c = Ledger.colors
    Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(h.dateCaps, style = Ledger.type.caps, modifier = Modifier.weight(1f))
        Box(
            Modifier.size(40.dp).clip(CircleShape).background(c.paper2).clickable(role = Role.Button) { actions.openSheet(TodaySheet.Profile) },
            contentAlignment = Alignment.Center,
        ) { Text(h.monogram, style = Ledger.type.title.copy(fontSize = 17.sp)) }
    }
    @OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
    androidx.compose.foundation.layout.FlowRow(Modifier.fillMaxWidth().padding(horizontal = Space.margin), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        StatusChip(h.capture.text, h.capture.dot, pulse = h.capture.pulse, onClick = actions::openCapture)
        h.hub?.let { StatusChip(it.text, it.dot, pulse = it.pulse, onClick = actions::openMacSettings) }
    }
    if (h.paused != null) {
        Spacer(Modifier.height(16.dp))
        Rule()
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Capture is paused. Payments you make now won't be seen until you resume.", style = Ledger.type.body, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            TextAction("Resume", actions::resumeCapture)
        }
        Rule()
    } else if (h.degradedSource != null) {
        Spacer(Modifier.height(16.dp))
        Rule()
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("I can't see ${h.degradedSource.lowercase()}, so some payments may be missed.", style = Ledger.type.body, modifier = Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            TextAction("Turn it back on", actions::fixPermissions)
        }
        Rule()
    }
}

@Composable
private fun TodayContent(s: TodayUiState.Content, actions: TodayActions) {
    val c = Ledger.colors
    val t = Ledger.type
    if (s.arrival != null) LaunchedEffect(s.arrival) { kotlinx.coroutines.delay(6_000); actions.dismissArrival() }
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
            HeaderBlock(s.header, actions)
            Spacer(Modifier.height(if (s.header.paused != null || s.header.degradedSource != null) 20.dp else 30.dp))
            // Hero
            Column(Modifier.fillMaxWidth().clickable { actions.openSheet(TodaySheet.HowWeGot) }.padding(horizontal = Space.margin)) {
                Text("SAFE TO SPEND TODAY", style = t.caps)
                Spacer(Modifier.height(10.dp))
                HighlightNumber(s.safePaise, t.hero, contentDescription = "Safe to spend today, ${app.ledgerline.ui.components.spokenAmount(s.safePaise)}")
                Spacer(Modifier.height(10.dp))
                if (s.overspent) Text("${Fmt.money(-s.leftPaise)} over today's room", style = t.body.copy(color = c.tangerineInk, fontWeight = FontWeight.SemiBold))
                else Text(s.heroCopy, style = t.body.copy(color = c.ink2))
            }
            Spacer(Modifier.height(22.dp))
            Box(Modifier.padding(horizontal = Space.margin)) {
                Tape(s.spentPaise, s.safePaise, s.tickEveryPaise, planLabel = Fmt.money(s.safePaise))
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin)) {
                Text("Spent ", style = t.label)
                Text(Fmt.money(s.spentPaise), style = t.numS.copy(color = c.ink))
                Spacer(Modifier.weight(1f))
                if (s.overspent) {
                    Text(Fmt.money(-s.leftPaise), style = t.numS.copy(color = c.tangerineInk))
                    Text(" over", style = t.label.copy(color = c.tangerineInk))
                } else {
                    Text(Fmt.money(s.leftPaise), style = t.numS.copy(color = c.ink))
                    Text(" left", style = t.label)
                }
            }
            AnimatedVisibility(s.arrival != null, enter = fadeIn() + expandVertically(), exit = fadeOut()) {
                Column { Spacer(Modifier.height(14.dp)); MarginNote(s.arrival?.note ?: "", kind = if (s.overspent) app.ledgerline.ui.components.NoteKind.Over else app.ledgerline.ui.components.NoteKind.Win) }
            }
            if (s.overNote != null && s.arrival == null) {
                Spacer(Modifier.height(14.dp))
                MarginNote(s.overNote, kind = app.ledgerline.ui.components.NoteKind.Over)
            }
            s.pendingCheck?.let { pc ->
                Spacer(Modifier.height(14.dp))
                PendingCheckNote(pc.text, { actions.answerPending(pc.txnId, true) }, { actions.answerPending(pc.txnId, false) })
            }
            Spacer(Modifier.height(28.dp))
            // Save today row
            Rule()
            Row(
                Modifier.fillMaxWidth().heightIn(min = 76.dp).clickable { actions.openSheet(TodaySheet.SaveBreakdown) }.padding(horizontal = Space.margin, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("SAVE TODAY", style = t.caps)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(Fmt.money(s.savePaise), style = t.numL)
                        Spacer(Modifier.width(10.dp))
                        when {
                            s.savePaise == 0L -> {}
                            s.saveMet -> Tag("Done", color = c.credit)
                            else -> Tag("${Fmt.money(s.savePaise - s.savedPaise)} to go", caps = false, color = c.ink)
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Tally(s.streakDays, preview = s.nextMilestone != null)
                    Spacer(Modifier.height(4.dp))
                    Text(if (s.streakDays == 0) "New run starts today" else "${s.streakDays} days in a row", style = t.label)
                    if (s.nextMilestone != null) Text(s.nextMilestone, style = t.label.copy(color = c.limeInk, fontWeight = FontWeight.SemiBold))
                }
            }
            Rule()
            if (s.notes.isNotEmpty()) {
                Spacer(Modifier.height(20.dp))
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) { s.notes.forEach { MarginNote(it) } }
            }
            Spacer(Modifier.height(30.dp))
            Caps("Today", trailing = "See all", onTrailing = actions::seeAll)
            Spacer(Modifier.height(4.dp))
            Rule()
            if (s.rows.isEmpty()) {
                EmptyState("Nothing yet today.", "Payments you make in Slice, SBI or any UPI app show up here within seconds.")
            } else {
                s.rows.forEach { r -> LedgerRow(r, onClick = { actions.openRow(r.txnId) }, fresh = r.txnId == s.arrival?.txnId) }
            }
            Spacer(Modifier.height(24.dp))
            Rule()
            Row(Modifier.fillMaxWidth().clickable(onClick = actions::openInsights).padding(horizontal = Space.margin, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${s.monthName.uppercase()} SO FAR", style = t.caps)
                    Spacer(Modifier.height(4.dp))
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(Fmt.whole(s.monthOutPaise), style = t.numL)
                        Text(" out", style = t.label.copy(fontSize = 15.sp), modifier = Modifier.padding(bottom = 3.dp))
                    }
                    if (s.monthNote != null) Text(s.monthNote, style = t.label)
                }
                Text("Insights", style = t.label.copy(color = c.ink, fontWeight = FontWeight.SemiBold))
                Spacer(Modifier.width(6.dp))
                Glyph(G.Arrow, size = 16.dp)
            }
            Rule()
            Spacer(Modifier.height(32.dp))
        }
        TodaySheets(s, actions)
    }
}

@Composable
private fun BoxScope.TodaySheets(s: TodayUiState.Content, actions: TodayActions) {
    val c = Ledger.colors
    val t = Ledger.type
    when (s.sheet) {
        TodaySheet.None -> {}
        TodaySheet.HowWeGot -> Sheet(onDismiss = { actions.openSheet(TodaySheet.None) }, title = "How we got ${Fmt.money(s.safePaise)}") {
            Text("You have ${Fmt.money(s.spendableNowPaise)} right now. Today's number starts from the morning:", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
            Spacer(Modifier.height(8.dp))
            val last = s.howWeGot.lastIndex
            s.howWeGot.forEachIndexed { i, line ->
                if (line.total && i != last) Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(1.dp).background(c.ink))
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(line.op.replace("−", Fmt.MINUS), style = t.num.copy(color = c.ink2), modifier = Modifier.width(18.dp))
                    Column(Modifier.weight(1f)) {
                        Text(line.label, style = if (line.total) t.body.copy(fontWeight = FontWeight.SemiBold) else t.body)
                        if (line.note != null) Text(line.note, style = t.numS)
                    }
                    if (i == last) HighlightNumber(line.paise, t.num.copy(fontWeight = FontWeight.SemiBold))
                    else Text(Fmt.money(line.paise), style = t.num.copy(fontWeight = if (line.total) FontWeight.SemiBold else FontWeight.Medium))
                }
                if (!line.total) app.ledgerline.ui.components.Rule()
            }
            Spacer(Modifier.height(12.dp))
            Text("Worked out from the start of today, so spending during the day moves only what's left, never this number.",
                style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
        }
        TodaySheet.SaveBreakdown -> Sheet(onDismiss = { actions.openSheet(TodaySheet.None) }, title = "Where today's ${Fmt.money(s.savePaise)} goes") {
            Spacer(Modifier.height(4.dp))
            s.saveBreakdown.forEach { (name, paise) ->
                Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(name, style = t.subtitle, modifier = Modifier.weight(1f))
                    Text(Fmt.money(paise), style = t.num)
                    Spacer(Modifier.width(12.dp))
                    if (s.saveMet) Tag("Done", color = c.credit) else Tag("Not yet", caps = false)
                }
                Rule()
            }
            Spacer(Modifier.height(16.dp))
            if (!s.saveMet && s.savePaise > 0) {
                LButton("Set aside ${Fmt.money(s.savePaise - s.savedPaise)} now", actions::setAsideNow, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
            } else {
                Text("Done for today. ${s.streakDays} days in a row.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin))
            }
        }
        TodaySheet.Profile -> Sheet(onDismiss = { actions.openSheet(TodaySheet.None) }, title = "Kartik") {
            ProfileRow("Accounts", "Slice, SBI and where balances come from", actions::openAccounts)
            ProfileRow("Capture status", s.header.capture.text, actions::openCapture)
            ProfileRow("Mac assistant", s.header.hub?.text ?: "Not connected", actions::openMacSettings)
            ProfileRow("Settings", "Income, buffer, watch, data", actions::openSettings)
        }
    }
}

@Composable
private fun ProfileRow(title: String, detail: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).heightIn(min = 64.dp).padding(horizontal = Space.margin, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, style = Ledger.type.subtitle)
            Text(detail, style = Ledger.type.label)
        }
        Glyph(G.Chevron, size = 18.dp, color = Ledger.colors.ink2)
    }
    Rule()
}

@Composable
private fun TodayLoading() {
    val c = Ledger.colors
    val t = Ledger.type
    val a = breathe()
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = 16.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(" ", style = t.caps, modifier = Modifier.weight(1f))
            Box(Modifier.size(40.dp).clip(CircleShape).background(c.paper2))
        }
        Spacer(Modifier.height(62.dp))
        Column(Modifier.padding(horizontal = Space.margin)) {
            Text("SAFE TO SPEND TODAY", style = t.caps)
            Spacer(Modifier.height(10.dp))
            var baseline = 0f
            var width = 0f
            Text("₹—", style = t.hero.copy(color = c.ink3), onTextLayout = { baseline = it.firstBaseline; width = it.size.width.toFloat() },
                modifier = Modifier.drawBehind { highlighterStroke(c.lime.copy(alpha = a), baseline, t.hero.fontSize.toPx(), width, 1f) })
            Spacer(Modifier.height(10.dp))
            Text("Reading this month's payments…", style = t.body.copy(color = c.ink2))
        }
        Spacer(Modifier.height(22.dp))
        Box(Modifier.padding(horizontal = Space.margin)) { Tape(0, 0, 0, planLabel = "") }
        Spacer(Modifier.height(40.dp))
        Rule()
        repeat(4) { EmptyLine() }
    }
}

@Composable
private fun TodayEmpty(s: TodayUiState.Empty, actions: TodayActions) {
    val t = Ledger.type
    Box(Modifier.fillMaxSize()) {
    Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
        HeaderBlock(s.header, actions)
        Spacer(Modifier.height(40.dp))
        Column(Modifier.padding(horizontal = Space.margin)) {
            Text("SET UP", style = t.caps)
            Spacer(Modifier.height(12.dp))
            Text("Tell me when money comes in", style = t.display)
            Spacer(Modifier.height(10.dp))
            Text("Add your stipend or salary date and I'll work out what's safe to spend each day.", style = t.body.copy(color = Ledger.colors.ink2))
            Spacer(Modifier.height(22.dp))
            LButton("Add income", actions::addIncome, Modifier.fillMaxWidth())
            Spacer(Modifier.height(10.dp))
            LButton("Add a payment by hand", actions::addPayment, Modifier.fillMaxWidth(), kind = ButtonKind.Outline)
        }
        Spacer(Modifier.height(36.dp))
        Caps("Today")
        Spacer(Modifier.height(4.dp))
        EmptyState("Nothing yet today.", "Payments you make in Slice, SBI or any UPI app show up here within seconds.")
        Spacer(Modifier.height(32.dp))
    }
    FormSheet(s.form, actions)
    }
}
