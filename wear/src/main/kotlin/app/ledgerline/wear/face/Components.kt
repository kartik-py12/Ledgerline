package app.ledgerline.wear.face

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ledgerline.wear.logic.RingArc
import app.ledgerline.wear.logic.RingModel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The Today ring (design.md §2.9): track, 25/50/75% ticks, lime arc of what's LEFT clockwise from
 * 12 o'clock; when over, the lime is gone and a tangerine arc shows the overspend ([RingModel]).
 */
@Composable
fun Ring(leftFraction: Float, overFraction: Float, stroke: Dp, modifier: Modifier = Modifier, dimmed: Boolean = false) {
    val ambient = LocalAmbient.current
    Canvas(modifier) {
        val sw = stroke.toPx()
        val inset = sw / 2f + 1.dp.toPx()
        val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
        val topLeft = Offset(inset, inset)
        val alpha = if (dimmed) 0.5f else 1f
        if (ambient) {
            drawArc(WatchColors.Paper2, -90f, 360f, false, topLeft, arcSize, style = Stroke(2.dp.toPx()))
            if (leftFraction > 0f) drawArc(WatchColors.Paper2, -90f, 360f * leftFraction, false, topLeft, arcSize, style = Stroke(sw / 3f, cap = StrokeCap.Butt))
            return@Canvas
        }
        drawArc(WatchColors.Night2, -90f, 360f, false, topLeft, arcSize, style = Stroke(sw))
        // Ticks at 25/50/75% on the track.
        val r = arcSize.width / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        for (q in 1..3) {
            val a = (-90f + q * 90f) * (PI / 180f).toFloat()
            val outer = Offset(c.x + (r + sw / 2f) * cos(a), c.y + (r + sw / 2f) * sin(a))
            val inner = Offset(c.x + (r - sw / 2f) * cos(a), c.y + (r - sw / 2f) * sin(a))
            drawLine(WatchColors.NightRule, inner, outer, strokeWidth = 2.dp.toPx())
        }
        for (arc in RingModel.arcs(leftFraction, overFraction)) {
            val color = when (arc.role) {
                RingArc.Role.TRACK -> continue // drawn above, under the ticks
                RingArc.Role.LEFT -> WatchColors.Lime
                RingArc.Role.OVER -> WatchColors.Tangerine
            }
            drawArc(color.copy(alpha = alpha), -90f, arc.sweepDeg, false, topLeft, arcSize, style = Stroke(sw, cap = StrokeCap.Butt))
        }
    }
}

/**
 * The highlighter stroke behind a number (design.md §2.1, watch variant): it runs under the lower
 * part of the digits only (about a quarter of the cap height), so paper-coloured digits stay readable; ragged top/bottom, cut end,
 * rotated −1.5°. Fixed wobble so it is identical every frame.
 */
fun Modifier.highlighter(color: Color, enabled: Boolean = true): Modifier = if (!enabled) this else drawBehind { drawHighlighter(color) }

private val WOBBLE = floatArrayOf(0.0f, 0.6f, -0.4f, 0.9f, -0.7f, 0.3f, -0.2f, 0.8f, -0.5f, 0.4f, 0.0f)

fun DrawScope.drawHighlighter(color: Color) {
    val left = -6.dp.toPx()
    val right = size.width + 10.dp.toPx()
    // Glyph box for a line-height = font-size face: baseline ~ 80% down; digits ~ 70% tall.
    // Kept low (ui-review.md finding 32): paper digits on lime are low contrast, so the stroke covers
    // only the bottom of the glyphs and the band under the baseline.
    val bottom = size.height * 0.97f
    val top = size.height * 0.71f
    val w = 1.5.dp.toPx()
    val p = Path()
    val n = WOBBLE.size - 1
    p.moveTo(left, top + WOBBLE[0] * w)
    for (i in 1..n) p.lineTo(left + (right - left) * i / n, top + WOBBLE[i] * w)
    // Cut end at ~80°.
    p.lineTo(right - (bottom - top) * 0.18f, bottom + WOBBLE[n - 1] * w)
    for (i in n - 1 downTo 0) p.lineTo(left + (right - left) * i / n, bottom - WOBBLE[(i + 3) % n] * w)
    p.close()
    rotate(-1.5f, pivot = Offset(size.width / 2f, (top + bottom) / 2f)) { drawPath(p, color) }
}

/** The hero number with its paise at half size: "₹290" ".59". */
@Composable
fun HeroNumber(sign: String, rupees: String, paise: String, color: Color, stroke: Color?, modifier: Modifier = Modifier) {
    val ambient = LocalAmbient.current
    Row(modifier, verticalAlignment = Alignment.Bottom) {
        BasicText(sign + rupees, style = WatchType.hero(color), modifier = Modifier.highlighter(stroke ?: Color.Transparent, enabled = stroke != null && !ambient))
        if (paise.isNotEmpty()) {
            BasicText(paise, style = WatchType.hero(WatchColors.Paper2).copy(fontSize = 20.sp, lineHeight = 20.sp), modifier = Modifier.padding(bottom = 6.dp))
        }
    }
}

