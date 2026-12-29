package app.ledgerline.capture.core

import app.ledgerline.parse.email.GmailSyncState
import app.ledgerline.parse.health.HealthState

/** Persistence for capture. Android implementation: [app.ledgerline.capture.CaptureStateStore]. */
interface CaptureStore {
    fun state(): CaptureState
    fun updateState(f: (CaptureState) -> CaptureState): CaptureState

    fun health(): HealthState
    fun updateHealth(f: (HealthState) -> HealthState)

    fun gmailSync(): GmailSyncState
    fun saveGmailSync(s: GmailSyncState)

    /** Gmail ids listed but not fetched yet (over a run's fetch cap), oldest first; fetched before anything new. */
    fun gmailBacklog(): List<String>
    fun saveGmailBacklog(ids: List<String>)

    /** Last Gmail attempt (success or failure), for the failure backoff. */
    fun gmailLastAttemptAt(): Long?
    fun setGmailLastAttemptAt(at: Long)

    /** Screen-rule JSON that replaces or adds to the bundled rules (layout hot-fixes). */
    fun screenRuleOverrides(): List<String>

    /** Called whenever state changes; the tile and app UI refresh from it. */
    fun addListener(l: () -> Unit)
    fun removeListener(l: () -> Unit)
}

/** In-memory store for tests and previews. */
class MemoryCaptureStore(
    private var s: CaptureState = CaptureState(),
    private var h: HealthState = HealthState(),
    private var g: GmailSyncState = GmailSyncState(),
    private val overrides: List<String> = emptyList(),
) : CaptureStore {
    private val listeners = mutableListOf<() -> Unit>()
    private var lastAttempt: Long? = null
    private var backlog: List<String> = emptyList()
    private fun fire() = listeners.toList().forEach { it() }

    override fun state() = s
    @Synchronized override fun updateState(f: (CaptureState) -> CaptureState): CaptureState { s = f(s); fire(); return s }
    override fun health() = h
    @Synchronized override fun updateHealth(f: (HealthState) -> HealthState) { h = f(h) }
    override fun gmailSync() = g
    override fun saveGmailSync(s: GmailSyncState) { g = s }
    override fun gmailBacklog() = backlog
    override fun saveGmailBacklog(ids: List<String>) { backlog = ids }
    override fun gmailLastAttemptAt() = lastAttempt
    override fun setGmailLastAttemptAt(at: Long) { lastAttempt = at }
    override fun screenRuleOverrides() = overrides
    override fun addListener(l: () -> Unit) { listeners += l }
    override fun removeListener(l: () -> Unit) { listeners -= l }
}
