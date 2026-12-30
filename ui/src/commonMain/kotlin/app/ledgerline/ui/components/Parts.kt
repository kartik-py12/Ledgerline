package app.ledgerline.ui.components

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.layout
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

private val R1 = RoundedCornerShape(6.dp)
private val R2 = RoundedCornerShape(12.dp)

/** A 1dp ledger rule across the content column (inset by the side margin unless [full]). */
@Composable
fun Rule(modifier: Modifier = Modifier, color: Color = Ledger.colors.rule, full: Boolean = false, thickness: Dp = 1.dp) {
    Box(modifier.fillMaxWidth().padding(horizontal = if (full) 0.dp else Space.margin).height(thickness).background(color))
}

/** Caps kicker ("TODAY", "HOW WE KNOW") with an optional right text button. */
@Composable
fun Caps(text: String, modifier: Modifier = Modifier, color: Color = Ledger.colors.ink2, trailing: String? = null, onTrailing: (() -> Unit)? = null) {
    Row(modifier.fillMaxWidth().padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
        Text(text.uppercase(), style = Ledger.type.caps.copy(color = color), modifier = Modifier.weight(1f), maxLines = 1)
        if (trailing != null) TextAction(trailing, onTrailing ?: {})
    }
}

/**
 * A text button: ink 600 label, 48dp touch target. [flushEnd] (the default) puts the label's right edge
 * on the content margin like the amount column: the touch area extends past it instead of padding it in.
 * Pass false for a button that starts a line.
 */
@Composable
fun TextAction(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, color: Color = Ledger.colors.ink, enabled: Boolean = true, flushEnd: Boolean = true, flushStart: Boolean = false) {
    Box(
        modifier
            .layout { measurable, constraints ->
                // Draw the label without inner padding on the flush side(s); the 48dp target spills into the margin.
                val p = measurable.measure(constraints.copy(minWidth = 0))
                val pad = 12.dp.roundToPx()
                val w = p.width - (if (flushEnd) pad else 0) - (if (flushStart) pad else 0)
                layout(w.coerceAtLeast(0), p.height) { p.place(if (flushStart) -pad else 0, 0) }
            }
            .heightIn(min = 48.dp).clip(R2).clickable(enabled = enabled, role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Ledger.type.label.copy(color = if (enabled) color else Ledger.colors.ink3, fontWeight = FontWeight.SemiBold), maxLines = 1)
    }
}

/** Screen header (design.md 3, global header): display title left, up to two text buttons right. */
@Composable
fun Header(title: String, modifier: Modifier = Modifier, onBack: (() -> Unit)? = null, actions: @Composable RowScope.() -> Unit = {}) {
    Column(modifier.fillMaxWidth()) {
        if (onBack != null) {
            Row(Modifier.fillMaxWidth().height(48.dp).padding(start = 10.dp, end = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                BackButton(onBack)
                Spacer(Modifier.weight(1f))
                actions()
            }
            Text(title, style = Ledger.type.display, modifier = Modifier.padding(horizontal = Space.margin), maxLines = 2, overflow = TextOverflow.Ellipsis)
        } else {
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = Space.margin, end = Space.margin, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = Ledger.type.display, modifier = Modifier.weight(1f), maxLines = 1)
                actions()
            }
        }
    }
}

@Composable
fun BackButton(onBack: () -> Unit) {
    Row(
        Modifier.height(44.dp).clip(R2).clickable(role = Role.Button, onClick = onBack).padding(horizontal = 10.dp)
            .semantics { contentDescription = "Back" },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Glyph(G.Back, size = 20.dp)
    }
}

enum class ButtonKind { Primary, Outline, Alert, Lime }

