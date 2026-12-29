package app.ledgerline.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ledgerline.core.MoneyFormat
import app.ledgerline.ui.theme.Ledger
import kotlin.math.sin

/** design.md 1.6 easing curves. */
object Ease {
    val standard = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val emphasis = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
    val exit = CubicBezierEasing(0.3f, 0f, 1f, 1f)
}

/**
 * The highlighter stroke (design.md 2.1): a lime band under the lower half of the glyphs, from 8% of
 * the font size below the baseline up to 55% of cap height, 6dp past the text on the left and 10dp
 * on the right, tilted -1.5 degrees, with wobbly top and bottom edges (fixed seed, so every frame is
 * the same) and a right end cut at 80 degrees. [progress] grows it left to right.
 */
fun DrawScope.highlighterStroke(
    color: Color,
    baseline: Float,
    fontSizePx: Float,
    textWidth: Float,
    progress: Float,
    left: Dp = 6.dp,
    right: Dp = 10.dp,
    cover: Float = 0.55f,
    hollow: Boolean = false,
) {
    if (progress <= 0f) return
    val cap = fontSizePx * 0.70f
    val top = baseline - cap * cover
    val bottom = baseline + fontSizePx * 0.08f
    val l = -left.toPx()
    val fullW = textWidth + left.toPx() + right.toPx()
    val w = fullW * progress
    val h = bottom - top
    val wob = 1.5.dp.toPx()
    val cut = h / 5.671f // tan(80°)
    val steps = 14
    rotate(-1.5f, pivot = Offset(textWidth / 2f, baseline)) {
        val path = Path()
        path.moveTo(l, top + wob * 0.3f)
        for (i in 1..steps) {
            val x = l + w * i / steps
            path.lineTo(x, top + wob * (0.5f * sin(i * 1.7f) + 0.35f * sin(i * 3.1f + 1f)))
        }
        path.lineTo(l + w - cut, bottom + wob * 0.2f)
        for (i in steps - 1 downTo 0) {
            val x = l + (w - cut) * i / steps
            path.lineTo(x, bottom + wob * (0.45f * sin(i * 2.3f + 0.4f) + 0.3f * sin(i * 0.9f)))
        }
        path.close()
        // "Partly": a faint stroke (an outline would cut through the glyphs like a strikethrough).
        drawPath(path, if (hollow) color.copy(alpha = 0.35f) else color)
    }
}

/** Animated 0..1 for a draw-in that starts after [delayMillis], keyed so it redraws on change. */
@Composable
fun rememberDrawIn(key: Any?, delayMillis: Int = 60): Float {
    val reduced = Ledger.motion.reduced
    val a = remember(key) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(key, reduced) {
        if (reduced) a.snapTo(1f) else a.animateTo(1f, tween(420, delayMillis, Ease.emphasis))
    }
    return a.value
}

/**
 * Text with the highlighter stroke behind its lower half. Used for words ("Capturing") and for
 * amounts via [HighlightNumber].
 */
@Composable
fun HighlightText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    stroke: Color = Ledger.colors.lime,
    drawStroke: Boolean = true,
    /** An outline stroke: something is only partly true ("Partly capturing"). */
    hollow: Boolean = false,
) {
    var baseline by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(0f) }
    val p = rememberDrawIn(text)
    Text(
        text, style = style, maxLines = 1,
        onTextLayout = { baseline = it.firstBaseline; width = it.size.width.toFloat() },
        modifier = modifier.drawBehind { if (drawStroke) highlighterStroke(stroke, baseline, style.fontSize.toPx(), width, p, hollow = hollow) },
    )
}

/** Splits "₹484.59" into "₹484" and ".59"; "₹118" has no paise part. */
fun splitPaise(formatted: String): Pair<String, String> {
    val i = formatted.lastIndexOf('.')
    return if (i < 0) formatted to "" else formatted.substring(0, i) to formatted.substring(i)
}

/**
 * The hero amount (design.md 2.1): rupees in [style], the paise part at 50% size in ink2 on the same
 * baseline, the lime stroke behind, digits that roll when the value changes. [overspent] switches the
 * stroke to tangerine and prefixes a minus. [struck] shows a not-counted amount (ink3, struck, no stroke).
 */
