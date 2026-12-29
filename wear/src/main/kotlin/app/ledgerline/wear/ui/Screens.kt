package app.ledgerline.wear.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.rotary.onRotaryScrollEvent
import androidx.compose.ui.platform.LocalView
import app.ledgerline.sync.WishDto
import app.ledgerline.wear.face.AffordFace
import app.ledgerline.wear.face.AskFace
import app.ledgerline.wear.face.CaptureHeader
import app.ledgerline.wear.face.GoalItem
import app.ledgerline.wear.face.InsightItem
import app.ledgerline.wear.face.ListHeader
import app.ledgerline.wear.face.QuickAddDoneFace
import app.ledgerline.wear.face.QuickAddFace
import app.ledgerline.wear.face.SettingRow
import app.ledgerline.wear.face.WatchChip
import app.ledgerline.wear.face.WishItem
import app.ledgerline.wear.logic.AffordMachine
import app.ledgerline.wear.logic.AffordState
import app.ledgerline.wear.logic.AskEvent
import app.ledgerline.wear.logic.AskMachine
import app.ledgerline.wear.logic.AskState
import app.ledgerline.wear.logic.BezelDial
import app.ledgerline.wear.logic.CaptureStatusModel
import app.ledgerline.wear.logic.GoalsModel
import app.ledgerline.wear.logic.MacStatusModel
import app.ledgerline.wear.logic.QuickAddModel
import app.ledgerline.wear.logic.QuickPick
import app.ledgerline.wear.logic.SpokenQuickAdd
import app.ledgerline.wear.logic.WatchFormat
import app.ledgerline.wear.logic.WatchStore
import app.ledgerline.wear.platform.Haptics
import app.ledgerline.wear.platform.Speaker
import app.ledgerline.wear.platform.VoiceInput
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val fmt = WatchFormat.IST

// ================================================================================================
// Quick add: bezel dials the amount, works offline
// ================================================================================================

@Composable
fun QuickAddScreen(store: WatchStore, onSaved: (line: String, clientId: String) -> Unit) {
    val view = LocalView.current
    val settings by store.settings.collectAsState()
    val today by store.today.collectAsState()
    val recent by store.recent.collectAsState()
    val accounts = today?.accounts.orEmpty()
    val picks = remember(recent) { QuickAddModel.picks(recent) }
    var dial by remember { mutableStateOf(BezelDial.State(rupees = 30)) }
    var pick by remember { mutableStateOf<QuickPick?>(null) }
    var account by remember(accounts) { mutableStateOf(accounts.firstOrNull()) }
    var note by remember { mutableStateOf<String?>(null) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { focus.requestFocus() }

    val say = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = VoiceInput.result(r.resultCode, r.data) ?: return@rememberLauncherForActivityResult
        val parsed = SpokenQuickAdd.parse(text, accounts)
        if (parsed == null) { Haptics.reject(view, settings.haptics); return@rememberLauncherForActivityResult }
        dial = BezelDial.set(dial, parsed.rupees)
        pick = parsed.categoryId?.let { c -> picks.firstOrNull { it.categoryId == c } ?: QuickPick(parsed.note ?: "Other", c, parsed.note) }
        note = parsed.note
        parsed.account?.let { account = it }
        Haptics.confirm(view, settings.haptics)
    }

    QuickAddFace(
        amount = fmt.hero(dial.paise),
        picks = picks,
        selected = pick,
        accountLabel = QuickAddModel.accountLabel(account),
        note = note ?: pick?.note,
        modifier = Modifier
            .onRotaryScrollEvent { e ->
                val r = BezelDial.rotate(dial, e.verticalScrollPixels, e.uptimeMillis)
                dial = r.state
                if (r.changed) Haptics.tick(view, settings.haptics) else if (r.hitLimit) Haptics.reject(view, settings.haptics)
                true
            }
            .rotaryFocus(focus),
        onPick = { p -> pick = if (pick == p) null else p; note = null; Haptics.tick(view, settings.haptics) },
        onAccount = { account = QuickAddModel.nextAccount(account, accounts); Haptics.tick(view, settings.haptics) },
        onMinus = { dial = BezelDial.nudge(dial, increase = false); Haptics.tick(view, settings.haptics) },
        onPlus = { dial = BezelDial.nudge(dial, increase = true); Haptics.tick(view, settings.haptics) },
        onAdd = {
            if (dial.rupees <= 0) { Haptics.reject(view, settings.haptics); return@QuickAddFace }
            val id = store.newClientId()
            store.addQuickAdd(QuickAddModel.request(id, dial.rupees, pick, account, System.currentTimeMillis(), note))
            Haptics.confirm(view, settings.haptics)
            onSaved(QuickAddModel.confirmLine(dial.rupees, pick, account), id)
        },
        onSay = { say.launch(VoiceInput.intent("Say it, like 250 chai from Slice")) },
    )
}