/** Tally marks for the save streak (design.md §2.8), compact watch size. */
@Composable
fun Tally(days: Int, modifier: Modifier = Modifier, color: Color = WatchColors.Paper2) {
    val shown = days.coerceIn(0, 10)
    if (shown == 0) return
    val groups = (shown + 4) / 5
    val width = (groups * 5 * 4 + groups * 4).dp
    Canvas(modifier.size(width = width, height = 10.dp)) {
        val gap = 4.dp.toPx()
        val h = size.height
        val sw = 1.5.dp.toPx()
        var x = 0f
        var drawn = 0
        val leans = floatArrayOf(0.6f, -0.4f, 0.3f, -0.6f, 0.2f)
        repeat(groups) {
            val inGroup = minOf(5, shown - drawn)
            val start = x
            for (i in 0 until minOf(4, inGroup)) {
                val lean = leans[i] * 1.dp.toPx()
                drawLine(color, Offset(x + lean, 0f), Offset(x - lean, h), strokeWidth = sw, cap = StrokeCap.Round)
                x += gap
            }
            if (inGroup == 5) drawLine(color, Offset(start - gap * 0.4f, h * 0.85f), Offset(x - gap * 0.6f, h * 0.15f), strokeWidth = sw, cap = StrokeCap.Round)
            drawn += inGroup
            x += gap
        }
    }
}

/** 52dp pill chip (design.md §1.4 watch chips). [primary] = lime fill with ink text. */
@Composable
fun WatchChip(
    label: String,
    modifier: Modifier = Modifier,
    secondary: String? = null,
    primary: Boolean = false,
    selected: Boolean = false,
    trailing: String? = null,
    trailingColor: Color = WatchColors.Paper,
    leading: (@Composable () -> Unit)? = null,
    /** The secondary line is a figure, time or count (mono); words use the body face (design.md §1.3). */
    secondaryMono: Boolean = false,
    onClick: (() -> Unit)? = null,
) {
    val fill = when {
        primary -> WatchColors.Lime
        selected -> WatchColors.Paper
        else -> WatchColors.Night2
    }
    val text = if (primary || selected) WatchColors.Ink else WatchColors.Paper
    val text2 = if (primary || selected) WatchColors.Ink.copy(alpha = 0.75f) else WatchColors.Paper2
    Row(
        modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 52.dp)
            .background(fill, RoundedCornerShape(26.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(10.dp))
        }
        Column(Modifier.weight(1f)) {
            BasicText(label, style = WatchType.body(text), maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (secondary != null) BasicText(secondary, style = if (secondaryMono) WatchType.numS(text2) else WatchType.label(text2), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            BasicText(trailing, style = WatchType.num(if (primary || selected) WatchColors.Ink else trailingColor))
        }
    }
}

/**
 * A small chip: outline (a pick), [selected] (paper fill), or [source] (night2 fill, no outline: the
 * account a quick add comes "from", so it never reads as one more payee pick).
 */
@Composable
fun SmallChip(label: String, modifier: Modifier = Modifier, selected: Boolean = false, source: Boolean = false, onClick: (() -> Unit)? = null) {
    Box(
        modifier
            .defaultMinSize(minHeight = 40.dp)
            .let {
                when {
                    selected -> it.background(WatchColors.Paper, CircleShape)
                    source -> it.background(WatchColors.Night2, RoundedCornerShape(10.dp))
                    else -> it.border(1.dp, WatchColors.NightRule, CircleShape)
                }
            }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(label, style = WatchType.label(if (selected) WatchColors.Ink else WatchColors.Paper))
    }
}

/** A lane stamp ("BUY NOW"): ink caps on a filled tag. */
@Composable
fun Stamp(text: String, fill: Color, modifier: Modifier = Modifier) {
    Box(modifier.background(fill, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 1.dp)) {
        BasicText(text, style = WatchType.caps(WatchColors.Ink).copy(fontSize = 10.sp, lineHeight = 13.sp))
    }
}

/** Square payee stamp with a two-letter monogram (design.md §2.2: no emoji). */
@Composable
fun Monogram(text: String, modifier: Modifier = Modifier, round: Boolean = false) {
    Box(
        modifier.size(30.dp).background(WatchColors.NightRule, if (round) CircleShape else RoundedCornerShape(6.dp)),
        contentAlignment = Alignment.Center,
    ) {
        BasicText(text, style = WatchType.label(WatchColors.Paper).copy(fontFamily = LocalWatchFonts.current.display, fontSize = 12.sp))
    }
}

/** Goal progress as a mini 270° arc (design.md §4.4), with the percent inside when [label] is given. */
@Composable
fun MiniArc(fraction: Float, modifier: Modifier = Modifier, label: String? = null, size: Dp = 30.dp) {
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val sw = 3.dp.toPx()
            val inset = sw / 2f
            val s = Size(this.size.width - sw, this.size.height - sw)
            drawArc(WatchColors.NightRule, 135f, 270f, false, Offset(inset, inset), s, style = Stroke(sw))
            drawArc(WatchColors.Lime, 135f, 270f * fraction.coerceIn(0f, 1f), false, Offset(inset, inset), s, style = Stroke(sw))
        }
        if (label != null) BasicText(label, style = WatchType.numS(WatchColors.Paper).copy(fontSize = 11.sp, lineHeight = 12.sp))
    }
}

