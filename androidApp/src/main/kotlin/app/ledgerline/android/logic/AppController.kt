package app.ledgerline.android.logic

import app.ledgerline.android.watch.WatchActions
import app.ledgerline.android.watch.WatchPayloads
import app.ledgerline.core.CaptureState
import app.ledgerline.core.Transaction
import app.ledgerline.core.goals.AffordAnswer
import app.ledgerline.core.goals.Goal
import app.ledgerline.core.goals.WishPlan
import app.ledgerline.core.money.TodayView
import app.ledgerline.hub.AskEvent
import app.ledgerline.hub.AskFrom
import app.ledgerline.hub.AskMode
import app.ledgerline.hub.HubStatus
import app.ledgerline.hub.HubUiState
import app.ledgerline.hub.InsightCard
import app.ledgerline.hub.LedgerIn
import app.ledgerline.hub.LedgerlineHubClient
import app.ledgerline.hub.WhatIfResult
import app.ledgerline.hub.replica.SyncOutcome
import app.ledgerline.parse.health.HealthState
import app.ledgerline.sync.WatchPaths
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/** Sends a Data Layer item to the watch. Android: DataClient.putDataItem (urgent). */
fun interface WatchSender {
    suspend fun put(path: String, bytes: ByteArray)
}

/**
 * The capture switch, owned by the capture module (tile, watch and app all go through it). The
 * Android side ([app.ledgerline.android.system.CaptureBridge]) maps the capture module's own state
 * to the core [CaptureState] the watch contract and the UI use.
 */
interface CaptureControl {
    fun state(now: Long): CaptureState
    fun health(): HealthState = HealthState()
    fun pause(minutes: Int)
    fun resume()
    fun setQuiet(app: String, quiet: Boolean) {}
    fun onChange(listener: () -> Unit)
    /** Asks the Quick Settings tile to redraw (a pause ran out with nobody touching the switch). */
    fun refreshTile() {}
    /** The owner turned screen reading off for a bank app. */
    fun bankMode(): Boolean = false
}

/** Everything the phone's state-holders read from the controller, in one immutable value. */
data class AppSnapshot(
    val today: TodayView? = null,
    val recent: List<Transaction> = emptyList(),
    val needsReview: Int = 0,
    val goals: List<Goal> = emptyList(),
    val wishPlans: List<WishPlan> = emptyList(),
    val hub: HubStatus = HubStatus.of(HubUiState.NOT_SET_UP, 0),
    val insights: List<InsightCard> = emptyList(),
    val capture: CaptureState = CaptureState(),
    val lastSync: SyncOutcome? = null,
)

interface AppModel {
    val snapshot: StateFlow<AppSnapshot>
    fun ask(text: String, mode: AskMode = AskMode.TEXT): Flow<AskEvent>
    suspend fun canIAfford(itemName: String, pricePaise: Long): AffordAnswer
    fun pauseCapture(minutes: Int = 30)
    fun resumeCapture()
    suspend fun syncNow(force: Boolean = false): SyncOutcome
}

/**
 * Glue between the ledger writer, the hub client and the watch: after each burst of writes it
 * refreshes the UI snapshot, pushes changed payloads to the watch, and syncs what changed to the Mac,
 * so the assistant hears of a payment within seconds (WorkManager covers a Mac that was away).
 * Categories the assistant chose come back the same way and fill the blanks here.
 */