@Composable
fun QuickAddDoneScreen(store: WatchStore, line: String, clientId: String, onDone: () -> Unit) {
    val reachable by store.phoneReachable.collectAsState()
    var canUndo by remember { mutableStateOf(true) }
    val view = LocalView.current
    LaunchedEffect(clientId) {
        delay(app.ledgerline.wear.logic.QuickAddQueue.UNDO_WINDOW_MS)
        canUndo = false
        delay(2_500)
        onDone()
    }
    QuickAddDoneFace(
        line = line,
        waitingNote = if (reachable) null else "Saved on watch · will sync when your phone is near",
        onUndo = if (canUndo) ({ if (store.undo(clientId)) { Haptics.tick(view); onDone() } }) else null,
        onDone = onDone,
    )
}

// ================================================================================================
// Goals, wishes, "Can I buy it?"
// ================================================================================================

@Composable
fun GoalsScreen(store: WatchStore, onWishes: () -> Unit) {
    val goals by store.goals.collectAsState()
    val lines = GoalsModel.goals(goals, fmt)
    WatchList {
        item { TitleItem("Goals") }
        if (lines.isEmpty()) item { ListHeader("Add goals on your phone") }
        items(lines.size) { i -> GoalItem(lines[i]) }
        item { WatchChip("Can I buy it?", primary = true, onClick = onWishes) }
    }
}

@Composable
fun WishesScreen(store: WatchStore, onAskMore: () -> Unit, onWish: (WishDto) -> Unit) {
    val goals by store.goals.collectAsState()
    val today by store.today.collectAsState()
    val wishes = GoalsModel.orderedWishes(goals?.wishes.orEmpty()) // Buy now first, as on the phone
    WatchList {
        item { TitleItem("Can I buy it?") }
        if (wishes.isEmpty()) item { ListHeader("Your wishlist is empty") }
        items(wishes.size) { i -> WishItem(GoalsModel.wish(wishes[i], fmt)) { onWish(wishes[i]) } }
        if (MacStatusModel.of(today?.macState, System.currentTimeMillis()).askVisible) {
            item { WatchChip("Ask about something else", onClick = onAskMore) }
        }
    }
}

@Composable
fun AffordScreen(store: WatchStore, wish: WishDto, onBack: () -> Unit) {
    var state by remember { mutableStateOf<AffordState>(AffordState.Idle) }
    val now = rememberNow()
    LaunchedEffect(wish.id) {
        val id = store.newRequestId("a")
        state = AffordMachine.ask(id, wish.name, wish.price, System.currentTimeMillis())
        val delivered = store.afford(id, wish.name, wish.price, wish.id)
        state = AffordMachine.sent(state, id, delivered)
    }
    LaunchedEffect(Unit) { store.affordReplies.collect { state = AffordMachine.reply(state, it) } }
    LaunchedEffect(now) { state = AffordMachine.tick(state, now) }
    WatchList { item { AffordFace(state, fmt = fmt, onAgain = onBack) } }
}

// ================================================================================================
// Ask: system voice input -> phone -> Mac; answer shown and spoken on the watch
// ================================================================================================

@Composable
fun AskScreen(store: WatchStore, speaker: Speaker, onTodayRoom: () -> Unit = {}, onGoals: () -> Unit = {}) {
    val view = LocalView.current
    val today by store.today.collectAsState()
    val settings by store.settings.collectAsState()
    val now = rememberNow()
    val mac = MacStatusModel.of(today?.macState, now)
    var state by remember { mutableStateOf<AskState>(AskMachine.initial(today?.macState, now)) }
    var lastQuestion by remember { mutableStateOf<String?>(null) }
    var phase by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    fun send(text: String, later: Boolean = false) {
        val id = store.newRequestId("q")
        lastQuestion = text
        state = AskMachine.reduce(state, AskEvent.Heard(text, id, System.currentTimeMillis()))
        scope.launch {
            val delivered = store.ask(id, text, queueIfAway = later)
            state = AskMachine.reduce(state, AskEvent.Sent(id, delivered, System.currentTimeMillis()))
        }
    }

    val voice = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = VoiceInput.result(r.resultCode, r.data)
        if (text == null) state = AskMachine.reduce(state, AskEvent.VoiceCancelled) else send(text)
    }

    LaunchedEffect(Unit) { store.askReplies.collect { state = AskMachine.reduce(state, AskEvent.Reply(it, System.currentTimeMillis())) } }
    LaunchedEffect(now) {
        state = AskMachine.reduce(state, AskEvent.Tick(now))
        phase++
    }
    // Speak (or buzz) once per answer.
    val answered = state as? AskState.Answered
    LaunchedEffect(answered?.requestId) {
        val a = answered ?: return@LaunchedEffect
        if (settings.speakAnswers) a.speech?.let(speaker::speak) else Haptics.confirm(view, settings.haptics)
    }
    LaunchedEffect((state as? AskState.Failed)?.message) { if ((state as? AskState.Failed)?.alert == true) Haptics.reject(view, settings.haptics) }
    // The watch gave up on its own (timeout): tell the phone, so the Mac stops working on it.
    val abandoned = (state as? AskState.Failed)?.abandonedRequestId
    LaunchedEffect(abandoned) { abandoned?.let { store.cancelAsk(it) } }
    DisposableEffect(Unit) {
        onDispose {
            speaker.stop()
            val s = state
            val id = (s as? AskState.Waiting)?.requestId ?: (s as? AskState.Sending)?.requestId
            if (id != null) app.ledgerline.wear.data.WatchGraph.scope.launch { store.cancelAsk(id) }
        }
    }

    WatchList {
        item {
            AskFace(
                state = state,
                mac = mac,
                phase = phase,
                onMic = {
                    val blocked = AskMachine.preflight(today?.macState, System.currentTimeMillis())
                    if (blocked != null) state = blocked
                    else {
                        state = AskMachine.reduce(state, AskEvent.StartListening)
                        voice.launch(VoiceInput.intent("Ask about your money"))
                    }
                },
                onAgain = { state = AskMachine.reduce(state, AskEvent.Reset) },
                onAskLater = lastQuestion?.let { q -> { send(q, later = true) } },
                onTodayRoom = onTodayRoom,
                onGoals = onGoals,
            )
        }
    }
}