/** The drawn mic glyph (design.md §2.16): rounded capsule outline, stem and base. */
fun DrawScope.drawMic(color: Color, scale: Float = 1f) {
    val w = 14.dp.toPx() * scale
    val h = 22.dp.toPx() * scale
    val sw = 2.5.dp.toPx() * scale
    val cx = size.width / 2f
    val top = size.height / 2f - h * 0.7f
    drawRoundRect(color, Offset(cx - w / 2f, top), Size(w, h), androidx.compose.ui.geometry.CornerRadius(w / 2f), style = Stroke(sw))
    val cupTop = top + h * 0.45f
    drawArc(color, 0f, 180f, false, Offset(cx - w, cupTop), Size(w * 2f, h * 0.85f), style = Stroke(sw))
    drawLine(color, Offset(cx, cupTop + h * 0.85f), Offset(cx, cupTop + h * 1.1f), strokeWidth = sw)
    drawLine(color, Offset(cx - w * 0.6f, cupTop + h * 1.1f), Offset(cx + w * 0.6f, cupTop + h * 1.1f), strokeWidth = sw, cap = StrokeCap.Round)
}

/** Big round push-to-talk button: lime ring, ink fill, paper mic (design.md §4.5). */
@Composable
fun MicButton(modifier: Modifier = Modifier, size: Dp = 88.dp, listening: Boolean = false, contentDescription: String = "Ask", onClick: (() -> Unit)? = null) {
    Canvas(
        modifier
            .size(size)
            .semantics { this.contentDescription = contentDescription }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) {
        val ring = (if (listening) 6.dp else 4.dp).toPx()
        drawCircle(WatchColors.Ink, radius = this.size.minDimension / 2f - ring)
        drawCircle(WatchColors.Lime, radius = this.size.minDimension / 2f - ring / 2f, style = Stroke(ring))
        drawMic(WatchColors.Paper)
    }
}

/** A drawn check (two strokes) for the Add button. */
@Composable
fun CheckButton(modifier: Modifier = Modifier, size: Dp = 56.dp, contentDescription: String = "Add", onClick: (() -> Unit)? = null) {
    Canvas(
        modifier.size(size).semantics { this.contentDescription = contentDescription }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) {
        drawCircle(WatchColors.Lime)
        val s = this.size.minDimension
        val sw = 3.5.dp.toPx()
        drawLine(WatchColors.Ink, Offset(s * 0.30f, s * 0.52f), Offset(s * 0.44f, s * 0.66f), strokeWidth = sw, cap = StrokeCap.Round)
        drawLine(WatchColors.Ink, Offset(s * 0.44f, s * 0.66f), Offset(s * 0.71f, s * 0.36f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

/** A round +/− nudge button. */
@Composable
fun NudgeButton(plus: Boolean, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Canvas(
        modifier.size(40.dp).semantics { contentDescription = if (plus) "More" else "Less" }
            .let { if (onClick != null) it.clickable(onClick = onClick) else it },
    ) {
        drawCircle(WatchColors.Night2)
        val s = size.minDimension
        val sw = 2.5.dp.toPx()
        drawLine(WatchColors.Paper, Offset(s * 0.32f, s / 2f), Offset(s * 0.68f, s / 2f), strokeWidth = sw, cap = StrokeCap.Round)
        if (plus) drawLine(WatchColors.Paper, Offset(s / 2f, s * 0.32f), Offset(s / 2f, s * 0.68f), strokeWidth = sw, cap = StrokeCap.Round)
    }
}

/** A status dot: filled, hollow or alert. */
@Composable
fun Dot(color: Color, hollow: Boolean = false, modifier: Modifier = Modifier) {
    Canvas(modifier.size(8.dp)) {
        if (hollow) drawCircle(color, radius = size.minDimension / 2f - 1.dp.toPx(), style = Stroke(1.5.dp.toPx()))
        else drawCircle(color)
    }
}

/** Plain text helper so faces read cleanly. */
@Composable
fun T(text: String, style: TextStyle, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE, struck: Boolean = false) {
    BasicText(text, modifier, style = if (struck) style.copy(textDecoration = TextDecoration.LineThrough) else style, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** Three dots for "thinking" (static: motion is optional and never the only cue). */
@Composable
fun ThinkingDots(phase: Int, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (i in 0..2) {
            Box(Modifier.size(8.dp).background(if (i == phase % 3) WatchColors.Lime else WatchColors.NightRule, CircleShape))
        }
    }
}

@Composable
fun VSpace(h: Dp) = Spacer(Modifier.height(h))
