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

    /** Left behind after an unpair the Mac hasn't confirmed yet (PROTOCOL.md 2a): can revoke, can't log in. */
    fun pendingRevoke(): PendingRevoke?
    fun savePendingRevoke(p: PendingRevoke?)
}

class MemoryCredentialStore(@Volatile var credentials: Credentials? = null, @Volatile var revoke: PendingRevoke? = null) : HubCredentialStore {
    override fun load() = credentials
    override fun save(credentials: Credentials) { this.credentials = credentials }
    override fun clear() { credentials = null }
    override fun pendingRevoke() = revoke
    override fun savePendingRevoke(p: PendingRevoke?) { revoke = p }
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
    /** "Turn off Mac AI" was used; the client stays disconnected until it is turned back on. */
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
