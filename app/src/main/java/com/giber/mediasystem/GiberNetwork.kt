package com.giber.mediasystem

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.ext.SdkExtensions
import android.util.Log
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.Collections

// GIBER_NETWORK_FIX_0721: LOCAL_NETWORK is a downstream, not an upstream.
internal object GiberNetwork {
    data class Candidate(val name: String, val ip: String)
    fun selected(options: List<Candidate>, name: String?): Candidate? =
        options.singleOrNull { it.name == name }

    private var lastDiagnostic: String? = null
    @Synchronized private fun report(message: String) {
        if (message != lastDiagnostic) {
            Log.i("GiberLab", "[NET] $message")
            lastDiagnostic = message
        }
    }

    @Suppress("DEPRECATION")
    fun candidates(context: Context): List<Candidate> = runCatching {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: error("Connectivity unavailable")
        val supportsLocal = Build.VERSION.SDK_INT >= 35 ||
            (Build.VERSION.SDK_INT >= 34 && SdkExtensions.getExtensionVersion(34) >= 12)
        val upstreamNames = mutableSetOf<String>()
        val upstreamIps = mutableSetOf<String>()
        val downstreamIps = mutableMapOf<String, MutableSet<String>>()
        val active = cm.activeNetwork
        val networks = (cm.allNetworks.toList() + listOfNotNull(active)).distinct()
        for (network in networks) {
            val lp = cm.getLinkProperties(network) ?: error("Network properties unavailable; retry")
            val caps = cm.getNetworkCapabilities(network)
            val name = lp.interfaceName
            val ips = lp.linkAddresses.mapNotNull { it.address.hostAddress }
            val localWifi = supportsLocal && caps != null &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_LOCAL_NETWORK) &&
                caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) &&
                !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                lp.routes.none { it.isDefaultRoute }
            if (localWifi && name != null) {
                downstreamIps.getOrPut(name) { mutableSetOf() }.addAll(ips)
            } else {
                name?.let(upstreamNames::add)
                upstreamIps.addAll(ips)
            }
        }
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: error("No network interfaces")
        val options = Collections.list(interfaces).mapNotNull { nic ->
            if (!nic.isUp || nic.isLoopback || nic.isPointToPoint || nic.name in upstreamNames) return@mapNotNull null
            // On modern Android require positive local-network classification. Older releases
            // retain the v0.7.2 candidate heuristic and explicit user confirmation.
            if (supportsLocal && nic.name !in downstreamIps) return@mapNotNull null
            val ips = Collections.list(nic.inetAddresses).filterIsInstance<Inet4Address>()
                .filter { it.isSiteLocalAddress && !it.isLoopbackAddress && it.hostAddress !in upstreamIps }
                .filter { !supportsLocal || it.hostAddress in downstreamIps[nic.name].orEmpty() }
            val ip = ips.singleOrNull()?.hostAddress ?: return@mapNotNull null
            Candidate(nic.name,ip)
        }.sortedBy { it.name }
        report("localApi=$supportsLocal upstream=${upstreamNames.sorted()} local=${downstreamIps.keys.sorted()} candidates=$options")
        options
    }.getOrElse {
        report("Detection failed: ${it.javaClass.simpleName}")
        emptyList()
    }
}
