package app.ledgerline.ui.screens.ask

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.ledgerline.ui.Fmt
import app.ledgerline.ui.components.ButtonKind
import app.ledgerline.ui.components.Chip
import app.ledgerline.ui.components.LButton
import app.ledgerline.ui.components.MicMark
import app.ledgerline.ui.components.HighlightNumber
import app.ledgerline.ui.components.MarginNote
import app.ledgerline.ui.components.NoteKind
import app.ledgerline.ui.components.Tag
import androidx.compose.runtime.getValue
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.StatusChip
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

/**
 * The Ask sheet (design.md 3.10). It opens at about 60% height (idle, listening, a blocked state) so the
 * screen behind stays in view, and grows to 92% once there is a conversation to read.
 */
@Composable
fun BoxScope.AskSheet(state: AskUiState, actions: AskActions) {
    val c = Ledger.colors
    // Idle 62%; one exchange 80%; a longer thread takes the full 92%.
    val target = when {
        state.messages.size > 2 -> 0.92f
        state.messages.isNotEmpty() || state.phase is AskPhase.Thinking -> 0.8f
        else -> 0.62f
    }
    val frac by androidx.compose.animation.core.animateFloatAsState(target,
        if (Ledger.motion.reduced) tween(0) else tween(420, easing = app.ledgerline.ui.components.Ease.emphasis), label = "askHeight")
    Box(Modifier.matchParentSize().background(c.ink.copy(alpha = 0.32f)).clickable(onClick = actions::close))
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(frac)
            .clip(RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)).background(c.sheet).clickable(enabled = false) {},
    ) {
        Box(Modifier.fillMaxWidth().padding(top = 8.dp), contentAlignment = Alignment.Center) {
            Box(Modifier.size(36.dp, 4.dp).clip(RoundedCornerShape(2.dp)).background(c.rule2))
        }
        AskContent(state, actions)
    }
}

@Composable
fun AskContent(state: AskUiState, actions: AskActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = Space.margin, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ask", style = t.title, modifier = Modifier.weight(1f))
            state.chip?.let { StatusChip(it.text, it.dot, pulse = it.pulse) }
        }
        // A blocked state leads: what's wrong and the way forward, right under the header.
        if (state.block != null) { BlockView(state.block, actions); Rule() }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(app.ledgerline.ui.components.screenScroll()), verticalArrangement = if (state.messages.isEmpty()) Arrangement.Top else Arrangement.Bottom) {
            if (state.messages.isEmpty() && state.phase is AskPhase.Idle) {
                if (state.block == null) {
                    Spacer(Modifier.height(12.dp))
                    Text("Ask about your money, out loud or typed. Your Mac works out the answer from your ledger and says it back.", style = t.body.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin))
                    Spacer(Modifier.height(20.dp))
                    Text("FOR EXAMPLE", style = t.caps, modifier = Modifier.padding(horizontal = Space.margin))
                    Spacer(Modifier.height(6.dp))
                    Rule()
                    (state.suggestions + QUICK_ADD_EXAMPLE).forEach { q -> ExampleRow(q, enabled = true, actions) }
                } else {
                    Spacer(Modifier.height(14.dp))
                    Text("STILL WORKS", style = t.caps, modifier = Modifier.padding(horizontal = Space.margin))
                    Spacer(Modifier.height(6.dp))
                    Rule()
                    ExampleRow(QUICK_ADD_EXAMPLE, enabled = true, actions)
                }
                if (state.stillWorks != null) {
                    Spacer(Modifier.height(16.dp))
                    MarginNote(state.stillWorks, kind = NoteKind.Info, maxLines = 4)
                }
            }
            state.messages.forEachIndexed { i, m -> MessageView(m, i, state, actions) }
            val ph = state.phase
            if (ph is AskPhase.Thinking) ThinkingLine(ph)
            Spacer(Modifier.height(12.dp))
        }
        val ph = state.phase
        when {
            ph is AskPhase.Listening -> ListeningPanel(ph, actions)
            state.block is AskBlock.MacAsleep -> InputBar(state, actions, hint = "Add a payment, or ask for later")
            state.block != null -> InputBar(state, actions, hint = "Add a payment: 250 chai from Slice")
            else -> InputBar(state, actions)
        }
        Spacer(Modifier.height(12.dp))
    }
}

