package app.ledgerline.capture

import android.content.Context
import android.content.SharedPreferences
import app.ledgerline.capture.core.CaptureState
import app.ledgerline.capture.core.CaptureStore
import app.ledgerline.parse.email.GmailSyncState
import app.ledgerline.parse.health.HealthState
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * SharedPreferences-backed [CaptureStore]. Holds no secrets: pause state, quiet list, the day's
 * count, health counters and Gmail bookkeeping (ids, a backlog of ids and a historyId, never mail content or tokens).
 * Screen-rule overrides are JSON files in filesDir/capture-rules/ (one rule per file).
 */
class CaptureStateStore private constructor(context: Context) : CaptureStore {
    private val app = context.applicationContext
    private val prefs: SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()
    private val lock = Any()

    private fun <T> read(key: String, ser: KSerializer<T>, default: T): T =
        prefs.getString(key, null)?.let { runCatching { json.decodeFromString(ser, it) }.getOrNull() } ?: default

    private fun <T> write(key: String, ser: KSerializer<T>, value: T) {
        prefs.edit().putString(key, json.encodeToString(ser, value)).apply()
    }

    override fun state(): CaptureState = read(K_STATE, CaptureState.serializer(), CaptureState())

    override fun updateState(f: (CaptureState) -> CaptureState): CaptureState {
        val next = synchronized(lock) { f(state()).also { write(K_STATE, CaptureState.serializer(), it) } }
        listeners.forEach { it() }
        return next
    }

    override fun health(): HealthState = read(K_HEALTH, HealthState.serializer(), HealthState())

    override fun updateHealth(f: (HealthState) -> HealthState) {
        synchronized(lock) { write(K_HEALTH, HealthState.serializer(), f(health())) }
    }

    override fun gmailSync(): GmailSyncState = read(K_GMAIL, GmailSyncState.serializer(), GmailSyncState())

    override fun saveGmailSync(s: GmailSyncState) = synchronized(lock) { write(K_GMAIL, GmailSyncState.serializer(), s) }

    override fun gmailBacklog(): List<String> = read(K_GMAIL_BACKLOG, ListSerializer(String.serializer()), emptyList())

    override fun saveGmailBacklog(ids: List<String>) = synchronized(lock) { write(K_GMAIL_BACKLOG, ListSerializer(String.serializer()), ids) }

    override fun gmailLastAttemptAt(): Long? = prefs.getLong(K_GMAIL_ATTEMPT, -1L).takeIf { it >= 0 }

    override fun setGmailLastAttemptAt(at: Long) { prefs.edit().putLong(K_GMAIL_ATTEMPT, at).apply() }

    override fun screenRuleOverrides(): List<String> =
        File(app.filesDir, RULES_DIR).listFiles { f -> f.isFile && f.name.endsWith(".json") && f.length() < 64_000 }
            ?.sortedBy { it.name }?.mapNotNull { runCatching { it.readText() }.getOrNull() }.orEmpty()

    override fun addListener(l: () -> Unit) { listeners += l }

    override fun removeListener(l: () -> Unit) { listeners -= l }

    companion object {
        private const val PREFS = "ledgerline_capture"
        private const val K_STATE = "state"
        private const val K_HEALTH = "health"
        private const val K_GMAIL = "gmail_sync"
        private const val K_GMAIL_ATTEMPT = "gmail_last_attempt"
        private const val K_GMAIL_BACKLOG = "gmail_backlog"
        const val RULES_DIR = "capture-rules"

        @Volatile private var instance: CaptureStateStore? = null

        fun get(context: Context): CaptureStateStore =
            instance ?: synchronized(this) { instance ?: CaptureStateStore(context).also { instance = it } }
    }
}
