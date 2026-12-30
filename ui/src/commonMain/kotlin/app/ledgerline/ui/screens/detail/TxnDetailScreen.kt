package app.ledgerline.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.BackButton
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.ConfidenceMeter
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.FactRow
import app.ledgerline.ui.components.HighlightNumber
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.ProgressBar
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.SegmentedFilter
import app.ledgerline.ui.components.Sheet
import app.ledgerline.ui.components.Stamp
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

@Composable
fun TxnDetailScreen(state: TxnDetailUiState, actions: TxnDetailActions) {
    when (state) {
        TxnDetailUiState.Loading -> Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(10.dp)) { BackButton(actions::back) }
            Row(Modifier.padding(horizontal = Space.margin, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(56.dp).clip(RoundedCornerShape(10.dp)).background(Ledger.colors.paper2))
                Spacer(Modifier.width(14.dp))
                Box(Modifier.width(160.dp).height(18.dp).background(Ledger.colors.paper2))
            }
            Text("₹—", style = Ledger.type.hero.copy(color = Ledger.colors.ink3), modifier = Modifier.padding(horizontal = Space.margin, vertical = 18.dp))
            Rule()
            repeat(6) { app.ledgerline.ui.components.EmptyLine(height = 52.dp) }
        }
        is TxnDetailUiState.NotFound -> Column(Modifier.fillMaxSize()) {
            Row(Modifier.padding(10.dp)) { BackButton(actions::back) }
            EmptyState("This payment moved", "It was merged with another sighting or separated. Find it on the Timeline.", action = "Back", onAction = actions::back)
        }
        is TxnDetailUiState.Content -> DetailContent(state, actions)
    }
}