@OptIn(FlowPreview::class)
class AppController(
    private val scope: CoroutineScope,
    private val writer: LedgerWriter,
    private val hub: LedgerlineHubClient,
    private val mapper: ReplicaMapper,
    private val watch: WatchSender,
    private val capture: CaptureControl,
    private val now: () -> Long = System::currentTimeMillis,
    private val log: (String) -> Unit = {},
    private val debounceMs: Long = 1_200,
    /** Where answers to held asks go once the Mac is back (a phone notification). */
    private val onHeldAnswer: (HeldAsks.Held, AskEvent) -> Unit = { _, _ -> },
    /** New captured payments for the phone notification that bridges to the watch. */
    private val onPayments: (PaymentAlerts.Batch) -> Unit = {},
    /** Something the assistant wants the owner to know (a phone notification). */
    private val onInsights: (List<InsightCard>) -> Unit = {},
    /** Wait this long past a pause's end before republishing (clock skew between timers). */
    private val pauseSlackMs: Long = 1_000,
    private val days: app.ledgerline.core.time.Days = app.ledgerline.core.time.Days(),
) : AppModel, WatchActions {
    private val alerts = PaymentAlerts()
    /** Questions kept while the Mac is away (hub-architecture.md section 10, "Ask when my Mac is back"). */
    val held = HeldAsks(now)
    private val _snapshot = MutableStateFlow(AppSnapshot())
    override val snapshot: StateFlow<AppSnapshot> = _snapshot.asStateFlow()

    private val sent = HashMap<String, String>() // watch path -> hash of last payload
    private val publishLock = Mutex()
    @Volatile private var syncedVersion = -1L

    fun start() {
        scope.launch { writer.version.debounce(debounceMs).collect { refresh() } }
        scope.launch {
            combine(hub.status, hub.insights) { s, i -> s to i }.distinctUntilChanged().collect { (s, i) ->
                _snapshot.value = _snapshot.value.copy(hub = s, insights = i)
                publishWatch(only = setOf(WatchPaths.TODAY, WatchPaths.INSIGHTS))
                if (s.state.canAsk && s.live) {
                    drainHeld()
                    maybeSync() // a change that came while the Mac wasn't ready yet
                }
            }
        }
        scope.launch {
            hub.events.collect { ev ->
                when (ev) {
                    is LedgerIn.Categories -> takeCategories(ev.items)
                    is LedgerIn.InsightsPush -> if (ev.cards.isNotEmpty()) onInsights(ev.cards)
                    else -> Unit
                }
            }
        }
        capture.onChange { scope.launch { onCaptureChanged() } }
        scope.launch { refresh() }
        armPauseEnd()
        // A new day: yesterday's numbers on the tile and complication until something changed (review item 22).
        scope.launch {
            while (isActive) {
                delay(msUntilNextDay(now()))
                refresh()
            }
        }
    }

    private suspend fun onCaptureChanged() {
        _snapshot.value = _snapshot.value.copy(capture = capture.state(now()))
        publishWatch(only = setOf(WatchPaths.TODAY))
        armPauseEnd()
    }

    @Volatile private var pauseEndJob: Job? = null

    /**
     * When a pause runs out nothing changes in the store, so nothing told the tile or the watch:
     * both kept showing "Paused until ..." (review item 22). Re-arms on every switch change.
     */
    private fun armPauseEnd() {
        pauseEndJob?.cancel()
        val t = now()
        val end = CaptureMapping.pauseEndsAt(capture.state(t), t) ?: return
        pauseEndJob = scope.launch {
            delay(end - t + pauseSlackMs)
            capture.refreshTile()
            onCaptureChanged()
        }
    }

    /** Milliseconds until the next day starts in the ledger's zone, plus a few seconds. */
    fun msUntilNextDay(at: Long): Long {
        val next = days.startOf(LocalDate.fromEpochDays(days.dateOf(at).toEpochDays() + 1))
        return (next - at).coerceAtLeast(0) + 5_000
    }

    /** Re-reads the ledger (on the writer thread), updates the UI, the watch, and maybe the Mac. */
    suspend fun refresh() {
        val t = now()
        val s = writer.read { b ->
            val txns = b.ledger.transactions()
            val today = b.today(t)
            val batch = alerts.update(txns, b.ledger::evidenceOf, today.leftTodayPaise, b.store.accounts(), b.store.categories().ifEmpty { app.ledgerline.core.category.Categories.defaults }, t)
            if (batch.alerts.isNotEmpty()) onPayments(batch)
            AppSnapshot(
                today = today,
                recent = txns.sortedByDescending { it.occurredAt }.take(50),
                needsReview = txns.count { it.needsReview },
                goals = b.store.goals(),
                wishPlans = b.wishlistPlan(t),
            )
        }
        _snapshot.value = s.copy(hub = hub.status.value, insights = hub.insights.value, capture = capture.state(t), lastSync = _snapshot.value.lastSync)
        publishWatch()
        maybeSync()
    }

    private suspend fun maybeSync() {
        if (!hub.isPaired) return
        if (syncedVersion == writer.version.value) return
        if (!hub.status.value.state.canAsk && hub.status.value.live) return
        scope.launch { syncNow() }
    }

    /** [items]: replica id to category name. Unknown ids and names are skipped; the owner's choices are never touched. */
    private suspend fun takeCategories(items: Map<String, String>) {
        try {
            val changed = writer.write { b ->
                val ids = b.store.categories().associate { it.name to it.id }
                b.suggestCategories(
                    b.ledger.transactions().mapNotNull { t -> items[mapper.opaqueTxnId(t.id)]?.let(ids::get)?.let { t.id to it } }.toMap(),
                )
            }
            log("assistant sorted $changed payments")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("categories not saved (${e::class.simpleName}); the Mac sends them again")
        }
    }

    override suspend fun syncNow(force: Boolean): SyncOutcome {
        val version = writer.version.value
        val result = try {
            val r = writer.read { mapper.map(it, now()) }
            hub.sync(r.snapshot, forceSnapshot = force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncOutcome.Failed(e.message ?: "sync failed")
        }
        if (result is SyncOutcome.Done) syncedVersion = version
        log("hub sync: ${result::class.simpleName}")
        _snapshot.value = _snapshot.value.copy(lastSync = result)
        return result
    }

    /** Pushes the watch payloads whose bytes changed (all of them, or only [only]). */
    suspend fun publishWatch(only: Set<String>? = null) = publishLock.withLock {
        val t = now()
        val payloads = try {
            val cards = hub.insights.value
            val mac = HubBridge.mac(hub.status.value, cards.maxOfOrNull { it.createdAt })
            val insights = HubBridge.watchInsights(cards, t)
            writer.read { WatchPayloads.all(it, capture.state(t), mac, insights, t, idOf = mapper::opaqueTxnId) }
        } catch (e: CancellationException) { throw e } catch (e: Exception) { log("watch payloads failed: ${e.message}"); return@withLock }
        for ((path, bytes) in payloads) {
            if (only != null && path !in only) continue
            // asOf changes every time; compare without it so an unchanged card isn't re-sent.
            val h = hash(bytes.toString(Charsets.UTF_8).replace(Regex("\"asOf\":\\d+"), ""))
            if (sent[path] == h) continue
            try {
                watch.put(path, bytes)
                sent[path] = h
            } catch (e: CancellationException) { throw e } catch (e: Exception) {
                log("watch put $path failed: ${e.message}")
            }
        }
    }

    /** For the hub's plan.whatIf.request: the phone's own planner answers. */
    suspend fun whatIf(amountPaise: Long, byDate: Long?): WhatIfResult = writer.read { mapper.whatIf(it, amountPaise, byDate, now()) }

    // ---- AppModel / WatchActions --------------------------------------------------------------

    override fun ask(text: String, mode: AskMode): Flow<AskEvent> = hub.ask(text, mode, AskFrom.PHONE)
    override fun ask(text: String, mode: AskMode, from: AskFrom, lang: String?, id: String): Flow<AskEvent> = hub.ask(text, mode, from, lang, id = id)
    override fun cancelAsk(id: String) { hub.cancelAsk(id) }
    override fun holdAsk(text: String, from: AskFrom, lang: String?): Boolean = held.add(text, from, lang)
    override suspend fun canIAfford(itemName: String, pricePaise: Long): AffordAnswer = writer.read { it.canIAfford(itemName, pricePaise, now()) }
    override fun pauseCapture(minutes: Int) = capture.pause(minutes)
    override fun resumeCapture() = capture.resume()
    override fun captureState(now: Long): CaptureState = capture.state(now)
    fun hubStatus(): HubStatus = hub.status.value

    /** Forgets what was sent, so every DataItem goes out again (the watch asked for a refresh). */
    override suspend fun republish() {
        publishLock.withLock { sent.clear() }
        publishWatch()
    }

    override suspend fun onQuickAdd(txnId: String?) {
        refresh()
    }

    private val draining = Mutex()

    /** Sends held asks once the Mac can answer; each final event goes to [onHeldAnswer]. */
    suspend fun drainHeld() {
        if (!draining.tryLock()) return
        try {
            while (true) {
                val h = held.next() ?: break
                var last: AskEvent? = null
                try {
                    hub.ask(h.text, AskMode.TEXT, h.from, h.lang).collect { last = it }
                } catch (e: CancellationException) { throw e } catch (e: Exception) { log("held ask failed: ${e.message}") }
                val ev = last
                if (ev is AskEvent.Failed && HubBridge.holdable(ev.code)) { held.putBack(h); break }
                if (ev != null) onHeldAnswer(h, ev)
            }
        } finally {
            draining.unlock()
        }
    }

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).take(12).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
