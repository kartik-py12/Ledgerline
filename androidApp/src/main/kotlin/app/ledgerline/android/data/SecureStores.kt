package app.ledgerline.android.data

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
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
import kotlinx.serialization.json.Json
import java.security.SecureRandom

/**
 * SharedPreferences whose values are sealed with [KeystoreSealer]. The prefs file is excluded from
 * backups (allowBackup=false and data_extraction_rules), and a restored copy couldn't be opened
 * anyway because the Keystore key doesn't travel.
 */
class SecurePrefs(context: Context, name: String, private val sealer: KeystoreSealer) {
    private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }

    fun getBytes(key: String): ByteArray? =
        prefs.getString(key, null)?.let { runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull() }?.let(sealer::open)

    fun putBytes(key: String, value: ByteArray?) {
        val e = prefs.edit()
        if (value == null) e.remove(key) else e.putString(key, Base64.encodeToString(sealer.seal(value), Base64.NO_WRAP))
        e.commit() // secrets: write synchronously so a crash right after can't lose a rotated token
    }

    fun <T> get(key: String, ser: KSerializer<T>): T? =
        getBytes(key)?.let { runCatching { json.decodeFromString(ser, it.toString(Charsets.UTF_8)) }.getOrNull() }

    fun <T> put(key: String, ser: KSerializer<T>, value: T?) =
        putBytes(key, value?.let { json.encodeToString(ser, it).toByteArray(Charsets.UTF_8) })

    /** A random secret created once and kept (database passphrase, replica id key). */
    @Synchronized
    fun secret(key: String, size: Int = 32): ByteArray =
        getBytes(key) ?: ByteArray(size).also { SecureRandom().nextBytes(it); putBytes(key, it) }
}

class PrefsHubCredentialStore(private val p: SecurePrefs) : HubCredentialStore {
    override fun load(): Credentials? = p.get(K_CREDS, Credentials.serializer())
    override fun save(credentials: Credentials) = p.put(K_CREDS, Credentials.serializer(), credentials)
    override fun clear() = p.put(K_CREDS, Credentials.serializer(), null)
    override fun pendingRevoke(): PendingRevoke? = p.get(K_REVOKE, PendingRevoke.serializer())
    override fun savePendingRevoke(p: PendingRevoke?) = this.p.put(K_REVOKE, PendingRevoke.serializer(), p)

    private companion object {
        const val K_CREDS = "hub.credentials"
        const val K_REVOKE = "hub.pendingRevoke"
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

    var gmailEnabled: Boolean
        get() = prefs.getBoolean("gmail.enabled", false)
        set(v) { prefs.edit().putBoolean("gmail.enabled", v).apply() }

    var onboardingDone: Boolean
        get() = prefs.getBoolean("onboarding.done", false)
        set(v) { prefs.edit().putBoolean("onboarding.done", v).apply() }

    var speakAnswers: Boolean
        get() = prefs.getBoolean("ui.speakAnswers", true)
        set(v) { prefs.edit().putBoolean("ui.speakAnswers", v).apply() }

    var reducedMotion: Boolean
        get() = prefs.getBoolean("ui.reducedMotion", false)
        set(v) { prefs.edit().putBoolean("ui.reducedMotion", v).apply() }

    var appLock: Boolean
        get() = prefs.getBoolean("ui.appLock", false)
        set(v) { prefs.edit().putBoolean("ui.appLock", v).apply() }
}
