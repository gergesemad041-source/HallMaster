package com.hallmaster.app.network.pc

import android.content.Context
import android.net.wifi.WifiManager
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.network.discovery.LocalNetworkInterfaces
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

class PcUdpDiscovery(private val context: Context) {

    suspend fun discover(timeoutMs: Long = 2200L): List<DiscoveredPc> = withContext(Dispatchers.IO) {
        val results = LinkedHashMap<String, DiscoveredPc>()
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("HallMasterUdpDiscovery")?.apply {
            setReferenceCounted(true)
            runCatching { acquire() }
        }

        val socket = DatagramSocket().apply {
            broadcast = true
            soTimeout = 350
        }

        try {
            val targets = collectBroadcastAddresses()
            DebugLogger.net("PcDiscovery", "إرسال بث UDP 8766 إلى: ${targets.joinToString { it.hostAddress ?: "" }}")

            val probeBytes = PcProtocol.DISCOVERY_REQUEST_MAGIC.toByteArray(Charsets.UTF_8)
            fun sendProbes() {
                for (addr in targets) {
                    runCatching {
                        socket.send(DatagramPacket(probeBytes, probeBytes.size, addr, PcProtocol.DEFAULT_DISCOVERY_PORT))
                    }
                }
            }

            sendProbes()
            var secondBurstSent = false
            val start = System.currentTimeMillis()
            val deadline = start + timeoutMs
            val recvBuf = ByteArray(4096)

            while (System.currentTimeMillis() < deadline) {
                if (!secondBurstSent && System.currentTimeMillis() - start > 650L) {
                    sendProbes()
                    secondBurstSent = true
                }
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                try {
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, Charsets.UTF_8).trim()
                    val senderIp = packet.address.hostAddress ?: continue
                    parseAnnouncement(text, senderIp)?.let { pc ->
                        results[pc.deviceId] = pc
                        DebugLogger.net(
                            "PcDiscovery",
                            "تم اكتشاف PC: ${pc.displayName} (${pc.ipAddress}:${pc.httpPort}) BT=${pc.btAvailable}"
                        )
                    }
                } catch (_: SocketTimeoutException) {
                    // Continue waiting until deadline
                }
            }
        } catch (e: Exception) {
            DebugLogger.error("PcDiscovery", "فشل بث اكتشاف أجهزة الكمبيوتر UDP 8766", e)
        } finally {
            runCatching { socket.close() }
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
        }

        results.values.toList()
    }

    private fun parseAnnouncement(text: String, senderIp: String): DiscoveredPc? {
        return try {
            val obj = JSONObject(text)
            if (obj.optString("type") != PcProtocol.DISCOVERY_RESPONSE_TYPE) return null
            val deviceId = obj.optString("device_id").ifBlank { "$senderIp:${obj.optInt("http_port", 8765)}" }
            val hostname = obj.optString("hostname", "Windows PC")
            val displayName = obj.optString("display_name", hostname).ifBlank { hostname }
            DiscoveredPc(
                deviceId = deviceId,
                mac = obj.optString("mac", ""),
                hostname = hostname,
                displayName = displayName,
                ipAddress = senderIp,
                httpPort = obj.optInt("http_port", PcProtocol.DEFAULT_HTTP_PORT),
                btAvailable = obj.optBoolean("bt_available", false),
                btAddress = obj.optString("bt_address", "").takeUnless { it == "null" } ?: "",
                dryRun = obj.optBoolean("dry_run", false),
                agentVersion = obj.optString("agent_version", "1.0.0")
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun collectBroadcastAddresses(): List<InetAddress> {
        val activeIfaces = LocalNetworkInterfaces.getActiveInterfaces()
        val out = LinkedHashSet<InetAddress>()
        out.addAll(LocalNetworkInterfaces.collectBroadcastInetAddresses(activeIfaces))
        runCatching { out.add(InetAddress.getByName("255.255.255.255")) }
        return out.toList()
    }
}
