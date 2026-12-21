package com.hallmaster.app.network.pc

import org.json.JSONObject
import java.util.UUID

object PcProtocol {
    const val DEFAULT_HTTP_PORT = 8765
    const val DEFAULT_DISCOVERY_PORT = 8766
    const val DISCOVERY_REQUEST_MAGIC = "HALLMASTER_DISCOVER"
    const val DISCOVERY_RESPONSE_TYPE = "HALLMASTER_AGENT"

    // Must match HallMasterService bt_server.py BLUETOOTH_SERVICE_UUID
    const val BLUETOOTH_SERVICE_UUID_STRING = "8a7c3e10-5b42-4d91-9f3a-2c1e8b4d6a01"
    val BLUETOOTH_SERVICE_UUID: UUID = UUID.fromString(BLUETOOTH_SERVICE_UUID_STRING)

    const val CMD_SHUTDOWN = "shutdown"
    const val CMD_RESTART = "restart"
    const val CMD_SLEEP = "sleep"
    const val CMD_LOCK = "lock"
    const val CMD_CANCEL_TIMER = "cancel_timer"
    const val CMD_VOLUME_UP = "volume_up"
    const val CMD_VOLUME_DOWN = "volume_down"
    const val CMD_VOLUME_MUTE = "volume_mute"
    const val CMD_SET_VOLUME = "set_volume"
    const val CMD_MEDIA_PLAY_PAUSE = "media_play_pause"
    const val CMD_SLIDE_NEXT = "slide_next"
    const val CMD_SLIDE_PREV = "slide_prev"
    const val CMD_BLACKOUT_TOGGLE = "blackout_toggle"
    const val CMD_STATUS = "status"

    fun buildCommandJson(
        command: String,
        pin: String,
        params: Map<String, Any?> = emptyMap(),
        requestId: String = UUID.randomUUID().toString()
    ): String {
        val root = JSONObject()
        root.put("command", command)
        root.put("pin", pin)
        root.put("request_id", requestId)
        if (params.isNotEmpty()) {
            val paramsObj = JSONObject()
            params.forEach { (k, v) ->
                if (v != null) paramsObj.put(k, v)
            }
            root.put("params", paramsObj)
        }
        return root.toString()
    }
}

data class DiscoveredPc(
    val deviceId: String,
    val mac: String,
    val hostname: String,
    val displayName: String,
    val ipAddress: String,
    val httpPort: Int,
    val btAvailable: Boolean,
    val btAddress: String,
    val dryRun: Boolean,
    val agentVersion: String
)

data class PcTimerSnapshot(
    val active: Boolean = false,
    val timerType: String? = null, // "shutdown" | "restart"
    val totalSeconds: Int = 0,
    val remainingSeconds: Int = 0,
    val targetEpoch: Long? = null,
    val dryRun: Boolean = false
)

data class PcStatusTelemetry(
    val deviceId: String,
    val displayName: String,
    val blackoutActive: Boolean,
    val volume: Int,
    val muted: Boolean,
    val trayConnected: Boolean,
    val dryRun: Boolean,
    val btAvailable: Boolean,
    val timer: PcTimerSnapshot
)

data class PcCommandResult(
    val ok: Boolean,
    val command: String,
    val message: String,
    val transportUsed: String = "wifi",
    val errorCode: String? = null,
    val rawData: JSONObject? = null,
    val telemetry: PcStatusTelemetry? = null,
    val timer: PcTimerSnapshot? = null
)

object PcResponseParser {
    fun parse(jsonText: String, transport: String, fallbackCommand: String): PcCommandResult {
        return try {
            val obj = JSONObject(jsonText)
            val ok = obj.optBoolean("ok", false)
            val command = obj.optString("command", fallbackCommand)
            val message = obj.optString("message", if (ok) "تم التنفيذ" else "فشل التنفيذ")
            val errorCode = obj.optString("error_code").ifBlank { null }
            val data = obj.optJSONObject("data")

            val timerObj = data?.optJSONObject("timer")
            val timer = timerObj?.let { parseTimer(it) }

            val telemetry = if (command == PcProtocol.CMD_STATUS && data != null) {
                PcStatusTelemetry(
                    deviceId = data.optString("device_id", ""),
                    displayName = data.optString("display_name", ""),
                    blackoutActive = data.optBoolean("blackout_active", false),
                    volume = data.optInt("volume", 50),
                    muted = data.optBoolean("muted", false),
                    trayConnected = data.optBoolean("tray_connected", false),
                    dryRun = data.optBoolean("dry_run", false),
                    btAvailable = data.optJSONObject("bluetooth")?.optBoolean("available", false) ?: false,
                    timer = timer ?: PcTimerSnapshot()
                )
            } else {
                null
            }

            PcCommandResult(
                ok = ok,
                command = command,
                message = message,
                transportUsed = transport,
                errorCode = errorCode,
                rawData = data,
                telemetry = telemetry,
                timer = timer
            )
        } catch (e: Exception) {
            PcCommandResult(
                ok = false,
                command = fallbackCommand,
                message = "رد غير صالح من الوكيل: ${e.message}",
                transportUsed = transport,
                errorCode = "PARSE_ERROR"
            )
        }
    }

    private fun parseTimer(t: JSONObject): PcTimerSnapshot {
        val active = t.optBoolean("active", false)
        val type = t.optString("timer_type").ifBlank { null }
        val target = if (t.isNull("target_epoch")) null else t.optLong("target_epoch")
        return PcTimerSnapshot(
            active = active,
            timerType = type,
            totalSeconds = t.optInt("total_seconds", 0),
            remainingSeconds = t.optInt("remaining_seconds", 0),
            targetEpoch = target,
            dryRun = t.optBoolean("dry_run", false)
        )
    }
}