private const val QUICK_ADD_EXAMPLE = "250 chai from Slice"

@Composable
private fun ExampleRow(q: String, enabled: Boolean, actions: AskActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled) { actions.send(q) }.heightIn(min = 52.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
        Text(q, style = t.body.copy(color = if (enabled) c.ink else c.ink3), modifier = Modifier.weight(1f))
        if (q.first().isDigit()) Text("adds a payment", style = t.label)
    }
    Rule()
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MessageView(m: AskMessage, index: Int, state: AskUiState, actions: AskActions) {
    val c = Ledger.colors
    val t = Ledger.type
    when (m) {
        is AskMessage.Question -> Column(Modifier.fillMaxWidth().padding(start = 64.dp, end = Space.margin, top = 14.dp), horizontalAlignment = Alignment.End) {
            Text(m.text, style = t.body, textAlign = TextAlign.End)
            Spacer(Modifier.height(4.dp))
            Box(Modifier.width(48.dp).height(1.dp).background(c.rule2))
            Text(Fmt.time(m.at), style = t.numS.copy(fontSize = t.numS.fontSize * 0.9f))
        }
        is AskMessage.Answer -> {
            val a = m.outcome
            Spacer(Modifier.height(14.dp))
            Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(2.dp).background(c.ink))
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 14.dp)) {
                // The answer's hierarchy: verdict stamp, the one figure highlighted, then the words.
                if (a.verdict != null) { VerdictStamp(a.verdict); Spacer(Modifier.height(10.dp)) }
                val key = a.keyFigure ?: a.numbers.firstOrNull()
                if (key != null) {
                    Row(verticalAlignment = Alignment.Bottom) {
                        HighlightNumber(key.paise, t.numL, showPaise = false)
                        if (key.suffix.isNotEmpty()) Text(key.suffix, style = t.subtitle, modifier = Modifier.padding(start = 2.dp, bottom = 3.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                }
                Text(a.display, style = t.body)
                val rest = a.numbers.filterNot { it == key }
                if (rest.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        rest.forEach { n ->
                            Row(Modifier.border(1.dp, c.rule2, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(Fmt.whole(n.paise) + n.suffix, style = t.numS.copy(color = c.ink, fontWeight = FontWeight.SemiBold))
                                Spacer(Modifier.width(6.dp))
                                Text(n.label, style = t.label)
                            }
                        }
                    }
                }
                if (!a.webChecked) {
                    Spacer(Modifier.height(8.dp))
                    Text("Couldn't check prices online; used your wishlist price.", style = t.label)
                }
                Spacer(Modifier.height(12.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlayButton(state.speaking && index == state.messages.lastIndex, { if (state.speaking) actions.stopSpeaking() else actions.play(a) })
                    Spacer(Modifier.width(4.dp))
                    TextAction(if (m.spokenOpen) "Hide spoken words" else "Show spoken words", { actions.toggleSpoken(index) }, color = c.ink2, flushEnd = false)
                }
                if (m.spokenOpen) Text("“${a.speech}”", style = t.body.copy(color = c.ink2), modifier = Modifier.padding(top = 2.dp, bottom = 4.dp))
                Text("as of ${Fmt.time(a.asOf)} · ${if (a.fromMac) "from your Mac" else "worked out on this phone"}", style = t.numS.copy(fontSize = t.numS.fontSize * 0.9f))
                val w = a.wish
                if (w != null && a.verdict != "BUY NOW") {
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (w.dailyPaise != null) LButton("Start setting aside", { actions.startSettingAside(a) }, compact = true)
                        if (!w.onList) LButton("Add to wishlist", { actions.addToWishlist(a) }, kind = ButtonKind.Outline, compact = true)
                    }
                }
            }
            Rule()
        }
        is AskMessage.Added -> Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = Space.margin, top = 8.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).let { if (m.undone) it.border(1.5.dp, c.rule2) else it.background(c.lime) }); Spacer(Modifier.width(10.dp))
            val line = "${Fmt.money(m.outcome.amountPaise)} · ${m.outcome.what}" + (m.outcome.account?.let { " · $it" } ?: "")
            Text(if (m.undone) "Took out $line." else "Added $line. No Mac needed for that.", style = t.body, modifier = Modifier.weight(1f))
            if (m.canUndo && !m.undone) TextAction("Undo", { actions.undoQuickAdd(index) })
        }
        is AskMessage.Note -> Box(Modifier.padding(vertical = 10.dp)) { MarginNote(m.text, maxLines = 3) }
        is AskMessage.Held -> Column(Modifier.padding(horizontal = Space.margin, vertical = 12.dp)) {
            Text(m.text, style = t.body)
            if (state.queueOffered && state.hub.state == HubState.AWAY_LAN_ONLY) {
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    app.ledgerline.ui.components.Toggle(true, {})
                    Spacer(Modifier.width(10.dp))
                    Text("Queue it (until ${m.until?.let { Fmt.time(it) }})", style = t.label.copy(color = c.ink))
                }
            }
        }
        is AskMessage.Failed -> Text(m.text, style = t.body.copy(color = c.tangerineInk), modifier = Modifier.padding(horizontal = Space.margin, vertical = 12.dp))
    }
}

