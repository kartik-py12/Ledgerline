package app.ledgerline.wear.face

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.ledgerline.sync.WatchLane
import app.ledgerline.wear.logic.AffordState
import app.ledgerline.wear.logic.AskState
import app.ledgerline.wear.logic.CaptureStatus
import app.ledgerline.wear.logic.GoalsModel
import app.ledgerline.wear.logic.MacStatus
import app.ledgerline.wear.logic.QuickPick
import app.ledgerline.wear.logic.RecentLine
import app.ledgerline.wear.logic.TodayUi
import app.ledgerline.wear.logic.WatchFormat
import app.ledgerline.wear.logic.WatchTokens

/*
 * Screen faces: the content of each watch screen, drawn the same in the Wear app and the desktop
 * preview. List screens are split into item composables; the Wear app puts them in a
 * ScalingLazyColumn, the preview in a Column.
 */

// ================================================================================================
// Today ring (design.md §4.1)
// ================================================================================================

@Composable
fun TodayFace(ui: TodayUi, modifier: Modifier = Modifier, onCentre: (() -> Unit)? = null, onCapture: (() -> Unit)? = null) {
    BoxWithConstraints(modifier.fillMaxSize().background(WatchColors.Night).semantics { contentDescription = ui.contentDescription }) {
        val screen = maxWidth.value
        Ring(ui.leftFraction, ui.overFraction, WatchTokens.ringStrokeDp(screen).dp, Modifier.fillMaxSize(), dimmed = ui.stale)
        Column(Modifier.fillMaxSize().padding(horizontal = 30.dp, vertical = 22.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.size(8.dp))
            T("SAFE TODAY", WatchType.caps())
            Spacer(Modifier.weight(1f))
            when (ui.state) {
                TodayUi.State.LOADING -> {
                    T(ui.heroCaption, WatchType.body().copy(textAlign = TextAlign.Center), Modifier.padding(horizontal = 8.dp))
                }
                else -> {
                    val over = ui.state == TodayUi.State.OVER
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = if (onCentre != null) Modifier.clickable(onClick = onCentre) else Modifier,
                    ) {
                        HeroNumber(
                            ui.hero.sign, ui.hero.rupees, ui.hero.paise,
                            color = if (over) WatchColors.Tangerine else WatchColors.Paper,
                            stroke = if (over) null else WatchColors.Lime,
                        )
                        T(ui.heroCaption, WatchType.numS(if (over) WatchColors.Tangerine else WatchColors.Paper2))
                        ui.staleLabel?.let { T(it, WatchType.numS(WatchColors.Tangerine)) }
                    }
                }
            }
            Spacer(Modifier.size(10.dp))
            ui.savedLine?.let {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    T(it, WatchType.label(WatchColors.Paper))
                    if (ui.streakDays > 0) {
                        Spacer(Modifier.width(6.dp))
                        Tally(ui.streakDays.coerceAtMost(5))
                    }
                }
            }
            ui.pendingNote?.let { T(it, WatchType.label()) }
            Spacer(Modifier.weight(1f))
            if (!ui.capture.unknown) Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = (if (onCapture != null) Modifier.clickable(onClick = onCapture) else Modifier).padding(4.dp),
            ) {
                Dot(if (ui.capture.alert) WatchColors.Tangerine else WatchColors.Credit)
                Spacer(Modifier.width(5.dp))
                T(ui.capture.word, WatchType.label(if (ui.capture.alert) WatchColors.Tangerine else WatchColors.Paper2))
            }
            Spacer(Modifier.size(6.dp))
        }
    }
}

// ================================================================================================
// Lists: headers, Recent rows, menu
// ================================================================================================

@Composable
fun ListTitle(text: String, modifier: Modifier = Modifier) {
    T(text, WatchType.title(), modifier.fillMaxWidth().padding(vertical = 4.dp).let { it }, maxLines = 2)
}

@Composable
fun ListHeader(text: String, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().padding(top = 6.dp, bottom = 2.dp), contentAlignment = Alignment.Center) {
        T(text, WatchType.label(), maxLines = 1)
    }
}

