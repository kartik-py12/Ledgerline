package app.ledgerline.android.logic

import app.ledgerline.android.watch.CaptureView
import app.ledgerline.android.watch.WatchActions
import app.ledgerline.android.watch.WatchPaths
import app.ledgerline.android.watch.WatchPayloads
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
import app.ledgerline.hub.LedgerlineHubClient
import app.ledgerline.hub.WhatIfResult
import app.ledgerline.hub.replica.SyncOutcome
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

/** Sends a Data Layer item to the watch. Android: DataClient.putDataItem (urgent). */
fun interface WatchSender {
    suspend fun put(path: String, bytes: ByteArray)
}

/** The capture switch, owned by the capture module (tile, watch and app all go through it). */
interface CaptureControl {
    fun view(now: Long): CaptureView
    fun pause(minutes: Int)
    fun resume()
    fun onChange(listener: () -> Unit)
}

/**
 * Everything the phone UI needs, in one immutable value.
 *
 * SEAM for the ui builder: until their presenters/UiState land, MainActivity renders this through
 * [AppModel]. Their presenters can take an [AppModel] (or the same flows) without changing the wiring.
 */
data class AppSnapshot(
    val today: TodayView? = null,
    val recent: List<Transaction> = emptyList(),
    val needsReview: Int = 0,
    val goals: List<Goal> = emptyList(),
    val wishPlans: List<WishPlan> = emptyList(),
    val hub: HubStatus = HubStatus.of(HubUiState.NOT_SET_UP, 0),
    val insights: List<InsightCard> = emptyList(),
    val capture: CaptureView = CaptureView(paused = false, pausedUntil = null),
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
 * refreshes the UI snapshot, pushes changed payloads to the watch, and syncs the Mac replica when
 * enough has changed (section 5: after >= [syncEveryTxns] new transactions; WorkManager covers the
 * 2-hourly sync, and the app syncs on open).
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
    private val syncEveryTxns: Int = 10,
) : AppModel, WatchActions {
    private val _snapshot = MutableStateFlow(AppSnapshot())
    override val snapshot: StateFlow<AppSnapshot> = _snapshot.asStateFlow()

    private val sent = HashMap<String, String>() // watch path -> hash of last payload
    private val publishLock = Mutex()
    @Volatile private var txnsAtLastSync = -1
    @Volatile private var lastTxnCount = 0

    fun start() {
        scope.launch { writer.version.debounce(debounceMs).collect { refresh() } }
        scope.launch {
            combine(hub.status, hub.insights) { s, i -> s to i }.distinctUntilChanged().collect { (s, i) ->
                _snapshot.value = _snapshot.value.copy(hub = s, insights = i)
                publishWatch(only = setOf(WatchPaths.HUB, WatchPaths.INSIGHTS))
            }
        }
        capture.onChange { scope.launch { _snapshot.value = _snapshot.value.copy(capture = capture.view(now())); publishWatch(only = setOf(WatchPaths.TODAY)) } }
        scope.launch { refresh() }
    }

    /** Re-reads the ledger (on the writer thread), updates the UI, the watch, and maybe the Mac. */
    suspend fun refresh() {
        val t = now()
        val s = writer.read { b ->
            val txns = b.ledger.transactions()
            AppSnapshot(
                today = b.today(t),
                recent = txns.sortedByDescending { it.occurredAt }.take(50),
                needsReview = txns.count { it.needsReview },
                goals = b.store.goals(),
                wishPlans = b.wishlistPlan(t),
            ) to txns.size
        }
        lastTxnCount = s.second
        _snapshot.value = s.first.copy(hub = hub.status.value, insights = hub.insights.value, capture = capture.view(t), lastSync = _snapshot.value.lastSync)
        publishWatch()
        maybeSync()
    }

    private suspend fun maybeSync() {
        if (!hub.isPaired) return
        if (txnsAtLastSync >= 0 && lastTxnCount - txnsAtLastSync < syncEveryTxns) return
        if (!hub.status.value.state.canAsk && hub.status.value.live) return
        scope.launch { syncNow() }
    }

    override suspend fun syncNow(force: Boolean): SyncOutcome {
        val result = try {
            val r = writer.read { mapper.map(it, now()) }
            hub.sync(r.snapshot, forceSnapshot = force)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            SyncOutcome.Failed(e.message ?: "sync failed")
        }
        if (result is SyncOutcome.Done) txnsAtLastSync = lastTxnCount
        log("hub sync: ${result::class.simpleName}")
        _snapshot.value = _snapshot.value.copy(lastSync = result)
        return result
    }

    /** Pushes the watch payloads whose bytes changed (all of them, or only [only]). */
    suspend fun publishWatch(only: Set<String>? = null) = publishLock.withLock {
        val t = now()
        val payloads = try {
            writer.read { WatchPayloads.all(it, capture.view(t), hub.status.value, hub.insights.value, t) }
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
    override fun ask(text: String, mode: AskMode, from: AskFrom, lang: String?): Flow<AskEvent> = hub.ask(text, mode, from, lang)
    override suspend fun canIAfford(itemName: String, pricePaise: Long): AffordAnswer = writer.read { it.canIAfford(itemName, pricePaise, now()) }
    override fun pauseCapture(minutes: Int) = capture.pause(minutes)
    override fun resumeCapture() = capture.resume()
    override fun hubStatus(): HubStatus = hub.status.value

    private fun hash(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray(Charsets.UTF_8)).take(12).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
