package app.ledgerline.android.data

import android.content.Context
import android.content.SharedPreferences
import app.ledgerline.android.logic.QueuedRead
import app.ledgerline.android.logic.ReadQueueStore
import app.ledgerline.android.logic.SecretUnreadableException
import app.ledgerline.hub.HubCredentialStore
import app.ledgerline.hub.protocol.Credentials
import app.ledgerline.hub.protocol.PendingRevoke
import app.ledgerline.hub.replica.ReplicaStateStore
import app.ledgerline.hub.replica.ReplicaSyncState
import app.ledgerline.net.OutboxStore
import app.ledgerline.net.PendingWrite
import app.ledgerline.net.SharingTokenStore
import app.ledgerline.net.SharingTokens
import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.security.SecureRandom
import java.util.Base64

/** Wraps and unwraps small secrets ([KeystoreSealer] on the phone). [open] throws when a blob doesn't open. */
interface Sealer {
    fun seal(plain: ByteArray): ByteArray
    fun open(sealed: ByteArray): ByteArray
}

/** The raw string store under [SecurePrefs] (SharedPreferences on the phone; a map in tests). */
interface BlobPrefs {
    fun getString(key: String): String?
    /** Synchronous: a crash right after must not lose a rotated token. */
    fun putString(key: String, value: String?)
}

/** What a sealed value read gave: nothing stored, the value, or a stored blob that doesn't open now. */
sealed interface SecretRead {
    data object Absent : SecretRead
    class Value(val bytes: ByteArray) : SecretRead
    class Unreadable(val cause: Throwable) : SecretRead
}

/**
 * SharedPreferences whose values are sealed with [KeystoreSealer]. The prefs file is excluded from
 * backups (allowBackup=false and data_extraction_rules), and a restored copy couldn't be opened
 * anyway because the Keystore key doesn't travel.
 *
 * "Absent" and "unreadable" are different (review finding 4): [secret] creates a new random value
 * only when nothing is stored. A stored blob that doesn't open is retried and then reported with
 * [SecretUnreadableException]; it is never overwritten, because overwriting the database
 * passphrase would make the encrypted ledger unreadable for good.
 */
class SecurePrefs(
    private val blobs: BlobPrefs,
    private val sealer: Sealer,
    private val retries: Int = 2,
    private val pauseMs: Long = 150,
) {
    constructor(context: Context, name: String, sealer: Sealer) : this(SharedPrefsBlobs(context, name), sealer)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun read(key: String): SecretRead {
        val stored = blobs.getString(key) ?: return SecretRead.Absent
        val sealed = try { Base64.getDecoder().decode(stored) } catch (e: IllegalArgumentException) { return SecretRead.Unreadable(e) }
        return try { SecretRead.Value(sealer.open(sealed)) } catch (e: Exception) { SecretRead.Unreadable(e) }
    }

    /** The value, or null when absent or unreadable (credentials and tokens: the owner can sign in or pair again). */
    fun getBytes(key: String): ByteArray? = (read(key) as? SecretRead.Value)?.bytes

    fun putBytes(key: String, value: ByteArray?) {
        blobs.putString(key, value?.let { Base64.getEncoder().encodeToString(sealer.seal(it)) })
    }

    fun <T> get(key: String, ser: KSerializer<T>): T? =
        getBytes(key)?.let { runCatching { json.decodeFromString(ser, it.toString(Charsets.UTF_8)) }.getOrNull() }

    fun <T> put(key: String, ser: KSerializer<T>, value: T?) =
        putBytes(key, value?.let { json.encodeToString(ser, it).toByteArray(Charsets.UTF_8) })

    /**
     * A random secret created once and kept (database passphrase, replica id key). Created only when
     * nothing is stored under [key]; a stored blob that won't open is retried, then reported with
     * [SecretUnreadableException], and left in place.
     */
    @Synchronized
    fun secret(key: String, size: Int = 32): ByteArray {
        var attempt = 0
        while (true) {
            when (val r = read(key)) {
                is SecretRead.Value -> return r.bytes
                SecretRead.Absent -> return ByteArray(size).also { SecureRandom().nextBytes(it); putBytes(key, it) }
                is SecretRead.Unreadable -> {
                    if (attempt++ >= retries) throw SecretUnreadableException(key, r.cause)
                    if (pauseMs > 0) Thread.sleep(pauseMs)
                }
            }
        }
    }
}

