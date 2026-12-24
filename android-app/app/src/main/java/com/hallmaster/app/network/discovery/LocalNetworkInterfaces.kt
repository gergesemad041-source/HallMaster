package com.hallmaster.app.network.discovery

import com.hallmaster.app.diagnostics.DebugLogger
import java.io.File
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.concurrent.TimeUnit

data class ActiveLanInterface(
    val interfaceName: String,
    val localIp: String,
    val prefixLength: Int,
    val broadcastIp: String,
    val subnetPrefix: String, // e.g. "192.168.43." or "10.95.167."
    val isHotspotCandidate: Boolean
) {
    /**
     * Generates all candidate IPv4 host addresses in the local /24 subnet around [localIp],
     * excluding the phone's own IP.
     */
    fun enumerateSubnetHosts(): List<String> {
        val parts = localIp.split(".")
        if (parts.size != 4) return emptyList()
        val selfLastOctet = parts[3].toIntOrNull() ?: -1
        val prefix = "${parts[0]}.${parts[1]}.${parts[2]}."
        return (1..254)
            .filter { it != selfLastOctet }
            .map { "$prefix$it" }
    }
}

/**
 * Enumerates ALL active local IPv4 network interfaces, including Android Mobile Hotspot
 * interfaces (`ap*`, `swlan*`, `softap*`, `wlan1`, `wlan2`, `rndis*`) where `WifiManager`
 * typically returns `0.0.0.0`.
 */
object LocalNetworkInterfaces {
    private val hotspotPrefixes = listOf("ap", "ap_br", "swlan", "softap", "wlan", "wifi", "bridge", "rndis", "eth")
    private val ignoredPrefixes = listOf("rmnet", "ccmni", "tun", "ppp", "lo", "dummy", "p2p", "v4-rmnet")

    @Volatile
    private var cachedInterfaces: List<ActiveLanInterface> = emptyList()

    @Volatile
    private var cachedAtMs: Long = 0L

    fun invalidateCache() {
        cachedAtMs = 0L
        cachedInterfaces = emptyList()
    }

    fun getActiveInterfaces(): List<ActiveLanInterface> {
        val result = scanInterfacesQuietly()
        cachedInterfaces = result
        cachedAtMs = System.currentTimeMillis()

        if (result.isEmpty()) {
            DebugLogger.warn("NetInterfaces", "لم يتم رصد واجهات LAN/Hotspot نشطة")
        } else {
            val summary = result.joinToString {
                val tag = if (it.isHotspotCandidate) "[Hotspot]" else ""
                "${it.interfaceName}$tag=${it.localIp}/${it.prefixLength} (bcast=${it.broadcastIp})"
            }
            DebugLogger.net("NetInterfaces", "الواجهات النشطة: $summary")
        }
        return result
    }

    /**
     * Reads `/proc/net/arp` safely when permitted, with a safe `ip -4 neigh show` fallback.
     * On Android 10-16 (including Honor MagicOS), SELinux typically restricts ARP reads;
     * exceptions are caught cleanly so discovery falls back to SSDP + SubnetPortScanner.
     */
    fun readArpTable(): Map<String, String> {
        val map = LinkedHashMap<String, String>()
        try {
            val file = File("/proc/net/arp")
            if (file.exists() && file.canRead()) {
                file.readLines().drop(1).forEach { line ->
                    val cols = line.trim().split(Regex("\\s+"))
                    if (cols.size >= 4) {
                        val ip = cols[0]
                        val flags = cols[2]
                        val mac = cols[3].uppercase()
                        if (isPrivateLanIpv4(ip) && flags != "0x0" && mac != "00:00:00:00:00:00") {
                            map[ip] = mac
                        }
                    }
                }
            }
        } catch (_: Exception) {
            // Restricted by SELinux on Android 10+
        }

        if (map.isEmpty()) {
            readIpNeighFallback(map)
        }

        if (map.isNotEmpty()) {
            DebugLogger.net("NetInterfaces", "قراءة ARP/Neigh: ${map.size} مضيف متصل (${map.keys.joinToString()})")
        } else {
            DebugLogger.net("NetInterfaces", "/proc/net/arp غير متاح (SELinux Android 10+) — الاعتماد على SSDP ومسح الشبكة الفرعية")
        }
        return map
    }

    private fun readIpNeighFallback(outMap: MutableMap<String, String>) {
        runCatching {
            val proc = ProcessBuilder("ip", "-4", "neigh", "show").redirectErrorStream(true).start()
            val finished = proc.waitFor(450, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching
            }
            val text = proc.inputStream.bufferedReader().use { it.readText() }
            for (line in text.lineSequence()) {
                if (line.contains("FAILED", ignoreCase = true) || line.contains("INCOMPLETE", ignoreCase = true)) {
                    continue
                }
                val parts = line.trim().split(Regex("\\s+"))
                val ip = parts.firstOrNull() ?: continue
                if (!isPrivateLanIpv4(ip)) continue
                val llIdx = parts.indexOf("lladdr")
                val mac = if (llIdx >= 0 && llIdx + 1 < parts.size) parts[llIdx + 1].uppercase() else ""
                if (mac != "00:00:00:00:00:00") {
                    outMap[ip] = mac
                }
            }
        }
    }

