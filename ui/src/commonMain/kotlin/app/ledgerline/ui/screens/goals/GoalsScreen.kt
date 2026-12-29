package app.ledgerline.ui.screens.goals

import app.ledgerline.ui.screens.forms.FormSheet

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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ledgerline.core.goals.Lane
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.EmptyLine
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.ProgressBar
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.SegmentedFilter
import app.ledgerline.ui.components.Sheet
import app.ledgerline.ui.components.Tag
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

val Lane.label: String get() = when (this) { Lane.BUY_NOW -> "Buy now"; Lane.PLAN -> "Plan for it"; Lane.SOMEDAY -> "Someday" }

@Composable
fun GoalsScreen(state: GoalsUiState, actions: GoalsActions) {
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
            Header("Goals") { TextAction("+ Add", actions::openAdd) }
            when (state) {
                GoalsUiState.Loading -> { Spacer(Modifier.height(16.dp)); Rule(); repeat(6) { EmptyLine(height = 80.dp) } }
                is GoalsUiState.Error -> EmptyState("Couldn't load goals", state.message, action = "Try again")
                is GoalsUiState.Content -> GoalsContent(state, actions)
            }
            Spacer(Modifier.height(32.dp))
        }
        if (state is GoalsUiState.Content) { GoalsSheets(state, actions); FormSheet(state.form, actions) }
    }
}

@Composable
private fun GoalsContent(s: GoalsUiState.Content, actions: GoalsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Spacer(Modifier.height(8.dp))
    if (s.setAside != null) {
        Rule()
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Today: ${Fmt.money(s.setAside.totalPaise)} set aside · " + s.setAside.parts.joinToString(" · ") { "${it.first} ${Fmt.money(it.second)}" },
                style = t.label.copy(color = c.ink), modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(10.dp))
            if (s.setAside.done) Tag("Done", color = c.credit) else Tag("Not yet")
        }
        Rule()
    }
    Spacer(Modifier.height(24.dp))
    Caps("Goals")
    Spacer(Modifier.height(6.dp))
    if (s.goals.isEmpty()) {
        EmptyState("What's the money for?", "Add a goal (a trip, a laptop, a cushion for bad months) and I'll work out a small daily amount.", action = "Add a goal", onAction = actions::openAdd)
    } else {
        Rule()
        s.goals.forEach { g ->
            Column(Modifier.fillMaxWidth().clickable { actions.openGoal(g.id) }.heightIn(min = 112.dp).padding(horizontal = Space.margin, vertical = 16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(g.name, style = t.subtitle, modifier = Modifier.weight(1f))
                    Text(Fmt.whole(g.savedPaise), style = t.num)
                    Text(" / ${Fmt.whole(g.targetPaise)}", style = t.num.copy(color = c.ink2))
                }
                Spacer(Modifier.height(10.dp))
                ProgressBar(g.fraction, milestoneAt = g.milestoneAt, full = g.reached)
                Spacer(Modifier.height(8.dp))
                Text(g.line, style = t.label, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Rule()
        }
    }
    Spacer(Modifier.height(32.dp))
    Caps("Wishlist")
    SegmentedFilter(Lane.entries.map { it.label to (s.laneCounts[it] ?: 0) }, s.lane.ordinal, { actions.setLane(Lane.entries[it]) })
    if (s.wishes.isEmpty()) {
        if (s.laneCounts.values.sum() == 0) EmptyState("Keep a list of things you want.", "I'll tell you which ones fit now and which need a plan.", action = "Add a wish", onAction = actions::addWish)
        else EmptyState("Nothing in ${s.lane.label.lowercase()}.", "Your other wishes are in the next lane.")
    }
    s.wishes.forEach { w ->
        Column(Modifier.fillMaxWidth().clickable { actions.editWish(w.id) }.padding(horizontal = Space.margin, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Text(w.name, style = t.subtitle, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(12.dp))
                Text(Fmt.whole(w.pricePaise), style = t.num)
            }
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) { WantSquares(w.want); Spacer(Modifier.width(8.dp)); Text("want ${w.want} of 5", style = t.numS.copy(fontSize = t.numS.fontSize * 0.9f)) }
            if (w.planLine != null) { Spacer(Modifier.height(6.dp)); Text(w.planLine, style = t.numS.copy(color = c.ink)) }
            Spacer(Modifier.height(4.dp))
            Text(w.reason, style = t.label)
            when (w.lane) {
                Lane.BUY_NOW -> { Spacer(Modifier.height(12.dp)); Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LButton("Mark bought", { actions.markBought(w.id) }, compact = true); LButton("Not now", { actions.notNow(w.id) }, kind = ButtonKind.Outline, compact = true) } }
                Lane.PLAN -> { Spacer(Modifier.height(12.dp)); LButton("Start setting aside", { actions.startPlan(w.id) }, compact = true) }
                Lane.SOMEDAY -> {}
            }
        }
        Rule()
    }
    Spacer(Modifier.height(32.dp))
    AffordBlock(s.afford, s.affordVerdict, s.affordReason, actions)
}

