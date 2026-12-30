package app.ledgerline.ui.screens.ask

import app.ledgerline.core.store.GoalDraft
import app.ledgerline.core.store.SaveResult
import app.ledgerline.core.store.WishDraft
import app.ledgerline.ui.screens.forms.FormHost
import kotlinx.datetime.LocalDate

import app.ledgerline.ui.Fmt
import app.ledgerline.ui.data.AskOutcome
import app.ledgerline.ui.data.AskStage
import app.ledgerline.ui.data.ForgetReceipt
import app.ledgerline.ui.data.HubState
import app.ledgerline.ui.data.HubStatus
import app.ledgerline.ui.data.LedgerRepository
import app.ledgerline.ui.state.ChipModel
import app.ledgerline.ui.state.Chips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** What replaces the input area when the Mac can't take questions (design.md 3.10 table). */
sealed interface AskBlock {
    data object NotSetUp : AskBlock
    data class MacAsleep(val lastInsightAt: Long?) : AskBlock
    data class Resting(val until: Long?, val daily: Boolean) : AskBlock
    data class Command(val lead: String, val command: String) : AskBlock
    data object Revoked : AskBlock
    data class Off(val receipt: ForgetReceipt?) : AskBlock
}

sealed interface AskMessage {
    data class Question(val text: String, val at: Long) : AskMessage
    data class Answer(val outcome: AskOutcome.Answer, val spokenOpen: Boolean = false) : AskMessage
    data class Added(val outcome: AskOutcome.QuickAdded, val undone: Boolean = false, val canUndo: Boolean = false) : AskMessage
    /** A local write the owner made from an answer ("Started a goal…", "Added to your wishlist"). */
    data class Note(val text: String) : AskMessage
    data class Held(val text: String, val until: Long?) : AskMessage
    data class Failed(val text: String) : AskMessage
}

sealed interface AskPhase {
    data object Idle : AskPhase
    data class Listening(val final: String, val partial: String, val levels: List<Float>, val onDevice: Boolean) : AskPhase
    data class Thinking(val line: String, val seconds: Int) : AskPhase
}

data class AskUiState(
    val hub: HubStatus,
    val chip: ChipModel?,
    val block: AskBlock?,
    val messages: List<AskMessage>,
    val phase: AskPhase,
    val input: String,
    val suggestions: List<String>,
    val speaking: Boolean,
    val queueOffered: Boolean = false,
    /** What keeps working in this hub state (hub-architecture.md section 10, "Still works"). */
    val stillWorks: String? = null,
)

interface AskActions {
    fun close() {}
    fun editInput(text: String) {}
    fun send(text: String) {}
    fun startListening() {}
    fun stopListening() {}
    fun cancelListening() {}
    fun play(answer: AskOutcome.Answer) {}
    fun stopSpeaking() {}
    fun toggleSpoken(index: Int) {}
    fun askWhenBack() {}
    fun setUpMac() {}
    fun copy(text: String) {}
    fun turnOnMac() {}
    fun undoQuickAdd(index: Int) {}
    /** "Start setting aside": a goal for the item with the answer's daily amount and date. */
    fun startSettingAside(answer: AskOutcome.Answer) {}
    fun addToWishlist(answer: AskOutcome.Answer) {}
    /** Answers worked out on the phone while the Mac can't ("Today's room", "Goals"). */
    fun localAnswer(kind: LocalAsk) {}
}

enum class LocalAsk(val label: String) { Room("Today's room"), Goals("Goals") }

/**
 * The Ask flow: listening (levels and live transcript come from the platform recogniser), thinking
 * with the hub's progress stages, the answer card (spoken once by [speak]), and every hub state.
 * Plain StateFlow; the Android app binds Deepgram through the Mac to it, with the phone's own speech as the fallback.
 */
