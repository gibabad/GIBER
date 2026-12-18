package com.giber.mediasystem

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.Executors
import javax.jmdns.JmDNS
import javax.jmdns.ServiceInfo

// Advertise HTTPS service on the explicitly confirmed local address.
internal class GiberMdnsProbe(context: Context) {
    private val wifi = context.getSystemService(WifiManager::class.java)
    private val worker = Executors.newSingleThreadExecutor()
    private var dns: JmDNS? = null
    private var lock: WifiManager.MulticastLock? = null
    fun start(address: String) { worker.execute {
        release()
        try {
            val ip = InetAddress.getByName(address) as? Inet4Address ?: error("IPv4 required")
            check(ip.isSiteLocalAddress && !ip.isLoopbackAddress && NetworkInterface.getByInetAddress(ip)?.isUp == true) { "Selected address unavailable" }
            val ml = wifi.createMulticastLock("giber-mdns-probe")
            lock = ml; ml.setReferenceCounted(false); ml.acquire()
            val namedAddress = InetAddress.getByAddress("giber", ip.address)
            val d = JmDNS.create(namedAddress, "giber"); dns = d
            d.registerService(ServiceInfo.create("_https._tcp.local.", "Giber", 8443, "tls"))
            Log.i("GiberLab", "[MDNS] host=${d.hostName} ip=${ip.hostAddress}")
        } catch (e: Exception) {
            Log.i("GiberLab", "[MDNS] Failed: ${e.javaClass.simpleName}: ${e.message}")
            release()
        }
    } }
    fun stop() { worker.execute { release() } }
    fun close() { worker.execute { release() }; worker.shutdown() }
    private fun release() {
        runCatching { dns?.close() }; dns = null
        runCatching { lock?.let { if (it.isHeld) it.release() } }; lock = null
    }
}