@Composable
fun RecentLineItem(line: RecentLine, modifier: Modifier = Modifier, onRow: ((RecentLine.Row) -> Unit)? = null) {
    when (line) {
        is RecentLine.Header -> ListHeader(line.text, modifier)
        is RecentLine.Empty -> Box(modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
            T(line.text, WatchType.body(WatchColors.Paper2).copy(textAlign = TextAlign.Center))
        }
        is RecentLine.Row -> {
            val amountColor = when {
                line.struck -> WatchColors.Paper2
                line.credit -> WatchColors.Credit
                else -> WatchColors.Paper
            }
            Row(
                modifier.fillMaxWidth()
                    .background(WatchColors.Night2, RoundedCornerShape(26.dp))
                    .let { m -> if (onRow != null) m.clickable { onRow(line) } else m }
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    T(line.payee, WatchType.body(), maxLines = 2)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (line.waiting) {
                            // Not on the phone yet: a hollow dot, then the short tag.
                            Dot(WatchColors.Paper2, hollow = true)
                            Spacer(Modifier.width(4.dp))
                        } else {
                            T(line.time, WatchType.numS())
                        }
                        line.tag?.let {
                            if (!line.waiting) Spacer(Modifier.width(5.dp))
                            T(it, WatchType.label(if (line.needsReview || line.struck) WatchColors.Tangerine else WatchColors.Paper2), maxLines = 1)
                        }
                    }
                }
                Spacer(Modifier.width(6.dp))
                T(line.amount, WatchType.num(amountColor), struck = line.struck)
            }
        }
    }
}

/** Detail of one payment (design.md §4.2 "Tap → detail"). */
@Composable
fun RecentDetailFace(row: RecentLine.Row, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        VSpace(8.dp)
        Monogram(row.monogram)
        VSpace(6.dp)
        T(row.amount, WatchType.hero(if (row.credit) WatchColors.Credit else WatchColors.Paper).copy(fontSize = 32.sp, lineHeight = 34.sp), struck = row.struck)
        T(row.payee, WatchType.body().copy(textAlign = TextAlign.Center), maxLines = 2)
        VSpace(4.dp)
        // One item per line (time, category, account): a wrapped "a · b · c" leaves a dangling "·".
        row.detailParts.forEach { T(it, WatchType.label().copy(textAlign = TextAlign.Center), maxLines = 1) }
        row.tag?.let { VSpace(4.dp); T(it, WatchType.label(WatchColors.Tangerine)) }
    }
}

// ================================================================================================
// Quick add (design.md §4.3)
// ================================================================================================

@Composable
fun QuickAddFace(
    amount: WatchFormat.HeroParts,
    picks: List<QuickPick>,
    selected: QuickPick?,
    accountLabel: String,
    note: String?,
    modifier: Modifier = Modifier,
    onPick: (QuickPick) -> Unit = {},
    onAccount: () -> Unit = {},
    onMinus: () -> Unit = {},
    onPlus: () -> Unit = {},
    onAdd: () -> Unit = {},
    onSay: (() -> Unit)? = null,
) {
    Column(modifier.fillMaxSize().background(WatchColors.Night).padding(top = 26.dp, bottom = 14.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        T("QUICK ADD", WatchType.caps())
        VSpace(6.dp)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center, modifier = Modifier.fillMaxWidth()) {
            NudgeButton(false, onClick = onMinus)
            Spacer(Modifier.width(8.dp))
            HeroNumber(amount.sign, amount.rupees, amount.paise, WatchColors.Paper, WatchColors.Lime, Modifier.semantics { contentDescription = "Amount ${amount.text}" })
            Spacer(Modifier.width(8.dp))
            NudgeButton(true, onClick = onPlus)
        }
        T(note ?: "Turn the bezel", WatchType.numS(), maxLines = 1)
        VSpace(6.dp)
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 24.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            picks.forEach { p -> SmallChip(p.label, selected = p == selected, onClick = { onPick(p) }) }
            if (onSay != null) SmallChip("Say it", onClick = onSay)
        }
        VSpace(6.dp)
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallChip(accountLabel, source = true, onClick = onAccount)
            Spacer(Modifier.width(8.dp))
            CheckButton(size = 48.dp, onClick = onAdd)
        }
    }
}

@Composable
fun QuickAddDoneFace(line: String, waitingNote: String?, modifier: Modifier = Modifier, onUndo: (() -> Unit)? = null, onDone: () -> Unit = {}) {
    Column(modifier.fillMaxSize().background(WatchColors.Night).padding(28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CheckButton(size = 44.dp)
        VSpace(10.dp)
        T(line, WatchType.body().copy(textAlign = TextAlign.Center), maxLines = 3)
        waitingNote?.let { VSpace(4.dp); T(it, WatchType.label().copy(textAlign = TextAlign.Center), maxLines = 3) }
        VSpace(10.dp)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onUndo != null) SmallChip("Undo", onClick = onUndo)
            SmallChip("Done", selected = true, onClick = onDone)
        }
    }
}

// ================================================================================================
// Goals and wishes (design.md §4.4)
// ================================================================================================

