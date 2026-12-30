package app.ledgerline.ui.screens.timeline

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Caps
import app.ledgerline.ui.components.Chip
import app.ledgerline.ui.components.EmptyLine
import app.ledgerline.ui.components.EmptyState
import app.ledgerline.ui.components.G
import app.ledgerline.ui.components.Glyph
import app.ledgerline.ui.components.Header
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.LedgerRow
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.SegmentedFilter
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

@Composable
fun TimelineScreen(state: TimelineUiState, actions: TimelineActions) {
    Column(Modifier.fillMaxSize()) {
        Header("Timeline") { TextAction(if ((state as? TimelineUiState.Content)?.query != null) "Close" else "Search", { actions.search(if ((state as? TimelineUiState.Content)?.query != null) null else "") }) }
        when (state) {
            TimelineUiState.Loading -> {
                SegmentedFilter(TimelineFilter.entries.map { it.label to null }, 0, {})
                repeat(3) {
                    Spacer(Modifier.height(18.dp))
                    Box(Modifier.padding(horizontal = Space.margin).width(90.dp).height(10.dp).background(Ledger.colors.paper2))
                    Spacer(Modifier.height(8.dp))
                    Rule()
                    repeat(2) { EmptyLine() }
                }
            }
            is TimelineUiState.Error -> EmptyState("Couldn't read the timeline", "Your payments are safe on this phone. Try again in a moment.", action = "Try again")
            TimelineUiState.Empty -> {
                SegmentedFilter(TimelineFilter.entries.map { it.label to null }, 0, {})
                EmptyState("No payments yet.", "Turn on capture and they'll appear here.", action = "Check capture", onAction = actions::checkCapture)
            }
            is TimelineUiState.Content -> TimelineContent(state, actions)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun TimelineContent(s: TimelineUiState.Content, actions: TimelineActions) {
    val c = Ledger.colors
    val t = Ledger.type
    if (s.query != null) {
        Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 6.dp).height(48.dp).clip(RoundedCornerShape(12.dp)).background(c.paper2).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            Glyph(G.Search, size = 18.dp, color = c.ink2)
            Spacer(Modifier.width(10.dp))
            Box(Modifier.weight(1f)) {
                if (s.query.isEmpty()) Text("Payee, amount, UPI ID or note", style = t.body.copy(color = c.ink3))
                BasicTextField(s.query, { actions.search(it) }, textStyle = t.body, cursorBrush = SolidColor(c.ink), singleLine = true, modifier = Modifier.fillMaxWidth())
            }
        }
        if (s.query.isNotBlank() && s.matchCount != null) Text("${s.matchCount} ${if (s.matchCount == 1) "payment" else "payments"} match", style = t.label, modifier = Modifier.padding(horizontal = Space.margin, vertical = 2.dp))
    }
    SegmentedFilter(
        TimelineFilter.entries.map { it.label to if (it == TimelineFilter.NeedsReview) s.reviewCount else null },
        s.filter.ordinal, { actions.setFilter(TimelineFilter.entries[it]) }, alertIndex = TimelineFilter.NeedsReview.ordinal,
    )
    if (s.categoryFilter != null) {
        Row(Modifier.padding(horizontal = Space.margin, vertical = 10.dp)) { Chip("Category: ${s.categoryFilter}", true, {}) }
    } else if (s.accounts.size > 1) {
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = Space.margin, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("All accounts", s.account == null, { actions.setAccount(null) })
            s.accounts.forEach { (id, name) -> Chip(name, s.account == id, { actions.setAccount(id) }) }
        }
    }
    val rowsShown = s.items.any { it is TimelineItem.Day && it.group.rows.isNotEmpty() }
    LazyColumn(Modifier.fillMaxSize()) {
        if (s.review != null) item(key = "review") { ReviewBlock(s.review, actions) }
        if (!rowsShown) {
            item {
                when (s.filter) {
                    TimelineFilter.NeedsReview -> EmptyState("Nothing in Needs review.", "Every payment this month has a home.", tick = true)
                    else -> EmptyState("Nothing matches.", if (s.query != null) "No payee, amount, UPI ID or note matches \"${s.query}\"." else "Try another filter.")
                }
            }
        }
        s.items.forEachIndexed { idx, item ->
            when (item) {
                is TimelineItem.Month -> item(key = "m$idx") {
                    Column(Modifier.fillMaxWidth().padding(top = 28.dp)) {
                        Row(Modifier.padding(horizontal = Space.margin), verticalAlignment = Alignment.Bottom) {
                            Text(item.name, style = t.title, modifier = Modifier.weight(1f))
                            Text(Fmt.whole(item.outPaise), style = t.numS)
                        }
                        Spacer(Modifier.height(6.dp))
                        Rule(color = c.ink)
                    }
                }
                is TimelineItem.Day -> {
                    val g = item.group
                    if (g.rows.isEmpty() && !g.noSpend) return@forEachIndexed
                    stickyHeader(key = "h${g.date}") {
                        Row(Modifier.fillMaxWidth().background(c.paper).height(40.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                            val label = g.label.uppercase() + if (g.noSpend && g.rows.isEmpty()) " · NO SPEND" else ""
                            if (g.noSpend && g.rows.isEmpty()) { Box(Modifier.size(10.dp).background(c.lime)); Spacer(Modifier.width(8.dp)) }
                            Text(label, style = t.caps, modifier = Modifier.weight(1f))
                            val totals = buildList {
                                if (g.outPaise > 0) add(Fmt.money(g.outPaise) + if (g.inPaise > 0) " out" else "")
                                if (g.inPaise > 0) add("+" + Fmt.money(g.inPaise) + " in")
                            }.joinToString(" · ")
                            Text(if (g.noSpend && g.outPaise == 0L && g.inPaise == 0L) (if (g.rows.isEmpty()) "" else "No spend") else totals, style = t.numS)
                        }
                    }
                    if (g.label == "Today" && s.pausedLine != null) item(key = "pause") {
                        Text(s.pausedLine, style = t.label, modifier = Modifier.padding(horizontal = Space.margin, vertical = 8.dp))
                        Rule()
                    }
                    item(key = "r${g.date}-rule") { Rule() }
                    g.rows.forEach { r -> item(key = r.txnId) { LedgerRow(r, onClick = { actions.openRow(r.txnId) }) } }
                }
            }
        }
        item { Spacer(Modifier.height(32.dp)) }
    }
}

@Composable
private fun ReviewBlock(r: ReviewCard, actions: TimelineActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 12.dp)) {
        Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(2.dp).background(c.tangerine))
        Column(Modifier.padding(horizontal = Space.margin, vertical = 14.dp)) {
            Text(if (r.unsure) "IS THIS RIGHT?" else "MAYBE THE SAME?", style = t.caps.copy(color = c.tangerineInk))
            Spacer(Modifier.height(6.dp))
            Text(r.explanation, style = t.body)
            Spacer(Modifier.height(10.dp))
            r.lines.forEachIndexed { i, l ->
                if (i > 0) Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
                Row(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(l.title, style = t.subtitle.copy(fontSize = t.body.fontSize), maxLines = 1)
                        Text(l.detail, style = t.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(Fmt.money(l.amountPaise), style = t.num)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (r.unsure) {
                    LButton("It's right", { actions.rightAsRead(r.txnId) }, Modifier.weight(1f), compact = true)
                    LButton("Not a payment", { actions.notAPayment(r.txnId) }, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
                    return@Row
                }
                LButton("Same payment", { actions.samePayment(r.txnId) }, Modifier.weight(1f), compact = true)
                LButton("Two payments", { r.lines.lastOrNull()?.let { actions.twoPayments(it.evidenceId) } }, Modifier.weight(1f), kind = ButtonKind.Outline, compact = true)
            }
            Spacer(Modifier.height(4.dp))
            TextAction("Decide later", actions::decideLater, color = c.ink2, flushEnd = false, flushStart = true)
        }
        Rule()
    }
}
