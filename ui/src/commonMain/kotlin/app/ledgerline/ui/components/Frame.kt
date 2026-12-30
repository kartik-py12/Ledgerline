package app.ledgerline.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.theme.Ledger

enum class Tab(val label: String) { Today("Today"), Timeline("Timeline"), Insights("Insights"), Goals("Goals"), Shared("Shared") }

/** Status bar and gesture bar insets used by the frame (design.md 3: 24dp / 16dp). */
object Insets {
    val status = 24.dp
    val gesture = 16.dp
    val tabBar = 64.dp
}

/**
 * The phone frame: status bar inset, content, then the text tab bar (when [tab] is set) with the Ask
 * button docked at its right end, so Ask never sits over content (amounts, stamps, a just-arrived row).
 * An optional toast rises above the bar. Sheets are drawn by the screen inside [overlay].
 */
@Composable
fun AppFrame(
    tab: Tab?,
    onTab: (Tab) -> Unit = {},
    timelineBadge: Boolean = false,
    showAsk: Boolean = tab != null,
    askConnected: Boolean = true,
    onAsk: () -> Unit = {},
    /** Long-press on Ask: push to talk (opens the sheet listening). */
    onAskHold: (() -> Unit)? = null,
    toast: String? = null,
    toastAction: String? = null,
    onToastAction: () -> Unit = {},
    overlay: @Composable BoxScope.() -> Unit = {},
    content: @Composable () -> Unit,
) {
    val c = Ledger.colors
    val host = androidx.compose.runtime.remember { OverlayHost() }
    androidx.compose.runtime.CompositionLocalProvider(LocalOverlayHost provides host) {
    Box(Modifier.fillMaxSize().background(c.paper)) {
        Column(Modifier.fillMaxSize()) {
            Spacer(Modifier.height(Insets.status))
            Box(Modifier.weight(1f).fillMaxWidth()) { content() }
            if (tab != null) TabBar(tab, onTab, timelineBadge, ask = if (showAsk) ({ AskButton(onAsk, askConnected, size = 48.dp, onLongPress = onAskHold) }) else null)
            Spacer(Modifier.height(Insets.gesture).fillMaxWidth().background(c.paper))
        }
        val bottom = Insets.gesture + (if (tab != null) Insets.tabBar else 0.dp)
        AnimatedVisibility(
            visible = toast != null,
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = bottom + 16.dp),
            enter = if (Ledger.motion.reduced) fadeIn() else fadeIn() + slideInVertically { it / 3 },
            exit = fadeOut(),
        ) { Toast(toast ?: "", action = toastAction, onAction = onToastAction) }
        host.content?.invoke(this)
        overlay()
    }
    }
}

/**
 * Text tab bar (design.md 2.17): no icons; the active tab gets the lime highlighter underline. [ask]
 * docks the Ask button at the right end; the tabs share the rest of the width.
 */
@Composable
fun TabBar(selected: Tab, onTab: (Tab) -> Unit, timelineBadge: Boolean, ask: (@Composable () -> Unit)? = null) {
    val c = Ledger.colors
    Column(Modifier.fillMaxWidth().height(Insets.tabBar).background(c.paper)) {
        Box(Modifier.fillMaxWidth().height(1.dp).background(c.rule))
        Row(Modifier.fillMaxWidth().weight(1f).padding(start = 4.dp, end = if (ask != null) 12.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
                Tab.entries.forEach { t ->
                    val sel = t == selected
                    Column(
                        Modifier.width(IntrinsicSize.Max).clip(CircleShape).clickable(role = Role.Tab) { onTab(t) }.padding(horizontal = 4.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(t.label, style = Ledger.type.label.copy(fontWeight = FontWeight.SemiBold, color = if (sel) c.ink else c.ink2), maxLines = 1)
                            if (t == Tab.Timeline && timelineBadge) {
                                Spacer(Modifier.width(3.dp))
                                Box(Modifier.size(6.dp).clip(CircleShape).background(c.tangerine))
                            }
                        }
                        Spacer(Modifier.height(5.dp))
                        if (sel) TabUnderline(rememberDrawIn(t, 0), Modifier.fillMaxWidth()) else Spacer(Modifier.height(3.dp))
                    }
                }
            }
            if (ask != null) { Spacer(Modifier.width(6.dp)); ask() }
        }
    }
}

/** Ask button (design.md 2.16): ink circle with a drawn mic, docked in the tab bar; a dot top-right shows the hub state. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun AskButton(onClick: () -> Unit, connected: Boolean, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = 56.dp, onLongPress: (() -> Unit)? = null) {
    val c = Ledger.colors
    val press = if (onLongPress == null) Modifier.clickable(role = Role.Button, onClick = onClick)
    else Modifier.combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onLongPress)
    Box(modifier.size(size).semantics { contentDescription = "Ask" }) {
        Box(Modifier.fillMaxSize().clip(CircleShape).background(c.ink).then(press), contentAlignment = Alignment.Center) {
            MicMark(Modifier.size(size * 0.43f))
        }
        Canvas(Modifier.align(Alignment.TopEnd).offset((-2).dp, 2.dp).size(12.dp)) {
            drawCircle(c.paper, this.size.minDimension / 2)
            if (connected) drawCircle(c.lime, this.size.minDimension / 2 - 2.dp.toPx())
            else drawCircle(c.ink2, this.size.minDimension / 2 - 2.75.dp.toPx(), style = Stroke(1.5.dp.toPx()))
        }
    }
}

/** The drawn mic: a rounded capsule outline, a cradle, a stem and a base, 2dp paper strokes. */
@Composable
fun MicMark(modifier: Modifier = Modifier, color: androidx.compose.ui.graphics.Color = Ledger.colors.paper) {
    Canvas(modifier) {
        val s = 2.dp.toPx()
        val w = size.width
        val h = size.height
        val capW = w * 0.42f
        val capH = h * 0.62f
        val left = (w - capW) / 2
        drawRoundRect(color, Offset(left, 0f), Size(capW, capH), CornerRadius(capW / 2), style = Stroke(s))
        drawArc(color, 0f, 180f, false, Offset(w * 0.14f, h * 0.28f), Size(w * 0.72f, h * 0.5f), style = Stroke(s, cap = StrokeCap.Round))
        drawLine(color, Offset(w / 2, h * 0.78f), Offset(w / 2, h * 0.96f), s, StrokeCap.Round)
        drawLine(color, Offset(w * 0.32f, h * 0.97f), Offset(w * 0.68f, h * 0.97f), s, StrokeCap.Round)
    }
}
