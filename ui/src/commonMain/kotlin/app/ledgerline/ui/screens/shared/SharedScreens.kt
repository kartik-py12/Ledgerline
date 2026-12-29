package app.ledgerline.ui.screens.shared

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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.EmptyLine
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.G
import app.ledgerline.ui.components.Glyph
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.HighlightNumber
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.Sheet
import app.ledgerline.ui.components.Stamp
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.components.initials
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

@Composable
fun SharedScreen(state: SharedUiState, actions: SharedActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
        Header("Shared") { TextAction("+ Group", actions::newGroup) }
        when (state) {
            SharedUiState.Loading -> { Spacer(Modifier.height(30.dp)); Rule(); repeat(3) { EmptyLine(height = 72.dp) } }
            SharedUiState.Empty -> EmptyState("Nothing shared yet", "Split dinners, cabs and rent with flatmates. Ledgerline keeps the balance and settles through UPI.", action = "Start a group", onAction = actions::newGroup)
            is SharedUiState.Content -> {
                Spacer(Modifier.height(20.dp))
                Text("OVERALL", style = t.caps, modifier = Modifier.padding(horizontal = Space.margin))
                Spacer(Modifier.height(6.dp))
                Row(Modifier.padding(horizontal = Space.margin), verticalAlignment = Alignment.Bottom) {
                    HighlightNumber(kotlin.math.abs(state.netPaise), t.display, showPaise = false)
                    Spacer(Modifier.width(12.dp))
                    Text(if (state.netPaise >= 0) "owed to you" else "you owe", style = t.label.copy(fontSize = t.body.fontSize), modifier = Modifier.padding(bottom = 6.dp))
                }
                Spacer(Modifier.height(28.dp))
                Caps("Groups")
                Spacer(Modifier.height(6.dp))
                Rule()
                state.groups.forEach { g ->
                    Row(Modifier.fillMaxWidth().clickable { actions.openGroup(g.id) }.heightIn(min = 76.dp).padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Stamp(initials(g.name))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(g.name, style = t.subtitle)
                            Text("${g.people} people · ${Fmt.whole(g.spentPaise)} spent", style = t.label)
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            if (g.netPaise == 0L) Text("settled", style = t.label.copy(color = c.ink2))
                            else Text(if (g.netPaise > 0) "+${Fmt.whole(g.netPaise)}" else Fmt.whole(-g.netPaise), style = t.num.copy(color = if (g.netPaise > 0) c.credit else c.ink))
                            Text(when { g.netPaise > 0 -> "you're owed"; g.netPaise < 0 -> "you owe"; else -> "settled" }, style = t.label)
                        }
                    }
                    Rule()
                }
                Spacer(Modifier.height(32.dp))
            }
        }
    }
}