@Composable
private fun DetailContent(s: TxnDetailUiState.Content, actions: TxnDetailActions) {
    val c = Ledger.colors
    val t = Ledger.type
    val r = s.row
    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
            Row(Modifier.fillMaxWidth().height(52.dp).padding(start = 10.dp, end = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                BackButton(actions::back)
                Spacer(Modifier.weight(1f))
                TextAction(if (s.editing) "Done" else "Edit", actions::toggleEdit)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Stamp(r.stamp, person = r.person, mono = r.stampMono, size = 56.dp)
                Spacer(Modifier.width(14.dp))
                Column(Modifier.weight(1f)) {
                    Text(r.title, style = t.title, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (s.subtitle != null) Text(s.subtitle, style = t.numS)
                }
            }
            Spacer(Modifier.height(18.dp))
            Box(Modifier.padding(horizontal = Space.margin)) {
                Row(verticalAlignment = Alignment.Bottom) {
                    // Credits always carry their "+" (design.md 1.1), on the hero too.
                    if (r.credit && !r.ownTransfer) Text("+", style = t.hero.copy(color = c.credit))
                    HighlightNumber(
                        r.amountPaise, t.hero.copy(color = if (r.credit && !r.ownTransfer) c.credit else c.ink), showPaise = r.amountPaise % 100 != 0L, struck = r.struck,
                    )
                }
            }
            if (s.statusCaps != null) {
                Spacer(Modifier.height(6.dp))
                Text(s.statusCaps.uppercase(), style = t.caps.copy(color = c.tangerineInk), modifier = Modifier.padding(horizontal = Space.margin))
            }
            if (s.reversedNote != null) {
                Spacer(Modifier.height(4.dp))
                Text(s.reversedNote, style = t.body.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin))
            }
            Spacer(Modifier.height(24.dp))
            if (s.pendingAsk != null) {
                Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(2.dp).background(c.rule2))
                Column(Modifier.padding(horizontal = Space.margin, vertical = 14.dp)) {
                    Text(s.pendingAsk, style = t.body)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        LButton("It went through", { actions.answerPending(true) }, Modifier.weight(1f), compact = true)
                        LButton("It didn't", { actions.answerPending(false) }, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            if (s.reviewNote != null) {
                Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(2.dp).background(c.tangerine))
                Column(Modifier.padding(horizontal = Space.margin, vertical = 14.dp)) {
                    Text(s.reviewNote, style = t.body)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (s.reviewUnsure) {
                            LButton("It's right", actions::samePayment, Modifier.weight(1f), compact = true)
                            LButton("Not a payment", actions::notAPayment, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
                            return@Row
                        }
                        LButton("Same payment", actions::samePayment, Modifier.weight(1f), compact = true)
                        LButton("Two payments", { s.evidence.lastOrNull()?.let { actions.askSeparate(it.evidenceId) } }, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
                    }
                }
                Spacer(Modifier.height(10.dp))
            }
            Rule()
            s.facts.forEach { f ->
                val color = when (f.tone) { FactTone.Alert -> c.tangerineInk; FactTone.Credit -> c.credit; FactTone.Normal -> c.ink }
                FactRow(
                    f.label, f.value, mono = f.mono, valueColor = color,
                    trailing = when {
                        f.label == "Confidence" -> ({ ConfidenceMeter(r.confidence, r.needsReview) })
                        f.action != null -> ({ TextAction(f.action, { if (f.label == "Category") actions.openSheet(DetailSheet.Category) else actions.copy(f.value) }) })
                        else -> null
                    },
                    onClick = if (f.label == "Category") ({ actions.openSheet(DetailSheet.Category) }) else null,
                )
            }
            Spacer(Modifier.height(30.dp))
            Caps("How we know")
            Spacer(Modifier.height(6.dp))
            Rule()
            s.evidence.forEach { e ->
                Row(
                    Modifier.fillMaxWidth().clickable { actions.askSeparate(e.evidenceId) }.heightIn(min = 52.dp).padding(horizontal = Space.margin, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(e.time, style = t.numS.copy(color = c.ink), modifier = Modifier.width(104.dp), maxLines = 2, softWrap = false)
                    Column(Modifier.weight(1f)) {
                        Text(e.source, style = t.label.copy(color = c.ink, fontWeight = FontWeight.SemiBold), maxLines = 1)
                        Text(e.excerpt, style = t.label, maxLines = 1, overflow = TextOverflow.Ellipsis, softWrap = false)
                    }
                    if (e.delta != null) Text(e.delta, style = t.numS)
                }
                Rule()
            }
            Spacer(Modifier.height(24.dp))
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LButton("Split this", { actions.openSheet(DetailSheet.Split) }, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
                LButton("Add to goal", { actions.openSheet(DetailSheet.AddToGoal) }, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
                LButton("Note", { actions.openSheet(DetailSheet.Note) }, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
            }
            Spacer(Modifier.height(24.dp))
            Text("Found by Ledgerline. Edits you make are never overwritten.", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
            Spacer(Modifier.height(40.dp))
        }
        DetailSheets(s, actions)
    }
}

@Composable
private fun BoxScope.DetailSheets(s: TxnDetailUiState.Content, actions: TxnDetailActions) {
    val c = Ledger.colors
    val t = Ledger.type
    val close = { actions.openSheet(DetailSheet.None) }
    when (s.sheet) {
        DetailSheet.None -> {}
        DetailSheet.Category -> Sheet(close, title = "Category", heightFraction = 0.78f) {
            Column(Modifier.weight(1f).verticalScroll(app.ledgerline.ui.components.screenScroll())) {
                s.categories.forEach { cat ->
                    // Monogram stamps (no meaningless grey squares); the current one carries an ink check.
                    Row(Modifier.fillMaxWidth().clickable { actions.pickCategory(cat.id) }.heightIn(min = 52.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                        Stamp(app.ledgerline.ui.components.initials(cat.name), size = 28.dp, fill = if (cat.selected) c.lime else c.paper2)
                        Spacer(Modifier.width(14.dp))
                        Text(cat.name, style = t.body.copy(fontWeight = if (cat.selected) FontWeight.SemiBold else FontWeight.Normal), modifier = Modifier.weight(1f))
                        if (cat.selected) app.ledgerline.ui.components.Glyph(app.ledgerline.ui.components.G.Check, size = 18.dp, color = c.ink, stroke = 2.4f)
                    }
                    Rule()
                }
            }
            if (s.counterpartyVpa != null) {
                Row(Modifier.padding(horizontal = Space.margin, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(20.dp).clip(RoundedCornerShape(4.dp)).background(c.ink), contentAlignment = Alignment.Center) {
                        app.ledgerline.ui.components.Glyph(app.ledgerline.ui.components.G.Check, size = 14.dp, color = c.paper, stroke = 2.4f)
                    }
                    Spacer(Modifier.width(10.dp))
                    Text("Always use this for ${s.counterpartyVpa}", style = t.label.copy(color = c.ink))
                }
            }
        }
        DetailSheet.AddToGoal -> Sheet(close, title = "Add to a goal") {
            Text("Counts this ${Fmt.money(s.row.amountPaise)} toward the goal you pick.", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
            Spacer(Modifier.height(8.dp))
            Rule()
            s.goals.forEach { g ->
                Column(Modifier.fillMaxWidth().clickable { actions.addToGoal(g.id) }.padding(horizontal = Space.margin, vertical = 14.dp)) {
                    Row {
                        Text(g.name, style = t.subtitle, modifier = Modifier.weight(1f))
                        Text("${Fmt.whole(g.saved)} / ${Fmt.whole(g.target)}", style = t.numS.copy(color = c.ink))
                    }
                    Spacer(Modifier.height(8.dp))
                    ProgressBar(g.percent / 100f)
                }
                Rule()
            }
            if (s.onGoal != null) {
                Spacer(Modifier.height(12.dp))
                LButton("Take it off ${s.onGoal}", actions::removeFromGoal, Modifier.fillMaxWidth().padding(horizontal = Space.margin), kind = ButtonKind.Outline, compact = true)
            }
        }
        DetailSheet.Split -> Sheet(close, title = "Split this") {
            var method by remember { mutableIntStateOf(0) }
            Text(s.groupName ?: "Pick a group", style = t.subtitle, modifier = Modifier.padding(horizontal = Space.margin))
            Text("Group", style = t.label, modifier = Modifier.padding(horizontal = Space.margin))
            Spacer(Modifier.height(6.dp))
            SegmentedFilter(listOf("Equal" to null, "Exact" to null, "%" to null, "Shares" to null), method, { method = it })
            val n = s.groupMembers.size.coerceAtLeast(1)
            // No groups yet (sharing off or not signed in): nothing to allocate, and Save stays a no-op.
            val parts = if (s.groupMembers.isEmpty()) emptyList()
            else app.ledgerline.core.split.Splits.allocate(s.row.amountPaise, s.groupMembers.indices.map { "m$it" }, app.ledgerline.core.split.SplitMethod.Equal)
            s.groupMembers.forEachIndexed { i, m ->
                Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                    Text(m, style = t.body, modifier = Modifier.weight(1f))
                    Text(Fmt.money(parts.getOrNull(i)?.paise ?: (s.row.amountPaise / n)), style = t.num)
                }
                Rule()
            }
            Spacer(Modifier.height(16.dp))
            LButton("Save split", { s.groupId?.let(actions::saveSplit) }, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
        }
        DetailSheet.Separate -> Sheet(close, title = "Separate this?") {
            val e = s.separateTarget
            if (e != null) {
                Row(Modifier.padding(horizontal = Space.margin, vertical = 8.dp)) {
                    Text(e.time, style = t.numS.copy(color = c.ink), modifier = Modifier.width(96.dp))
                    Column { Text(e.source, style = t.label.copy(color = c.ink, fontWeight = FontWeight.SemiBold)); Text(e.excerpt, style = t.label) }
                }
            }
            Text("Use this if it's really a different payment. It becomes its own row, and Ledgerline won't merge them again.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin, vertical = 8.dp))
            Spacer(Modifier.height(12.dp))
            LButton("Separate this", { e?.let { actions.separate(it.evidenceId) } }, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
        }
        DetailSheet.Note -> Sheet(close, title = "Note") {
            var text by remember { mutableStateOf(s.note ?: "") }
            Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).heightIn(min = 96.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, c.rule2, RoundedCornerShape(12.dp)).padding(14.dp)) {
                if (text.isEmpty()) Text("What was it for?", style = t.body.copy(color = c.ink3))
                BasicTextField(text, { text = it }, textStyle = t.body, cursorBrush = SolidColor(c.ink), modifier = Modifier.fillMaxWidth())
            }
            Spacer(Modifier.height(16.dp))
            LButton("Save note", { actions.saveNote(text) }, Modifier.fillMaxWidth().padding(horizontal = Space.margin))
        }
    }
}
