package com.hallmaster.app.network.discovery

import android.content.Context
import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.data.repository.HallRepository
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.network.pc.DiscoveredPc
import com.hallmaster.app.network.pc.PcUdpDiscovery
import com.hallmaster.app.tv.TvPairingVault
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

data class UniversalDiscoverySummary(
    val interfacesFound: Int,
    val discoveredPcs: List<DiscoveredPc>,
    val discoveredTvs: List<DiscoveredTvCandidate>
)

class UniversalDiscoveryEngine(
    context: Context,
    private val repository: HallRepository,
    private val pcUdpDiscovery: PcUdpDiscovery
) {
    private val ssdpDiscovery = SsdpDiscovery(context)
    private val mdnsDiscovery = MdnsDiscovery(context)
    private val subnetScanner = SubnetPortScanner()

    suspend fun discoverAll(hallId: Long, defaultPcPin: String): UniversalDiscoverySummary = coroutineScope {
        val interfaces = LocalNetworkInterfaces.getActiveInterfaces()
        val arpTable = LocalNetworkInterfaces.readArpTable()
        val existingTvs = repository.getTvs(hallId)
        val existingPcs = repository.getPcs(hallId)
        val knownIps = (existingTvs.map { it.ipAddress } + existingPcs.map { it.ipAddress })
            .filter { it.isNotBlank() }
            .toSet()

        DebugLogger.info(
            "UniversalDiscovery",
            "بدء الاكتشاف الشامل على ${interfaces.size} واجهة شبكة (SSDP + mDNS + UDP 8766 + Subnet Fingerprinting)"
        )

        val ssdpJob = async { ssdpDiscovery.discover(interfaces) }
        val mdnsJob = async { mdnsDiscovery.discover() }
        val udpPcJob = async { pcUdpDiscovery.discover() }
        val subnetJob = async { subnetScanner.scan(interfaces, arpTable, knownIps) }

        val ssdpTvs = ssdpJob.await()
        val mdnsTvs = mdnsJob.await()
        val udpPcs = udpPcJob.await()
        val subnetResult = subnetJob.await()

        // 1. Merge PCs and mark any previously saved PC that did not respond as offline
        val mergedPcs = LinkedHashMap<String, DiscoveredPc>()
        (udpPcs + subnetResult.pcs).forEach { pc ->
            mergedPcs[pc.deviceId] = pc
        }
        for (pc in mergedPcs.values) {
            repository.upsertDiscoveredPc(
                hallId = hallId,
                deviceId = pc.deviceId,
                name = pc.displayName,
                mac = pc.mac.ifBlank { arpTable[pc.ipAddress].orEmpty() },
                ipAddress = pc.ipAddress,
                httpPort = pc.httpPort,
                defaultPin = defaultPcPin,
                bluetoothAddress = pc.btAddress
            )
        }
        val onlinePcIds = mergedPcs.keys
        for (pc in existingPcs) {
            if (pc.deviceId !in onlinePcIds && pc.isOnline) {
                repository.updatePcOnline(pc.id, false)
            }
        }

        // 2. Merge TVs intelligently: prefer SSDP/mDNS richer metadata over port-scan fallback
        val mergedTvs = LinkedHashMap<String, DiscoveredTvCandidate>()
        for (cand in subnetResult.tvs) {
            val mac = cand.mac.ifBlank { arpTable[cand.ipAddress].orEmpty() }
            val key = "${cand.brand.name}|${cand.ipAddress}"
            mergedTvs[key] = cand.copy(mac = mac, identityKey = cand.identityKey.ifBlank { mac.ifBlank { key } })
        }
        for (cand in (ssdpTvs + mdnsTvs)) {
            val mac = cand.mac.ifBlank { arpTable[cand.ipAddress].orEmpty() }
            val key = "${cand.brand.name}|${cand.ipAddress}"
            val prev = mergedTvs[key]
            val bestIdentity = cand.identityKey.takeIf { it.isNotBlank() && !it.startsWith("${cand.brand.name}:") }
                ?: mac.ifBlank { prev?.identityKey ?: cand.identityKey }
            mergedTvs[key] = cand.copy(
                mac = mac.ifBlank { prev?.mac.orEmpty() },
                identityKey = bestIdentity
            )
        }

        // 3. Persist discovered TVs while remapping dynamic Hotspot IPs & preserving pairing tokens
        val savedTvs = repository.getTvs(hallId)
        val seenSavedTvIds = HashSet<Long>()
        for (tv in mergedTvs.values) {
            val match = findMatchingSavedTv(savedTvs, tv, seenSavedTvIds)
            val now = System.currentTimeMillis()
            val entity = if (match != null) {
                seenSavedTvIds.add(match.id)
                match.copy(
                    ipAddress = tv.ipAddress,
                    port = if (match.port > 0 && match.brand == tv.brand.name && tv.source == "port_scan") match.port else tv.port,
                    mac = tv.mac.ifBlank { match.mac },
                    identityKey = if (match.identityKey.startsWith("${tv.brand.name}:") && tv.identityKey.isNotBlank()) {
                        tv.identityKey
                    } else {
                        match.identityKey
                    },
                    isOnline = true,
                    lastSeenAt = now
                )
            } else {
                TvDeviceEntity(
                    hallId = hallId,
                    identityKey = tv.identityKey,
                    brand = tv.brand.name,
                    name = tv.name,
                    ipAddress = tv.ipAddress,
                    port = tv.port,
                    mac = tv.mac,
                    isOnline = true,
                    lastSeenAt = now
                )
            }
            val finalEntity = if (entity.pairingToken.isBlank()) {
                val vaulted = TvPairingVault.lookupToken(entity)
                if (!vaulted.isNullOrBlank()) entity.copy(pairingToken = vaulted) else entity
            } else {
                entity
            }
            repository.saveTv(finalEntity)
        }

        // 4. Mark any saved TV that is powered off / did not respond during discovery as OFFLINE!
        for (savedTv in savedTvs) {
            if (savedTv.id !in seenSavedTvIds) {
                val reachableCustom = savedTv.tvBrand() == TvBrand.GENERIC &&
                    savedTv.ipAddress.isNotBlank() &&
                    savedTv.port > 0 &&
                    subnetScanner.isHostPortReachable(savedTv.ipAddress, savedTv.port, 350)
                if (!reachableCustom && savedTv.isOnline) {
                    repository.saveTv(savedTv.copy(isOnline = false))
                }
            }
        }

        DebugLogger.info(
            "UniversalDiscovery",
            "انتهى الاكتشاف الشامل: ${mergedTvs.size} شاشة متصلة | ${mergedPcs.size} كمبيوتر متصل"
        )
        UniversalDiscoverySummary(
            interfacesFound = interfaces.size,
            discoveredPcs = mergedPcs.values.toList(),
            discoveredTvs = mergedTvs.values.toList()
        )
    }

    private fun findMatchingSavedTv(
        saved: List<TvDeviceEntity>,
        cand: DiscoveredTvCandidate,
        alreadyMatchedIds: Set<Long>
    ): TvDeviceEntity? {
        val candidates = saved.filter { it.id !in alreadyMatchedIds }
        // 1. Exact persistent identity (UDN / UUID / MAC)
        candidates.firstOrNull { it.identityKey.equals(cand.identityKey, ignoreCase = true) }?.let { return it }
        // 2. MAC address match across dynamic Hotspot IP changes
        if (cand.mac.isNotBlank()) {
            candidates.firstOrNull { it.mac.equals(cand.mac, ignoreCase = true) && it.brand == cand.brand.name }?.let { return it }
        }
        // 3. Same IP + Brand fallback
        candidates.firstOrNull { it.ipAddress == cand.ipAddress && it.brand == cand.brand.name }?.let { return it }
        // 4. Same non-generic Name + Brand (preserves pairing when moving Router <-> Hotspot without ARP)
        if (!cand.name.contains(cand.ipAddress) && cand.name.isNotBlank()) {
            candidates.firstOrNull { it.name.equals(cand.name, ignoreCase = true) && it.brand == cand.brand.name }?.let { return it }
        }
        // 5. Single already-paired TV of this exact brand in the hall (seamless Hotspot IP migration)
        val pairedOfBrand = candidates.filter { it.brand == cand.brand.name && it.pairingToken.isNotBlank() }
        if (pairedOfBrand.size == 1) {
            return pairedOfBrand.first()
        }
        return null
    }
}