@Composable
fun GroupScreen(state: GroupUiState, actions: GroupActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
            when (state) {
                GroupUiState.Loading -> Header("", onBack = actions::back)
                is GroupUiState.NotFound -> { Header("Group", onBack = actions::back); EmptyState("This group is gone", "It may have been deleted on another device.") }
                is GroupUiState.Content -> {
                    Header(state.name, onBack = actions::back) { TextAction("Add expense", actions::addExpense) }
                    Spacer(Modifier.height(20.dp))
                    Rule()
                    state.members.forEach { m ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Space.margin, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                            Stamp(if (m.isMe) "K" else initials(m.name), person = true)
                            Spacer(Modifier.width(12.dp))
                            Text(m.name, style = t.subtitle, modifier = Modifier.weight(1f))
                            Text(m.text, style = if (m.isMe && m.netPaise > 0) t.num.copy(color = c.credit) else if (m.isMe && m.netPaise == 0L) t.label.copy(color = c.ink2) else if (m.isMe) t.label.copy(color = c.ink) else t.label.copy(color = if (m.netPaise == 0L) c.ink2 else c.ink))
                        }
                        Rule()
                    }
                    Spacer(Modifier.height(30.dp))
                    Caps("Simplest way to settle")
                    Spacer(Modifier.height(6.dp))
                    Rule()
                    if (state.transfers.isEmpty()) Text("Everyone is square.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin, vertical = 16.dp))
                    state.transfers.forEach { tr ->
                        Column(Modifier.fillMaxWidth().clickable { actions.openSettle(tr) }.padding(horizontal = Space.margin, vertical = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(tr.fromName, style = t.subtitle)
                                Glyph(G.Arrow, Modifier.padding(horizontal = 8.dp), size = 18.dp, color = c.ink2)
                                Text(tr.toName, style = t.subtitle, modifier = Modifier.weight(1f))
                                Text(Fmt.whole(tr.amountPaise), style = t.num)
                            }
                            Spacer(Modifier.height(10.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (tr.mine) LButton("Pay with UPI", { actions.openSettle(tr) }, compact = true)
                                else LButton("Remind", { actions.remind(tr) }, kind = ButtonKind.Outline, compact = true)
                                LButton(if (tr.mine) "Mark settled (cash)" else "Mark settled", { actions.openSettle(tr) }, kind = ButtonKind.Outline, compact = true)
                            }
                        }
                        Rule()
                    }
                    Spacer(Modifier.height(30.dp))
                    Caps("Expenses")
                    Spacer(Modifier.height(6.dp))
                    Rule()
                    state.expenses.forEach { e ->
                        Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) { Text(e.title, style = t.subtitle); Text(e.detail, style = t.label) }
                            Text(Fmt.whole(e.amountPaise), style = t.num)
                        }
                        Rule()
                    }
                    Spacer(Modifier.height(48.dp))
                }
            }
        }
        if (state is GroupUiState.Content && state.settle != null) SettleSheetView(state.settle, actions)
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.SettleSheetView(s: SettleSheet, actions: GroupActions) {
    val c = Ledger.colors
    val t = Ledger.type
    val tr = s.transfer
    val other = if (tr.mine) tr.toName else tr.fromName
    Sheet(actions::closeSheet, title = "Settle with $other") {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(64.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, c.rule2, RoundedCornerShape(12.dp)).padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("₹", style = t.numL.copy(color = c.ink2))
            Spacer(Modifier.width(6.dp))
            BasicTextField(s.amountText, actions::editAmount, textStyle = t.numL, singleLine = true, cursorBrush = SolidColor(c.ink), modifier = Modifier.weight(1f))
        }
        Spacer(Modifier.height(10.dp))
        if (tr.mine) Row(Modifier.padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
            Text("Method", style = t.label, modifier = Modifier.weight(1f)); Text("UPI app (your choice)", style = t.body)
        }
        Spacer(Modifier.height(18.dp))
        when (s.phase) {
            SettlePhase.Ready -> {
                if (tr.mine) {
                    LButton("Pay ${Fmt.whole((GroupPresenter.parseAmount(s.amountText) ?: tr.amountPaise))} with UPI", actions::payWithUpi, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
                    Spacer(Modifier.height(4.dp))
                    Row(Modifier.padding(horizontal = Space.margin)) { TextAction("Mark settled (cash)", { actions.markSettled(true) }, flushEnd = false, flushStart = true) }
                    Text("Your UPI app asks for your PIN. Ledgerline never sees it and never moves money itself.", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
                } else {
                    LButton("Mark settled", { actions.markSettled(false) }, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
                    Spacer(Modifier.height(4.dp))
                    Text("Use this when ${tr.fromName} has paid you by UPI or cash.", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
                }
            }
            SettlePhase.Returned -> {
                Text("Did it go through?", style = t.title, modifier = Modifier.padding(horizontal = Space.margin))
                Text("If capture sees the payment in the next few minutes, I'll mark it settled for you.", style = t.body.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin, vertical = 6.dp))
                Spacer(Modifier.height(10.dp))
                Row(Modifier.padding(horizontal = Space.margin), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    LButton("Yes, mark settled", { actions.markSettled(false) }, Modifier.weight(1f), compact = true)
                    LButton("No, it didn't", actions::notThrough, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
                }
            }
            SettlePhase.Seen, SettlePhase.Done -> {
                Row(Modifier.padding(horizontal = Space.margin), verticalAlignment = Alignment.Top) {
                    Box(Modifier.padding(top = 6.dp).size(10.dp).background(c.lime)); Spacer(Modifier.width(10.dp))
                    Text(s.seenLine ?: "Settled.", style = t.body)
                }
                Spacer(Modifier.height(14.dp))
                LButton("Done", actions::closeSheet, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
            }
        }
    }
}