/** [BlobPrefs] over a private SharedPreferences file. */
class SharedPrefsBlobs(context: Context, name: String) : BlobPrefs {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String?) {
        val e = prefs.edit()
        if (value == null) e.remove(key) else e.putString(key, value)
        e.commit()
    }
}

class PrefsHubCredentialStore(private val p: SecurePrefs) : HubCredentialStore {
    override fun load(): Credentials? = p.get(K_CREDS, Credentials.serializer())
    override fun save(credentials: Credentials) = p.put(K_CREDS, Credentials.serializer(), credentials)
    override fun clear() = p.put(K_CREDS, Credentials.serializer(), null)
    private val revokesSer = ListSerializer(PendingRevoke.serializer())

    /** The list, plus the single revoke older builds kept under [K_REVOKE_V1] (moved into the list on the next save). */
    @Synchronized
    override fun pendingRevokes(): List<PendingRevoke> {
        val list = p.get(K_REVOKES, revokesSer) ?: emptyList()
        val old = p.get(K_REVOKE_V1, PendingRevoke.serializer()) ?: return list
        return if (list.any { it.bridgeId == old.bridgeId && it.deviceId == old.deviceId }) list else list + old
    }

    @Synchronized
    override fun savePendingRevokes(list: List<PendingRevoke>) {
        p.put(K_REVOKES, revokesSer, list)
        p.put(K_REVOKE_V1, PendingRevoke.serializer(), null)
    }

    override fun pendingForget(): String? = p.getBytes(K_FORGET)?.toString(Charsets.UTF_8)
    override fun savePendingForget(bridgeId: String?) = p.putBytes(K_FORGET, bridgeId?.toByteArray(Charsets.UTF_8))

    private companion object {
        const val K_CREDS = "hub.credentials"
        const val K_REVOKE_V1 = "hub.pendingRevoke"
        const val K_REVOKES = "hub.pendingRevokes"
        const val K_FORGET = "hub.pendingForget"
    }
}

class PrefsReplicaStateStore(private val p: SecurePrefs) : ReplicaStateStore {
    override fun load(): ReplicaSyncState = p.get(KEY, ReplicaSyncState.serializer()) ?: ReplicaSyncState()
    override fun save(state: ReplicaSyncState) = p.put(KEY, ReplicaSyncState.serializer(), state)
    private companion object { const val KEY = "hub.replicaState" }
}

class PrefsSharingTokenStore(private val p: SecurePrefs) : SharingTokenStore {
    override fun load(): SharingTokens? = p.get(KEY, SharingTokens.serializer())
    override fun save(tokens: SharingTokens) = p.put(KEY, SharingTokens.serializer(), tokens)
    override fun clear() = p.put(KEY, SharingTokens.serializer(), null)
    private companion object { const val KEY = "sharing.tokens" }
}

class PrefsOutboxStore(private val p: SecurePrefs) : OutboxStore {
    private val ser = ListSerializer(PendingWrite.serializer())
    override fun load(): List<PendingWrite> = p.get(KEY, ser) ?: emptyList()
    override fun save(items: List<PendingWrite>) = p.put(KEY, ser, items)
    private companion object { const val KEY = "sharing.outbox" }
}

