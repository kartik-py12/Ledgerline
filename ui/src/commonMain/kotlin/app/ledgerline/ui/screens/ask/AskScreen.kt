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
import app.ledgerline.ui.components.Rule
import app.ledgerline.ui.components.StatusChip
import app.ledgerline.ui.components.TextAction
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.theme.Ledger
import app.ledgerline.ui.theme.Space

/** The Ask sheet (design.md 3.10): 92% height over whatever screen opened it. */
@Composable
fun BoxScope.AskSheet(state: AskUiState, actions: AskActions) {
    val c = Ledger.colors
    Box(Modifier.matchParentSize().background(c.ink.copy(alpha = 0.32f)).clickable(onClick = actions::close))
    Column(
        Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.92f)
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
        Row(Modifier.fillMaxWidth().padding(start = Space.margin, end = 16.dp, top = 16.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Ask", style = t.title, modifier = Modifier.weight(1f))
            state.chip?.let { StatusChip(it.text, it.dot, pulse = it.pulse) }
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(app.ledgerline.ui.components.screenScroll()), verticalArrangement = if (state.messages.isEmpty()) Arrangement.Top else Arrangement.Bottom) {
            if (state.messages.isEmpty() && state.phase is AskPhase.Idle) {
                Spacer(Modifier.height(20.dp))
                Text("Ask about your money, out loud or typed. Your Mac works out the answer from your ledger and says it back.", style = t.body.copy(color = c.ink2), modifier = Modifier.padding(horizontal = Space.margin))
                Spacer(Modifier.height(24.dp))
                Text("FOR EXAMPLE", style = t.caps, modifier = Modifier.padding(horizontal = Space.margin))
                Spacer(Modifier.height(6.dp))
                Rule()
                val blocked = state.block != null
                (state.suggestions + "250 chai from Slice").forEach { q ->
                    Row(Modifier.fillMaxWidth().clickable(enabled = !blocked || q.first().isDigit()) { actions.send(q) }.heightIn(min = 52.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
                        Text(q, style = t.body.copy(color = if (blocked && !q.first().isDigit()) c.ink3 else c.ink), modifier = Modifier.weight(1f))
                        if (q.first().isDigit()) Text("adds a payment", style = t.label)
                    }
                    Rule()
                }
                if (state.stillWorks != null) {
                    Spacer(Modifier.height(18.dp))
                    Row(Modifier.padding(horizontal = Space.margin), verticalAlignment = Alignment.Top) {
                        Box(Modifier.padding(top = 6.dp).size(10.dp).background(c.lime)); Spacer(Modifier.width(10.dp))
                        Text(state.stillWorks, style = t.body)
                    }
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
            state.block != null -> BlockView(state.block, actions)
            else -> InputBar(state, actions)
        }
        Spacer(Modifier.height(12.dp))
    }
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
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 12.dp)) {
                Text(a.display, style = t.body)
                if (a.numbers.isNotEmpty()) {
                    Spacer(Modifier.height(10.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        a.numbers.forEach { n ->
                            Row(Modifier.border(1.dp, c.rule2, RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(Fmt.whole(n.paise), style = t.numS.copy(color = c.ink, fontWeight = FontWeight.SemiBold))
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
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PlayButton(state.speaking && index == state.messages.lastIndex, { if (state.speaking) actions.stopSpeaking() else actions.play(a) })
                    Spacer(Modifier.width(10.dp))
                    TextAction(if (m.spokenOpen) "Hide spoken" else "Spoken", { actions.toggleSpoken(index) }, color = c.ink2)
                }
                Spacer(Modifier.height(6.dp))
                Text("as of ${Fmt.time(a.asOf)} · ${if (a.fromMac) "from your Mac" else "on this phone"}", style = t.numS.copy(fontSize = t.numS.fontSize * 0.9f))
                if (m.spokenOpen) Text("“${a.speech}”", style = t.body.copy(color = c.ink2), modifier = Modifier.padding(top = 4.dp))
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    LButton("Start setting aside", {}, compact = true)
                    LButton("Add to wishlist", {}, kind = ButtonKind.Outline, compact = true)
                }
            }
            Rule()
        }
        is AskMessage.Added -> Row(Modifier.padding(horizontal = Space.margin, vertical = 12.dp), verticalAlignment = Alignment.Top) {
            Box(Modifier.padding(top = 6.dp).size(10.dp).background(c.lime)); Spacer(Modifier.width(10.dp))
            Text("Added ${Fmt.money(m.outcome.amountPaise)} · ${m.outcome.what}" + (m.outcome.account?.let { " · $it" } ?: "") + ". No Mac needed for that.", style = t.body)
        }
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

@Composable
private fun ThinkingLine(p: AskPhase.Thinking) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        if (Ledger.motion.reduced) {
            Text("…", style = t.body)
        } else {
            val tr = rememberInfiniteTransition(label = "think")
            val ph = tr.animateFloat(0f, 3f, infiniteRepeatable(tween(1600)), label = "t").value
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                repeat(3) { i -> Box(Modifier.size(4.dp).alpha(if (ph.toInt() == i) 1f else 0.3f).background(c.ink)) }
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(p.line, style = t.body, modifier = Modifier.weight(1f))
        Text("${p.seconds} s", style = t.numS)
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
private fun InputBar(state: AskUiState, actions: AskActions) {
    val c = Ledger.colors
    val t = Ledger.type
    Row(Modifier.fillMaxWidth().height(64.dp).padding(horizontal = Space.margin), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(12.dp)).background(c.paper2).padding(horizontal = 16.dp), contentAlignment = Alignment.CenterStart) {
            if (state.input.isEmpty()) Text("Ask about your money", style = t.body.copy(color = c.ink3))
            BasicTextField(state.input, actions::editInput, textStyle = t.body, singleLine = true, cursorBrush = SolidColor(c.ink), modifier = Modifier.fillMaxWidth())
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
    Rule()
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.margin, vertical = 18.dp)) {
        when (b) {
            AskBlock.NotSetUp -> {
                Text("Connect your Mac to ask questions out loud. Your Mac runs the assistant; nothing leaves your network unless you turn on the relay.", style = t.body)
                Spacer(Modifier.height(14.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { LButton("Set up", actions::setUpMac, compact = true); LButton("Not now", actions::close, kind = ButtonKind.Outline, compact = true) }
                Spacer(Modifier.height(14.dp))
                Text("Quick add by voice still works: say “250 chai from Slice” to add a payment.", style = t.label)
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
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Chip("Today's room", false, { actions.send("today's room") }); Chip("Goals", false, {}) }
            }
            is AskBlock.Command -> {
                Text(b.lead, style = t.body)
                Spacer(Modifier.height(10.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(c.paper2).padding(start = 14.dp, end = 6.dp), verticalAlignment = Alignment.CenterVertically) {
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