/** A goal: the percent sits inside the arc, so the name and figures get the full row (two lines each). */
@Composable
fun GoalItem(g: GoalsModel.GoalLine, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    Row(
        modifier.fillMaxWidth().background(WatchColors.Night2, RoundedCornerShape(26.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp)
            .semantics { contentDescription = "${g.name}, ${g.percent} percent, ${g.detail}" + (g.dateLine?.let { ", $it" } ?: "") },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MiniArc(g.fraction, label = g.percentText, size = 40.dp)
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            T(g.name, WatchType.body(), maxLines = 2)
            T(g.detail, WatchType.numS(), maxLines = 1)
            g.dateLine?.let { T(it, WatchType.label(), maxLines = 1) }
        }
    }
}

@Composable
fun WishItem(w: GoalsModel.WishLine, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val laneColor = when (w.lane) {
        WatchLane.BUY_NOW -> WatchColors.Lime
        WatchLane.PLAN -> WatchColors.Paper
        else -> WatchColors.Paper2
    }
    Row(
        modifier.fillMaxWidth().background(WatchColors.Night2, RoundedCornerShape(26.dp))
            .let { if (onClick != null) it.clickable(onClick = onClick) else it }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            T(w.name, WatchType.body(), maxLines = 2)
            Row(verticalAlignment = Alignment.CenterVertically) {
                T(w.priceText, WatchType.numS())
                Spacer(Modifier.width(6.dp))
                if (w.lane == WatchLane.BUY_NOW) Stamp(w.stamp, WatchColors.Lime)
                else T(w.laneText, WatchType.label(laneColor), maxLines = 1)
            }
        }
    }
}

@Composable
fun AffordFace(state: AffordState, modifier: Modifier = Modifier, fmt: WatchFormat = WatchFormat.IST, onAgain: (() -> Unit)? = null) {
    Column(modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        when (state) {
            AffordState.Idle -> T("Pick a wish", WatchType.body())
            is AffordState.Asking -> {
                T("CAN I BUY IT?", WatchType.caps())
                VSpace(8.dp)
                T(state.item, WatchType.title().copy(textAlign = TextAlign.Center), maxLines = 2)
                VSpace(8.dp)
                ThinkingDots(1)
                VSpace(6.dp)
                T("Checking with your phone", WatchType.label())
            }
            is AffordState.Answer -> {
                val ui = GoalsModel.afford(state.reply, fmt)
                val stamp = when (ui.lane) {
                    WatchLane.BUY_NOW -> WatchColors.Lime
                    WatchLane.PLAN -> WatchColors.Paper
                    else -> WatchColors.Paper2
                }
                Box(Modifier.background(stamp, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp)) {
                    T(ui.laneText.uppercase(), WatchType.caps(WatchColors.Ink))
                }
                VSpace(6.dp)
                T(ui.title, WatchType.label(WatchColors.Paper).copy(textAlign = TextAlign.Center), maxLines = 2)
                VSpace(6.dp)
                T(ui.headline, WatchType.title().copy(textAlign = TextAlign.Center, fontSize = 17.sp), maxLines = 3)
                VSpace(4.dp)
                T(ui.roomLine, WatchType.label(WatchColors.Paper))
                ui.reason?.let { VSpace(6.dp); T(it, WatchType.label().copy(textAlign = TextAlign.Center), maxLines = 4) }
            }
            is AffordState.Failed -> {
                T(state.item, WatchType.title(), maxLines = 2)
                VSpace(6.dp)
                T(state.message, WatchType.body(WatchColors.Tangerine).copy(textAlign = TextAlign.Center))
            }
        }
        if (onAgain != null && (state is AffordState.Answer || state is AffordState.Failed)) {
            VSpace(8.dp)
            SmallChip("Back to wishes", onClick = onAgain)
        }
    }
}

// ================================================================================================
// Ask (design.md §4.5)
// ================================================================================================