/** Texts waiting for the reader, one sealed value each, so a long queue is never rewritten whole. */
class PrefsReadQueueStore(private val p: SecurePrefs) : ReadQueueStore {
    private val idsSer = ListSerializer(String.serializer())
    private val timesSer = ListSerializer(Long.serializer())
    override fun ids(): List<String> = readable(K_IDS, idsSer) ?: emptyList()
    override fun load(id: String): QueuedRead? = readable(K_ITEM + id, QueuedRead.serializer())
    override fun save(q: QueuedRead) {
        p.put(K_ITEM + q.text.id, QueuedRead.serializer(), q)
        val ids = ids()
        if (q.text.id !in ids) p.put(K_IDS, idsSer, ids + q.text.id)
    }
    override fun remove(id: String) {
        p.put(K_IDS, idsSer, ids() - id)
        p.put(K_ITEM + id, QueuedRead.serializer(), null)
    }
    override fun clear() { ids().forEach(::remove); givenUpAt = emptyList() }
    override var givenUpAt: List<Long>
        get() = p.get(K_GIVEN_UP, timesSer) ?: emptyList()
        set(v) = p.put(K_GIVEN_UP, timesSer, v.takeIf { it.isNotEmpty() })

    /** "Can't open it now" must not look like "empty": the next save would drop everything that waits. */
    private fun <T> readable(key: String, ser: KSerializer<T>): T? {
        (p.read(key) as? SecretRead.Unreadable)?.let { throw SecretUnreadableException(key, it.cause) }
        return p.get(key, ser)
    }

    private companion object {
        const val K_IDS = "reader.ids"
        const val K_ITEM = "reader.item."
        const val K_GIVEN_UP = "reader.givenUp"
    }
}

/** Plain (non-secret) switches the owner sets in the app. */
class AppSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ledgerline_settings", Context.MODE_PRIVATE)

    var relayAllowed: Boolean
        get() = prefs.getBoolean("hub.relayAllowed", false)
        set(v) { prefs.edit().putBoolean("hub.relayAllowed", v).apply() }

    var macAiOff: Boolean
        get() = prefs.getBoolean("hub.aiOff", false)
        set(v) { prefs.edit().putBoolean("hub.aiOff", v).apply() }

    /** "gateway/prefix" of the network where the Mac was last reached directly (no SSID, so no location permission). */
    var homeNetworkKey: String?
        get() = prefs.getString("hub.homeNetwork", null)
        set(v) { prefs.edit().putString("hub.homeNetwork", v).apply() }

    /**
     * The old app-side Gmail flag, read once and removed. Gmail's one switch is the capture module's
     * (GmailSwitch over CaptureState); this flag was never read by the sync worker (review finding 2).
     */
    fun takeLegacyGmailEnabled(): Boolean {
        if (!prefs.contains("gmail.enabled")) return false
        val on = prefs.getBoolean("gmail.enabled", false)
        prefs.edit().remove("gmail.enabled").apply()
        return on
    }

    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding.done", false)
        set(v) { prefs.edit().putBoolean("onboarding.done", v).apply() }

    var speakAnswers: Boolean
        get() = prefs.getBoolean("ui.speakAnswers", true)
        set(v) { prefs.edit().putBoolean("ui.speakAnswers", v).apply() }

    var reducedMotion: Boolean
        get() = prefs.getBoolean("ui.reducedMotion", false)
        set(v) { prefs.edit().putBoolean("ui.reducedMotion", v).apply() }

    var balanceCheck: Boolean
        get() = prefs.getBoolean("check.on", true)
        set(v) { prefs.edit().putBoolean("check.on", v).apply() }

    /** Minutes after midnight on the phone's clock. */
    var balanceCheckMinute: Int
        get() = prefs.getInt("check.minute", app.ledgerline.android.logic.NightlyCheck.DEFAULT_MINUTE).coerceIn(0, 24 * 60 - 1)
        set(v) { prefs.edit().putInt("check.minute", v).apply() }

    var balanceCheckDueAt: Long?
        get() = prefs.getLong("check.dueAt", 0).takeIf { it > 0 }
        set(v) { prefs.edit().putLong("check.dueAt", v ?: 0).apply() }

    var balanceCheckFrom: Long?
        get() = prefs.getLong("check.from", 0).takeIf { it > 0 }
        set(v) { prefs.edit().putLong("check.from", v ?: 0).apply() }

    var appLock: Boolean
        get() = prefs.getBoolean("ui.appLock", false)
        set(v) { prefs.edit().putBoolean("ui.appLock", v).apply() }
}
