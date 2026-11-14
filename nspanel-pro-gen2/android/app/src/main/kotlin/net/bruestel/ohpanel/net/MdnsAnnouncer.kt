package net.bruestel.ohpanel.net

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

/**
 * <name>.local and the web interface (_https._tcp, _http._tcp) over mDNS, from a responder
 * of our own (jmDNS, as the eWeLink app announces nspanelpro.local): Android's own answers
 * for a name of its choosing (Android-2.local). Made anew when the address changes.
 */
class MdnsAnnouncer(private val context: Context, private val name: () -> String) {
    companion object {
        private const val TAG = "OHpanel.Mdns"
    }

    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private var lock: WifiManager.MulticastLock? = null
    private var jmdns: JmDNS? = null
    private var address: InetAddress? = null
    private var announced: String? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onLinkPropertiesChanged(network: Network, lp: LinkProperties) = update(lp)
        override fun onLost(network: Network) = synchronized(this@MdnsAnnouncer) { close() }
    }

    fun start() {
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        cm.registerNetworkCallback(request, callback)
    }

    fun stop() {
        runCatching { cm.unregisterNetworkCallback(callback) }
        synchronized(this) { close() }
    }

    /** After the name changed. */
    fun refresh() {
        cm.activeNetwork?.let { cm.getLinkProperties(it) }?.let { update(it, force = true) }
    }

    @Synchronized
    private fun update(lp: LinkProperties, force: Boolean = false) {
        val ip = lp.linkAddresses.map { it.address }.firstOrNull { it is Inet4Address } ?: return
        val n = name()
        if (!force && ip == address && n == announced) return
        close()
        try {
            lock = context.getSystemService(WifiManager::class.java).createMulticastLock("ohpanel-mdns").apply {
                setReferenceCounted(false)
                acquire()
            }
            val j = JmDNS.create(ip, n)
            j.registerService(ServiceInfo.create("_https._tcp.local.", n, 8443, "path=/"))
            j.registerService(ServiceInfo.create("_http._tcp.local.", n, 8888, "path=/"))
            jmdns = j
            address = ip
            announced = n
            Log.i(TAG, "announcing $n.local at ${ip.hostAddress}")
        } catch (e: Exception) {
            Log.w(TAG, "mDNS not started", e)
        }
    }

    private fun close() {
        runCatching { jmdns?.close() }
        jmdns = null
        address = null
        lock?.release()
        lock = null
    }
}
