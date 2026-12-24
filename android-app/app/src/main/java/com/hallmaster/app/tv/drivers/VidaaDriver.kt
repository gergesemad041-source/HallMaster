package com.hallmaster.app.tv.drivers

import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.PairingRequirement
import com.hallmaster.app.tv.TvCommandResult
import com.hallmaster.app.tv.TvDriver
import com.hallmaster.app.tv.TvInputOption
import com.hallmaster.app.tv.TvPairingVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real Toshiba / Hisense VIDAA Smart TV driver speaking RemoteNow MQTT 3.1.1 over TLS (port 36669).
 */
class VidaaDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.ENTER_PIN

    private fun clientIdFor(device: TvDeviceEntity): String {
        val saved = device.pairingToken.trim().ifBlank { TvPairingVault.lookupToken(device).orEmpty() }
        if (saved.startsWith("vidaa_")) return saved
        val seed = device.mac.ifBlank { device.identityKey.ifBlank { device.ipAddress } }
        val hex = Integer.toHexString(seed.hashCode()).padStart(8, '0')
        return "vidaa_hm_$hex"
    }

    private fun portFor(device: TvDeviceEntity): Int =
        if (device.port > 0) device.port else 36669

    /**
     * Triggers authentication prompt on VIDAA TV or submits entered 4-digit PIN.
     */
    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val clientId = clientIdFor(device)
        val cleanPin = pin?.trim().orEmpty()
        try {
            VidaaMqttSession.connect(device.ipAddress, portFor(device), clientId).use { mqtt ->
                mqtt.subscribe("/remoteapp/mobile/$clientId/#")
                if (cleanPin.isBlank()) {
                    // Request TV state to trigger the 4-digit PIN popup on VIDAA screen
                    mqtt.publish("/remoteapp/tv/ui_service/$clientId/actions/gettvstate", "")
                    runCatching { Thread.sleep(80) }
                    mqtt.disconnectQuietly()
                    return@withContext TvCommandResult(
                        ok = true,
                        message = "أدخل رمز PIN الظاهر على شاشة VIDAA"
                    )
                }

                val authPayload = JSONObject().put("authNum", cleanPin).toString()
                mqtt.publish("/remoteapp/tv/ui_service/$clientId/actions/authenticationcode", authPayload)
                val reply = mqtt.readNextPublish()
                runCatching { Thread.sleep(80) }
                mqtt.disconnectQuietly()

                val accepted = reply?.let {
                    runCatching { JSONObject(it.payload).optInt("result", 0) == 1 }.getOrDefault(false)
                } ?: false

                if (accepted) {
                    DebugLogger.info("Vidaa", "تم اقتران شاشة VIDAA (${device.name}) بنجاح (clientId=$clientId)")
                    TvCommandResult(
                        ok = true,
                        message = "تم الاقتران بشاشة VIDAA بنجاح",
                        updatedToken = clientId.also { TvPairingVault.saveToken(device, it) }
                    )
                } else {
                    TvCommandResult(ok = false, message = "رفضت شاشة VIDAA رمز PIN المدخل")
                }
            }
        } catch (e: Exception) {
            DebugLogger.error("Vidaa", "فشل اقتران VIDAA على ${device.ipAddress}:${portFor(device)}", e)
            TvCommandResult(ok = false, message = "فشل اتصال VIDAA MQTTS: ${e.message}")
        }
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult =
        sendKey(device, "KEY_POWER", "إطفاء الشاشة")

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> = withContext(Dispatchers.IO) {
        val clientId = clientIdFor(device)
        runCatching {
            VidaaMqttSession.connect(device.ipAddress, portFor(device), clientId).use { mqtt ->
                mqtt.subscribe("/remoteapp/mobile/$clientId/ui_service/data/sourcelist")
                mqtt.publish("/remoteapp/tv/ui_service/$clientId/actions/sourcelist", "")
                val msg = mqtt.readNextPublish()
                runCatching { Thread.sleep(80) }
                mqtt.disconnectQuietly()
                val arr = JSONArray(msg?.payload ?: "[]")
                val list = mutableListOf<TvInputOption>()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("sourceid")
                    if (id.isBlank()) continue
                    val label = obj.optString("displayname").ifBlank { obj.optString("sourcename", id) }
                    list.add(TvInputOption(id = id, label = label))
                }
                if (list.isEmpty()) DEFAULT_INPUTS else list
            }
        }
    }

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult =
        withContext(Dispatchers.IO) {
            val clientId = clientIdFor(device)
            val normalized = normalizeVidaaSource(inputId)
            val payload = JSONObject()
                .put("sourceid", normalized)
                .put("sourcename", inputId)
                .toString()
            try {
                VidaaMqttSession.connect(device.ipAddress, portFor(device), clientId).use { mqtt ->
                    mqtt.publish("/remoteapp/tv/ui_service/$clientId/actions/changesource", payload)
                    runCatching { Thread.sleep(80) }
                    mqtt.disconnectQuietly()
                }
                DebugLogger.net("Vidaa", "تبديل مدخل ${device.name} إلى $normalized")
                TvCommandResult(ok = true, message = "تم تبديل شاشة VIDAA إلى $normalized")
            } catch (e: Exception) {
                DebugLogger.warn("Vidaa", "فشل تبديل مدخل VIDAA: ${e.message}")
                TvCommandResult(ok = false, message = "فشل تبديل مدخل VIDAA: ${e.message}")
            }
        }

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult =
        sendKey(device, "KEY_MUTE", "كتم الصوت")

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult =
        withContext(Dispatchers.IO) {
            val clientId = clientIdFor(device)
            val clamped = volume.coerceIn(0, 100)
            try {
                VidaaMqttSession.connect(device.ipAddress, portFor(device), clientId).use { mqtt ->
                    mqtt.publish("/remoteapp/tv/platform_service/$clientId/actions/changevolume", clamped.toString())
                    runCatching { Thread.sleep(80) }
                    mqtt.disconnectQuietly()
                }
                TvCommandResult(ok = true, message = "تم ضبط صوت VIDAA على $clamped")
            } catch (e: Exception) {
                TvCommandResult(ok = false, message = "فشل ضبط الصوت على VIDAA: ${e.message}")
            }
        }

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult =
        sendKey(device, "KEY_VOLUMEUP", "رفع الصوت")

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult =
        sendKey(device, "KEY_VOLUMEDOWN", "خفض الصوت")

    private suspend fun sendKey(device: TvDeviceEntity, key: String, labelAr: String): TvCommandResult =
        withContext(Dispatchers.IO) {
            val clientId = clientIdFor(device)
            try {
                VidaaMqttSession.connect(device.ipAddress, portFor(device), clientId).use { mqtt ->
                    mqtt.publish("/remoteapp/tv/remote_service/$clientId/actions/sendkey", key)
                    runCatching { Thread.sleep(80) }
                    mqtt.disconnectQuietly()
                }
                DebugLogger.net("Vidaa", "إرسال مفتاح $key إلى ${device.name} (${device.ipAddress})")
                TvCommandResult(ok = true, message = "تم $labelAr (VIDAA)")
            } catch (e: Exception) {
                DebugLogger.warn("Vidaa", "فشل إرسال $key إلى VIDAA: ${e.message}")
                TvCommandResult(ok = false, message = "فشل اتصال VIDAA: ${e.message}")
            }
        }

    private fun normalizeVidaaSource(raw: String): String {
        val cleaned = raw.trim().uppercase().replace(" ", "").replace("_", "")
        return when (cleaned) {
            "HDMI1" -> "HDMI1"
            "HDMI2" -> "HDMI2"
            "HDMI3" -> "HDMI3"
            "HDMI4" -> "HDMI4"
            "AV", "AV1", "COMPOSITE" -> "AV"
            "TV" -> "TV"
            else -> raw.trim()
        }
    }

    companion object {
        val DEFAULT_INPUTS = listOf(
            TvInputOption("HDMI1", "HDMI 1"),
            TvInputOption("HDMI2", "HDMI 2"),
            TvInputOption("HDMI3", "HDMI 3"),
            TvInputOption("HDMI4", "HDMI 4"),
            TvInputOption("AV", "AV"),
            TvInputOption("TV", "TV")
        )
    }
}
