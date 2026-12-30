package app.ledgerline.ui.screens.insights

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.EmptyLine
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.HighlightNumber
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.SegmentedFilter
import app.ledgerline.ui.components.StatusChip
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.data.InsightCard
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

@Composable
fun InsightsScreen(state: InsightsUiState, actions: InsightsActions) {
    val t = Ledger.type
    Column(Modifier.fillMaxSize().verticalScroll(app.ledgerline.ui.components.screenScroll())) {
        Header("Insights") { (state as? InsightsUiState.Content)?.macChip?.let { StatusChip(it.text, it.dot, pulse = it.pulse) } }
        when (state) {
            InsightsUiState.Loading -> {
                SegmentedFilter(listOf("Week" to null, "Month" to null), 1, {})
                Spacer(Modifier.height(24.dp))
                Text("THIS MONTH SO FAR", style = t.caps, modifier = Modifier.padding(horizontal = Space.margin))
                Text("₹—", style = t.display.copy(color = Ledger.colors.ink3), modifier = Modifier.padding(horizontal = Space.margin, vertical = 6.dp))
                Spacer(Modifier.height(20.dp)); Rule(); repeat(6) { EmptyLine(height = 52.dp) }
            }
            is InsightsUiState.Error -> EmptyState("Couldn't work out insights", state.message, action = "Try again")
            is InsightsUiState.Content -> Content(state, actions)
        }
        Spacer(Modifier.height(32.dp))
    }
}

