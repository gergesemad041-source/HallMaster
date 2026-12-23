package com.hallmaster.app.network.discovery

import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.network.pc.DiscoveredPc
import com.hallmaster.app.network.pc.PcProtocol
import com.hallmaster.app.tv.LanTlsSupport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.net.InetSocketAddress
import java.net.Socket

data class SubnetScanResult(
    val tvs: List<DiscoveredTvCandidate>,
    val pcs: List<DiscoveredPc>
)

class SubnetPortScanner {
    private val httpClient = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 1, readTimeoutSec = 2)
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    // NOTE: Port 55000 is intentionally excluded from blind scanning because regular devices
    // frequently open ephemeral ports around 55000, causing false "Samsung Legacy" detections.
    private val fingerprintPorts = listOf(3001, 3000, 8002, 8001, 6466, 6467, 5555, 36669, 8060, 1925, 80, 8765)

    suspend fun scan(
        interfaces: List<ActiveLanInterface>,
        arpTable: Map<String, String>,
        alreadyKnownIps: Set<String> = emptySet()
    ): SubnetScanResult = withContext(Dispatchers.IO) {
        val candidateHosts = LinkedHashSet<String>()
        candidateHosts.addAll(arpTable.keys)
        candidateHosts.addAll(alreadyKnownIps)
        interfaces.forEach { iface ->
            candidateHosts.addAll(iface.enumerateSubnetHosts())
        }

        if (candidateHosts.isEmpty()) {
            return@withContext SubnetScanResult(emptyList(), emptyList())
        }

        DebugLogger.net("SubnetScan", "بدء مسح البصمة لعدد ${candidateHosts.size} عنوان محتمل...")
        val discoveredTvs = mutableListOf<DiscoveredTvCandidate>()
        val discoveredPcs = mutableListOf<DiscoveredPc>()
        val sem = Semaphore(48)

        val hostResults = coroutineScope {
            candidateHosts.map { ip ->
                async {
                    sem.withPermit {
                        probeHost(ip, arpTable[ip].orEmpty())
                    }
                }
            }.awaitAll()
        }

        for ((tvs, pcs) in hostResults) {
            discoveredTvs.addAll(tvs)
            discoveredPcs.addAll(pcs)
        }

        DebugLogger.net(
            "SubnetScan",
            "انتهى مسح الشبكة الفرعية: ${discoveredTvs.size} شاشة | ${discoveredPcs.size} كمبيوتر"
        )
        SubnetScanResult(discoveredTvs, discoveredPcs)
    }

    fun isHostPortReachable(ip: String, port: Int, timeoutMs: Int = 350): Boolean {
        return isTcpPortOpen(ip, port, timeoutMs)
    }

    private fun probeHost(ip: String, macHint: String): Pair<List<DiscoveredTvCandidate>, List<DiscoveredPc>> {
        val openPorts = mutableSetOf<Int>()
        for (port in fingerprintPorts) {
            if (isTcpPortOpen(ip, port, timeoutMs = 220)) {
                openPorts.add(port)
            }
        }
        if (openPorts.isEmpty()) return emptyList<DiscoveredTvCandidate>() to emptyList()

        DebugLogger.net("SubnetScan", "المضيف $ip لديه منافذ مفتوحة: $openPorts")
        val tvs = mutableListOf<DiscoveredTvCandidate>()
        val pcs = mutableListOf<DiscoveredPc>()

        // 1. HallMaster PC Agent (8765)
        if (8765 in openPorts) {
            probePcHealth(ip, 8765)?.let { pcs.add(it) }
        }

        // 2. LG webOS (3000/3001)
        if (3001 in openPorts || 3000 in openPorts) {
            val port = if (3001 in openPorts) 3001 else 3000
            tvs.add(
                DiscoveredTvCandidate(
                    identityKey = macHint.ifBlank { "lg:$ip" },
                    brand = TvBrand.LG_WEBOS,
                    name = "شاشة LG webOS ($ip)",
                    ipAddress = ip,
                    port = port,
                    mac = macHint,
                    source = "port_scan"
                )
            )
        }

        // 3. Samsung Tizen (8001/8002)
        if (8002 in openPorts || 8001 in openPorts) {
            val meta = probeSamsungApiV2(ip)
            val port = if (8002 in openPorts) 8002 else 8001
            val mac = meta?.mac?.ifBlank { macHint } ?: macHint
            tvs.add(
                DiscoveredTvCandidate(
                    identityKey = meta?.id?.ifBlank { mac } ?: mac.ifBlank { "samsung:$ip" },
                    brand = TvBrand.SAMSUNG_TIZEN,
                    name = meta?.name?.ifBlank { "شاشة Samsung ($ip)" } ?: "شاشة Samsung ($ip)",
                    ipAddress = ip,
                    port = port,
                    mac = mac,
                    source = "port_scan"
                )
            )
        }

        // 4. Android TV (6466/6467 or 5555 ADB)
        if (6466 in openPorts || 6467 in openPorts || 5555 in openPorts) {
            val port = if (6466 in openPorts || 6467 in openPorts) 6466 else 5555
            tvs.add(
                DiscoveredTvCandidate(
                    identityKey = macHint.ifBlank { "androidtv:$ip" },
                    brand = TvBrand.ANDROID_TV,
                    name = if (port == 5555) "Android TV ADB ($ip)" else "شاشة Android TV ($ip)",
                    ipAddress = ip,
                    port = port,
                    mac = macHint,
                    source = "port_scan"
                )
            )
        }

        // 5. VIDAA (36669)
        if (36669 in openPorts) {
            tvs.add(
                DiscoveredTvCandidate(
                    identityKey = macHint.ifBlank { "vidaa:$ip" },
                    brand = TvBrand.VIDAA,
                    name = "شاشة VIDAA ($ip)",
                    ipAddress = ip,
                    port = 36669,
                    mac = macHint,
                    source = "port_scan"
                )
            )
        }

        // 5b. Roku TV (8060 -> verified ECP device-info XML)
        if (8060 in openPorts) {
            val rokuName = probeRokuName(ip)
            if (rokuName != null) {
                tvs.add(
                    DiscoveredTvCandidate(
                        identityKey = macHint.ifBlank { "roku:$ip" },
                        brand = TvBrand.ROKU,
                        name = rokuName,
                        ipAddress = ip,
                        port = 8060,
                        mac = macHint,
                        source = "port_scan"
                    )
                )
            }
        }

        // 5c. Philips JointSpace (1925 -> verified JointSpace /system JSON)
        if (1925 in openPorts) {
            val philipsName = probePhilipsSystem(ip)
            if (philipsName != null) {
                tvs.add(
                    DiscoveredTvCandidate(
                        identityKey = macHint.ifBlank { "philips:$ip" },
                        brand = TvBrand.PHILIPS_JOINTSPACE,
                        name = philipsName,
                        ipAddress = ip,
                        port = 1925,
                        mac = macHint,
                        source = "port_scan"
                    )
                )
            }
        }

        // 6. Sony Bravia (80 -> verified /sony/system RPC)
        if (80 in openPorts) {
            val sonyInfo = probeSonySystem(ip, 80)
            if (sonyInfo != null) {
                tvs.add(
                    DiscoveredTvCandidate(
                        identityKey = sonyInfo.mac.ifBlank { macHint.ifBlank { "sony:$ip" } },
                        brand = TvBrand.SONY_BRAVIA,
                        name = sonyInfo.name.ifBlank { "شاشة Sony Bravia ($ip)" },
                        ipAddress = ip,
                        port = 80,
                        mac = sonyInfo.mac.ifBlank { macHint },
                        source = "port_scan"
                    )
                )
            }
        }

        return tvs to pcs
    }

    private fun isTcpPortOpen(ip: String, port: Int, timeoutMs: Int): Boolean {
        return try {
            Socket().use { socket ->
                LanTlsSupport.bindToLocalLanIfApplicable(socket, ip)
                socket.connect(InetSocketAddress(ip, port), timeoutMs)
                true
            }
        } catch (_: Exception) {
            false
        }
    }

    private fun probePcHealth(ip: String, port: Int): DiscoveredPc? {
        return runCatching {
            val req = Request.Builder().url("http://$ip:$port/health").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val json = JSONObject(resp.body?.string().orEmpty())
                val deviceId = json.optString("device_id")
                if (deviceId.isBlank()) return@runCatching null
                DiscoveredPc(
                    deviceId = deviceId,
                    mac = json.optString("mac", ""),
                    hostname = json.optString("hostname", "Windows PC"),
                    displayName = json.optString("display_name", json.optString("hostname", "Windows PC")),
                    ipAddress = ip,
                    httpPort = json.optInt("http_port", PcProtocol.DEFAULT_HTTP_PORT),
                    btAvailable = json.optBoolean("bt_available", false),
                    btAddress = json.optString("bt_address", "").takeUnless { it == "null" } ?: "",
                    dryRun = json.optBoolean("dry_run", false),
                    agentVersion = json.optString("agent_version", "1.0.0")
                )
            }
        }.getOrNull()
    }

    private data class SamsungMeta(val id: String, val name: String, val mac: String)

    private fun probeSamsungApiV2(ip: String): SamsungMeta? {
        return runCatching {
            val req = Request.Builder().url("http://$ip:8001/api/v2/").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val obj = JSONObject(resp.body?.string().orEmpty())
                val dev = obj.optJSONObject("device")
                SamsungMeta(
                    id = obj.optString("id", ""),
                    name = obj.optString("name", dev?.optString("name", "") ?: ""),
                    mac = dev?.optString("wifiMac", "")?.uppercase() ?: ""
                )
            }
        }.getOrNull()
    }

    private fun probeRokuName(ip: String): String? {
        return runCatching {
            val req = Request.Builder().url("http://$ip:8060/query/device-info").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                if (!body.contains("roku", ignoreCase = true) && !body.contains("device-info", ignoreCase = true)) {
                    return@runCatching null
                }
                val startTag = "<friendly-device-name>"
                val endTag = "</friendly-device-name>"
                val extracted = if (body.contains(startTag) && body.contains(endTag)) {
                    body.substringAfter(startTag, "").substringBefore(endTag, "").trim()
                } else {
                    ""
                }
                extracted.ifBlank { "شاشة Roku ($ip)" }
            }
        }.getOrNull()
    }

    private fun probePhilipsSystem(ip: String): String? {
        val urls = listOf("http://$ip:1925/1/system", "http://$ip:1925/6/system")
        for (url in urls) {
            val found = runCatching {
                val req = Request.Builder().url(url).get().build()
                httpClient.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) return@runCatching null
                    val body = resp.body?.string().orEmpty()
                    if (!body.contains("menulanguage", ignoreCase = true) && !body.contains("serialnumber", ignoreCase = true)) {
                        return@runCatching null
                    }
                    val obj = JSONObject(body)
                    obj.optString("name", "").trim().ifBlank { "شاشة Philips ($ip)" }
                }
            }.getOrNull()
            if (found != null) return found
        }
        return null
    }

    private data class SonyMeta(val name: String, val mac: String)

    private fun probeSonySystem(ip: String, port: Int): SonyMeta? {
        return runCatching {
            val payload = """{"method":"getSystemInformation","params":[],"id":1,"version":"1.0"}"""
            val req = Request.Builder()
                .url("http://$ip:$port/sony/system")
                .header("X-Auth-PSK", "0000")
                .post(payload.toRequestBody(jsonMedia))
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (resp.code == 403) {
                    return@runCatching SonyMeta(name = "شاشة Sony Bravia ($ip)", mac = "")
                }
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                if (!body.contains("result")) return@runCatching null
                val obj = JSONObject(body)
                val info = obj.optJSONArray("result")?.optJSONObject(0)
                SonyMeta(
                    name = info?.optString("name", "")?.ifBlank { info.optString("model", "") } ?: "",
                    mac = info?.optString("macAddr", "")?.uppercase() ?: ""
                )
            }
        }.getOrNull()
    }
}
