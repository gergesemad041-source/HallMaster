package com.hallmaster.app.tv.drivers

import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.LanTlsSupport
import com.hallmaster.app.tv.PairingRequirement
import com.hallmaster.app.tv.TvCommandResult
import com.hallmaster.app.tv.TvDriver
import com.hallmaster.app.tv.TvInputOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Roku TV / Roku OS External Control Protocol (ECP) driver on HTTP port 8060.
 * Zero pairing popup required; works 100% locally over Wi-Fi or offline Hotspot.
 */
class RokuDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.NONE

    private val client = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 3, readTimeoutSec = 5)

    private fun portFor(device: TvDeviceEntity): Int = if (device.port > 0) device.port else 8060

    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult = withContext(Dispatchers.IO) {
        try {
            val req = Request.Builder().url("http://${device.ipAddress}:${portFor(device)}/query/device-info").get().build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    TvCommandResult(
                        ok = true,
                        message = "شاشة Roku متصلة وجاهزة (لا تحتاج اقتران)",
                        updatedToken = "roku_ecp_ready",
                        fetchedInputs = STANDARD_INPUTS
                    )
                } else {
                    TvCommandResult(ok = false, message = "لم تستجب شاشة Roku (HTTP ${resp.code})")
                }
            }
        } catch (e: Exception) {
            TvCommandResult(ok = false, message = "تعذر الاتصال بشاشة Roku: ${e.message}")
        }
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult =
        keypress(device, "PowerOff", "إطفاء شاشة Roku")

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> =
        Result.success(STANDARD_INPUTS)

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult {
        val norm = inputId.trim().uppercase().replace(" ", "").replace("_", "")
        val key = when (norm) {
            "HDMI1" -> "InputHDMI1"
            "HDMI2" -> "InputHDMI2"
            "HDMI3" -> "InputHDMI3"
            "HDMI4" -> "InputHDMI4"
            "AV", "AV1", "COMPOSITE" -> "InputAV1"
            "TV", "TUNER" -> "InputTuner"
            else -> "InputHDMI1"
        }
        return keypress(device, key, "التبديل إلى $inputId")
    }

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult =
        keypress(device, "VolumeMute", "تبديل كتم الصوت (Roku)")

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult =
        keypress(device, if (volume <= 0) "VolumeMute" else "VolumeUp", "تعديل الصوت (Roku)")

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult =
        keypress(device, "VolumeUp", "رفع الصوت (Roku)")

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult =
        keypress(device, "VolumeDown", "خفض الصوت (Roku)")

    private suspend fun keypress(device: TvDeviceEntity, key: String, labelAr: String): TvCommandResult =
        withContext(Dispatchers.IO) {
            try {
                val url = "http://${device.ipAddress}:${portFor(device)}/keypress/$key"
                val req = Request.Builder().url(url).post(ByteArray(0).toRequestBody(null)).build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        DebugLogger.net("Roku", "ECP keypress/$key -> ${device.ipAddress}")
                        TvCommandResult(ok = true, message = "تم $labelAr", updatedToken = "roku_ecp_ready")
                    } else {
                        TvCommandResult(ok = false, message = "فشل أمر Roku ($key): HTTP ${resp.code}")
                    }
                }
            } catch (e: Exception) {
                DebugLogger.warn("Roku", "فشل اتصال Roku (${device.ipAddress}): ${e.message}")
                TvCommandResult(ok = false, message = "فشل اتصال Roku: ${e.message}")
            }
        }

    companion object {
        val STANDARD_INPUTS = listOf(
            TvInputOption("HDMI 1", "HDMI 1"),
            TvInputOption("HDMI 2", "HDMI 2"),
            TvInputOption("HDMI 3", "HDMI 3"),
            TvInputOption("HDMI 4", "HDMI 4"),
            TvInputOption("AV", "AV"),
            TvInputOption("TV", "TV")
        )
    }
}
