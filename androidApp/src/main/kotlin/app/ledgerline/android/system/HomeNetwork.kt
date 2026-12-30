package app.ledgerline.android.system

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import app.ledgerline.hub.protocol.HostPolicy
import app.ledgerline.hub.protocol.HostPort
import app.ledgerline.hub.protocol.WatchClient
import okhttp3.Dns
import okhttp3.OkHttpClient
import java.net.Inet4Address
import java.net.InetAddress

/**
 * Wi-Fi awareness for the hub connection (hub-architecture.md section 5).
 *
 * - "Home network" is remembered as the gateway address and IPv4 prefix of the Wi-Fi where the Mac
 *   was last reached directly. That needs no location permission (an SSID would).
 * - LAN hosts are dialled over the Wi-Fi network explicitly, so a phone whose default network is
 *   mobile data (Wi-Fi without internet) still reaches the Mac.
 */
class HomeNetwork(context: Context, private val remembered: () -> String?, private val remember: (String) -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    @Volatile private var wifi: Network? = null
    @Volatile private var wifiKey: String? = null
    private val base: OkHttpClient by lazy { WatchClient.defaultHttpClient() }
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<() -> Unit>()

    fun start() {
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { wifi = network; fire() }
            override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) {
                wifi = network
                wifiKey = keyOf(lp)
                fire()
            }
            override fun onLost(network: Network) {
                if (wifi == network) { wifi = null; wifiKey = null; fire() }
            }
        })
    }

    fun onChange(l: () -> Unit) { listeners += l }
    private fun fire() = listeners.forEach { it() }

    /** True on the remembered home Wi-Fi, false on another network or none, null before the first direct connection. */
    fun onHome(): Boolean? {
        val home = remembered() ?: return null
        return wifiKey == home
    }

    /** Called after a direct (LAN) connection to the Mac worked. */
    fun markHome() { wifiKey?.let(remember) }

    val onWifi: Boolean get() = wifi != null

    fun clientFor(target: HostPort): OkHttpClient {
        val net = wifi
        if (net == null || !HostPolicy.isLanHost(target.host)) return base
        return base.newBuilder()
            .socketFactory(net.socketFactory)
            .dns(object : Dns { override fun lookup(hostname: String): List<InetAddress> = net.getAllByName(hostname).toList() })
            .build()
    }

    companion object {
        /** "192.168.1.1/24": the default route's gateway plus the IPv4 prefix length. */
        fun keyOf(lp: LinkProperties): String? {
            val gw = lp.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress ?: return null
            val prefix = lp.linkAddresses.firstOrNull { it.address is Inet4Address }?.prefixLength ?: return null
            return "$gw/$prefix"
        }
    }
}
