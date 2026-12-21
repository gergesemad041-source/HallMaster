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
import org.json.JSONArray
import org.json.JSONObject

/**
 * Real Sony Bravia Smart TV driver speaking HTTP JSON-RPC 1.0:
 * - `/sony/system`    (getSystemInformation, getPowerStatus, setPowerStatus)
 * - `/sony/avContent` (getCurrentExternalInputsStatus, setPlayContent)
 * - `/sony/audio`     (getVolumeInformation, setAudioVolume, setAudioMute)
 * Authenticated via `X-Auth-PSK` header persisted in Room DB.
 */
class SonyBraviaDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.ENTER_PIN

    private val client = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 4, readTimeoutSec = 6)
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    private fun baseUrl(device: TvDeviceEntity): String {
        val port = if (device.port > 0) device.port else 80
        return if (port == 80) "http://${device.ipAddress}" else "http://${device.ipAddress}:$port"
    }

    private fun effectivePsk(device: TvDeviceEntity, overridePin: String? = null): String {
        return overridePin?.trim()?.takeIf { it.isNotBlank() }
            ?: device.pairingToken.trim().takeIf { it.isNotBlank() }
            ?: device.psk.trim().ifBlank { "0000" }
    }

    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val pskToTest = effectivePsk(device, pin)
        if (pin == null) {
            return@withContext TvCommandResult(
                ok = true,
                message = "أدخل مفتاح Pre-Shared Key (PSK) المضبوط في إعدادات شبكة شاشة Sony (الافتراضي: 0000)"
            )
        }
        val sysRes = rpcCall(device, "/sony/system", "getSystemInformation", JSONArray(), pskToTest)
        if (!sysRes.ok) {
            return@withContext TvCommandResult(ok = false, message = sysRes.errorMessage)
        }
        val inputsRes = fetchInputsWithPsk(device, pskToTest)
        DebugLogger.info("SonyBravia", "تم التحقق من PSK لشاشة Sony (${device.name}) بنجاح")
        TvCommandResult(
            ok = true,
            message = "تم ربط شاشة Sony Bravia وحفظ مفتاح PSK بنجاح",
            updatedToken = pskToTest,
            fetchedInputs = inputsRes.getOrNull()
        )
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult = withContext(Dispatchers.IO) {
        val params = JSONArray().put(JSONObject().put("status", false))
        val res = rpcCall(device, "/sony/system", "setPowerStatus", params, effectivePsk(device))
        if (res.ok) TvCommandResult(ok = true, message = "تم إطفاء شاشة Sony Bravia")
        else TvCommandResult(ok = false, message = res.errorMessage)
    }

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> =
        fetchInputsWithPsk(device, effectivePsk(device))

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult =
        withContext(Dispatchers.IO) {
            val uri = resolveSonyInputUri(inputId)
            val params = JSONArray().put(JSONObject().put("uri", uri))
            val res = rpcCall(device, "/sony/avContent", "setPlayContent", params, effectivePsk(device))
            if (res.ok) TvCommandResult(ok = true, message = "تم تبديل Sony إلى $inputId")
            else TvCommandResult(ok = false, message = res.errorMessage)
        }

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult =
        withContext(Dispatchers.IO) {
            val params = JSONArray().put(JSONObject().put("status", mute))
            val res = rpcCall(device, "/sony/audio", "setAudioMute", params, effectivePsk(device))
            if (res.ok) TvCommandResult(ok = true, message = if (mute) "تم كتم الصوت (Sony)" else "تم إلغاء الكتم")
            else TvCommandResult(ok = false, message = res.errorMessage)
        }

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult =
        setAudioVolumeRaw(device, volume.coerceIn(0, 100).toString(), "ضبط الصوت على $volume")

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult =
        setAudioVolumeRaw(device, "+1", "رفع الصوت")

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult =
        setAudioVolumeRaw(device, "-1", "خفض الصوت")

    private suspend fun setAudioVolumeRaw(
        device: TvDeviceEntity,
        volumeSpec: String,
        labelAr: String
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val params = JSONArray().put(
            JSONObject()
                .put("target", "speaker")
                .put("volume", volumeSpec)
        )
        val res = rpcCall(device, "/sony/audio", "setAudioVolume", params, effectivePsk(device))
        if (res.ok) TvCommandResult(ok = true, message = "تم $labelAr (Sony Bravia)")
        else TvCommandResult(ok = false, message = res.errorMessage)
    }

    private suspend fun fetchInputsWithPsk(device: TvDeviceEntity, psk: String): Result<List<TvInputOption>> =
        withContext(Dispatchers.IO) {
            val res = rpcCall(device, "/sony/avContent", "getCurrentExternalInputsStatus", JSONArray(), psk)
            if (!res.ok) return@withContext Result.failure(IllegalStateException(res.errorMessage))
            val list = mutableListOf<TvInputOption>()
            val outer = res.json?.optJSONArray("result")?.optJSONArray(0)
            if (outer != null) {
                for (i in 0 until outer.length()) {
                    val item = outer.optJSONObject(i) ?: continue
                    val uri = item.optString("uri")
                    if (uri.isBlank()) continue
                    val label = item.optString("label").ifBlank { item.optString("title", uri) }
                    list.add(TvInputOption(id = uri, label = label))
                }
            }
            Result.success(if (list.isEmpty()) STANDARD_INPUTS else list)
        }

    private data class RpcOutcome(val ok: Boolean, val json: JSONObject? = null, val errorMessage: String = "")

    private fun rpcCall(
        device: TvDeviceEntity,
        path: String,
        method: String,
        params: JSONArray,
        psk: String
    ): RpcOutcome {
        val url = "${baseUrl(device)}$path"
        val body = JSONObject().apply {
            put("method", method)
            put("params", params)
            put("id", 1)
            put("version", "1.0")
        }.toString()

        val req = Request.Builder()
            .url(url)
            .header("X-Auth-PSK", psk)
            .post(body.toRequestBody(jsonMedia))
            .build()

        return try {
            client.newCall(req).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                DebugLogger.net("SonyBravia", "POST $path [$method] -> HTTP ${resp.code}")
                if (resp.code == 403 || resp.code == 401) {
                    return RpcOutcome(false, errorMessage = "مفتاح PSK غير صحيح (HTTP ${resp.code})")
                }
                if (!resp.isSuccessful) {
                    return RpcOutcome(false, errorMessage = "رد خطأ من شاشة Sony (HTTP ${resp.code})")
                }
                val json = JSONObject(text)
                if (json.has("error")) {
                    return RpcOutcome(false, json, "خطأ Sony JSON-RPC: ${json.opt("error")}")
                }
                RpcOutcome(true, json)
            }
        } catch (e: Exception) {
            DebugLogger.warn("SonyBravia", "فشل اتصال $url [$method]: ${e.message}")
            RpcOutcome(false, errorMessage = "تعذر الاتصال بشاشة Sony: ${e.message}")
        }
    }

    private fun resolveSonyInputUri(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.startsWith("extInput:", ignoreCase = true) || trimmed.startsWith("tv:", ignoreCase = true)) {
            return trimmed
        }
        val norm = trimmed.uppercase().replace(" ", "").replace("_", "")
        return when (norm) {
            "HDMI1" -> "extInput:hdmi?port=1"
            "HDMI2" -> "extInput:hdmi?port=2"
            "HDMI3" -> "extInput:hdmi?port=3"
            "HDMI4" -> "extInput:hdmi?port=4"
            "AV", "AV1", "COMPOSITE" -> "extInput:composite?port=1"
            "TV" -> "tv:dvbt"
            else -> trimmed
        }
    }

    companion object {
        val STANDARD_INPUTS = listOf(
            TvInputOption("extInput:hdmi?port=1", "HDMI 1"),
            TvInputOption("extInput:hdmi?port=2", "HDMI 2"),
            TvInputOption("extInput:hdmi?port=3", "HDMI 3"),
            TvInputOption("extInput:hdmi?port=4", "HDMI 4"),
            TvInputOption("extInput:composite?port=1", "AV")
        )
    }
}