/** The lane word as a caps stamp, the same component as the Goals afford result. */
@Composable
fun VerdictStamp(verdict: String) {
    val c = Ledger.colors
    when (verdict) {
        "BUY NOW" -> Tag(verdict, filled = c.lime, color = c.ink)
        "SOMEDAY" -> Tag(verdict, color = c.ink2)
        else -> Tag(verdict, color = c.ink)
    }
}

@Composable
private fun PlayButton(speaking: Boolean, onClick: () -> Unit) {
    val c = Ledger.colors
    Row(
        Modifier.height(36.dp).clip(RoundedCornerShape(999.dp)).background(c.ink).clickable(role = Role.Button, onClick = onClick).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (speaking) {
            val tr = if (Ledger.motion.reduced) null else rememberInfiniteTransition(label = "tts")
            val phase = tr?.animateFloat(0f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "p")?.value ?: 0.5f
            Canvas(Modifier.size(14.dp)) {
                listOf(0.5f + 0.4f * phase, 0.9f - 0.3f * phase, 0.4f + 0.5f * phase).forEachIndexed { i, h ->
                    drawRect(c.lime, Offset(i * 5.dp.toPx(), size.height * (1 - h)), Size(3.dp.toPx(), size.height * h))
                }
            }
            Spacer(Modifier.width(6.dp))
            Text("Speaking", style = Ledger.type.label.copy(color = c.paper))
        } else {
            Canvas(Modifier.size(10.dp)) {
                val p = androidx.compose.ui.graphics.Path().apply { moveTo(0f, 0f); lineTo(size.width, size.height / 2); lineTo(0f, size.height); close() }
                drawPath(p, c.paper)
            }
            Spacer(Modifier.width(6.dp))
            Text("Play", style = Ledger.type.label.copy(color = c.paper))
        }
    }
}

/**
 * "Thinking on your Mac" with three 4dp ink squares pulsing in sequence (design.md 3.10). With reduced
 * motion the squares hold still at stepped strengths, so the line still reads as waiting.
 */
@Composable
private fun ThinkingLine(p: AskPhase.Thinking) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 16.dp).semantics { contentDescription = p.line }, verticalAlignment = Alignment.CenterVertically) {
        val ph = if (Ledger.motion.reduced) -1f else rememberInfiniteTransition(label = "think").animateFloat(0f, 3f, infiniteRepeatable(tween(1600)), label = "t").value
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            repeat(3) { i ->
                val a = if (ph < 0f) 1f - i * 0.3f else if (ph.toInt() == i) 1f else 0.3f
                Box(Modifier.size(4.dp).alpha(a).background(c.ink))
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(p.line, style = t.body, modifier = Modifier.weight(1f))
        Text(Fmt.seconds(p.seconds), style = t.numS)
    }
}

