package app.ledgerline.hub

import app.ledgerline.hub.protocol.ConnState
import app.ledgerline.hub.protocol.Credentials
import app.ledgerline.hub.protocol.FailReason
import app.ledgerline.hub.protocol.HostPolicy
import app.ledgerline.hub.protocol.HostPort
import app.ledgerline.hub.protocol.Inbound
import app.ledgerline.hub.protocol.NotConnectedException
import app.ledgerline.hub.protocol.Out
import app.ledgerline.hub.protocol.ProtocolException
import app.ledgerline.hub.protocol.QrPairing
import app.ledgerline.hub.protocol.Revoke
import app.ledgerline.hub.protocol.RevokeResult
import app.ledgerline.hub.protocol.Timings
import app.ledgerline.hub.protocol.WatchClient
import app.ledgerline.hub.replica.ReplicaSnapshot
import app.ledgerline.hub.replica.ReplicaStateStore
import app.ledgerline.hub.replica.ReplicaSyncEngine
import app.ledgerline.hub.replica.SyncOutcome
import app.ledgerline.hub.replica.SyncTransport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/** What an ask turns into, in order: Queued?, Progress*, then exactly one of Answered or Failed. */
sealed interface AskEvent {
    val id: String
    data class Queued(override val id: String, val position: Int, val etaMs: Long) : AskEvent
    data class Progress(override val id: String, val stage: String) : AskEvent
    data class Answered(override val id: String, val answer: Answer) : AskEvent
    /**
     * [code] is a worker code (off, usage_limited, auth_needed, budget_paused, agent_error, queue_full,
     * expired, cancelled, too_many_steps, timeout, no_answer, agent_restarting, policy_lan_only) or a
     * phone-side one: not_set_up, mac_unreachable, away_lan_only, disconnected.
     */
    data class Failed(override val id: String, val code: String, val until: Long? = null) : AskEvent
}

sealed interface PairResult {
    data class Paired(val macName: String) : PairResult
    data class Failed(val reason: String) : PairResult
}

/**
 * Ledgerline's connection to the Wristline hub on the owner's Mac.
 *
 * Transport: the vendored Wristline [WatchClient] (v1 handshake, AES-GCM frames, keepalive,
 * reconnect). LAN first: the paired Mac is looked up by mDNS (matched on its bridge id) and the
 * last address is the fallback; the relay is tried only when the owner allowed it ([HubSettings]).
 * After every authenticated connection the client negotiates the app with `hub.hello` (Ledgerline
 * protocol 1) before sending any `ledger.*` message.
 *
 * The phone does not keep a socket open all day (section 5): it connects for an ask (and lingers
 * [lingerMs] for follow-ups), for a sync, or while the app holds it open (foreground, or on home
 * Wi-Fi while charging) via [hold].
 */
