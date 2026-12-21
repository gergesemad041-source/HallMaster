package com.hallmaster.app.network.discovery

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.diagnostics.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Real Android NsdManager mDNS discovery for Android TV / Google TV:
 * - `_androidtvremote2._tcp.`
 * - `_googlecast._tcp.`
 */
class MdnsDiscovery(private val context: Context) {

    @Suppress("DEPRECATION")
    suspend fun discover(timeoutMs: Long = 2400L): List<DiscoveredTvCandidate> = withContext(Dispatchers.IO) {
        val nsdManager = context.getSystemService(Context.NSD_SERVICE) as? NsdManager
            ?: return@withContext emptyList()
        val wifiManager = context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val multicastLock = wifiManager?.createMulticastLock("HallMasterMdnsDiscovery")?.apply {
            setReferenceCounted(true)
            runCatching { acquire() }
        }

        val discovered = ConcurrentHashMap<String, DiscoveredTvCandidate>()
        val listeners = mutableListOf<NsdManager.DiscoveryListener>()
        val serviceTypes = listOf("_androidtvremote2._tcp.", "_googlecast._tcp.")

        for (type in serviceTypes) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    DebugLogger.net("mDNS", "بدء البحث عن $regType")
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    runCatching {
                        nsdManager.resolveService(
                            serviceInfo,
                            object : NsdManager.ResolveListener {
                                override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                                    DebugLogger.warn("mDNS", "فشل حل خدمة ${info.serviceName} (code=$errorCode)")
                                }

                                override fun onServiceResolved(resolved: NsdServiceInfo) {
                                    val ip = resolved.host?.hostAddress ?: return
                                    val attrs = resolved.attributes
                                    val friendly = attrs["fn"]?.decodeToString()?.trim()
                                        ?.ifBlank { null } ?: resolved.serviceName
                                    val macOrId = attrs["bt"]?.decodeToString()?.trim()
                                        ?.ifBlank { null }
                                        ?: attrs["id"]?.decodeToString()?.trim()?.ifBlank { null }
                                        ?: ""
                                    val port = if (type.contains("androidtvremote2") && resolved.port > 0) {
                                        resolved.port
                                    } else {
                                        6466
                                    }
                                    val identity = macOrId.ifBlank { "androidtv:$ip" }
                                    val candidate = DiscoveredTvCandidate(
                                        identityKey = identity,
                                        brand = TvBrand.ANDROID_TV,
                                        name = friendly,
                                        ipAddress = ip,
                                        port = port,
                                        mac = if (macOrId.contains(":")) macOrId.uppercase() else "",
                                        source = "mdns"
                                    )
                                    discovered[ip] = candidate
                                    DebugLogger.net("mDNS", "تم اكتشاف Android TV: $friendly @ $ip:$port (id=$identity)")
                                }
                            }
                        )
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) = Unit
                override fun onDiscoveryStopped(serviceType: String) = Unit
                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    DebugLogger.warn("mDNS", "فشل بدء بحث $serviceType (code=$errorCode)")
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit
            }

            runCatching {
                nsdManager.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
                listeners.add(listener)
            }.onFailure {
                DebugLogger.warn("mDNS", "تعذر تسجيل مستمع mDNS لـ $type: ${it.message}")
            }
        }

        delay(timeoutMs)

        listeners.forEach { l -> runCatching { nsdManager.stopServiceDiscovery(l) } }
        runCatching { if (multicastLock?.isHeld == true) multicastLock.release() }

        discovered.values.toList()
    }
}