@Composable
fun AskFace(
    state: AskState,
    mac: MacStatus,
    modifier: Modifier = Modifier,
    phase: Int = 0,
    onMic: () -> Unit = {},
    onAgain: () -> Unit = {},
    onAskLater: (() -> Unit)? = null,
    /** Answers without the Mac, offered when it is resting (null hides them). */
    onTodayRoom: (() -> Unit)? = null,
    onGoals: (() -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 6.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        T("ASK", WatchType.caps())
        VSpace(8.dp)
        when (state) {
            is AskState.Idle, AskState.Listening -> {
                MicButton(listening = state == AskState.Listening, onClick = onMic, contentDescription = "Ask your Mac")
                VSpace(8.dp)
                val hint = if (state == AskState.Listening) "Listening…" else (state as AskState.Idle).hint ?: mac.label
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state != AskState.Listening && mac.dot != MacStatus.Dot.NONE) {
                        Dot(if (mac.dot == MacStatus.Dot.ALERT) WatchColors.Tangerine else WatchColors.Lime, hollow = mac.dot == MacStatus.Dot.HOLLOW)
                        Spacer(Modifier.width(5.dp))
                    }
                    T(hint ?: "Tap and speak", WatchType.label())
                }
            }
            is AskState.Sending -> {
                T("“${state.question}”", WatchType.body(WatchColors.Paper2).copy(textAlign = TextAlign.Center), maxLines = 3)
                VSpace(10.dp)
                ThinkingDots(phase)
                VSpace(6.dp)
                T("Sending to your phone", WatchType.label())
            }
            is AskState.Waiting -> {
                T("“${state.question}”", WatchType.body(WatchColors.Paper2).copy(textAlign = TextAlign.Center), maxLines = 3)
                VSpace(10.dp)
                ThinkingDots(phase)
                VSpace(6.dp)
                T(state.line, WatchType.label(WatchColors.Paper))
            }
            is AskState.Answered -> {
                val r = state.reply
                r.title?.let { T(it, WatchType.title().copy(textAlign = TextAlign.Center), maxLines = 2) }
                VSpace(4.dp)
                (r.speech ?: "").takeIf { it.isNotBlank() }?.let { T(it, WatchType.body().copy(textAlign = TextAlign.Center)) }
                r.lines.forEach { line ->
                    VSpace(3.dp)
                    T(line, WatchType.numS(WatchColors.Paper).copy(textAlign = TextAlign.Center))
                }
                if (r.unverified) { VSpace(4.dp); T("Some numbers unverified", WatchType.label(WatchColors.Tangerine)) }
                r.followUp?.let { VSpace(6.dp); T(it, WatchType.label().copy(textAlign = TextAlign.Center)) }
                VSpace(8.dp)
                SmallChip("Ask again", onClick = onAgain)
            }
            is AskState.Failed -> {
                state.question?.let { T("“$it”", WatchType.label().copy(textAlign = TextAlign.Center), maxLines = 2); VSpace(6.dp) }
                // Tangerine only for real problems; a resting Mac is just a fact (design.md §1.2).
                T(state.message, WatchType.body(if (state.alert) WatchColors.Tangerine else WatchColors.Paper2).copy(textAlign = TextAlign.Center), maxLines = 3)
                VSpace(8.dp)
                if (state.canAskLater && onAskLater != null) {
                    SmallChip("Ask when it's back", selected = true, onClick = onAskLater)
                    VSpace(6.dp)
                }
                if (state.offersLocal && (onTodayRoom != null || onGoals != null)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        onTodayRoom?.let { SmallChip("Today's room", onClick = it) }
                        onGoals?.let { SmallChip("Goals", onClick = it) }
                    }
                    VSpace(6.dp)
                }
                if (state.canRetry) SmallChip("Try again", onClick = onAgain)
            }
        }
    }
}

// ================================================================================================
// Capture (design.md §4.6) and small pieces
// ================================================================================================

@Composable
fun CaptureHeader(status: CaptureStatus, sending: Boolean, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        T("CAPTURE", WatchType.caps())
        VSpace(6.dp)
        Box(Modifier.highlighter(if (status.paused || status.alert) WatchColors.Tangerine else WatchColors.Lime)) {
            T(status.word, WatchType.title().copy(fontSize = 24.sp, lineHeight = 26.sp))
        }
        status.detail?.let { VSpace(2.dp); T(it, WatchType.numS()) }
        if (sending) { VSpace(4.dp); T("Sending to phone…", WatchType.label(WatchColors.Paper)) }
    }
}

@Composable
fun InsightItem(title: String, body: String, meta: String, stale: Boolean, modifier: Modifier = Modifier) {
    Column(
        modifier.fillMaxWidth().alpha(if (stale) 0.55f else 1f)
            .background(WatchColors.Night2, RoundedCornerShape(18.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        T(title, WatchType.body(), maxLines = 2)
        VSpace(2.dp)
        T(body, WatchType.label(WatchColors.Paper), maxLines = 5)
        VSpace(4.dp)
        T(meta, WatchType.numS())
    }
}

@Composable
fun SettingRow(label: String, value: String, modifier: Modifier = Modifier, mono: Boolean = false, onClick: (() -> Unit)? = null) {
    WatchChip(label, modifier, secondary = value, secondaryMono = mono, onClick = onClick)
}
