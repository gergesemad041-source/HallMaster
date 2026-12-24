package com.hallmaster.app.tv.drivers

import android.util.Base64
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.network.discovery.LocalNetworkInterfaces
import com.hallmaster.app.tv.LanTlsSupport
import com.hallmaster.app.tv.PairingRequirement
import com.hallmaster.app.tv.TvCommandResult
import com.hallmaster.app.tv.TvDriver
import com.hallmaster.app.tv.TvInputOption
import com.hallmaster.app.tv.TvPairingVault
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
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.coroutines.resume

/**
 * Samsung Smart TV driver supporting:
 * 1. Tizen Modern (wss://IP:8002 ALWAYS prioritized first so TV issues & honors persistent token — Pair ONCE!)
 * 2. Tizen Early (ws://IP:8001 fallback)
 * 3. Samsung Legacy 2010-2015 TCP binary protocol (port 55000) with constant device ID.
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
        onStatusMessage("اضغط سماح / Allow على شاشة Samsung مرة واحدة فقط لإتمام الاقتران الدائم...")
        if (device.port == 55000) {
            return@withContext sendLegacyKeys(device, emptyList(), "تم الاقتران بشاشة Samsung القديمة بنجاح")
        }
        fetchDeviceInfo(device.ipAddress)
        openAndSendKeys(
            device = device,
            keys = emptyList(),
            timeoutMs = 28_000L,
            successMessage = "تم الاقتران بشاشة Samsung وحفظ رمز Token الدائم بنجاح"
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
        if (device.port == 55000 || device.pairingToken == "legacy_55000") {
            return@withContext sendLegacyKeys(device, keys, successMessage)
        }

        val effectiveToken = device.pairingToken.trim().ifBlank { TvPairingVault.lookupToken(device).orEmpty() }
        val tokenParam = if (effectiveToken.isNotBlank()) "&token=$effectiveToken" else ""
        val path = "/api/v2/channels/samsung.remote.control?name=$encodedAppName$tokenParam"
        // ALWAYS prefer wss://8002 first so Samsung TVs save and honor the persistent token!
        val urls = listOf(
            "wss://${device.ipAddress}:8002$path",
            "ws://${device.ipAddress}:8001$path"
        )

        var lastError = "تعذر الاتصال بشاشة Samsung"
        for (url in urls) {
            val res = tryWebSocket(device, url, effectiveToken, keys, timeoutMs, successMessage)
            if (res.ok) return@withContext res
            lastError = res.message
            DebugLogger.warn("Samsung", "فشل الاتصال عبر $url: ${res.message}")
            // If Samsung TV explicitly responded with unauthorized/timeout, do NOT spawn a 2nd popup on :8001/:55000!
            if (res.message.contains("رفضت شاشة Samsung")) {
                return@withContext res
            }
        }

        // Automatic fallback to Samsung Legacy TCP port 55000 (2010-2015 models)
        val legacyRes = sendLegacyKeys(device, keys, successMessage)
        if (legacyRes.ok) return@withContext legacyRes

        TvCommandResult(ok = false, message = lastError)
    }

    private suspend fun tryWebSocket(
        device: TvDeviceEntity,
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
                                val newToken = data?.optString("token")?.ifBlank { null } ?: obj.optString("token").ifBlank { null } ?: savedToken.ifBlank { null }
                                if (!newToken.isNullOrBlank()) { TvPairingVault.saveToken(device, newToken) }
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
                                if (keys.isNotEmpty()) {
                                    runCatching { Thread.sleep(180) }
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
                                            message = "رفضت شاشة Samsung الاتصال — اضغط (اقتران) ووافق على الشاشة مرة واحدة"
                                        )
                                    )
                                }
                            }
                        } catch (e: Exception) {
                            DebugLogger.error("Samsung", "خطأ تحليل رسالة Tizen WS", e)
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        runCatching { client.connectionPool.evictAll() }
                        if (cont.isActive) {
                            cont.resume(
                                TvCommandResult(
                                    ok = false,
                                    message = "فشل اتصال Samsung WS: ${LanTlsSupport.formatNetworkError(t)}"
                                )
                            )
                        }
                    }
                })
                cont.invokeOnCancellation { ws.cancel() }
            }
        }
        if (result?.ok == true && keys.isNotEmpty()) {
            delay(80)
        }
        return result ?: TvCommandResult(ok = false, message = "انتهت مهلة انتظار شاشة Samsung")
    }

    private fun sendLegacyKeys(
        device: TvDeviceEntity,
        keys: List<String>,
        successMessage: String
    ): TvCommandResult {
        return try {
            val localIp = LocalNetworkInterfaces.findLocalAddressForTarget(device.ipAddress)?.hostAddress ?: "192.168.1.2"
            Socket().use { sock ->
                LanTlsSupport.bindToLocalLanIfApplicable(sock, device.ipAddress)
                sock.connect(InetSocketAddress(device.ipAddress, 55000), 2500)
                sock.soTimeout = 3000
                val out = sock.getOutputStream()

                fun writeLenB64(buf: ByteArrayOutputStream, raw: String) {
                    val b64 = Base64.encodeToString(raw.toByteArray(Charsets.UTF_8), Base64.NO_WRAP).toByteArray(Charsets.UTF_8)
                    buf.write(b64.size and 0xFF)
                    buf.write((b64.size shr 8) and 0xFF)
                    buf.write(b64)
                }

                fun wrapPacket(appString: String, payload: ByteArray): ByteArray {
                    val appBytes = appString.toByteArray(Charsets.UTF_8)
                    val pkt = ByteArrayOutputStream()
                    pkt.write(0x00)
                    pkt.write(appBytes.size and 0xFF)
                    pkt.write((appBytes.size shr 8) and 0xFF)
                    pkt.write(appBytes)
                    pkt.write(payload.size and 0xFF)
                    pkt.write((payload.size shr 8) and 0xFF)
                    pkt.write(payload)
                    return pkt.toByteArray()
                }

                val authPayload = ByteArrayOutputStream().apply {
                    write(0x64)
                    write(0x00)
                    writeLenB64(this, localIp)
                    writeLenB64(this, "HallMaster-Permanent-ID")
                    writeLenB64(this, "HallMaster")
                }.toByteArray()
                out.write(wrapPacket("iphone.iapp.samsung", authPayload))
                out.flush()
                Thread.sleep(120)

                for (k in keys) {
                    val keyPayload = ByteArrayOutputStream().apply {
                        write(0x00); write(0x00); write(0x00)
                        writeLenB64(this, k)
                    }.toByteArray()
                    out.write(wrapPacket("iphone.iapp.samsung", keyPayload))
                    out.flush()
                    Thread.sleep(80)
                }
            }
            TvCommandResult(ok = true, message = successMessage, updatedToken = "legacy_55000")
        } catch (e: Exception) {
            TvCommandResult(ok = false, message = "فشل اتصال Samsung Legacy (55000): ${e.message}")
        }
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
