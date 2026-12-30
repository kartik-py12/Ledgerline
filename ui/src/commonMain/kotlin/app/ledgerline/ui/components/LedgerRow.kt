package app.ledgerline.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.state.RowModel
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

/**
 * The amount row (design.md 2.2): stamp, payee and meta, amount right with source stamps and the
 * confidence meter under it, an optional tag line, and a hairline rule inset to the content column.
 * [fresh] gives the lime wash of a just-arrived payment that fades over 1.2 s (static paper2 for 3 s
 * with reduced motion).
 */
@Composable
fun LedgerRow(row: RowModel, onClick: () -> Unit, modifier: Modifier = Modifier, fresh: Boolean = false, rule: Boolean = true) {
    val c = Ledger.colors
    val t = Ledger.type
    val reduced = Ledger.motion.reduced
    val wash = remember(row.txnId, fresh) { Animatable(if (fresh) 1f else 0f) }
    LaunchedEffect(row.txnId, fresh) {
        if (fresh) { if (reduced) { kotlinx.coroutines.delay(3_000); wash.snapTo(0f) } else wash.animateTo(0f, tween(1200, 400, LinearEasing)) }
    }
    val cd = buildString {
        append(row.title); append(", "); append(if (row.credit) "received " else ""); append(Fmt.money(row.amountPaise))
        append(", "); append(row.meta)
        if (row.statusTag != null) append(", ${row.statusTag}")
        if (row.needsReview) append(", needs a look")
    }
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth()
                .drawBehind { if (wash.value > 0f) drawRect(if (reduced) c.paper2 else c.lime.copy(alpha = 0.4f * wash.value)) }
                .clickable(onClick = onClick)
                .semantics(mergeDescendants = true) { contentDescription = cd }
                .heightIn(min = 60.dp)
                .padding(horizontal = Space.margin, vertical = 14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Stamp(row.stamp, person = row.person, mono = row.stampMono, fill = if (fresh) c.sheet else c.paper2)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(row.title, style = t.subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (row.needsCategory) {
                    val parts = row.meta.split(" · ")
                    Row {
                        Text(parts.first() + " · ", style = t.label, maxLines = 1)
                        Text("Needs a category", style = t.label.copy(color = c.tangerineInk), maxLines = 1)
                        val rest = parts.drop(2)
                        if (rest.isNotEmpty()) Text(" · " + rest.joinToString(" · "), style = t.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Text(row.meta, style = t.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (row.tagLine != null) {
                    Spacer(Modifier.padding(top = 2.dp))
                    Text(row.tagLine, style = t.label.copy(color = if (row.needsReview) c.tangerineInk else c.ink2), maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Spacer(Modifier.width(10.dp))
            Column(horizontalAlignment = Alignment.End) {
                val amount = if (row.credit && !row.ownTransfer) "+" + Fmt.money(row.amountPaise) else Fmt.money(row.amountPaise)
                Text(
                    amount,
                    style = t.num.copy(
                        color = when { row.struck -> c.ink3; row.ownTransfer -> c.ink2; row.credit -> c.credit; else -> c.ink },
                        textDecoration = if (row.struck) TextDecoration.LineThrough else null,
                    ),
                    maxLines = 1,
                )
                Spacer(Modifier.padding(top = 4.dp))
                if (row.statusTag != null && row.struck) {
                    Text(row.statusTag.uppercase(), style = t.caps.copy(color = c.tangerineInk))
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        ConfidenceMeter(row.confidence, row.needsReview)
                        Spacer(Modifier.width(6.dp))
                        row.sources.forEach { SourceStamp(it) }
                    }
                }
            }
        }
        if (rule) Rule()
    }
}
