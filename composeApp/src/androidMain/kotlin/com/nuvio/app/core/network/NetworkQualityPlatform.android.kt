package com.nuvio.app.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.net.Inet4Address

actual object NetworkQualityPlatform {
    private var context: Context? = null

    fun initialize(context: Context) {
        this.context = context.applicationContext
    }

    actual fun current(): PlatformNetworkQuality {
        val manager = context?.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return PlatformNetworkQuality(NetworkConnectionType.UNKNOWN, false, "android:unknown")
        val network = manager.activeNetwork
            ?: return PlatformNetworkQuality(NetworkConnectionType.OFFLINE, false, "android:offline")
        val capabilities = manager.getNetworkCapabilities(network)
            ?: return PlatformNetworkQuality(NetworkConnectionType.UNKNOWN, false, "android:${network.networkHandle}")
        val type = when {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkConnectionType.WIFI
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> NetworkConnectionType.CELLULAR
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> NetworkConnectionType.ETHERNET
            else -> NetworkConnectionType.UNKNOWN
        }
        val isMetered = !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        // The handle is new after every reconnect. A TV box that drops its Wi-Fi once a minute forgot what it had
        // measured each time, so the same film got another quality from one evening to the next.
        val home = if (type == NetworkConnectionType.WIFI || type == NetworkConnectionType.ETHERNET) homeOf(manager, network) else null
        return PlatformNetworkQuality(
            connectionType = type,
            isMetered = isMetered,
            networkId = "android:${home?.let { "$it:metered=$isMetered" } ?: network.networkHandle}:$type",
        )
    }

    /**
     * What stays the same when a device comes back to the same router: its address, its name servers and the name it
     * gives the network. Null without an address. Two homes can share all three; the second one then starts from the
     * first one's speed until it is measured again, which is at most a day.
     */
    private fun homeOf(manager: ConnectivityManager, network: Network): String? {
        val link = manager.getLinkProperties(network) ?: return null
        val router = link.routes.firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }?.gateway?.hostAddress ?: return null
        val names = link.dnsServers.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }.sorted()
        return (listOf(router) + names + listOfNotNull(link.domains)).joinToString(",")
    }
}
