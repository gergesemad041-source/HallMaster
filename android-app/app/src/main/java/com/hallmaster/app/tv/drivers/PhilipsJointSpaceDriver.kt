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
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

/**
 * Philips Smart TV JointSpace REST API driver (HTTP 1925 v1/v5/v6 + HTTPS 1926 fallback).
 */
class PhilipsJointSpaceDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.NONE

    private val client = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 3, readTimeoutSec = 5)
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val port = if (device.port > 0) device.port else 1925
        val urls = listOf(
            "http://${device.ipAddress}:$port/1/system",
            "http://${device.ipAddress}:$port/6/system",
            "https://${device.ipAddress}:1926/6/system"
        )
        for (url in urls) {
            runCatching {
                val req = Request.Builder().url(url).get().build()
                client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        return@withContext TvCommandResult(
                            ok = true,
                            message = "شاشة Philips متصلة وجاهزة للتحكم",
                            updatedToken = "philips_js_ready",
                            fetchedInputs = STANDARD_INPUTS
                        )
                    }
                }
            }
        }
        TvCommandResult(ok = false, message = "لم تستجب شاشة Philips على JointSpace (1925/1926)")
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult =
        sendKey(device, "Standby", "إطفاء شاشة Philips")

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> =
        Result.success(STANDARD_INPUTS)

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult =
        sendKey(device, "Source", "تبديل مصدر شاشة Philips")

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult =
        sendKey(device, "Mute", "تبديل كتم الصوت (Philips)")

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult =
        sendKey(device, if (volume <= 0) "Mute" else "VolumeUp", "تعديل الصوت (Philips)")

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult =
        sendKey(device, "VolumeUp", "رفع الصوت (Philips)")

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult =
        sendKey(device, "VolumeDown", "خفض الصوت (Philips)")

    private suspend fun sendKey(device: TvDeviceEntity, key: String, labelAr: String): TvCommandResult =
        withContext(Dispatchers.IO) {
            val port = if (device.port > 0) device.port else 1925
            val payload = JSONObject().put("key", key).toString()
            val urls = listOf(
                "http://${device.ipAddress}:$port/1/input/key",
                "http://${device.ipAddress}:$port/6/input/key",
                "https://${device.ipAddress}:1926/6/input/key"
            )
            var lastErr = "تعذر الاتصال بشاشة Philips"
            for (url in urls) {
                try {
                    val req = Request.Builder().url(url).post(payload.toRequestBody(jsonMedia)).build()
                    client.newCall(req).execute().use { resp ->
                        if (resp.isSuccessful) {
                            DebugLogger.net("Philips", "JointSpace $key -> $url")
                            return@withContext TvCommandResult(ok = true, message = "تم $labelAr", updatedToken = "philips_js_ready")
                        }
                        lastErr = "HTTP ${resp.code}"
                    }
                } catch (e: Exception) {
                    lastErr = e.message ?: lastErr
                }
            }
            TvCommandResult(ok = false, message = "فشل أمر Philips ($key): $lastErr")
        }

    companion object {
        val STANDARD_INPUTS = listOf(
            TvInputOption("HDMI 1", "HDMI 1"),
            TvInputOption("HDMI 2", "HDMI 2"),
            TvInputOption("HDMI 3", "HDMI 3"),
            TvInputOption("AV", "AV"),
            TvInputOption("SOURCE", "تبديل المصدر (Source)")
        )
    }
}