@Composable
private fun Content(s: InsightsUiState.Content, actions: InsightsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    SegmentedFilter(listOf("Week" to null, "Month" to null), s.period.ordinal, { actions.setPeriod(Period.entries[it]) })
    Spacer(Modifier.height(24.dp))
    Text(s.kicker, style = t.caps, modifier = Modifier.padding(horizontal = Space.margin))
    Spacer(Modifier.height(8.dp))
    if (s.count == 0) {
        // Nothing to total yet: no highlighted ₹0, just the empty ledger lines.
        EmptyState("No payments this ${if (s.period == Period.Month) "month" else "week"} yet.", "Patterns show up after a few days of payments.")
        Spacer(Modifier.height(24.dp))
        MacBlock(s.mac, actions)
        return
    }
    Box(Modifier.padding(horizontal = Space.margin)) { HighlightNumber(s.totalPaise, t.display, showPaise = false) }
    if (s.totalNote != null) Text(s.totalNote, style = t.label, modifier = Modifier.padding(horizontal = Space.margin, vertical = 4.dp))
    if (s.emptyNote != null) {
        Spacer(Modifier.height(12.dp))
        EmptyState("Early days", s.emptyNote)
        Spacer(Modifier.height(24.dp))
        MacBlock(s.mac, actions)
        return
    }
    Spacer(Modifier.height(26.dp))
    Caps(s.compareTitle)
    Spacer(Modifier.height(10.dp))
    val max = (s.bars.maxOfOrNull { it.paise } ?: 1L).coerceAtLeast(1L)
    if (s.period == Period.Month) {
        s.bars.forEach { b ->
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(b.label, style = t.numS.copy(color = c.ink), modifier = Modifier.width(96.dp))
                Box(Modifier.weight(1f).height(14.dp).background(c.paper2)) {
                    Box(Modifier.fillMaxWidth(b.paise.toFloat() / max).height(14.dp).background(c.ink))
                }
                Text(Fmt.whole(b.paise), style = t.num, modifier = Modifier.width(92.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
        }
        Text("Rent and own transfers left out.", style = t.label, modifier = Modifier.padding(horizontal = Space.margin, vertical = 6.dp))
    } else {
        Row(Modifier.fillMaxWidth().height(140.dp).padding(horizontal = Space.margin).semantics { contentDescription = s.bars.joinToString { "${it.label} ${Fmt.whole(it.paise)}" } }, horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Bottom) {
            s.bars.forEach { b ->
                Column(Modifier.weight(1f), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(if (b.paise == 0L) "–" else Fmt.whole(b.paise), style = t.numS.copy(fontSize = t.numS.fontSize * 0.85f), maxLines = 1)
                    Spacer(Modifier.height(4.dp))
                    Box(Modifier.fillMaxWidth().height(maxOf(2f, 90f * b.paise / max).dp).background(if (b.paise == 0L) c.lime else c.ink))
                    Spacer(Modifier.height(6.dp))
                    Text(b.label, style = t.caps)
                }
            }
        }
    }
    Spacer(Modifier.height(28.dp))
    Caps("Categories")
    Spacer(Modifier.height(6.dp))
    Rule()
    val catMax = (s.categories.maxOfOrNull { it.paise } ?: 1L).coerceAtLeast(1L)
    s.categories.forEach { cl ->
        Column(Modifier.fillMaxWidth().clickable { actions.openCategory(cl.id) }.padding(horizontal = Space.margin, vertical = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(cl.name, style = t.body.copy(color = if (cl.alert) c.tangerineInk else c.ink, fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f), maxLines = 1)
                Text(Fmt.whole(cl.paise), style = t.num.copy(color = if (cl.alert) c.tangerineInk else c.ink))
            }
            Spacer(Modifier.height(6.dp))
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val w = size.width * cl.paise / catMax
                drawRect(c.ink.copy(alpha = if (cl.alert) 0f else 1f), size = Size(w, 4.dp.toPx()), topLeft = Offset(0f, 2.dp.toPx()))
                if (cl.alert) drawRect(c.tangerine, size = Size(w, 4.dp.toPx()), topLeft = Offset(0f, 2.dp.toPx()))
                if (cl.budgetPaise != null) {
                    val bx = (size.width * cl.budgetPaise / catMax).coerceAtMost(size.width - 1f)
                    drawLine(c.ink2, Offset(bx, 0f), Offset(bx, size.height), 2.dp.toPx())
                }
            }
            if (cl.budgetPaise != null || cl.note != null) {
                Spacer(Modifier.height(4.dp))
                Row {
                    if (cl.budgetPaise != null) Text("of ${Fmt.whole(cl.budgetPaise)} budget", style = t.label)
                    if (cl.note != null) {
                        if (cl.budgetPaise != null) Text(" · ", style = t.label)
                        Text(cl.note, style = t.label.copy(color = if (cl.good) c.limeInk else c.ink2, fontWeight = if (cl.good) FontWeight.SemiBold else FontWeight.Medium))
                    }
                }
            }
        }
        Rule()
    }
    if (s.places.isNotEmpty()) {
        Spacer(Modifier.height(28.dp))
        Caps("Top places")
        Spacer(Modifier.height(6.dp))
        Rule()
        s.places.forEach { p ->
            Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(p.name, style = t.body, modifier = Modifier.weight(1f), maxLines = 1)
                Text("${p.visits} ${if (p.visits == 1) "visit" else "visits"}", style = t.label, modifier = Modifier.padding(end = 14.dp))
                Text(Fmt.whole(p.paise), style = t.num, modifier = Modifier.width(80.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End)
            }
            Rule()
        }
    }
    Spacer(Modifier.height(32.dp))
    MacBlock(s.mac, actions)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MacBlock(m: MacSection, actions: InsightsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
        Text("FROM YOUR MAC", style = t.caps, modifier = Modifier.weight(1f))
        if (m is MacSection.Cards && m.asOf != null) Text("as of ${Fmt.time(m.asOf)}", style = t.label)
    }
    Spacer(Modifier.height(10.dp))
    when (m) {
        MacSection.NotSetUp -> {
            Rule()
            Column(Modifier.padding(horizontal = Space.margin, vertical = 16.dp)) {
                Text("Connect your Mac for written insights. Everything else here works without it.", style = t.body)
                Spacer(Modifier.height(12.dp))
                LButton("Set up", actions::setUpMac, kind = ButtonKind.Outline, compact = true)
            }
            Rule()
        }
        MacSection.Off -> {
            Rule()
            Text("Mac AI is off. Turn it on in Settings to get written insights again.", style = t.body, modifier = Modifier.padding(horizontal = Space.margin, vertical = 16.dp))
            Rule()
        }
        is MacSection.Cards -> if (m.cards.isEmpty()) {
            Rule()
            Text("Nothing written yet. Your Mac writes insights once there are a few days of payments.", style = t.body.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin, vertical = 16.dp))
            Rule()
        } else m.cards.forEach { card ->
            InsightBlock(card, m.basedOn, actions)
            Spacer(Modifier.height(18.dp))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InsightBlock(card: InsightCard, basedOn: Int, actions: InsightsActions) {
    val c = Ledger.colors
    val t = Ledger.type
    // A stale card stays readable (title ink, body ink2) and says so with a tag; never all ink3.
    val fg = c.ink
    Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(if (card.stale) 1.dp else 2.dp).background(if (card.stale) c.rule2 else c.ink))
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 12.dp)) {
        if (card.stale) { app.ledgerline.ui.components.Tag("Out of date"); Spacer(Modifier.height(8.dp)) }
        Text(card.title, style = t.title.copy(color = fg))
        Spacer(Modifier.height(4.dp))
        Text(card.body, style = t.body.copy(color = if (card.stale) c.ink2 else c.ink))
        if (card.numbers.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                card.numbers.forEach { n ->
                    Row(Modifier.border(1.dp, c.rule2, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(Fmt.whole(n.paise), style = t.numS.copy(color = fg, fontWeight = FontWeight.SemiBold))
                        Spacer(Modifier.width(6.dp))
                        Text(n.label, style = t.label.copy(color = c.ink2))
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("as of ${Fmt.time(card.asOf)}" + if (card.stale) "" else " · based on $basedOn payments", style = t.numS.copy(fontSize = t.numS.fontSize * 0.92f, color = c.ink2), modifier = Modifier.weight(1f))
            if (!card.stale) TextAction("Ask about this", { actions.askAbout(card) })
        }
    }
    Rule()
}
