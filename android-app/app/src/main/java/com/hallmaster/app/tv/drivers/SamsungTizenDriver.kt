package com.hallmaster.app.tv.drivers

import android.util.Base64
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.LanTlsSupport
import com.hallmaster.app.tv.PairingRequirement
import com.hallmaster.app.tv.TvCommandResult
import com.hallmaster.app.tv.TvDriver
import com.hallmaster.app.tv.TvInputOption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONObject
import kotlin.coroutines.resume

/**
 * Real Samsung Tizen Smart TV driver implementing:
 * - REST info fetch (`GET http://IP:8001/api/v2/`)
 * - WebSocket remote control over `wss://IP:8002` (LAN trust-all TLS) and `ws://IP:8001`
 * - Persistent pairing token saved in Room DB upon `ms.channel.connect`
 */
class SamsungTizenDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.CONFIRM_ON_TV

    private val client = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 4, readTimeoutSec = 25)
    private val encodedAppName: String =
        Base64.encodeToString("HallMaster".toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult = withContext(Dispatchers.IO) {
        onStatusMessage("اضغط \"سماح / Allow\" على شاشة Samsung لإتمام الاقتران...")
        fetchDeviceInfo(device.ipAddress)
        openAndSendKeys(
            device = device,
            keys = emptyList(),
            timeoutMs = 28_000L,
            successMessage = "تم الاقتران بشاشة Samsung وحفظ رمز Token بنجاح"
        )
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult =
        openAndSendKeys(device, listOf("KEY_POWER"), successMessage = "تم إرسال أمر إطفاء شاشة Samsung")

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> =
        Result.success(STANDARD_INPUTS)

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult {
        val key = inputToSamsungKey(inputId)
        return openAndSendKeys(device, listOf(key), successMessage = "تم التبديل إلى $inputId ($key)")
    }

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult =
        openAndSendKeys(device, listOf("KEY_MUTE"), successMessage = "تم تبديل كتم الصوت (Samsung)")

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult {
        // Tizen WebSocket API controls volume via relative KEY_VOLUP/KEY_VOLDOWN pulses
        val key = if (volume <= 0) "KEY_MUTE" else "KEY_VOLUP"
        return openAndSendKeys(device, listOf(key), successMessage = "تم إرسال أمر الصوت إلى شاشة Samsung")
    }

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult =
        openAndSendKeys(device, listOf("KEY_VOLUP"), successMessage = "تم رفع الصوت (Samsung)")

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult =
        openAndSendKeys(device, listOf("KEY_VOLDOWN"), successMessage = "تم خفض الصوت (Samsung)")

    private fun fetchDeviceInfo(ip: String): JSONObject? {
        return runCatching {
            val req = Request.Builder().url("http://$ip:8001/api/v2/").get().build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching null
                val body = resp.body?.string().orEmpty()
                DebugLogger.net("Samsung", "REST /api/v2/ ($ip): $body")
                JSONObject(body)
            }
        }.getOrNull()
    }

    private suspend fun openAndSendKeys(
        device: TvDeviceEntity,
        keys: List<String>,
        timeoutMs: Long = 8000L,
        successMessage: String
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val tokenParam = if (device.pairingToken.isNotBlank()) "&token=${device.pairingToken}" else ""
        val path = "/api/v2/channels/samsung.remote.control?name=$encodedAppName$tokenParam"
        val urls = buildList {
            if (device.port == 8001) {
                add("ws://${device.ipAddress}:8001$path")
                add("wss://${device.ipAddress}:8002$path")
            } else {
                add("wss://${device.ipAddress}:${if (device.port > 0) device.port else 8002}$path")
                add("ws://${device.ipAddress}:8001$path")
            }
        }

        var lastError = "تعذر الاتصال بشاشة Samsung"
        for (url in urls) {
            val res = tryWebSocket(url, device.pairingToken, keys, timeoutMs, successMessage)
            if (res.ok) return@withContext res
            lastError = res.message
            DebugLogger.warn("Samsung", "فشل الاتصال عبر $url: ${res.message}")
        }
        TvCommandResult(ok = false, message = lastError)
    }

    private suspend fun tryWebSocket(
        url: String,
        savedToken: String,
        keys: List<String>,
        timeoutMs: Long,
        successMessage: String
    ): TvCommandResult {
        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<TvCommandResult> { cont ->
                val req = Request.Builder().url(url).build()
                val ws = client.newWebSocket(req, object : WebSocketListener() {
                    override fun onMessage(webSocket: WebSocket, text: String) {
                        try {
                            val obj = JSONObject(text)
                            val event = obj.optString("event")
                            DebugLogger.net("Samsung", "WS Event=$event")

                            if (event == "ms.channel.connect") {
                                val data = obj.optJSONObject("data")
                                val newToken = data?.optString("token")?.ifBlank { null } ?: savedToken.ifBlank { null }
                                for (k in keys) {
                                    val frame = JSONObject().apply {
                                        put("method", "ms.remote.control")
                                        put(
                                            "params",
                                            JSONObject().apply {
                                                put("Cmd", "Click")
                                                put("DataOfCmd", k)
                                                put("Option", "false")
                                                put("TypeOfRemote", "SendRemoteKey")
                                            }
                                        )
                                    }
                                    webSocket.send(frame.toString())
                                    DebugLogger.net("Samsung", "إرسال مفتاح $k إلى Samsung")
                                }
                                webSocket.close(1000, "done")
                                if (cont.isActive) {
                                    cont.resume(
                                        TvCommandResult(
                                            ok = true,
                                            message = successMessage,
                                            updatedToken = newToken
                                        )
                                    )
                                }
                            } else if (event == "ms.channel.unauthorized" || event == "ms.channel.timeOut") {
                                webSocket.close(1000, "unauthorized")
                                if (cont.isActive) {
                                    cont.resume(
                                        TvCommandResult(
                                            ok = false,
                                            message = "رفضت شاشة Samsung الاتصال — اضغط \"اقتران\" ووافق على الشاشة"
                                        )
                                    )
                                }
                            }
                        } catch (e: Exception) {
                            DebugLogger.error("Samsung", "خطأ تحليل رسالة Tizen WS", e)
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (cont.isActive) {
                            cont.resume(TvCommandResult(ok = false, message = "فشل اتصال Samsung WS: ${t.message}"))
                        }
                    }
                })
                cont.invokeOnCancellation { ws.cancel() }
            }
        }
        // Small settle delay when sending commands before returning
        if (result?.ok == true && keys.isNotEmpty()) {
            delay(80)
        }
        return result ?: TvCommandResult(ok = false, message = "انتهت مهلة انتظار شاشة Samsung")
    }

    private fun inputToSamsungKey(inputId: String): String {
        val norm = inputId.trim().uppercase().replace(" ", "").replace("_", "")
        return when (norm) {
            "HDMI1" -> "KEY_HDMI1"
            "HDMI2" -> "KEY_HDMI2"
            "HDMI3" -> "KEY_HDMI3"
            "HDMI4" -> "KEY_HDMI4"
            "AV", "AV1", "COMPOSITE" -> "KEY_AV1"
            "TV" -> "KEY_TV"
            else -> "KEY_SOURCE"
        }
    }

    companion object {
        val STANDARD_INPUTS = listOf(
            TvInputOption("HDMI 1", "HDMI 1"),
            TvInputOption("HDMI 2", "HDMI 2"),
            TvInputOption("HDMI 3", "HDMI 3"),
            TvInputOption("HDMI 4", "HDMI 4"),
            TvInputOption("AV", "AV"),
            TvInputOption("TV", "TV"),
            TvInputOption("SOURCE", "تبديل المصدر (Source)")
        )
    }
}
