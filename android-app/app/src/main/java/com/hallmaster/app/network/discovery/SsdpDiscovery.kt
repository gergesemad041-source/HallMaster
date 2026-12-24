package com.hallmaster.app.network.discovery

import android.content.Context
import android.net.wifi.WifiManager
import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.LanTlsSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.SocketTimeoutException

data class DiscoveredTvCandidate(
    val identityKey: String,
    val brand: TvBrand,
    val name: String,
    val ipAddress: String,
    val port: Int,
    val mac: String = "",
    val source: String = "ssdp"
)

class SsdpDiscovery(private val context: Context) {
    private val httpClient = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 2, readTimeoutSec = 3)

    suspend fun discover(
        interfaces: List<ActiveLanInterface>,
        timeoutMs: Long = 2200L
    ): List<DiscoveredTvCandidate> = withContext(Dispatchers.IO) {
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("HallMasterSsdpDiscovery")?.apply {
            setReferenceCounted(true)
            runCatching { acquire() }
        }

        val rawHits = LinkedHashMap<String, SsdpRawHit>()
        val searchTargets = listOf(
            "ssdp:all",
            "upnp:rootdevice",
            "urn:lge-com:service:webos-second-screen:1",
            "urn:samsung.com:device:RemoteControlReceiver:1",
            "urn:schemas-sony-com:service:ScalarWebAPI:1",
            "roku:ecp"
        )

        try {
            val multicastAddr = InetAddress.getByName("239.255.255.250")
            val targetsToScan: List<ActiveLanInterface?> = if (interfaces.isNotEmpty()) interfaces else listOf(null)

            coroutineScope {
                targetsToScan.map { iface ->
                    async {
                        runSingleInterfaceSearch(iface, multicastAddr, searchTargets, timeoutMs)
                    }
                }.awaitAll().flatten().forEach { hit ->
                    val key = "${hit.ip}|${hit.location.ifBlank { hit.usn }}"
                    rawHits[key] = hit
                }
            }
        } catch (e: Exception) {
            DebugLogger.warn("SSDP", "خطأ أثناء مسح SSDP: ${e.message}")
        } finally {
            runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }
        }

        // Fetch UPnP description XMLs in parallel to resolve brand, friendlyName, and persistent UDN
        coroutineScope {
            rawHits.values.map { hit ->
                async { enrichHit(hit) }
            }.awaitAll().filterNotNull()
        }
    }

    private fun runSingleInterfaceSearch(
        iface: ActiveLanInterface?,
        multicastAddr: InetAddress,
        searchTargets: List<String>,
        timeoutMs: Long
    ): List<SsdpRawHit> {
        val hits = mutableListOf<SsdpRawHit>()
        var sock: MulticastSocket? = null
        try {
            val nif: NetworkInterface? = iface?.let { LocalNetworkInterfaces.findNetworkInterface(it.interfaceName) }
            val activeSock = MulticastSocket(null).apply {
                reuseAddress = true
                soTimeout = 300
                if (iface != null) {
                    runCatching { bind(InetSocketAddress(InetAddress.getByName(iface.localIp), 0)) }
                        .onFailure { bind(InetSocketAddress(0)) }
                } else {
                    bind(InetSocketAddress(0))
                }
                if (nif != null) {
                    runCatching { networkInterface = nif }
                }
                runCatching { timeToLive = 4 }
            }
            sock = activeSock

            fun sendBurst() {
                for (st in searchTargets) {
                    val msg = buildString {
                        append("M-SEARCH * HTTP/1.1\r\n")
                        append("HOST: 239.255.255.250:1900\r\n")
                        append("MAN: \"ssdp:discover\"\r\n")
                        append("MX: 2\r\n")
                        append("ST: $st\r\n")
                        append("\r\n")
                    }.toByteArray(Charsets.UTF_8)
                    runCatching { activeSock.send(DatagramPacket(msg, msg.size, multicastAddr, 1900)) }
                }
            }

            sendBurst()
            var secondBurstSent = false
            val startedAt = System.currentTimeMillis()
            val deadline = startedAt + timeoutMs
            val buf = ByteArray(4096)
            while (System.currentTimeMillis() < deadline) {
                if (!secondBurstSent && System.currentTimeMillis() - startedAt >= 450L) {
                    secondBurstSent = true
                    sendBurst()
                }
                val pkt = DatagramPacket(buf, buf.size)
                try {
                    activeSock.receive(pkt)
                    val text = String(pkt.data, pkt.offset, pkt.length, Charsets.UTF_8)
                    val ip = pkt.address.hostAddress ?: continue
                    parseSsdpResponse(text, ip)?.let { hits.add(it) }
                } catch (_: SocketTimeoutException) {
                    // keep waiting until deadline
                }
            }
        } catch (_: Exception) {
            // Interface may not support multicast
        } finally {
            runCatching { sock?.close() }
        }
        return hits
    }

    private fun parseSsdpResponse(raw: String, ip: String): SsdpRawHit? {
        val headers = HashMap<String, String>()
        raw.lines().drop(1).forEach { line ->
            val idx = line.indexOf(':')
            if (idx > 0) {
                val k = line.substring(0, idx).trim().lowercase()
                val v = line.substring(idx + 1).trim()
                headers[k] = v
            }
        }
        val st = headers["st"].orEmpty()
        val usn = headers["usn"].orEmpty()
        val server = headers["server"].orEmpty()
        val location = headers["location"].orEmpty()
        if (st.isBlank() && location.isBlank() && usn.isBlank()) return null
        return SsdpRawHit(ip = ip, st = st, usn = usn, server = server, location = location)
    }

    private fun enrichHit(hit: SsdpRawHit): DiscoveredTvCandidate? {
        val combined = "${hit.st} ${hit.usn} ${hit.server} ${hit.location}".lowercase()
        var xmlText = ""
        if (hit.location.startsWith("http")) {
            runCatching {
                val req = Request.Builder().url(hit.location).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        xmlText = resp.body?.string().orEmpty()
                    }
                }
            }
        }
        val fullMeta = "$combined ${xmlText.lowercase()}"

        val brand = when {
            fullMeta.contains("lge-com") || fullMeta.contains("webos") || fullMeta.contains("lg electronics") -> TvBrand.LG_WEBOS
            fullMeta.contains("samsung") || fullMeta.contains("tizen") -> TvBrand.SAMSUNG_TIZEN
            fullMeta.contains("sony") || fullMeta.contains("bravia") || fullMeta.contains("scalarwebapi") -> TvBrand.SONY_BRAVIA
            fullMeta.contains("hisense") || fullMeta.contains("vidaa") -> TvBrand.VIDAA
            fullMeta.contains("roku") || fullMeta.contains("ecp") -> TvBrand.ROKU
            fullMeta.contains("philips") || fullMeta.contains("jointspace") -> TvBrand.PHILIPS_JOINTSPACE
            fullMeta.contains("android") || fullMeta.contains("google") || fullMeta.contains("tcl") || fullMeta.contains("xiaomi") || fullMeta.contains("sharp") || fullMeta.contains("tornado") || fullMeta.contains("fresh") -> TvBrand.ANDROID_TV
            else -> return null // Ignore routers / unrelated UPnP boxes
        }

        val friendlyName = extractXmlTag(xmlText, "friendlyName")
            .ifBlank { "${brand.labelAr} (${hit.ip})" }
        val udn = extractXmlTag(xmlText, "UDN")
            .ifBlank { hit.usn.substringBefore("::").ifBlank { "${brand.name}:${hit.ip}" } }
        val port = when (brand) {
            TvBrand.LG_WEBOS -> 3001
            TvBrand.SAMSUNG_TIZEN -> 8002
            TvBrand.SONY_BRAVIA -> extractUrlPort(hit.location) ?: 80
            TvBrand.VIDAA -> 36669
            TvBrand.ANDROID_TV -> 6466
            TvBrand.ROKU -> 8060
            TvBrand.PHILIPS_JOINTSPACE -> 1925
            TvBrand.GENERIC -> 80
        }

        DebugLogger.net("SSDP", "اكتشاف ${brand.labelAr}: $friendlyName @ ${hit.ip}:$port (UDN=$udn)")
        return DiscoveredTvCandidate(
            identityKey = udn,
            brand = brand,
            name = friendlyName,
            ipAddress = hit.ip,
            port = port,
            source = "ssdp"
        )
    }

    private fun extractXmlTag(xml: String, tag: String): String {
        val regex = Regex("<$tag[^>]*>([^<]+)</$tag>", RegexOption.IGNORE_CASE)
        return regex.find(xml)?.groupValues?.getOrNull(1)?.trim().orEmpty()
    }

    private fun extractUrlPort(url: String): Int? {
        return runCatching {
            val p = java.net.URI(url).port
            if (p > 0) p else null
        }.getOrNull()
    }

    private data class SsdpRawHit(
        val ip: String,
        val st: String,
        val usn: String,
        val server: String,
        val location: String
    )
}