/** Buttons: 56dp tall (48 compact), r2, subtitle text. No shadows. */
@Composable
fun LButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    kind: ButtonKind = ButtonKind.Primary,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val c = Ledger.colors
    val (bg, fg, border) = when (kind) {
        ButtonKind.Primary -> Triple(c.ink, c.paper, null)
        ButtonKind.Outline -> Triple(Color.Transparent, c.ink, c.rule2)
        ButtonKind.Alert -> Triple(c.tangerine, c.ink, null)
        ButtonKind.Lime -> Triple(c.lime, c.ink, null)
    }
    Row(
        modifier
            .heightIn(min = if (compact) 44.dp else 56.dp)
            .clip(R2)
            .background(bg)
            .let { if (border != null) it.border(1.dp, border, R2) else it }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .alpha(if (enabled) 1f else 0.4f)
            .padding(horizontal = if (compact) 14.dp else 20.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = (if (compact) Ledger.type.label.copy(fontWeight = FontWeight.SemiBold) else Ledger.type.subtitle.copy(fontSize = 16.sp)).copy(color = fg), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Filter chip (design.md 2.5): 40dp, r2, outline or ink fill, optional mono count. */
@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, count: Int? = null) {
    val c = Ledger.colors
    val bg by animateColorAsStateCompat(if (selected) c.ink else Color.Transparent)
    Row(
        modifier.height(40.dp).clip(R2).background(bg)
            .border(1.dp, if (selected) c.ink else c.rule2, R2)
            .clickable(role = Role.Tab, onClick = onClick)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Ledger.type.label.copy(color = if (selected) c.paper else c.ink), maxLines = 1)
        if (count != null) {
            Spacer(Modifier.width(6.dp))
            Text(count.toString(), style = Ledger.type.numS.copy(color = if (selected) c.lime else c.ink2))
        }
    }
}

@Composable
private fun animateColorAsStateCompat(target: Color) = androidx.compose.animation.animateColorAsState(
    target, if (Ledger.motion.reduced) tween(0) else tween(160, easing = Ease.standard), label = "chip",
)

/**
 * Segmented filter (design.md 2.6): text segments on a hairline, the selected one ink 600 with a 3dp
 * lime underline that slides between segments.
 */