@Composable
private fun WantSquares(n: Int) {
    val c = Ledger.colors
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        repeat(5) { i -> Box(Modifier.size(6.dp).background(if (i < n) c.ink else c.rule2)) }
    }
}

@Composable
private fun AffordBlock(f: AffordForm, verdict: String?, reason: String?, actions: GoalsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxWidth().background(c.paper2)) {
        Rule(full = true)
        Column(Modifier.padding(horizontal = Space.margin, vertical = 20.dp)) {
            Text("Can I afford this?", style = t.title)
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Field(f.name, "What is it?", { actions.editAfford(it, f.priceText) }, Modifier.weight(1.6f))
                Field(f.priceText, "amount", { actions.editAfford(f.name, it) }, Modifier.weight(1f), number = true)
            }
            Spacer(Modifier.height(10.dp))
            LButton("Check", actions::checkAfford, Modifier.fillMaxWidth(), compact = true)
            val a = f.answer
            if (a != null && verdict != null) {
                Spacer(Modifier.height(16.dp))
                app.ledgerline.ui.screens.ask.VerdictStamp(verdict)
                Spacer(Modifier.height(8.dp))
                Text(reason ?: a.reason, style = t.body)
                Spacer(Modifier.height(8.dp))
                TextAction("Add to wishlist", actions::addAffordToWishlist, flushEnd = false, flushStart = true)
            }
        }
        Rule(full = true)
    }
}

@Composable
private fun Field(value: String, hint: String, onChange: (String) -> Unit, modifier: Modifier, number: Boolean = false) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(modifier.height(48.dp).clip(RoundedCornerShape(12.dp)).background(c.sheet).border(1.dp, c.rule2, RoundedCornerShape(12.dp)).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        // A persistent ₹ prefix for amounts: it stays once the field is filled.
        if (number) { Text("₹", style = t.num.copy(color = c.ink2)); Spacer(Modifier.width(6.dp)) }
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, style = (if (number) t.num else t.body).copy(color = c.ink3))
            BasicTextField(value, onChange, textStyle = if (number) t.num else t.body, singleLine = true, cursorBrush = SolidColor(c.ink),
                keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text), modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun androidx.compose.foundation.layout.BoxScope.GoalsSheets(s: GoalsUiState.Content, actions: GoalsActions) {
    val t = Ledger.type
    when (s.sheet) {
        GoalsSheet.None -> {}
        GoalsSheet.Goal -> s.sheetGoal?.let { g ->
            Sheet(actions::closeSheet, title = g.name) {
                Text("${Fmt.whole(g.savedPaise)} of ${Fmt.whole(g.targetPaise)} · ${Fmt.percent(g.savedPaise, g.targetPaise)}%", style = t.num, modifier = Modifier.padding(horizontal = Space.margin))
                Spacer(Modifier.height(10.dp))
                Box(Modifier.padding(horizontal = Space.margin)) { ProgressBar(g.fraction, milestoneAt = g.milestoneAt) }
                Spacer(Modifier.height(18.dp))
                Caps("Set-asides")
                Spacer(Modifier.height(4.dp))
                Rule()
                s.sheetHistory.forEach { (label, paise) ->
                    Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 10.dp)) {
                        Text(label, style = t.label.copy(color = Ledger.colors.ink), modifier = Modifier.weight(1f))
                        Text(Fmt.money(paise), style = t.numS.copy(color = Ledger.colors.ink))
                    }
                    Rule()
                }
                Spacer(Modifier.height(16.dp))
                if (g.dailyPaise > 0) LButton("Set aside ${Fmt.money(g.dailyPaise)} now", { actions.setAsideNow(g.id, g.dailyPaise) }, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
                else LButton("Set aside ₹500 now", { actions.setAsideNow(g.id, 500_00) }, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
                Row(Modifier.padding(horizontal = Space.margin, vertical = 6.dp)) { TextAction("Edit target or date", { actions.editGoal(g.id) }, flushEnd = false, flushStart = true) }
            }
        }
        GoalsSheet.Add -> Sheet(actions::closeSheet, title = "Add") {
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).border(1.dp, Ledger.colors.rule2, RoundedCornerShape(12.dp)).clickable(onClick = actions::addGoal).padding(16.dp)) {
                    Text("A goal", style = t.subtitle); Text("Something to save toward, with or without a date.", style = t.label)
                }
                Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).border(1.dp, Ledger.colors.rule2, RoundedCornerShape(12.dp)).clickable(onClick = actions::addWish).padding(16.dp)) {
                    Text("A wish", style = t.subtitle); Text("Something you'd like to buy. I'll say when it fits.", style = t.label)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