@Composable
private fun ListeningPanel(l: AskPhase.Listening, actions: AskActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Column(Modifier.fillMaxWidth().background(c.paper).padding(horizontal = Space.margin, vertical = 20.dp)) {
        Text(if (l.onDevice) "Listening · on this phone" else "Listening · Deepgram on your Mac", style = t.caps)
        Spacer(Modifier.height(16.dp))
        Canvas(Modifier.fillMaxWidth().height(56.dp).semantics { contentDescription = "Microphone level" }) {
            val n = l.levels.size.coerceAtLeast(1)
            val gap = size.width / n
            l.levels.forEachIndexed { i, v ->
                val h = (size.height * v.coerceIn(0.06f, 1f))
                drawRect(c.ink, Offset(i * gap + gap / 2 - 1.dp.toPx(), (size.height - h) / 2), Size(2.dp.toPx(), h))
            }
        }
        Spacer(Modifier.height(16.dp))
        Row {
            Text(l.final + if (l.final.isNotEmpty() && l.partial.isNotEmpty()) " " else "", style = t.body.copy(fontSize = t.subtitle.fontSize))
            Text(l.partial, style = t.body.copy(fontSize = t.subtitle.fontSize, color = c.ink2))
        }
        Spacer(Modifier.height(18.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("‹ Slide to cancel", style = t.label, modifier = Modifier.weight(1f).clickable(onClick = actions::cancelListening))
            LButton("Done", actions::stopListening, compact = true)
        }
    }
}

@Composable
private fun InputBar(state: AskUiState, actions: AskActions, hint: String = "Ask about your money") {
    val c = Ledger.colors
    val t = Ledger.type
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(12.dp)).background(c.paper2).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
            if (state.input.isEmpty()) Text(hint, style = t.body.copy(color = c.ink3), maxLines = 1)
            BasicTextField(state.input, actions::editInput, textStyle = t.body, singleLine = true, cursorBrush = SolidColor(c.ink),
                keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSend = { actions.send(state.input) }),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(imeAction = androidx.compose.ui.text.input.ImeAction.Send),
                modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.width(10.dp))
        Box(Modifier.size(56.dp).clip(CircleShape).background(c.ink).clickable(role = Role.Button, onClick = actions::startListening).semantics { contentDescription = "Hold to talk" }, contentAlignment = Alignment.Center) {
            MicMark(Modifier.size(24.dp))
        }
    }
}

@Composable
private fun BlockView(b: AskBlock, actions: AskActions) {
    val c = Ledger.colors
    val t = Ledger.type
    val alert = b is AskBlock.Command
    Spacer(Modifier.height(4.dp))
    Box(Modifier.fillMaxWidth().padding(horizontal = Space.margin).height(2.dp).background(if (alert) c.tangerine else c.ink))
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 16.dp)) {
        when (b) {
            AskBlock.NotSetUp -> {
                Text("Connect your Mac to ask questions out loud. Your Mac runs the assistant; nothing leaves your network unless you turn on the relay.", style = t.body)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { LButton("Set up", actions::setUpMac, compact = true); LButton("Not now", actions::close, kind = ButtonKind.Outline, compact = true) }
            }
            is AskBlock.MacAsleep -> {
                Text("Your Mac is asleep or off. I can ask as soon as it's back and send the answer as a notification.", style = t.body)
                Spacer(Modifier.height(14.dp))
                LButton("Ask when it's back", actions::askWhenBack, Modifier.fillMaxWidth())
            }
            is AskBlock.Resting -> {
                Text(if (b.daily) "The assistant reached today's limit and is back tomorrow. Local answers still work:"
                    else "The assistant hit its usage limit and is back${b.until?.let { " at ${Fmt.time(it)}" } ?: " soon"}. Local answers still work:", style = t.body)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { LocalAsk.entries.forEach { k -> Chip(k.label, false, { actions.localAnswer(k) }) } }
            }
            is AskBlock.Command -> {
                Text(b.lead, style = t.body)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.paper2).padding(start = 14.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(b.command, style = t.numS.copy(color = c.ink), modifier = Modifier.weight(1f).padding(vertical = 14.dp))
                    TextAction("Copy", { actions.copy(b.command) })
                }
            }
            AskBlock.Revoked -> {
                Text("This Mac forgot this phone. Pair again to ask questions; everything else keeps working.", style = t.body)
                Spacer(Modifier.height(14.dp))
                LButton("Pair again", actions::setUpMac, Modifier.fillMaxWidth())
            }
            is AskBlock.Off -> {
                val r = b.receipt
                Text("Mac AI is off." + (r?.let { " Your copy on the Mac was deleted on ${Fmt.shortDate(Fmt.date(it.at))} (${it.files} files, ${Fmt.bytes(it.bytes)})." } ?: ""), style = t.body)
                Spacer(Modifier.height(14.dp))
                LButton("Turn on", actions::turnOnMac, kind = ButtonKind.Outline, compact = true)
            }
        }
    }
}
