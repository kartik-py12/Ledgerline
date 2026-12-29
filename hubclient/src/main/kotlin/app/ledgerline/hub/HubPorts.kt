package app.ledgerline.hub

import app.ledgerline.hub.protocol.Credentials
import app.ledgerline.hub.protocol.HostPort
import app.ledgerline.hub.protocol.PendingRevoke

/**
 * Where the hub credential lives. The Android implementation keeps it encrypted with a key held in
 * the Android Keystore; it never goes to a backup, a log or the sharing server.
 */
interface HubCredentialStore {
    fun load(): Credentials?
    fun save(credentials: Credentials)
    fun clear()

    /**
     * Left behind for every Mac that must still forget this phone (PROTOCOL.md 2a): an unpair the Mac
     * hasn't confirmed, or the Mac a new pairing replaced. Each can revoke, none can log in. Kept per
     * (bridge, device) and retried until each Mac confirms, independently of the current pairing.
     */
    fun pendingRevokes(): List<PendingRevoke>
    fun savePendingRevokes(list: List<PendingRevoke>)

    /**
     * The bridge id of a Mac that still has to delete its copy: "Turn off Mac AI" was used and no
     * receipt came back yet. Sent first on the next connection to that Mac.
     */
    fun pendingForget(): String?
    fun savePendingForget(bridgeId: String?)
}

class MemoryCredentialStore(
    @Volatile var credentials: Credentials? = null,
    @Volatile var revokes: List<PendingRevoke> = emptyList(),
    @Volatile var forget: String? = null,
) : HubCredentialStore {
    override fun load() = credentials
    override fun save(credentials: Credentials) { this.credentials = credentials }
    override fun clear() { credentials = null }
    override fun pendingRevokes() = revokes
    override fun savePendingRevokes(list: List<PendingRevoke>) { revokes = list }
    override fun pendingForget() = forget
    override fun savePendingForget(bridgeId: String?) { forget = bridgeId }
}

/**
 * Finds the paired Mac on the local network. Android: NsdManager resolving `_claudewatch._tcp` and
 * matching the TXT `id` against the paired bridge id. Returns null when it isn't seen in time.
 */
fun interface HubDiscovery {
    suspend fun resolve(bridgeId: String, timeoutMs: Long): HostPort?

    companion object {
        val NONE = HubDiscovery { _, _ -> null }
        const val SERVICE_TYPE = "_claudewatch._tcp."
    }
}

/** The owner's switches and what the phone knows about the network, read fresh on every use. */
data class HubSettings(
    /** "LAN + my relay" (off by default: Ledgerline is LAN only unless the owner opts in on both sides). */
    val relayAllowed: Boolean = false,
    /**
     * "Turn off Mac AI" was used; the client stays disconnected until it is turned back on, except to
     * deliver a forget that is still owed ([HubCredentialStore.pendingForget]).
     */
    val aiOff: Boolean = false,
    /** True on the remembered home network, false elsewhere, null when the phone can't tell. */
    val onHomeNetwork: Boolean? = null,
)

/**
 * Answers the worker's `plan.whatIf.request` with the phone's own planner (one plan engine,
 * section 4). Null means "can't answer"; the worker then falls back to the synced plan snapshot.
 */
fun interface WhatIfResponder {
    suspend fun whatIf(amountPaise: Long, byDate: Long?): WhatIfResult?
}