class LedgerlineHubClient(
    private val scope: CoroutineScope,
    private val credentials: HubCredentialStore,
    private val replicaState: ReplicaStateStore,
    private val settings: () -> HubSettings,
    private val discovery: HubDiscovery = HubDiscovery.NONE,
    private val whatIf: WhatIfResponder = WhatIfResponder { _, _ -> null },
    private val deviceName: String = "Ledgerline phone",
    private val clientVersion: String = "0.1.0",
    httpClientFor: suspend (HostPort) -> OkHttpClient = { WatchClient.defaultHttpClient() },
    hostCheck: (HostPort) -> String? = { HostPolicy.check(it.host) },
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    timings: Timings = Timings(),
    private val untilLabel: (Long) -> String? = { null },
    private val lingerMs: Long = 120_000,
    private val connectTimeoutMs: Long = 12_000,
    /** Must equal the watch contract's WatchPaths.ASK_PHONE_DEADLINE_MS (the app passes it; a test checks the default). */
    private val askTimeoutMs: Long = DEFAULT_ASK_TIMEOUT_MS,
    private val syncReplyTimeoutMs: Long = 20_000,
    private val discoveryTimeoutMs: Long = 2_500,
    private val revokeSender: suspend (app.ledgerline.hub.protocol.PendingRevoke) -> RevokeResult = { Revoke.send(it) },
    /** Where a pairing link may point ([PairingGate.addressProblem]); tests on loopback pass their own. */
    private val pairAddressCheck: (HostPort, relayAllowed: Boolean) -> String? = PairingGate::addressProblem,
) {
    private val client = WatchClient(
        scope = scope, httpClientFor = httpClientFor, deviceName = deviceName, hostCheck = hostCheck,
        random = SecureRandom(), now = now, log = log, timings = timings, relayAllowed = { settings().relayAllowed },
    )
    private val syncEngine = ReplicaSyncEngine(replicaState, now)

    // ---- observable state ------------------------------------------------------------------------

    private data class Live(
        val welcomed: Boolean = false,
        val agent: AgentState? = null,
        val hubError: String? = null,
        val hubErrorSince: Long = 0,
        val revoked: Boolean = false,
        val versionMismatch: Boolean = false,
    )

    private val live = MutableStateFlow(Live())
    private val _status = MutableStateFlow(HubStatus.of(if (credentials.load() == null) HubUiState.NOT_SET_UP else HubUiState.CONNECTING, now()))
    /** The section 10 state to show (phone) and send to the watch. */
    val status: StateFlow<HubStatus> = _status.asStateFlow()

    private val _insights = MutableStateFlow<List<InsightCard>>(emptyList())
    /** Latest AI insight cards from the Mac, newest first, de-duplicated by id. */
    val insights: StateFlow<List<InsightCard>> = _insights.asStateFlow()

    private val _events = MutableSharedFlow<LedgerIn>(extraBufferCapacity = 128)
    /** Every Ledgerline message from the worker (for tests and diagnostics). */
    val events: SharedFlow<LedgerIn> = _events.asSharedFlow()

    val connection: StateFlow<ConnState> get() = client.state
    val isPaired: Boolean get() = credentials.load() != null

    /** The paired Mac's name as the hub announced it at pairing (null when not paired). */
    val pairedMacName: String? get() = credentials.load()?.bridgeName?.takeIf { it.isNotBlank() }

    /** The paired Mac's name and id, for the "Replace <Mac>?" confirmation (no secret). */
    val pairedMac: PairedMac? get() = credentials.load()?.let { PairedMac(it.bridgeName.ifBlank { "your Mac" }, it.bridgeId) }

    private val _forgetPending = MutableStateFlow(credentials.pendingForget() != null)
    /** True while "Turn off Mac AI" waits to reach the Mac to delete its copy (review finding 6). */
    val forgetPending: StateFlow<Boolean> = _forgetPending.asStateFlow()

    private fun setPendingForget(bridgeId: String?) {
        credentials.savePendingForget(bridgeId)
        _forgetPending.value = bridgeId != null
    }

    // ---- internals ---------------------------------------------------------------------------------

    private val asks = ConcurrentHashMap<String, Channel<AskEvent>>()
    private val syncReplies = Channel<LedgerIn.SyncState>(Channel.UNLIMITED)
    @Volatile private var syncActive = false
    private val syncMutex = Mutex()
    private val pending = ConcurrentHashMap<String, CompletableDeferred<LedgerIn>>()
    private val holds = ConcurrentHashMap.newKeySet<String>()
    private val voiceIn = ConcurrentHashMap<String, Channel<Heard>>()
    private val voiceOut = ConcurrentHashMap<String, Channel<SpokenAudio>>()
    @Volatile private var lingerUntil = 0L
    @Volatile private var welcomeJob: Job? = null
    @Volatile private var lastConnected: ConnState.Connected? = null

    init {
        scope.launch { client.incoming.collect { onInbound(it) } }
        scope.launch {
            client.state.collect { st ->
                if (st is ConnState.Connected) {
                    if (st != lastConnected) {
                        lastConnected = st
                        live.value = live.value.copy(welcomed = false, agent = null, hubError = null)
                        welcomeJob?.cancel()
                        welcomeJob = scope.launch { negotiate() }
                    }
                } else {
                    if (lastConnected != null) onDisconnected()
                    lastConnected = null
                    if (st is ConnState.Failed && (st.reason == FailReason.BAD_DEVICE || st.reason == FailReason.WRONG_MAC)) onForgottenByMac()
                }
                recompute()
            }
        }
        scope.launch { live.collect { recompute() } }
        scope.launch {
            while (isActive) {
                delay(5_000)
                janitor()
            }
        }
    }

    // ---- pairing -----------------------------------------------------------------------------------

    /**
     * Pairs from the text of the Mac's QR code (`wristline pair --app ledgerline`). Only works on the
     * LAN (the hub refuses pairing over a relay). Waits until the hub has welcomed this phone as a
     * Ledgerline device, or fails.
     */
    suspend fun pairWithQr(qrText: String, timeoutMs: Long = 60_000): PairResult {
        val qr = try { QrPairing.parse(qrText) } catch (e: ProtocolException) { return PairResult.Failed(e.message ?: "not a pairing code") }
        if (qr.expiresAtMs in 1 until now()) return PairResult.Failed(PairingGate.EXPIRED)
        // The app asks the owner first (PairingGate.review); the address rule holds here too.
        pairAddressCheck(qr.addrs.first(), settings().relayAllowed)?.let { return PairResult.Failed(it) }
        val previous = credentials.load()
        live.value = Live()
        syncEngine.reset()
        val stored = CompletableDeferred<Credentials>()
        client.pair(qr) { creds ->
            credentials.save(creds)
            // The Mac this pairing replaces keeps a working credential for this phone until it is revoked (D5).
            if (previous != null && (previous.bridgeId != creds.bridgeId || previous.deviceId != creds.deviceId)) {
                addRevoke(Revoke.pendingFor(previous))
                // A forget still owed to a replaced Mac can't be sent any more (its credential is gone); the revoke removes this phone there.
                if (credentials.pendingForget() != null && credentials.pendingForget() != creds.bridgeId) setPendingForget(null)
            }
            stored.complete(creds)
        }
        return try {
            withTimeout(timeoutMs) {
                val result = client.state.first { it is ConnState.Failed || (it is ConnState.Connected && stored.isCompleted) }
                if (result is ConnState.Failed) return@withTimeout PairResult.Failed(result.message)
                val outcome = live.first { it.welcomed || it.versionMismatch || it.revoked }
                when {
                    outcome.welcomed -> {
                        lingerUntil = now() + lingerMs
                        if (credentials.pendingRevokes().isNotEmpty()) scope.launch { retryPendingRevoke() }
                        PairResult.Paired((result as ConnState.Connected).bridgeName)
                    }
                    outcome.versionMismatch -> PairResult.Failed(HubUiState.VERSION_MISMATCH.phone)
                    else -> PairResult.Failed("The Mac paired this phone for another app. Run `wristline pair --app ledgerline`.")
                }
            }
        } catch (e: CancellationException) {
            if (e is kotlinx.coroutines.TimeoutCancellationException) {
                client.disconnect()
                PairResult.Failed("No answer from the Mac. Is the pairing window still open?")
            } else throw e
        }
    }

    /** Agrees on Ledgerline protocol 1 inside the encrypted channel (PROTOCOL.md 4c). */
    private suspend fun negotiate() {
        val reply = try {
            client.request { Out.hubHello(it, mapOf(Ledgerline.APP_ID to Ledgerline.PROTO_MIN..Ledgerline.PROTO_MAX), clientName = "ledgerline-android", clientVersion = clientVersion) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("hub.hello failed: ${e.message}")
            return
        }
        when (reply) {
            is Inbound.HubWelcome -> {
                if (reply.app != Ledgerline.APP_ID || reply.proto !in Ledgerline.PROTO_MIN..Ledgerline.PROTO_MAX) {
                    live.update { it.copy(versionMismatch = true) }
                    client.disconnect()
                } else {
                    // A forget still owed to this Mac goes before anything else on the connection (review finding 6).
                    if (credentials.pendingForget() != null && credentials.pendingForget() == credentials.load()?.bridgeId) sendForget()
                    live.update { it.copy(welcomed = true, versionMismatch = false) }
                    log("welcomed: proto ${reply.proto}, scopes ${reply.scopes}, routes ${reply.routes}")
                }
            }
            is Inbound.Error -> when (reply.code) {
                // An older hub without app negotiation answers unknown_type: it can't host Ledgerline.
                "version_mismatch", "unknown_type" -> { live.update { it.copy(versionMismatch = true) }; client.disconnect() }
                "wrong_app" -> onForgottenByMac()
                else -> live.update { it.copy(hubError = reply.code, hubErrorSince = now()) }
            }
            else -> log("unexpected answer to hub.hello: $reply")
        }
    }

    // ---- connection management -------------------------------------------------------------------

    /** Keeps the socket open while [reason] is held (e.g. "foreground", "charging-at-home"). */
    fun hold(reason: String, on: Boolean) {
        if (on) { holds += reason; scope.launch { flushPendingForget(); ensureConnected() } } else holds -= reason
    }

    /**
     * Connects if paired and allowed, and waits until the Mac has welcomed this phone. With Mac AI
     * off it connects only [forForget], to send a forget that is still owed.
     */
    suspend fun ensureConnected(timeoutMs: Long = connectTimeoutMs, forForget: Boolean = false): Boolean {
        val creds = credentials.load() ?: return false
        val owed = forForget && credentials.pendingForget() == creds.bridgeId
        if ((settings().aiOff && !owed) || live.value.revoked || live.value.versionMismatch) return false
        if (client.isConnected && live.value.welcomed) return true
        val st = client.state.value
        if (st !is ConnState.Connected && st !is ConnState.Connecting && st !is ConnState.Retrying) {
            val target = withTimeoutOrNull(discoveryTimeoutMs + 500) { discovery.resolve(creds.bridgeId, discoveryTimeoutMs) }
            val use = if (target != null && target != creds.target) creds.copy(host = target.host, port = target.port).also { credentials.save(it) } else creds
            client.connect(use)
        } else client.nudge()
        // Poll rather than combine flows: stop on welcome, on a verdict, or when an attempt has failed.
        val started = now()
        while (now() - started < timeoutMs) {
            val l = live.value
            if (l.welcomed && client.isConnected) return true
            if (l.revoked || l.versionMismatch || l.hubError == "policy_lan_only") return false
            val c = client.state.value
            if (c is ConnState.Failed) return false
            if (c is ConnState.Retrying && now() - started > 300) return false
            delay(25)
        }
        return false
    }

    /** Drops the socket now (the app went to the background and nothing holds it). */
    fun disconnect() {
        client.disconnect()
        recompute()
    }

    private fun janitor() {
        if (client.isConnected && holds.isEmpty() && asks.isEmpty() && pending.isEmpty() && !syncActive && now() > lingerUntil) {
            log("idle: closing the hub connection")
            client.disconnect()
        }
        // A persisting app_unavailable turns into agent_error after the grace period.
        if (live.value.hubError == "app_unavailable") recompute()
    }

    private fun onDisconnected() {
        live.update { it.copy(welcomed = false) }
        // The worker cancels a device's asks when its last connection goes (worker-api.md); say so.
        for ((id, ch) in asks) ch.trySend(AskEvent.Failed(id, "disconnected"))
        voiceIn.keys.toList().forEach { voiceIn.remove(it)?.close() }
        voiceOut.keys.toList().forEach { voiceOut.remove(it)?.close(SpeechUnavailable("disconnected")) }
        if (syncActive) syncReplies.trySend(LedgerIn.SyncState(null, ok = false, haveSeq = -1, error = "disconnected"))
        pending.values.forEach { it.completeExceptionally(IllegalStateException("disconnected")) }
        pending.clear()
    }

    private fun onForgottenByMac() {
        credentials.clear()
        syncEngine.reset()
        live.update { it.copy(revoked = true, welcomed = false) }
        client.disconnect()
    }

    private fun recompute() {
        val l = live.value
        val s = settings()
        val st = HubStateMachine.derive(
            HubFacts(
                paired = credentials.load() != null || l.revoked,
                aiOff = s.aiOff,
                relayAllowed = s.relayAllowed,
                conn = client.state.value,
                welcomed = l.welcomed,
                agent = l.agent,
                hubError = l.hubError,
                hubErrorForMs = if (l.hubError != null) now() - l.hubErrorSince else 0,
                revoked = l.revoked,
                versionMismatch = l.versionMismatch,
                onHomeNetwork = s.onHomeNetwork,
                lastKnown = _status.value.takeIf { it.live || client.state.value is ConnState.Idle },
                now = now(),
                untilLabel = untilLabel,
            ),
        )
        _status.value = st
    }

    // ---- inbound -----------------------------------------------------------------------------------

    private suspend fun onInbound(msg: Inbound) {
        if (msg is Inbound.RelayInfo) {
            credentials.load()?.let { c -> if (c.relayUrl != msg.url) credentials.save(c.copy(relayUrl = msg.url)) }
            return
        }
        when (msg) {
            is Inbound.SttResult -> { voiceIn[msg.streamId]?.trySend(Heard(msg.text, msg.isFinal)); return }
            is Inbound.SttEnd -> { voiceIn.remove(msg.streamId)?.close(); return }
            is Inbound.TtsAudio -> { voiceOut[msg.streamId]?.trySend(SpokenAudio(msg.sampleRate, msg.pcm16le)); return }
            is Inbound.TtsEnd -> { voiceOut.remove(msg.streamId)?.close(msg.error?.let(::SpeechUnavailable)); return }
            else -> Unit
        }
        val ev = LedgerIn.from(msg) ?: return
        _events.tryEmit(ev)
        when (ev) {
            is LedgerIn.State -> live.update { it.copy(agent = ev.state, hubError = if (it.hubError == "app_unavailable") null else it.hubError) }
            is LedgerIn.SyncState -> if (!ev.announce && syncActive) syncReplies.trySend(ev)
            is LedgerIn.AskQueued -> asks[ev.id]?.trySend(AskEvent.Queued(ev.id, ev.position, ev.etaMs))
            is LedgerIn.AnswerProgress -> asks[ev.id]?.trySend(AskEvent.Progress(ev.id, ev.stage))
            is LedgerIn.Answered -> asks[ev.answer.id]?.trySend(AskEvent.Answered(ev.answer.id, ev.answer))
            is LedgerIn.AskFailed -> ev.id?.let { id -> asks[id]?.trySend(AskEvent.Failed(id, ev.code, ev.until)) }
            is LedgerIn.InsightsPush -> mergeInsights(ev.cards)
            is LedgerIn.InsightsList -> { mergeInsights(ev.cards); complete(ev.id, ev) }
            is LedgerIn.Log -> complete(ev.id, ev)
            is LedgerIn.Notes -> complete(ev.id, ev)
            is LedgerIn.Forgotten -> complete(ev.id, ev)
            is LedgerIn.CaptureRead -> complete(ev.id, ev)
            is LedgerIn.CaptureReadFailed -> complete(ev.id, ev)
            is LedgerIn.WhatIfRequest -> scope.launch { answerWhatIf(ev) }
            is LedgerIn.HubError -> onHubError(ev)
            is LedgerIn.Categories, is LedgerIn.Other -> Unit
        }
    }

    private fun onHubError(e: LedgerIn.HubError) {
        if (e.id != null && pending[e.id] != null) { complete(e.id, e); return }
        if (e.id != null && asks[e.id] != null) { asks[e.id]?.trySend(AskEvent.Failed(e.id, e.code)); return }
        if (syncActive) syncReplies.trySend(LedgerIn.SyncState(e.id, ok = false, haveSeq = -1, error = e.code))
        when (e.code) {
            "policy_lan_only" -> {
                // The hub closes a relayed connection of a LAN-only app; don't keep redialling it.
                live.update { it.copy(hubError = e.code, hubErrorSince = now()) }
                client.disconnect()
            }
            "app_unavailable", "unknown_app" -> live.update { it.copy(hubError = e.code, hubErrorSince = if (it.hubError == e.code) it.hubErrorSince else now()) }
            "version_mismatch" -> live.update { it.copy(versionMismatch = true) }
            "wrong_app" -> onForgottenByMac()
            else -> log("hub error ${e.code}: ${e.message}")
        }
    }

    private fun complete(id: String?, ev: LedgerIn) {
        if (id != null) pending.remove(id)?.complete(ev)
    }

    private fun mergeInsights(cards: List<InsightCard>) {
        if (cards.isEmpty()) return
        _insights.update { old ->
            val byId = LinkedHashMap<String, InsightCard>()
            (cards + old).forEach { byId.putIfAbsent(it.id, it) }
            byId.values.sortedByDescending { it.createdAt }.take(MAX_INSIGHTS)
        }
    }

    private suspend fun answerWhatIf(r: LedgerIn.WhatIfRequest) {
        val result = try { whatIf.whatIf(r.amountPaise, r.byDate) } catch (e: CancellationException) { throw e } catch (e: Exception) { null }
        client.send(if (result != null) LedgerOut.whatIfResult(r.id, result) else LedgerOut.whatIfResult(r.id, null, "unavailable"))
    }

    // ---- voice (the hub's Deepgram services; the key stays on the Mac) -------------------------------

    /**
     * Opens speech to text on the Mac. It runs until [SpeechInput.finish]: a pause never ends it.
     * Null when the Mac can't be reached or refuses (no Deepgram key), so the caller can listen on the phone.
     */
    suspend fun openSpeech(language: String): SpeechInput? {
        if (!ensureConnected()) return null
        val streamId = newId("v")
        val heard = Channel<Heard>(Channel.UNLIMITED)
        voiceIn[streamId] = heard
        val ok = try { (client.request { Out.sttStart(it, streamId, language) } as? Inbound.Ack)?.ok == true } catch (e: Exception) {
            if (e is CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) { voiceIn.remove(streamId); throw e }
            false
        }
        if (!ok) { voiceIn.remove(streamId); return null }
        return SpeechInput(heard, sendAudio = { client.send(Out.sttAudio(streamId, it)) }, stop = { client.send(Out.sttStop(streamId)) }, drop = {
            voiceIn.remove(streamId)?.close(); client.send(Out.sttStop(streamId))
        })
    }

    /** Has the Mac speak [text]; emits the sound as it is made. Throws [SpeechUnavailable] when it can't. */
    fun speak(text: String): Flow<SpokenAudio> = flow {
        if (!ensureConnected()) throw SpeechUnavailable("offline")
        val streamId = newId("s")
        val audio = Channel<SpokenAudio>(Channel.UNLIMITED)
        voiceOut[streamId] = audio
        try {
            val r = try { client.request { Out.ttsStart(it, streamId, text.take(MAX_SPOKEN_CHARS)) } } catch (e: kotlinx.coroutines.TimeoutCancellationException) { null } catch (e: NotConnectedException) { null }
            // An older hub has no such service and answers with an error.
            if ((r as? Inbound.Ack)?.ok != true) throw SpeechUnavailable((r as? Inbound.Ack)?.error ?: "no speech service")
            for (a in audio) emit(a)
        } finally {
            if (voiceOut.remove(streamId) != null) client.send(Out.ttsStop(streamId))
        }
    }

    // ---- asks --------------------------------------------------------------------------------------

    /**
     * Asks the Mac assistant. Emits Queued/Progress events and ends with Answered or Failed. A voice
     * ask carries the final transcript (speech-to-text runs through the hub's `stt.*` service or on
     * device; the worker never sees audio).
     */
    fun ask(text: String, mode: AskMode = AskMode.TEXT, from: AskFrom = AskFrom.PHONE, lang: String? = null, kind: AskKind = AskKind.ASK, id: String = newId("a")): Flow<AskEvent> = channelFlow {
        val q = text.trim()
        if (q.isEmpty()) { send(AskEvent.Failed(id, "empty")); return@channelFlow }
        if (!ensureConnected()) { send(AskEvent.Failed(id, offlineCode())); return@channelFlow }
        val ch = Channel<AskEvent>(Channel.UNLIMITED)
        asks[id] = ch
        try {
            if (!client.send(LedgerOut.ask(id, q, mode, from, now(), lang, kind))) { send(AskEvent.Failed(id, "disconnected")); return@channelFlow }
            val done = withTimeoutOrNull(askTimeoutMs) {
                for (ev in ch) {
                    send(ev)
                    if (ev is AskEvent.Answered || ev is AskEvent.Failed) return@withTimeoutOrNull true
                }
                false
            }
            if (done != true) {
                client.send(LedgerOut.askCancel(id))
                send(AskEvent.Failed(id, "timeout"))
            }
        } finally {
            asks.remove(id)
            lingerUntil = now() + lingerMs
        }
    }

    fun cancelAsk(id: String): Boolean = client.send(LedgerOut.askCancel(id))

    private fun offlineCode(): String {
        val s = status.value.state
        return when {
            credentials.load() == null -> "not_set_up"
            s == HubUiState.OFF -> "off"
            s == HubUiState.AWAY_LAN_ONLY || live.value.hubError == "policy_lan_only" -> "away_lan_only"
            s == HubUiState.VERSION_MISMATCH -> "version_mismatch"
            s == HubUiState.REVOKED -> "revoked"
            settings().onHomeNetwork == false && !settings().relayAllowed -> "away_lan_only"
            else -> "mac_unreachable"
        }
    }

    // ---- replica sync ------------------------------------------------------------------------------

    /** Sends what changed in the minimised replica since the last acknowledged sync (or a snapshot when needed). */
    suspend fun sync(snapshot: ReplicaSnapshot, forceSnapshot: Boolean = false, anomalies: List<Anomaly> = emptyList()): SyncOutcome = syncMutex.withLock {
        if (!ensureConnected()) return SyncOutcome.Failed(offlineCode())
        while (syncReplies.tryReceive().isSuccess) Unit
        syncActive = true
        var sent = false
        try {
            syncEngine.sync(snapshot, object : SyncTransport {
                override suspend fun exchange(message: JsonObject): LedgerIn.SyncState {
                    if (!client.send(message)) throw IllegalStateException("disconnected")
                    return withTimeoutOrNull(syncReplyTimeoutMs) { syncReplies.receive() }
                        ?: LedgerIn.SyncState(null, ok = false, haveSeq = -1, error = "timeout")
                }
            }, forceSnapshot, anomalies).also { sent = it is SyncOutcome.Done && it.opsSent > 0 }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncOutcome.Failed(e.message ?: "sync failed")
        } finally {
            syncActive = false
            // The worker goes through new payments right after a sync; stay for what it finds.
            lingerUntil = maxOf(lingerUntil, now() + if (sent) lingerMs else 10_000)
        }
    }

    // ---- requests ----------------------------------------------------------------------------------

    private suspend fun request(build: (String) -> JsonObject): LedgerIn? {
        if (!ensureConnected()) return null
        return exchange(build = build)
    }

    /** Sends one request on the open connection and waits for its answer (no connect, no welcome check). */
    private suspend fun exchange(id: String = newId("r"), timeoutMs: Long = 15_000, build: (String) -> JsonObject): LedgerIn? {
        val d = CompletableDeferred<LedgerIn>()
        pending[id] = d
        return try {
            if (!client.send(build(id))) null else withTimeoutOrNull(timeoutMs) { runCatching { d.await() }.getOrNull() }
        } finally {
            pending.remove(id)
            lingerUntil = maxOf(lingerUntil, now() + 10_000)
        }
    }

    /**
     * Asks the Mac's payment reader about one redacted text. Always answers: with the items, or with
     * a code (the worker's, the hub's, or why the Mac couldn't be reached). [id] stays the same on a retry.
     */
    suspend fun readCapture(id: String, kind: String, app: String, text: String, seenAt: Long, timeoutMs: Long = READ_TIMEOUT_MS): LedgerIn {
        if (!ensureConnected()) return LedgerIn.CaptureReadFailed(id, offlineCode(), null)
        return when (val r = exchange(id, timeoutMs) { LedgerOut.captureRead(it, kind, app, text, seenAt) }) {
            is LedgerIn.CaptureRead, is LedgerIn.CaptureReadFailed -> r
            is LedgerIn.HubError -> LedgerIn.CaptureReadFailed(id, r.code, null)
            else -> LedgerIn.CaptureReadFailed(id, if (client.isConnected) "timeout" else "disconnected", null)
        }
    }

    suspend fun refreshInsights(limit: Int = 20): List<InsightCard>? =
        (request { LedgerOut.insightsList(it, limit) } as? LedgerIn.InsightsList)?.cards

    /** Seen/dismiss/accept are idempotent on the Mac; accept and dismiss are final there. */
    fun ackInsights(ids: List<String>, action: InsightAction): Boolean {
        if (action != InsightAction.SEEN) _insights.update { list -> list.filterNot { it.id in ids } }
        return client.send(LedgerOut.insightsAck(ids, action))
    }

    suspend fun agentLog(before: Long? = null, limit: Int = 30): LedgerIn.Log? = request { LedgerOut.agentLogPage(it, before, limit) } as? LedgerIn.Log

    suspend fun notes(): LedgerIn.Notes? = request { LedgerOut.notesGet(it) } as? LedgerIn.Notes

    suspend fun clearNotes(): LedgerIn.Notes? = request { LedgerOut.notesClear(it) } as? LedgerIn.Notes

    /**
     * The off switch (section 9): the Mac stops the agent and deletes its copy, and answers with a
     * receipt. The caller then persists aiOff = true; turning it back on resyncs from a full snapshot.
     */
    suspend fun turnOffMacAi(): ForgetReceipt? {
        // Persisted before anything is sent: if the Mac can't be reached now (away from home, asleep,
        // relay down), the forget is sent first on the next connection (review finding 6).
        val bridge = credentials.load()?.bridgeId ?: return null
        setPendingForget(bridge)
        _insights.value = emptyList()
        return flushPendingForget()
    }

    /**
     * Sends a forget that is still owed, connecting just for it when Mac AI is off; returns the
     * Mac's receipt, or null when there was nothing owed or the Mac couldn't be reached.
     */
    suspend fun flushPendingForget(): ForgetReceipt? {
        val owed = credentials.pendingForget() ?: return null
        if (credentials.load()?.bridgeId != owed) return null
        if (!client.isConnected || !live.value.welcomed) {
            // negotiate() sends it as soon as the Mac welcomes this phone.
            // Unreachable: stop redialling with Mac AI off; the next trigger (app open, network change,
            // the 2-hourly worker) tries again from a fresh connection.
            if (!ensureConnected(forForget = true)) return null.also { disconnectIfOff() }
            if (credentials.pendingForget() == null) return lastForget.also { disconnectIfOff() }
        }
        return sendForget().also { disconnectIfOff() }
    }

    @Volatile private var lastForget: ForgetReceipt? = null

    private suspend fun sendForget(): ForgetReceipt? {
        val r = exchange { LedgerOut.forget(it) } as? LedgerIn.Forgotten ?: return null
        setPendingForget(null)
        syncEngine.markForgotten()
        _insights.value = emptyList()
        lastForget = r.receipt
        return r.receipt
    }

    private fun disconnectIfOff() { if (settings().aiOff) client.disconnect() }

    // ---- unpair ------------------------------------------------------------------------------------

    /**
     * Forgets the Mac. Connected: `device.unpair`, the Mac confirms, done. Otherwise the secret is
     * deleted now and a one-way revoke token is kept and sent on the next contact ([retryPendingRevoke]).
     */
    suspend fun unpair(): Boolean {
        val creds = credentials.load() ?: return true
        val confirmed = client.isConnected && client.unpairOnMac()
        if (!confirmed) addRevoke(Revoke.pendingFor(creds))
        credentials.clear()
        syncEngine.reset()
        client.disconnect()
        live.value = Live()
        _insights.value = emptyList()
        recompute()
        return confirmed
    }

    /** Sends every pending revoke, each on its own. True when nothing is left pending. */
    suspend fun retryPendingRevoke(): Boolean = revokeMutex.withLock {
        for (p in credentials.pendingRevokes()) {
            when (revokeSender(p)) {
                RevokeResult.REVOKED, RevokeResult.BAD_TOKEN -> credentials.savePendingRevokes(credentials.pendingRevokes().filterNot { it.sameDevice(p) })
                RevokeResult.UNREACHABLE -> Unit
            }
        }
        credentials.pendingRevokes().isEmpty()
    }

    private val revokeMutex = Mutex()

    private fun addRevoke(p: app.ledgerline.hub.protocol.PendingRevoke) {
        credentials.savePendingRevokes(credentials.pendingRevokes().filterNot { it.sameDevice(p) } + p)
    }

    private fun app.ledgerline.hub.protocol.PendingRevoke.sameDevice(o: app.ledgerline.hub.protocol.PendingRevoke) = bridgeId == o.bridgeId && deviceId == o.deviceId

    private fun newId(prefix: String) = prefix + UUID.randomUUID().toString().replace("-", "").take(12)

    companion object {
        const val MAX_SPOKEN_CHARS = 2_000
        /** How long the phone waits for an answer before failed + timeout and a cancel on the Mac. */
        const val DEFAULT_ASK_TIMEOUT_MS: Long = 180_000
        const val MAX_INSIGHTS = 50
        /** The worker gives one text 60 s; texts wait in its queue one at a time and the phone sends one at a time. */
        const val READ_TIMEOUT_MS: Long = 90_000
    }
}