    fun collectBroadcastInetAddresses(interfaces: List<ActiveLanInterface>): List<InetAddress> {
        val set = LinkedHashSet<InetAddress>()
        interfaces.forEach { iface ->
            runCatching { set.add(InetAddress.getByName(iface.broadcastIp)) }
        }
        runCatching { set.add(InetAddress.getByName("255.255.255.255")) }
        return set.toList()
    }

    fun isPrivateLanIpv4(ip: String): Boolean {
        return ip.startsWith("192.168.") ||
            ip.startsWith("10.") ||
            (ip.startsWith("172.") && (ip.split(".").getOrNull(1)?.toIntOrNull() in 16..31))
    }

    private fun computeBroadcast(ip: String, prefixLen: Int): String {
        val parts = ip.split(".").mapNotNull { it.toIntOrNull() }
        if (parts.size != 4) return "255.255.255.255"
        val ipInt = (parts[0] shl 24) or (parts[1] shl 16) or (parts[2] shl 8) or parts[3]
        val mask = if (prefixLen == 0) 0 else (-1 shl (32 - prefixLen))
        val bcast = ipInt or mask.inv()
        return "${(bcast ushr 24) and 0xFF}.${(bcast ushr 16) and 0xFF}.${(bcast ushr 8) and 0xFF}.${bcast and 0xFF}"
    }

    /**
     * Finds the local IPv4 address of the active Wi-Fi / Mobile Hotspot interface whose subnet
     * contains [targetIp]. Refreshes immediately on cache miss so newly enabled Hotspots work instantly.
     */
    fun findLocalAddressForTarget(targetIp: String): InetAddress? {
        if (!isPrivateLanIpv4(targetIp)) return null
        val now = System.currentTimeMillis()
        var ifaces = if (now - cachedAtMs > 2000L || cachedInterfaces.isEmpty()) {
            scanInterfacesQuietly().also {
                cachedInterfaces = it
                cachedAtMs = now
            }
        } else {
            cachedInterfaces
        }
        var match = ifaces.firstOrNull { sameSubnet(it.localIp, targetIp, it.prefixLength) }
        if (match == null && (now - cachedAtMs > 250L)) {
            ifaces = scanInterfacesQuietly().also {
                cachedInterfaces = it
                cachedAtMs = System.currentTimeMillis()
            }
            match = ifaces.firstOrNull { sameSubnet(it.localIp, targetIp, it.prefixLength) }
        }
        return match?.let { runCatching { InetAddress.getByName(it.localIp) }.getOrNull() }
    }

    fun findNetworkInterface(interfaceName: String): NetworkInterface? {
        return runCatching { NetworkInterface.getByName(interfaceName) }.getOrNull()
    }

    private fun scanInterfacesQuietly(): List<ActiveLanInterface> {
        val result = mutableListOf<ActiveLanInterface>()
        val seenIps = HashSet<String>()
        runCatching {
            val all = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (all.hasMoreElements()) {
                val nif = all.nextElement()
                if (!nif.isUp || nif.isLoopback) continue
                val name = nif.name.lowercase()
                if (ignoredPrefixes.any { name.startsWith(it) }) continue
                for (ifa in nif.interfaceAddresses) {
                    val addr = ifa.address
                    if (addr !is Inet4Address || addr.isLoopbackAddress) continue
                    val ip = addr.hostAddress ?: continue
                    if (!isPrivateLanIpv4(ip) || !seenIps.add(ip)) continue
                    val prefixLen = ifa.networkPrefixLength.toInt().coerceIn(8, 30)
                    val bcast = ifa.broadcast?.hostAddress ?: computeBroadcast(ip, prefixLen)
                    val octets = ip.split(".")
                    val subnetPrefix = if (octets.size == 4) "${octets[0]}.${octets[1]}.${octets[2]}." else ""
                    val isHotspot = name.startsWith("ap") ||
                        name.startsWith("swlan") ||
                        name.startsWith("softap") ||
                        (name.startsWith("wlan") && name != "wlan0") ||
                        ip.startsWith("192.168.43.") ||
                        ip.startsWith("192.168.137.")
                    if (hotspotPrefixes.any { name.startsWith(it) } || isPrivateLanIpv4(ip)) {
                        result.add(ActiveLanInterface(nif.name, ip, prefixLen, bcast, subnetPrefix, isHotspot))
                    }
                }
            }
        }.onFailure {
            DebugLogger.warn("NetInterfaces", "تعذر تعداد واجهات الشبكة: ${it.message}")
        }
        return result
    }

    private fun ipv4ToInt(ip: String): Int? {
        val parts = ip.split(".")
        if (parts.size != 4) return null
        var acc = 0
        for (p in parts) {
            val v = p.toIntOrNull() ?: return null
            if (v !in 0..255) return null
            acc = (acc shl 8) or v
        }
        return acc
    }

    private fun sameSubnet(ip1: String, ip2: String, prefixLen: Int): Boolean {
        val a = ipv4ToInt(ip1) ?: return false
        val b = ipv4ToInt(ip2) ?: return false
        val mask = if (prefixLen <= 0) 0 else (-1 shl (32 - prefixLen.coerceIn(1, 32)))
        return (a and mask) == (b and mask)
    }
}