// ================================================================================================
// Capture pause / resume
// ================================================================================================

@Composable
fun CaptureScreen(store: WatchStore) {
    val today by store.today.collectAsState()
    val now = rememberNow()
    val view = LocalView.current
    var sendingSince by remember { mutableStateOf(0L) }
    var failed by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val status = CaptureStatusModel.of(today?.captureState, now)
    LaunchedEffect(Unit) { store.captureReplies.collect { sendingSince = 0L; Haptics.confirm(view) } }
    LaunchedEffect(now) { if (sendingSince > 0 && now - sendingSince > 12_000) { sendingSince = 0L; failed = true } }

    fun act(block: suspend () -> Boolean) {
        failed = false
        sendingSince = System.currentTimeMillis()
        scope.launch { if (!block()) { sendingSince = 0L; failed = true } }
    }

    WatchList {
        item { CaptureHeader(status, sending = sendingSince > 0) }
        if (failed) item { ListHeader("Phone not reachable. Try again near it") }
        if (status.paused || status.word == "Capture off") {
            item { WatchChip("Resume now", primary = true, onClick = { act { store.resumeCapture() } }) }
            item { WatchChip("Pause 1 more hour", onClick = { act { store.pauseCapture(60) } }) }
        } else {
            item { WatchChip("Pause 30 min", onClick = { act { store.pauseCapture(30) } }) }
            item { WatchChip("Pause 1 hour", onClick = { act { store.pauseCapture(60) } }) }
            item { WatchChip("Until I resume", onClick = { act { store.pauseCapture(null) } }) }
        }
    }
}

// ================================================================================================
// Insights and settings
// ================================================================================================

@Composable
fun InsightsScreen(store: WatchStore, speaker: Speaker) {
    val insights by store.insights.collectAsState()
    val now = rememberNow(60_000)
    val cards = insights?.cards.orEmpty()
    WatchList {
        item { TitleItem("Insights") }
        if (cards.isEmpty()) item { ListHeader("Nothing from your Mac yet") }
        items(cards.size) { i ->
            val c = cards[i]
            Box(Modifier) {
                InsightItem(c.title, c.body, fmt.asOf(c.asOf, now), c.stale)
            }
        }
        cards.firstOrNull { it.speech != null }?.let { c -> item { WatchChip("Read it to me", onClick = { speaker.speak(c.speech!!) }) } }
    }
}

@Composable
fun SettingsScreen(store: WatchStore, onFlush: () -> Unit) {
    val settings by store.settings.collectAsState()
    val reachable by store.phoneReachable.collectAsState()
    val last by store.lastPhoneContactAt.collectAsState()
    val today by store.today.collectAsState()
    val queue by store.queue.collectAsState()
    val now = rememberNow(10_000)
    WatchList {
        item { TitleItem("Settings") }
        item { SettingRow("Phone", if (reachable) "Connected" else if (last > 0) "Last seen ${fmt.asOf(last, now).removePrefix("as of ")}" else "Not connected") }
        item { SettingRow("Speak answers", if (settings.speakAnswers) "On" else "Off · buzz instead", onClick = { store.updateSettings { it.copy(speakAnswers = !it.speakAnswers) } }) }
        item { SettingRow("Haptics", if (settings.haptics) "On" else "Off", onClick = { store.updateSettings { it.copy(haptics = !it.haptics) } }) }
        item { SettingRow("Data", today?.let { fmt.asOf(it.asOf, now) } ?: "Nothing yet", mono = today != null) }
        item { SettingRow("Waiting to sync", "${queue.waiting.size} quick adds · tap to send", mono = true, onClick = onFlush) }
        item { SettingRow("Version", "Ledgerline watch 0.1.0") }
    }
}
