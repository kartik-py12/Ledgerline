package app.ledgerline.wear.logic

import app.ledgerline.sync.AskFailure
import app.ledgerline.sync.AskReply
import app.ledgerline.sync.AskStatus
import app.ledgerline.sync.HubState
import app.ledgerline.sync.MacDto

/**
 * The Ask screen as a pure state machine (design.md §4.5, hub-architecture.md §7):
 * Idle -> Listening (system voice input) -> Sending -> Waiting (progress / queued) -> Answered | Failed.
 */
sealed interface AskState {
    data class Idle(val hint: String?) : AskState
    data object Listening : AskState
    data class Sending(val requestId: String, val question: String, val since: Long) : AskState
    data class Waiting(val requestId: String, val question: String, val line: String, val since: Long, val lastHeardAt: Long) : AskState
    data class Answered(val requestId: String, val question: String, val reply: AskReply, val speech: String?) : AskState
    data class Failed(val question: String?, val reason: AskFailure, val message: String, val canAskLater: Boolean) : AskState
}

sealed interface AskEvent {
    data object StartListening : AskEvent
    data class Heard(val text: String, val requestId: String, val now: Long) : AskEvent
    data object VoiceCancelled : AskEvent
    /** The message reached a phone node (true) or no phone was reachable (false). */
    data class Sent(val requestId: String, val delivered: Boolean, val now: Long) : AskEvent
    data class Reply(val reply: AskReply, val now: Long) : AskEvent
    data class Tick(val now: Long) : AskEvent
    data object Reset : AskEvent
}

object AskMachine {
    /** No word from the phone for this long while waiting -> timeout. */
    const val SILENCE_TIMEOUT_MS: Long = 45_000
    /** Sending with no Sent event (Data Layer stuck) for this long -> phone error. */
    const val SEND_TIMEOUT_MS: Long = 15_000

    fun initial(mac: MacDto?, now: Long, fmt: WatchFormat = WatchFormat.IST): AskState.Idle =
        AskState.Idle(MacStatusModel.of(mac, now, fmt).label)

    fun reduce(state: AskState, event: AskEvent, fmt: WatchFormat = WatchFormat.IST): AskState = when (event) {
        AskEvent.StartListening -> when (state) {
            is AskState.Sending, is AskState.Waiting -> state // one question at a time
            else -> AskState.Listening
        }
        is AskEvent.Heard -> {
            val q = event.text.trim()
            if (q.isEmpty()) AskState.Idle("Didn't catch that") else AskState.Sending(event.requestId, q, event.now)
        }
        AskEvent.VoiceCancelled -> if (state is AskState.Listening) AskState.Idle(null) else state
        is AskEvent.Sent -> when {
            state !is AskState.Sending || state.requestId != event.requestId -> state
            event.delivered -> AskState.Waiting(state.requestId, state.question, "Thinking on your Mac", state.since, event.now)
            else -> AskState.Failed(state.question, AskFailure.PHONE_ERROR, "Phone not reachable", canAskLater = false)
        }
        is AskEvent.Reply -> onReply(state, event.reply, event.now, fmt)
        is AskEvent.Tick -> when (state) {
            is AskState.Sending -> if (event.now - state.since > SEND_TIMEOUT_MS)
                AskState.Failed(state.question, AskFailure.PHONE_ERROR, "Phone not reachable", false) else state
            is AskState.Waiting -> if (event.now - state.lastHeardAt > SILENCE_TIMEOUT_MS)
                AskState.Failed(state.question, AskFailure.TIMEOUT, "No answer yet. Try again in a bit", false) else state
            else -> state
        }
        AskEvent.Reset -> AskState.Idle(null)
    }

    private fun onReply(state: AskState, r: AskReply, now: Long, fmt: WatchFormat): AskState {
        val (id, question) = when (state) {
            is AskState.Sending -> state.requestId to state.question
            is AskState.Waiting -> state.requestId to state.question
            else -> return state // late reply for a question we gave up on
        }
        if (r.requestId != id) return state
        val since = (state as? AskState.Waiting)?.since ?: (state as AskState.Sending).since
        return when (r.status) {
            AskStatus.PROGRESS -> AskState.Waiting(id, question, stageLine(r.stage), since, now)
            AskStatus.QUEUED -> AskState.Waiting(id, question,
                r.position?.takeIf { it > 0 }?.let { "Answering $it ${if (it == 1) "question" else "questions"} first" } ?: "Waiting for your Mac", since, now)
            AskStatus.ANSWER -> AskState.Answered(id, question, r, r.speech?.takeIf { it.isNotBlank() } ?: r.title)
            AskStatus.FAILED -> failure(question, r.failure, r.until, r.queuedForLater, now, fmt)
            AskStatus.UNKNOWN -> if (state is AskState.Waiting) state.copy(lastHeardAt = now) else state
        }
    }