@Composable
fun HighlightNumber(
    paise: Long,
    style: TextStyle,
    modifier: Modifier = Modifier,
    stroke: Color = Ledger.colors.lime,
    showPaise: Boolean = true,
    overspent: Boolean = false,
    struck: Boolean = false,
    color: Color = if (struck) Ledger.colors.ink3 else style.color,
    contentDescription: String? = null,
) {
    val c = Ledger.colors
    val formatted = if (showPaise) MoneyFormat.rupees(kotlin.math.abs(paise)) else MoneyFormat.wholeRupees(kotlin.math.abs(paise))
    val (main0, frac) = splitPaise(formatted)
    val main = (if (overspent) "−" else "") + main0
    var baseline by remember { mutableFloatStateOf(0f) }
    var width by remember { mutableFloatStateOf(0f) }
    var prev by remember { mutableStateOf(paise) }
    val increasing = paise >= prev
    LaunchedEffect(paise) { prev = paise }
    val p = rememberDrawIn(paise)
    val strokeColor = if (overspent) c.tangerine else stroke
    val big = style.copy(color = color, textDecoration = if (struck) TextDecoration.LineThrough else null)
    val small = big.copy(fontSize = style.fontSize * 0.5f, color = if (struck) c.ink3 else c.ink2, letterSpacing = 0.sp)
    val cd = contentDescription ?: spokenAmount(paise)
    Row(
        modifier
            .semantics { this.contentDescription = cd }
            .drawBehind { if (!struck) highlighterStroke(strokeColor, baseline, style.fontSize.toPx(), size.width - 2.dp.toPx(), p) }
            .padding(end = 2.dp),
    ) {
        RollingText(main, big, Modifier.alignByBaseline(), increasing, onLayout = { b, w -> baseline = b; width = w })
        if (frac.isNotEmpty()) Text(frac, style = small, modifier = Modifier.alignByBaseline().padding(start = 1.dp), maxLines = 1)
    }
}

fun spokenAmount(paise: Long): String {
    val r = kotlin.math.abs(paise) / 100
    val p = kotlin.math.abs(paise) % 100
    return buildString {
        if (paise < 0) append("minus ")
        append("$r rupees")
        if (p != 0L) append(" $p paise")
    }
}

/**
 * Digits that roll (design.md 1.6): each changed character slides vertically, old up and out, new up
 * and in (reversed when the value falls), 40 ms stagger from the right. Unchanged characters stay.
 * Reduced motion: a plain swap.
 */
@Composable
fun RollingText(
    text: String,
    style: TextStyle,
    modifier: Modifier = Modifier,
    increasing: Boolean = true,
    onLayout: (baseline: Float, width: Float) -> Unit = { _, _ -> },
) {
    val reduced = Ledger.motion.reduced
    if (reduced) {
        Text(text, style = style, modifier = modifier, maxLines = 1, onTextLayout = { onLayout(it.firstBaseline, it.size.width.toFloat()) })
        return
    }
    // A hidden full-width text gives the baseline and the width for the stroke; digits draw on top.
    Box(modifier) {
        Text(text, style = style.copy(color = Color.Transparent), maxLines = 1, onTextLayout = {
            onLayout(it.firstBaseline, it.size.width.toFloat())
        })
        Row {
            val n = text.length
            text.forEachIndexed { i, ch -> RollingChar(ch, style, delayMillis = (n - 1 - i) * 40, up = increasing) }
        }
    }
}

@Composable
private fun RollingChar(ch: Char, style: TextStyle, delayMillis: Int, up: Boolean) {
    var shown by remember { mutableStateOf(ch) }
    var old by remember { mutableStateOf<Char?>(null) }
    val a = remember { Animatable(1f) }
    LaunchedEffect(ch) {
        if (ch != shown) {
            old = shown
            shown = ch
            a.snapTo(0f)
            a.animateTo(1f, tween(420, delayMillis, Ease.emphasis))
            old = null
        }
    }
    Box(Modifier.clipToBounds()) {
        val t = a.value
        val dir = if (up) 1f else -1f
        old?.let { o ->
            Text(o.toString(), style = style, maxLines = 1, modifier = Modifier.graphicsLayer { translationY = -size.height * t * dir; alpha = 1f - t })
        }
        Text(shown.toString(), style = style, maxLines = 1, modifier = Modifier.graphicsLayer { translationY = size.height * (1f - t) * dir })
    }
}