class AskPresenter(
    private val repo: LedgerRepository,
    private val scope: CoroutineScope,
    private val speak: (String) -> Unit = {},
) : AskActions {
    private var messages = listOf<AskMessage>()
    private var phase: AskPhase = AskPhase.Idle
    private var input = ""
    private var speaking = false
    private var queueOffered = false
    private val _state = MutableStateFlow(build(emptyList(), AskPhase.Idle, ""))
    val state: StateFlow<AskUiState> = _state.asStateFlow()

    fun refresh() { _state.value = build(messages, phase, input) }

    private fun build(msgs: List<AskMessage>, ph: AskPhase, inp: String): AskUiState {
        val hub = repo.hub()
        return AskUiState(hub, Chips.hub(hub), blockFor(hub), msgs, ph, inp,
            listOf("Can I buy the smart glasses?", "How's food this month?", "What can I cut before 1 Jan?"), speaking, queueOffered, stillWorks(hub.state))
    }

    private fun blockFor(h: HubStatus): AskBlock? = when (h.state) {
        HubState.NOT_SET_UP -> AskBlock.NotSetUp
        HubState.MAC_UNREACHABLE -> AskBlock.MacAsleep(h.lastInsightAt)
        HubState.USAGE_LIMITED -> AskBlock.Resting(h.resumeAt, daily = false)
        HubState.BUDGET_PAUSED -> AskBlock.Resting(null, daily = true)
        HubState.AUTH_NEEDED -> AskBlock.Command("Your Mac needs a Claude sign-in. On the Mac run:", "wristline ledger account")
        HubState.VERSION_MISMATCH -> AskBlock.Command("Ledgerline on your Mac needs an update. On the Mac run:", "wristline apps update ledgerline")
        HubState.AGENT_ERROR -> AskBlock.Command("The assistant stopped on your Mac. The hub log has details:", "wristline logs ledgerline")
        HubState.REVOKED -> AskBlock.Revoked
        HubState.OFF -> AskBlock.Off(h.receipt)
        else -> null
    }

    private fun stillWorks(h: HubState): String? = when (h) {
        HubState.CONNECTED_LAN, HubState.CONNECTED_RELAY, HubState.CONNECTING -> null
        HubState.DEGRADED_VOICE -> "Speech is recognised on this phone while the Mac's voice service is down. Typed questions work as usual."
        HubState.DEGRADED_WEB -> "Answers from your ledger work; price checks online are off for now."
        HubState.SYNCING, HubState.AGENT_STARTING, HubState.BUSY -> "Questions wait in line (up to 5) and are answered in order."
        HubState.AWAY_LAN_ONLY -> "Away from home Wi-Fi: questions can wait until you're back. Capture, Today and goals work as usual."
        HubState.MAC_UNREACHABLE -> "Capture, Today, goals and quick add work as usual, and the last insights stay on Insights."
        HubState.RELAY_UNREACHABLE -> "Trying home Wi-Fi instead. Everything on the phone works as usual."
        else -> "Capture, Today, goals and quick add work as usual. Only questions to the Mac are off."
    }

    private fun waitingLine(h: HubState): String = when (h) {
        HubState.AGENT_STARTING -> "One sec, waking up"
        HubState.BUSY -> "Answering your watch's question first · you're next"
        HubState.SYNCING -> "Syncing first, then answering"
        HubState.CONNECTING -> "Connecting to your Mac"
        else -> "Thinking on your Mac"
    }

    private fun stageLine(s: AskStage): String = when (s) {
        AskStage.READING_LEDGER -> "Reading your ledger"
        AskStage.SEARCHING_WEB -> "Checking prices"
        AskStage.WRITING -> "Thinking on your Mac"
    }

    override fun editInput(text: String) { input = text; refresh() }

    override fun send(text: String) {
        val q = text.trim()
        if (q.isEmpty()) return
        val now = repo.now()
        messages = messages + AskMessage.Question(q, now)
        input = ""
        val hub = repo.hub().state
        phase = AskPhase.Thinking(waitingLine(hub), 0)
        refresh()
        scope.launch {
            val outcome = repo.ask(q) { stage ->
                if (hub == HubState.CONNECTED_LAN || hub == HubState.CONNECTED_RELAY || hub == HubState.DEGRADED_VOICE || hub == HubState.DEGRADED_WEB) {
                    phase = AskPhase.Thinking(stageLine(stage), (phase as? AskPhase.Thinking)?.seconds ?: 0); refresh()
                }
            }
            phase = AskPhase.Idle
            messages = messages + when (outcome) {
                is AskOutcome.Answer -> { speak(outcome.speech); speaking = true; AskMessage.Answer(outcome) }
                is AskOutcome.QuickAdded -> AskMessage.Added(outcome, canUndo = repo.quickAddUndoable)
                is AskOutcome.Held -> { queueOffered = outcome.state == HubState.AWAY_LAN_ONLY; AskMessage.Held(heldText(outcome.state), now + 6 * 3_600_000L) }
                is AskOutcome.Failed -> AskMessage.Failed(outcome.message)
            }
            refresh()
        }
    }

    private fun heldText(s: HubState) = when (s) {
        HubState.AWAY_LAN_ONLY -> "I'll ask when you're home."
        HubState.MAC_UNREACHABLE -> "Your Mac is asleep. I'll ask as soon as it's back and send the answer as a notification."
        else -> "I'll send this as soon as your Mac can answer."
    }

    /** Called by the recogniser host while listening. */
    fun onSpeech(final: String, partial: String, levels: List<Float>) {
        val l = phase as? AskPhase.Listening ?: return
        phase = l.copy(final = final, partial = partial, levels = levels); refresh()
    }

    /** Elapsed seconds while thinking (the host ticks it). */
    fun tick(seconds: Int) { (phase as? AskPhase.Thinking)?.let { phase = it.copy(seconds = seconds); refresh() } }

    override fun startListening() {
        phase = AskPhase.Listening("", "", List(24) { 0.08f }, onDevice = repo.hub().state == HubState.DEGRADED_VOICE || !repo.hub().state.canAnswer)
        refresh()
    }

    override fun stopListening() {
        val l = phase as? AskPhase.Listening ?: return
        phase = AskPhase.Idle
        send((l.final + " " + l.partial).trim())
    }

    override fun cancelListening() { phase = AskPhase.Idle; refresh() }

    /** Listening broke off: what was heard goes into the box, so nothing has to be said again. */
    fun listeningFailed() {
        val l = phase as? AskPhase.Listening ?: return
        (l.final + " " + l.partial).trim().takeIf { it.isNotEmpty() }?.let { input = it }
        phase = AskPhase.Idle; refresh()
    }
    override fun play(answer: AskOutcome.Answer) { speak(answer.speech); speaking = true; refresh() }
    override fun stopSpeaking() { speaking = false; refresh() }
    fun doneSpeaking() = stopSpeaking()

    override fun toggleSpoken(index: Int) {
        messages = messages.mapIndexed { i, m -> if (i == index && m is AskMessage.Answer) m.copy(spokenOpen = !m.spokenOpen) else m }
        refresh()
    }

    override fun askWhenBack() {
        val q = input.ifBlank { (messages.lastOrNull { it is AskMessage.Question } as? AskMessage.Question)?.text ?: "" }
        if (q.isNotEmpty()) {
            messages = messages + AskMessage.Question(q, repo.now()) + AskMessage.Held(heldText(HubState.MAC_UNREACHABLE), repo.now() + 6 * 3_600_000L)
            input = ""
        }
        refresh()
    }

    fun heldUntilLabel(m: AskMessage.Held) = m.until?.let { Fmt.time(it) }

    override fun undoQuickAdd(index: Int) {
        val m = messages.getOrNull(index) as? AskMessage.Added ?: return
        if (m.undone || !m.canUndo) return
        scope.launch {
            when (val r = repo.removeQuickAdd(m.outcome.txnId)) {
                is SaveResult.Ok -> messages = messages.map { x -> if (x === m) m.copy(undone = true) else x }
                is SaveResult.Invalid -> messages = messages + AskMessage.Note(r.message)
            }
            refresh()
        }
    }

    override fun startSettingAside(answer: AskOutcome.Answer) {
        val w = answer.wish ?: return
        // Link the wish to its new goal so the wishlist counts what's put aside.
        val wish = if (w.onList) repo.wishPlans().firstOrNull { it.wish.name.equals(w.name, true) }?.wish else null
        scope.launch {
            val goal = repo.addGoal(GoalDraft(w.name, w.pricePaise, w.readyByIso?.let(LocalDate::parse), FormHost.nextPriority(repo)))
            messages = messages + when (goal) {
                is SaveResult.Ok -> {
                    if (wish != null) repo.updateWish(wish.id, WishDraft(wish.name, wish.pricePaise, wish.wantLevel, wish.link, goal.value.id))
                    val daily = w.dailyPaise?.let { " ${Fmt.whole(it)} a day" } ?: ""
                    val by = w.readyByIso?.let { " to ${Fmt.shortDate(LocalDate.parse(it))}" } ?: ""
                    AskMessage.Note("Started a goal for the ${w.name.lowercase()}:$daily$by. It's on Goals.")
                }
                is SaveResult.Invalid -> AskMessage.Note(goal.message)
            }
            refresh()
        }
    }

    override fun addToWishlist(answer: AskOutcome.Answer) {
        val w = answer.wish ?: return
        if (w.onList) return
        scope.launch {
            messages = messages + when (val r = repo.addWish(WishDraft(w.name, w.pricePaise, 3))) {
                is SaveResult.Ok -> AskMessage.Note("Added the ${w.name.lowercase()} to your wishlist at ${Fmt.whole(w.pricePaise)}.")
                is SaveResult.Invalid -> AskMessage.Note(r.message)
            }
            refresh()
        }
    }

    override fun localAnswer(kind: LocalAsk) {
        val t = repo.today()
        val now = repo.now()
        val outcome = when (kind) {
            LocalAsk.Room -> AskOutcome.Answer(kind.label,
                "You can spend about ${Fmt.whole(t.leftTodayPaise.coerceAtLeast(0))} more today.",
                "Safe to spend today is ${Fmt.money(t.safeToSpendTodayPaise)}; you've spent ${Fmt.money(t.spentTodayPaise)} so far.",
                listOf(app.ledgerline.ui.data.InsightNumber("Left today", t.leftTodayPaise.coerceAtLeast(0))), fromMac = false, asOf = now)
            LocalAsk.Goals -> {
                val goals = repo.goals()
                val lines = goals.joinToString(" ") { g -> "${g.name}: ${Fmt.whole(g.savedPaise)} of ${Fmt.whole(g.targetPaise)} (${Fmt.percent(g.savedPaise, g.targetPaise)}%)." }
                AskOutcome.Answer(kind.label, lines.ifEmpty { "No goals yet." }, lines.ifEmpty { "No goals yet. Add one on Goals." },
                    goals.take(1).map { app.ledgerline.ui.data.InsightNumber(it.name, it.savedPaise) }, fromMac = false, asOf = now)
            }
        }
        messages = messages + AskMessage.Question(kind.label, now) + AskMessage.Answer(outcome)
        refresh()
    }
}