    fun stageLine(stage: String?): String = when (stage?.lowercase()) {
        "searching" -> "Checking prices"
        "checking plan" -> "Checking your plan"
        else -> "Thinking on your Mac"
    }

    fun failure(question: String?, f: AskFailure, until: Long?, queuedForLater: Boolean, now: Long, fmt: WatchFormat = WatchFormat.IST): AskState.Failed {
        val msg = when (f) {
            AskFailure.MAC_ASLEEP -> if (queuedForLater) "Mac asleep · I'll answer on your phone when it's back" else "Mac asleep · ask later?"
            AskFailure.AWAY -> if (queuedForLater) "At home only · queued for when you're back" else "At home only"
            AskFailure.BUSY -> "Your Mac is busy. Try again in a minute"
            AskFailure.USAGE_LIMITED -> until?.takeIf { it > now }?.let { "AI resting ${fmt.until(it, now)}" } ?: "AI resting for now"
            AskFailure.BUDGET_PAUSED -> "Daily AI limit reached"
            AskFailure.NOT_SET_UP -> "Connect your Mac in the phone app"
            AskFailure.OFF -> "Mac assistant is off"
            AskFailure.AUTH_NEEDED -> "Fix on Mac: it needs a Claude sign-in"
            AskFailure.VERSION_MISMATCH -> "Update needed on your Mac"
            AskFailure.AGENT_ERROR -> "Assistant stopped on your Mac"
            AskFailure.TIMEOUT -> "No answer yet. Try again in a bit"
            AskFailure.PHONE_ERROR -> "Phone couldn't send it"
            AskFailure.UNKNOWN -> "Couldn't get an answer"
        }
        val later = !queuedForLater && (f == AskFailure.MAC_ASLEEP || f == AskFailure.AWAY)
        return AskState.Failed(question, f, msg, canAskLater = later)
    }

    /** Pre-flight from the cached Mac state: states where sending is pointless fail fast, offline. */
    fun preflight(mac: MacDto?, now: Long, fmt: WatchFormat = WatchFormat.IST): AskState.Failed? = when (mac?.state) {
        HubState.NOT_SET_UP -> failure(null, AskFailure.NOT_SET_UP, null, false, now, fmt)
        HubState.OFF -> failure(null, AskFailure.OFF, null, false, now, fmt)
        HubState.AUTH_NEEDED -> failure(null, AskFailure.AUTH_NEEDED, null, false, now, fmt)
        HubState.VERSION_MISMATCH -> failure(null, AskFailure.VERSION_MISMATCH, null, false, now, fmt)
        HubState.USAGE_LIMITED -> if ((mac.until ?: Long.MAX_VALUE) > now) failure(null, AskFailure.USAGE_LIMITED, mac.until, false, now, fmt) else null
        HubState.BUDGET_PAUSED -> failure(null, AskFailure.BUDGET_PAUSED, mac.until, false, now, fmt)
        else -> null
    }
}

/** "Can I buy it?" request lifecycle (design.md §4.4). */
sealed interface AffordState {
    data object Idle : AffordState
    data class Asking(val requestId: String, val item: String, val price: Long, val since: Long) : AffordState
    data class Answer(val reply: app.ledgerline.sync.AffordReply) : AffordState
    data class Failed(val item: String, val message: String) : AffordState
}

object AffordMachine {
    const val TIMEOUT_MS: Long = 12_000

    fun ask(requestId: String, item: String, price: Long, now: Long): AffordState = AffordState.Asking(requestId, item, price, now)

    fun sent(state: AffordState, requestId: String, delivered: Boolean): AffordState =
        if (state is AffordState.Asking && state.requestId == requestId && !delivered) AffordState.Failed(state.item, "Phone not reachable") else state

    fun reply(state: AffordState, reply: app.ledgerline.sync.AffordReply): AffordState = when {
        state !is AffordState.Asking || state.requestId != reply.requestId -> state
        !reply.ok -> AffordState.Failed(state.item, reply.reason.ifBlank { "The phone couldn't check that" })
        else -> AffordState.Answer(reply)
    }

    fun tick(state: AffordState, now: Long): AffordState =
        if (state is AffordState.Asking && now - state.since > TIMEOUT_MS) AffordState.Failed(state.item, "No answer from your phone") else state
}
