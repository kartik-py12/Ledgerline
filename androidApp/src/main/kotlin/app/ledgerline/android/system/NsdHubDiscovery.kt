package app.ledgerline.android.system

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import app.ledgerline.hub.HubDiscovery
import app.ledgerline.hub.protocol.HostPort
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Finds the paired Mac with Android's NsdManager: browses `_claudewatch._tcp` (the hub keeps the
 * Wristline service type; the TXT record names no app) and resolves services until one's TXT `id`
 * equals the paired bridge id. A multicast lock is held only while browsing.
 */
class NsdHubDiscovery(private val context: Context) : HubDiscovery {
    private val nsd = context.getSystemService(NsdManager::class.java)

    override suspend fun resolve(bridgeId: String, timeoutMs: Long): HostPort? {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
        val lock = wifi?.createMulticastLock("ledgerline-mdns")?.apply { setReferenceCounted(false); acquire() }
        val found = CompletableDeferred<HostPort?>()
        val done = AtomicBoolean(false)
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { found.complete(null) }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                if (done.get()) return
                @Suppress("DEPRECATION") // resolveService(info, listener) is the API 26..33 path; fine on 34+ too
                nsd.resolveService(service, object : NsdManager.ResolveListener {
                    override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                    override fun onServiceResolved(info: NsdServiceInfo) {
                        val id = info.attributes["id"]?.toString(Charsets.UTF_8)
                        val host = hostOf(info) ?: return
                        if (id == bridgeId && done.compareAndSet(false, true)) found.complete(HostPort(host, info.port))
                    }
                })
            }
        }
        return try {
            nsd.discoverServices(HubDiscovery.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
            withTimeoutOrNull(timeoutMs) { found.await() }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
            runCatching { lock?.release() }
        }
    }

    private fun hostOf(info: NsdServiceInfo): String? =
        if (Build.VERSION.SDK_INT >= 34) info.hostAddresses.firstOrNull()?.hostAddress
        else @Suppress("DEPRECATION") info.host?.hostAddress
}
