package net.bruestel.ohpanel.tls

import android.content.Context
import android.net.ConnectivityManager
import java.net.Inet4Address
import java.net.Inet6Address

/**
 * The names and addresses the panel goes by now, for its server certificate (Tls.ensure):
 * <name>.local (mDNS), <hostname>.<the network's domain> (the router's name for it: the firmware's
 * hostname "smart" in its domain, "localdomain" here) and the names added; its private IPv4 address, its unique local IPv6 ones and any in a prefix added. Only what
 * the CA may vouch for: a name outside its constraints would make browsers refuse the whole chain
 * (the bare hostname, "localhost" and 127.0.0.1 are left out for that).
 */
object TlsNames {
    fun current(context: Context, deviceName: String, tls: Tls, hostname: String?): Tls.Names {
        val name = deviceName.lowercase()
        val host = hostname?.lowercase()?.takeIf { it.matches(Regex("^[a-z0-9]([a-z0-9-]*[a-z0-9])?$")) }
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val link = cm.activeNetwork?.let { cm.getLinkProperties(it) }
        val domains = link?.domains.orEmpty().split(' ', ',').map { it.trim().trimEnd('.').lowercase() }.filter { it.isNotEmpty() }
        val dns = (listOf("$name.local") + (host?.let { h -> domains.map { "$h.$it" } } ?: emptyList()))
            .filter { tls.allowed(it) }.distinct()
        val ips = link?.linkAddresses.orEmpty().map { it.address }.filter { a ->
            when (a) {
                is Inet4Address -> Tls.isPrivate(a) || tls.covered(a)
                is Inet6Address -> !a.isLinkLocalAddress && (Tls.isPrivate(a) || tls.covered(a))
                else -> false
            }
        }.map { if (it is Inet6Address) Inet6Address.getByAddress(null, it.address) else it }   // without the zone
        return Tls.Names(dns, ips)
    }
}
