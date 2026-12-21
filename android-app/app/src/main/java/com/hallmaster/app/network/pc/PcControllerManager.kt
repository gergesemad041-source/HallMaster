package com.hallmaster.app.network.pc

import com.hallmaster.app.data.db.PcDeviceEntity
import com.hallmaster.app.data.db.PcTransportMode
import com.hallmaster.app.data.repository.HallRepository
import com.hallmaster.app.diagnostics.DebugLogger
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class PcControllerManager(
    private val repository: HallRepository,
    val udpDiscovery: PcUdpDiscovery,
    val lanClient: PcLanClient,
    val bluetoothClient: PcBluetoothClient
) {
    private val _pcTimers = MutableStateFlow<Map<Long, PcTimerSnapshot>>(emptyMap())
    val pcTimers: StateFlow<Map<Long, PcTimerSnapshot>> = _pcTimers.asStateFlow()

    suspend fun sendCommand(
        pc: PcDeviceEntity,
        command: String,
        params: Map<String, Any?> = emptyMap()
    ): PcCommandResult {
        val mode = pc.transportMode()
        val result = when (mode) {
            PcTransportMode.WIFI -> {
                lanClient.sendCommandHttp(pc.ipAddress, pc.httpPort, pc.connectionPin, command, params)
            }
            PcTransportMode.BLUETOOTH -> {
                bluetoothClient.sendCommand(pc.bluetoothAddress, pc.connectionPin, command, params)
            }
            PcTransportMode.AUTO -> {
                val wifiResult = if (pc.ipAddress.isNotBlank()) {
                    lanClient.sendCommandHttp(pc.ipAddress, pc.httpPort, pc.connectionPin, command, params)
                } else {
                    null
                }
                if (wifiResult != null && (wifiResult.ok || wifiResult.errorCode == "UNAUTHORIZED")) {
                    wifiResult
                } else if (pc.bluetoothAddress.isNotBlank()) {
                    DebugLogger.net(
                        "PcManager",
                        "التبديل التلقائي إلى بلوتوث RFCOMM للجهاز ${pc.name} (${pc.bluetoothAddress})"
                    )
                    bluetoothClient.sendCommand(pc.bluetoothAddress, pc.connectionPin, command, params)
                } else {
                    wifiResult ?: PcCommandResult(
                        ok = false,
                        command = command,
                        message = "لا يوجد IP ولا عنوان بلوتوث مضبوط للجهاز ${pc.name}",
                        errorCode = "NO_TRANSPORT"
                    )
                }
            }
        }

        applyResultTelemetry(pc, result)
        return result
    }

    suspend fun refreshStatus(pc: PcDeviceEntity): PcCommandResult {
        return sendCommand(pc, PcProtocol.CMD_STATUS)
    }

    suspend fun refreshAllInHall(hallId: Long): Map<Long, PcCommandResult> = coroutineScope {
        val pcs = repository.getPcs(hallId)
        pcs.map { pc ->
            async { pc.id to refreshStatus(pc) }
        }.awaitAll().toMap()
    }

    private suspend fun applyResultTelemetry(pc: PcDeviceEntity, result: PcCommandResult) {
        if (result.ok) {
            val telemetry = result.telemetry
            if (telemetry != null) {
                repository.updatePcTelemetry(
                    id = pc.id,
                    online = true,
                    blackout = telemetry.blackoutActive,
                    volume = telemetry.volume,
                    muted = telemetry.muted
                )
                updateTimerMap(pc.id, telemetry.timer)
            } else {
                val raw = result.rawData
                val blackout = raw?.optBoolean("blackout_active", pc.blackoutActive) ?: pc.blackoutActive
                val vol = raw?.optInt("volume", pc.volume) ?: pc.volume
                val muted = raw?.optBoolean("muted", pc.muted) ?: pc.muted
                repository.updatePcTelemetry(pc.id, true, blackout, vol, muted)
                result.timer?.let { updateTimerMap(pc.id, it) }
            }
        } else if (result.errorCode != "UNAUTHORIZED") {
            repository.updatePcOnline(pc.id, false)
        }
    }

    private fun updateTimerMap(pcId: Long, timer: PcTimerSnapshot) {
        val mutable = _pcTimers.value.toMutableMap()
        if (timer.active) {
            mutable[pcId] = timer
        } else {
            mutable.remove(pcId)
        }
        _pcTimers.value = mutable
    }
}