@Composable
fun SegmentedFilter(options: List<Pair<String, Int?>>, selected: Int, onSelect: (Int) -> Unit, modifier: Modifier = Modifier, alertIndex: Int? = null) {
    val c = Ledger.colors
    Column(modifier.fillMaxWidth().padding(horizontal = Space.margin)) {
        Row(horizontalArrangement = Arrangement.spacedBy(22.dp)) {
            options.forEachIndexed { i, (label, count) ->
                val sel = i == selected
                Column(Modifier.width(androidx.compose.foundation.layout.IntrinsicSize.Max).clickable(role = Role.Tab) { onSelect(i) }.padding(top = 10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(label, style = Ledger.type.label.copy(fontSize = 15.sp, color = if (sel) c.ink else c.ink2, fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Medium), maxLines = 1)
                        if (count != null && count > 0) {
                            Spacer(Modifier.width(5.dp))
                            Text(count.toString(), style = Ledger.type.numS.copy(color = if (i == alertIndex && count > 0) c.tangerineInk else c.ink2))
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (sel) TabUnderline(rememberDrawIn(label, 0), Modifier.fillMaxWidth()) else Spacer(Modifier.height(3.dp))
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
    }
}

/** The 3dp lime underline of a selected tab or segment: skewed, with a ragged right end. */
@Composable
fun TabUnderline(progress: Float, modifier: Modifier = Modifier) {
    val lime = Ledger.colors.lime
    Canvas(modifier.height(3.dp)) {
        val w = size.width * progress
        if (w <= 0f) return@Canvas
        val path = androidx.compose.ui.graphics.Path().apply {
            moveTo(0f, size.height)
            lineTo(1.dp.toPx(), 0f)
            lineTo(w, 0.3f)
            lineTo(w - 1.5.dp.toPx(), size.height * 0.55f)
            lineTo(w - 0.5.dp.toPx(), size.height)
            close()
        }
        drawPath(path, lime)
    }
}

/** Tape (design.md 2.7): spent vs plan as a measuring tape with ruled ticks. */
@Composable
fun Tape(spent: Long, plan: Long, ticksEvery: Long, modifier: Modifier = Modifier, planLabel: String) {
    val c = Ledger.colors
    val t = Ledger.type
    val reduced = Ledger.motion.reduced
    val reserve = 24.dp
    val target = if (plan <= 0) (if (spent > 0) 2f else 0f) else spent.toFloat() / plan
    val frac by animateFloatAsState(target, if (reduced) tween(0) else tween(420, 120, Ease.emphasis), label = "tape")
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val tickStyle = t.numS.copy(fontSize = 11.sp, color = c.ink2)
    val planStyle = t.numS.copy(color = c.ink)
    Canvas(modifier.fillMaxWidth().height(78.dp).semantics { contentDescription = "Spent ${spokenAmount(spent)} of ${spokenAmount(plan)}" }) {
        val labelBand = 18.dp.toPx()
        val top = labelBand
        val h = 28.dp.toPx()
        val usable = size.width - reserve.toPx()
        drawRect(c.paper2, Offset(0f, top), Size(usable, h))
        drawRect(c.paper2.copy(alpha = 0.5f), Offset(usable, top), Size(reserve.toPx(), h))
        val spentW = (usable * frac).coerceAtMost(size.width)
        drawRect(c.ink, Offset(0f, top), Size(minOf(spentW, usable), h))
        if (spentW > usable) {
            val over = spentW - usable
            drawRect(c.tangerine, Offset(usable, top), Size(over, h))
            // torn edge at the far end
            val path = androidx.compose.ui.graphics.Path()
            val ex = size.width
            path.moveTo(ex, top)
            var y = top
            var flip = false
            while (y < top + h) { y += 4.dp.toPx(); path.lineTo(if (flip) ex else ex - 4.dp.toPx(), minOf(y, top + h)); flip = !flip }
            path.lineTo(ex + 1f, top + h); path.lineTo(ex + 1f, top); path.close()
            drawPath(path, c.paper)
        }
        if (plan > 0 && ticksEvery > 0) {
            val count = (plan / ticksEvery).toInt()
            // Large plans put the figures closer together than they are wide: then only every second, third… is written.
            val widest = measurer.measure(app.ledgerline.core.MoneyFormat.wholeRupees(count * ticksEvery), tickStyle).size.width
            val every = tapeLabelEvery(usable * (4 * ticksEvery).toFloat() / plan, widest + 8.dp.toPx())
            for (i in 1..count) {
                val x = usable * (i * ticksEvery).toFloat() / plan
                if (x >= usable - 1f) break
                val major = i % 4 == 0
                val tickColor = if (x < minOf(spentW, usable)) c.paper.copy(alpha = 0.45f) else c.rule2
                drawLine(tickColor, Offset(x, top), Offset(x, top + (if (major) 12.dp else 6.dp).toPx()), 1.dp.toPx())
                if (major && (i / 4) % every == 0) {
                    val lay = measurer.measure(app.ledgerline.core.MoneyFormat.wholeRupees(i * ticksEvery), tickStyle)
                    drawText(lay, topLeft = Offset(x - lay.size.width / 2f, 0f))
                }
            }
        }
        // plan marker: 2dp ink line, 36dp tall, with the plan figure under it
        val markerTop = top - 4.dp.toPx()
        drawLine(c.ink, Offset(usable, markerTop), Offset(usable, markerTop + 36.dp.toPx()), 2.dp.toPx())
        val lay = measurer.measure(planLabel, planStyle)
        drawText(lay, topLeft = Offset((usable - lay.size.width).coerceAtLeast(0f), markerTop + 37.dp.toPx()))
    }
}

/** Every how many major ticks get a figure, so that figures needing [need] pixels don't touch at [spacing] apart. */
internal fun tapeLabelEvery(spacing: Float, need: Float): Int =
    if (spacing <= 0f) 1 else kotlin.math.ceil(need / spacing).toInt().coerceAtLeast(1)

/** Tally (design.md 2.8): ink strokes, every fifth a cross-stroke over the previous four. */
@Composable
fun Tally(days: Int, modifier: Modifier = Modifier, newStroke: Boolean = false, preview: Boolean = false) {
    val c = Ledger.colors
    val real = if (days > 30) 5 else days
    // preview: the next stroke (tomorrow's) drawn at 30% so a coming cross-stroke is visible.
    val shown = real + if (preview) 1 else 0
    val drawIn = rememberDrawIn(days, 300)
    val last = if (newStroke) drawIn else 1f
    Row(modifier.semantics { contentDescription = "$days days in a row" }, verticalAlignment = Alignment.CenterVertically) {
        if (days > 30) Text("30+ ·", style = Ledger.type.numS.copy(color = c.ink2), modifier = Modifier.padding(end = 6.dp))
        val groups = (shown + 4) / 5
        val w = (groups * 5 * 5 + groups * 6).dp
        Canvas(Modifier.width(if (shown == 0) 1.dp else w).height(18.dp)) {
            val sw = 2.dp.toPx()
            val gap = 5.dp.toPx()
            val h = 16.dp.toPx()
            val top = 1.dp.toPx()
            var x = 1.dp.toPx()
            val leans = floatArrayOf(2f, -3f, 1.5f, -1f, 3.5f, -2.5f, 0.5f, 2.5f, -3.5f, 1f)
            for (i in 0 until shown) {
                val inGroup = i % 5
                val frac = if (i == real - 1) last else 1f
                val ink = if (i >= real) c.ink.copy(alpha = 0.3f) else c.ink
                if (inGroup < 4) {
                    val lean = leans[i % leans.size] * 0.07f * h / 4f
                    val x0 = x + lean
                    val x1 = x - lean
                    drawLine(ink, Offset(x0, top), Offset(x0 + (x1 - x0) * frac, top + h * frac), sw, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    x += gap
                } else {
                    val start = x - gap * 4 - 2.dp.toPx()
                    drawLine(ink, Offset(start, top + h * 0.8f), Offset(start + (x - start + 1.dp.toPx()) * frac, top + h * 0.8f - h * 0.6f * frac), sw, cap = androidx.compose.ui.graphics.StrokeCap.Round)
                    x += 6.dp.toPx()
                }
            }
        }
    }
}

/**
 * Goal progress bar (design.md 2.10): 6dp, square; milestone ticks at 25/50/75% are 10dp rule2 notches
 * that stand above and below the bar, drawn behind the fill so the fill stays one solid run; a lime
 * stroke runs under the fill when a milestone was passed today (or along the whole bar when reached).
 */
@Composable
fun ProgressBar(fraction: Float, modifier: Modifier = Modifier, milestoneAt: Float? = null, full: Boolean = false) {
    val c = Ledger.colors
    val f by animateFloatAsState(fraction.coerceIn(0f, 1f), if (Ledger.motion.reduced) tween(0) else tween(420, easing = Ease.emphasis), label = "progress")
    Canvas(modifier.fillMaxWidth().height(16.dp).semantics { contentDescription = "${app.ledgerline.ui.Fmt.percentOf(fraction)} percent" }) {
        val h = 6.dp.toPx()
        val top = (size.height - h) / 2
        if (milestoneAt != null || full) {
            val to = if (full) size.width else size.width * milestoneAt!!
            drawRect(c.lime, Offset(0f, top + h - 1.dp.toPx()), Size(to, 6.dp.toPx()))
        }
        for (i in 1..3) {
            val x = size.width * i / 4f
            drawLine(c.rule2, Offset(x, top - 2.dp.toPx()), Offset(x, top + h + 2.dp.toPx()), 1.dp.toPx())
        }
        drawRect(c.paper2, Offset(0f, top), Size(size.width, h))
        drawRect(c.ink, Offset(0f, top), Size(size.width * f, h))
    }
}

/** Source letter stamp (design.md 2.3). */
@Composable
fun SourceStamp(letter: Char, modifier: Modifier = Modifier) {
    val c = Ledger.colors
    Box(modifier.size(16.dp).clip(RoundedCornerShape(4.dp)).border(1.dp, c.rule2, RoundedCornerShape(4.dp)), contentAlignment = Alignment.Center) {
        Text(letter.toString(), style = Ledger.type.numS.copy(fontSize = 10.sp, lineHeight = 12.sp, fontWeight = FontWeight.SemiBold, color = c.ink2))
    }
}

/** Confidence meter (design.md 2.4): four bottom-aligned ticks; tangerine plus a dot when it needs review. */
@Composable
fun ConfidenceMeter(confidence: Double, needsReview: Boolean, modifier: Modifier = Modifier) {
    val c = Ledger.colors
    val filled = when { confidence >= 0.99 -> 4; confidence >= 0.85 -> 3; confidence >= 0.6 -> 2; else -> 1 }
    val fill = if (needsReview) c.tangerine else c.ink
    Row(modifier.semantics { contentDescription = if (needsReview) "Needs a look" else "Confidence $filled of 4" }, verticalAlignment = Alignment.Bottom) {
        Canvas(Modifier.size(width = 18.dp, height = 10.dp)) {
            for (i in 0 until 4) {
                val x = i * 5.dp.toPx()
                drawRect(if (i < filled) fill else c.rule2, Offset(x, 0f), Size(3.dp.toPx(), size.height))
            }
        }
        if (needsReview) { Spacer(Modifier.width(3.dp)); Box(Modifier.size(6.dp).clip(CircleShape).background(c.tangerine)) }
    }
}

/** Payee stamp (design.md 2.2): initials on paper2; people get a circle; a mono mark for special rows. */
@Composable
fun Stamp(text: String, modifier: Modifier = Modifier, person: Boolean = false, size: Dp = 36.dp, mono: Boolean = false, fill: Color = Ledger.colors.paper2) {
    val c = Ledger.colors
    val shape = if (person) CircleShape else RoundedCornerShape(if (size > 40.dp) 10.dp else 6.dp)
    Box(modifier.size(size).clip(shape).background(fill), contentAlignment = Alignment.Center) {
        val base = if (mono) Ledger.type.num.copy(fontWeight = FontWeight.SemiBold) else Ledger.type.title.copy(fontWeight = FontWeight.SemiBold)
        Text(text, style = base.copy(fontSize = (15 * size.value / 36).sp, lineHeight = (18 * size.value / 36).sp, color = c.ink), maxLines = 1)
    }
}

fun initials(name: String): String {
    val words = name.split(' ', '-', '.').filter { it.isNotBlank() && it.first().isLetterOrDigit() }
    return when {
        words.isEmpty() -> "?"
        words.size == 1 -> words[0].take(2).uppercase()
        else -> (words[0].take(1) + words[1].take(1)).uppercase()
    }
}

/** A small r1 tag ("DECLINED", "Done", "Not yet"). */
@Composable
fun Tag(text: String, modifier: Modifier = Modifier, color: Color = Ledger.colors.ink2, filled: Color? = null, caps: Boolean = true) {
    val c = Ledger.colors
    Box(
        modifier.clip(R1).let { if (filled != null) it.background(filled) else it.border(1.dp, c.rule2, R1) }.padding(horizontal = 6.dp, vertical = 1.dp),
    ) {
        Text(if (caps) text.uppercase() else text, style = (if (caps) Ledger.type.caps else Ledger.type.label).copy(color = color), maxLines = 1)
    }
}

enum class NoteKind { Win, Over, Info }

/**
 * "Did this go through?" for a pending payment: a neutral margin note with the two answers under it
 * (it went through: counted; it didn't: not counted). Used on Today.
 */
@Composable
fun PendingCheckNote(text: String, wentThrough: () -> Unit, didnt: () -> Unit) {
    Column {
        MarginNote(text, kind = NoteKind.Info, maxLines = 3)
        Row(Modifier.fillMaxWidth().padding(start = Space.margin + 20.dp, end = Space.margin, top = 2.dp), horizontalArrangement = Arrangement.spacedBy(18.dp)) {
            TextAction("It went through", wentThrough, flushEnd = false, flushStart = true)
            TextAction("It didn't", didnt, color = Ledger.colors.ink2, flushEnd = false)
        }
    }
}

/**
 * Margin note (design.md 2.14): a small filled lime square, then a line in the encouraging voice. Lime
 * is spent only on wins; [NoteKind.Over] uses a tangerine square and [NoteKind.Info] (neutral system
 * news: "Only questions to the Mac are off") a hollow rule2 square.
 */
@Composable
fun MarginNote(text: String, modifier: Modifier = Modifier, mark: Color = Ledger.colors.lime, kind: NoteKind = NoteKind.Win, maxLines: Int = 2) {
    val c = Ledger.colors
    Row(modifier.fillMaxWidth().padding(horizontal = Space.margin), verticalAlignment = Alignment.Top) {
        val square = Modifier.padding(top = 6.dp).size(10.dp)
        when (kind) {
            NoteKind.Win -> Box(square.background(mark))
            NoteKind.Over -> Box(square.background(c.tangerine))
            NoteKind.Info -> Box(square.border(1.5.dp, c.rule2))
        }
        Spacer(Modifier.width(10.dp))
        Text(text, style = Ledger.type.body, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
    }
}

enum class DotStyle { Credit, Tangerine, TangerineRing, Ink2, Hollow, Lime }

/** Status chip (design.md 2.15): 32dp pill, 1dp outline, an 8dp dot and a label. */
@Composable
fun StatusChip(text: String, dot: DotStyle, modifier: Modifier = Modifier, pulse: Boolean = false, onClick: (() -> Unit)? = null) {
    val c = Ledger.colors
    val shape = RoundedCornerShape(999.dp)
    val alpha = if (pulse && !Ledger.motion.reduced) {
        val tr = rememberInfiniteTransition(label = "dot")
        tr.animateFloat(0.35f, 1f, infiniteRepeatable(tween(800), RepeatMode.Reverse), label = "a").value
    } else 1f
    Row(
        modifier.height(32.dp).clip(shape).border(1.dp, c.rule2, shape)
            .let { if (onClick != null) it.clickable(role = Role.Button, onClick = onClick) else it }
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StatusDot(dot, Modifier.alpha(alpha))
        Spacer(Modifier.width(8.dp))
        Text(text, style = Ledger.type.label.copy(color = c.ink), maxLines = 1)
    }
}

@Composable
fun StatusDot(dot: DotStyle, modifier: Modifier = Modifier, size: Dp = 8.dp) {
    val c = Ledger.colors
    Canvas(modifier.size(size)) {
        val r = this.size.minDimension / 2
        when (dot) {
            DotStyle.Credit -> drawCircle(c.credit, r)
            DotStyle.Tangerine -> drawCircle(c.tangerine, r)
            DotStyle.Lime -> drawCircle(c.lime, r)
            DotStyle.Ink2 -> drawCircle(c.ink2, r)
            DotStyle.TangerineRing -> drawCircle(c.tangerine, r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
            DotStyle.Hollow -> drawCircle(c.ink2, r - 0.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
        }
    }
}

/** Custom toggle (rFull): ink track when on with a lime knob. */
@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, modifier: Modifier = Modifier) {
    val c = Ledger.colors
    val x by animateFloatAsState(if (checked) 1f else 0f, if (Ledger.motion.reduced) tween(0) else tween(160, easing = Ease.standard), label = "toggle")
    Box(
        modifier.size(48.dp, 28.dp).clip(RoundedCornerShape(999.dp)).background(if (checked) c.ink else c.paper2)
            .border(1.dp, if (checked) c.ink else c.rule2, RoundedCornerShape(999.dp))
            .clickable(role = Role.Switch) { onChange(!checked) },
    ) {
        Box(Modifier.offset(x = 3.dp + 20.dp * x, y = 3.dp).size(22.dp).clip(CircleShape).background(if (checked) c.lime else c.sheet)
            .border(1.dp, if (checked) c.lime else c.rule2, CircleShape))
    }
}

/**
 * A ruled block: space and rules instead of cards. [topRule] sets a heavier top rule (2dp ink for an
 * answer, 2dp tangerine for something to review); [fill] gives the pinned paper2 block.
 */
@Composable
fun RuledBlock(modifier: Modifier = Modifier, topRule: Color? = null, fill: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    val c = Ledger.colors
    Column(modifier.fillMaxWidth().let { if (fill != null) it.background(fill) else it }) {
        if (topRule != null) Box(Modifier.fillMaxWidth().padding(horizontal = if (fill != null) 0.dp else Space.margin).height(2.dp).background(topRule))
        else Rule(full = fill != null)
        Column(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 16.dp), content = content)
        Rule(full = fill != null, color = if (fill != null) c.rule else c.rule)
    }
}

/** Label-left, value-right row of a facts table. */
@Composable
fun FactRow(label: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false, valueColor: Color = Ledger.colors.ink, trailing: (@Composable RowScope.() -> Unit)? = null, onClick: (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().let { if (onClick != null) it.clickable(onClick = onClick) else it }.heightIn(min = 52.dp).padding(horizontal = Space.margin, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = Ledger.type.label, modifier = Modifier.widthIn(min = 96.dp))
            Spacer(Modifier.width(12.dp))
            Text(value, style = (if (mono) Ledger.type.numS.copy(fontSize = 15.sp) else Ledger.type.body).copy(color = valueColor), textAlign = TextAlign.End, modifier = Modifier.weight(1f), maxLines = 3, overflow = TextOverflow.Ellipsis)
            if (trailing != null) { Spacer(Modifier.width(8.dp)); trailing() }
        }
        Rule()
    }
}

/** Placeholder for loading: an empty 60dp ledger line, nothing else (design: never a spinner). */
@Composable
fun EmptyLine(modifier: Modifier = Modifier, height: Dp = 60.dp) {
    Column(modifier.fillMaxWidth()) { Spacer(Modifier.height(height - 1.dp)); Rule() }
}

/** A slow breathing alpha for loading marks; static at 0.45 when motion is reduced. */
@Composable
fun breathe(min: Float = 0.3f, max: Float = 0.6f): Float {
    if (Ledger.motion.reduced) return (min + max) / 2
    val t = rememberInfiniteTransition(label = "breathe")
    return t.animateFloat(min, max, infiniteRepeatable(tween(1600, easing = androidx.compose.animation.core.LinearEasing), RepeatMode.Reverse), label = "b").value
}

/**
 * Empty state (design.md 2.13): no illustration; three faint ledger lines, a title, a body and an
 * optional outline button.
 */
@Composable
fun EmptyState(title: String, body: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}, primary: Boolean = false, tick: Boolean = false) {
    val c = Ledger.colors
    Column(modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 8.dp)) {
        repeat(3) { Spacer(Modifier.height(14.dp)); Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule)) }
        Spacer(Modifier.height(22.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (tick) { Box(Modifier.size(12.dp).background(c.lime)); Spacer(Modifier.width(10.dp)) }
            Text(title, style = Ledger.type.title)
        }
        Spacer(Modifier.height(6.dp))
        Text(body, style = Ledger.type.body.copy(color = c.ink2))
        if (action != null) { Spacer(Modifier.height(18.dp)); LButton(action, onAction, kind = if (primary) ButtonKind.Primary else ButtonKind.Outline, compact = true) }
    }
}

/**
 * Where sheets draw: [AppFrame] provides one so a sheet's scrim covers the status bar and the tab bar
 * too. Without a host (a bare screen in a test) the sheet draws in place.
 */
class OverlayHost {
    var content: (@Composable BoxScope.() -> Unit)? by androidx.compose.runtime.mutableStateOf(null)
}

val LocalOverlayHost = androidx.compose.runtime.staticCompositionLocalOf<OverlayHost?> { null }

/** Bottom sheet (design.md 2.11): white sheet, r3 top corners, 32% ink scrim, 1dp rule top edge. */
@Composable
fun BoxScope.Sheet(onDismiss: () -> Unit, modifier: Modifier = Modifier, title: String? = null, heightFraction: Float? = null, content: @Composable ColumnScope.() -> Unit) {
    val host = LocalOverlayHost.current
    val body: @Composable BoxScope.() -> Unit = { SheetBody(onDismiss, modifier, title, heightFraction, content) }
    if (host == null) { body(); return }
    val latest = androidx.compose.runtime.rememberUpdatedState(body)
    androidx.compose.runtime.DisposableEffect(host) {
        host.content = { latest.value(this) }
        onDispose { host.content = null }
    }
}

@Composable
private fun BoxScope.SheetBody(onDismiss: () -> Unit, modifier: Modifier, title: String?, heightFraction: Float?, content: @Composable ColumnScope.() -> Unit) {
    val c = Ledger.colors
    Box(Modifier.matchParentSize().background(c.ink.copy(alpha = 0.32f)).clickable(onClick = onDismiss))
    Column(
        modifier.align(Alignment.BottomCenter).fillMaxWidth()
            .let { if (heightFraction != null) it.fillMaxHeight(heightFraction) else it }
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(c.sheet)
            .drawBehind { drawLine(c.rule, Offset(0f, 0f), Offset(size.width, 0f), 1.dp.toPx()) }
            .clickable(enabled = false) {}
            .padding(bottom = 32.dp),
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(c.rule2))
        }
        if (title != null) Text(title, style = Ledger.type.title, modifier = Modifier.padding(start = Space.margin, end = Space.margin, top = 20.dp, bottom = 8.dp))
        content()
    }
}

/** Toast (design.md 2.12): ink fill, r2, paper label, optional lime action. The app's only shadow. */
@Composable
fun Toast(text: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    val c = Ledger.colors
    Row(
        modifier.fillMaxWidth().padding(horizontal = Space.margin)
            .androidxShadow()
            .clip(R2).background(c.ink).heightIn(min = 52.dp).padding(start = 16.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Ledger.type.label.copy(color = c.paper), modifier = Modifier.weight(1f).padding(vertical = 14.dp), maxLines = 2)
        if (action != null) {
            Box(Modifier.clip(R2).clickable(role = Role.Button, onClick = onAction).padding(horizontal = 10.dp, vertical = 10.dp)) {
                Text(action, style = Ledger.type.label.copy(color = c.lime, fontWeight = FontWeight.SemiBold))
            }
        }
    }
}

private fun Modifier.androidxShadow(): Modifier = this.then(
    Modifier.drawBehind {
        // 0 6dp 16dp rgba(20,32,25,0.18), approximated with stacked translucent rounded rects.
        val steps = 6
        for (i in 1..steps) {
            val spread = 16.dp.toPx() * i / steps
            drawRoundRect(
                Color(0xFF142019).copy(alpha = 0.18f / steps),
                topLeft = Offset(-spread / 2, 6.dp.toPx() - spread / 2 + spread / 3),
                size = Size(size.width + spread, size.height + spread * 0.6f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(12.dp.toPx() + spread / 2),
            )
        }
    },
)

/** Initial vertical scroll for screen previews (0 on the phone); lets the renderer show lower parts. */
val LocalInitialScroll = androidx.compose.runtime.compositionLocalOf { 0 }

@Composable
fun screenScroll(): androidx.compose.foundation.ScrollState = androidx.compose.foundation.rememberScrollState(LocalInitialScroll.current)
