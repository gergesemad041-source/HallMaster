package com.hallmaster.app.tv.drivers

import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.LanTlsSupport
import com.hallmaster.app.tv.PairingRequirement
import com.hallmaster.app.tv.TvCommandResult
import com.hallmaster.app.tv.TvDriver
import com.hallmaster.app.tv.TvInputOption
import com.hallmaster.app.tv.TvPairingVault
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume

/**
 * Hardened LG webOS SSAP driver (wss://3001 + ws://3000) engineered for strict Pair-Once:
 * - Uses standard valid LG webOS manifest permissions (no invalid POWER_OFF flag).
 * - Immediately persists client-key & working port in TvPairingVault the moment "registered" arrives.
 * - Pairing succeeds immediately upon registration (never discards key if input-list fetch fails).
 * - Never spawns a second PROMPT popup on the fallback port once the first port prompted.
 */
class LgWebOsDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.CONFIRM_ON_TV

    private val client = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 4, readTimeoutSec = 30)
    private val seq = AtomicInteger(1)

    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult {
        val regResult = executeSsapSession(
            device = device,
            requestUri = null,
            requestPayload = null,
            timeoutMs = 35_000L,
            isPairing = true,
            onPrompt = {
                onStatusMessage("اضغط (موافق / قبول) على شاشة LG مرة واحدة فقط لإتمام الاقتران الدائم...")
            }
        ) { _, newKey ->
            TvCommandResult(
                ok = true,
                message = "تم الاقتران بشاشة LG بنجاح وحفظ مفتاح الاتصال الدائم",
                updatedToken = newKey
            )
        }

        if (!regResult.ok) return regResult

        // Best-effort input list fetch using the newly saved client-key (never fails pairing!)
        val hydrated = device.copy(pairingToken = regResult.updatedToken ?: device.pairingToken)
        val inputs = runCatching { listInputs(hydrated).getOrNull() }.getOrNull()
        return regResult.copy(fetchedInputs = inputs?.ifEmpty { null })
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult {
        return executeSsapSession(device, "ssap://system/turnOff", null) { _, newKey ->
            TvCommandResult(ok = true, message = "تم إرسال أمر إطفاء شاشة LG", updatedToken = newKey)
        }
    }

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> {
        var parsed: List<TvInputOption> = emptyList()
        val res = executeSsapSession(device, "ssap://tv/getExternalInputList", null) { payload, newKey ->
            parsed = parseInputs(payload)
            TvCommandResult(
                ok = true,
                message = "تم جلب ${parsed.size} مدخل",
                updatedToken = newKey,
                fetchedInputs = parsed
            )
        }
        return if (res.ok) Result.success(parsed) else Result.failure(IllegalStateException(res.message))
    }

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult {
        val normalizedId = normalizeLgInputId(inputId)
        val payload = JSONObject().put("inputId", normalizedId)
        return executeSsapSession(device, "ssap://tv/switchInput", payload) { _, newKey ->
            TvCommandResult(ok = true, message = "تم التبديل إلى $normalizedId", updatedToken = newKey)
        }
    }

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult {
        val payload = JSONObject().put("mute", mute)
        return executeSsapSession(device, "ssap://audio/setMute", payload) { _, newKey ->
            TvCommandResult(ok = true, message = if (mute) "تم كتم الصوت" else "تم إلغاء الكتم", updatedToken = newKey)
        }
    }

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult {
        val clamped = volume.coerceIn(0, 100)
        val payload = JSONObject().put("volume", clamped)
        return executeSsapSession(device, "ssap://audio/setVolume", payload) { _, newKey ->
            TvCommandResult(ok = true, message = "تم ضبط الصوت على $clamped", updatedToken = newKey)
        }
    }

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult {
        return executeSsapSession(device, "ssap://audio/volumeUp", null) { _, newKey ->
            TvCommandResult(ok = true, message = "تم رفع الصوت", updatedToken = newKey)
        }
    }

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult {
        return executeSsapSession(device, "ssap://audio/volumeDown", null) { _, newKey ->
            TvCommandResult(ok = true, message = "تم خفض الصوت", updatedToken = newKey)
        }
    }

    private data class EndpointCandidate(val url: String, val port: Int)

    private suspend fun executeSsapSession(
        device: TvDeviceEntity,
        requestUri: String?,
        requestPayload: JSONObject?,
        timeoutMs: Long = 10_000L,
        isPairing: Boolean = false,
        onPrompt: () -> Unit = {},
        onSuccess: (responsePayload: JSONObject, updatedClientKey: String?) -> TvCommandResult
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val effectiveKey = device.pairingToken.trim()
            .ifBlank { TvPairingVault.lookupToken(device).orEmpty() }
        val preferredPort = TvPairingVault.lookupPreferredPort(device) ?: device.port

        val endpoints = buildList {
            if (preferredPort == 3000) {
                add(EndpointCandidate("ws://${device.ipAddress}:3000/", 3000))
                add(EndpointCandidate("wss://${device.ipAddress}:3001/", 3001))
            } else {
                val p = if (preferredPort > 0 && preferredPort != 3000) preferredPort else 3001
                add(EndpointCandidate("wss://${device.ipAddress}:$p/", p))
                add(EndpointCandidate("ws://${device.ipAddress}:3000/", 3000))
            }
        }

        DebugLogger.net(
            "LgWebOs",
            "بدء جلسة LG (${device.ipAddress}) [cmd=${requestUri ?: "PAIR"}] savedKey=${if (effectiveKey.isNotBlank()) "YES(${effectiveKey.length})" else "EMPTY"}"
        )

        var lastError = "تعذر الاتصال بشاشة LG"
        for (ep in endpoints) {
            val prompted = AtomicBoolean(false)
            val attempt = trySingleEndpoint(
                device = device,
                endpoint = ep,
                savedClientKey = effectiveKey,
                requestUri = requestUri,
                requestPayload = requestPayload,
                timeoutMs = timeoutMs,
                isPairing = isPairing,
                onPrompt = {
                    prompted.set(true)
                    onPrompt()
                },
                onSuccess = onSuccess
            )
            if (attempt.ok) return@withContext attempt
            lastError = attempt.message
            // If this port already connected and showed PROMPT on TV, do NOT hit the other port!
            if (prompted.get()) {
                return@withContext attempt
            }
            DebugLogger.warn("LgWebOs", "فشل ${ep.url} لـ [${requestUri ?: "PAIR"}]: ${attempt.message}")
        }
        TvCommandResult(ok = false, message = lastError)
    }

    private suspend fun trySingleEndpoint(
        device: TvDeviceEntity,
        endpoint: EndpointCandidate,
        savedClientKey: String,
        requestUri: String?,
        requestPayload: JSONObject?,
        timeoutMs: Long,
        isPairing: Boolean,
        onPrompt: () -> Unit,
        onSuccess: (JSONObject, String?) -> TvCommandResult
    ): TvCommandResult {
        val regId = "reg_${seq.getAndIncrement()}"
        val reqId = "req_${seq.getAndIncrement()}"
        var negotiatedKey: String? = savedClientKey.ifBlank { null }

        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<TvCommandResult> { cont ->
                val wsReq = Request.Builder().url(endpoint.url).build()
                val ws = client.newWebSocket(wsReq, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        DebugLogger.net("LgWebOs", "تم فتح اتصال SSAP مع ${endpoint.url}")
                        val registerMsg = buildRegisterManifest(regId, savedClientKey)
                        webSocket.send(registerMsg.toString())
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        try {
                            val obj = JSONObject(text)
                            val type = obj.optString("type")
                            val id = obj.optString("id")
                            val payload = obj.optJSONObject("payload") ?: JSONObject()

                            when (type) {
                                "response" -> {
                                    if (id == regId && payload.optString("pairingType") == "PROMPT") {
                                        DebugLogger.info("LgWebOs", "الشاشة تطلب تأكيد الاقتران (PROMPT)")
                                        onPrompt()
                                    } else if (id == reqId) {
                                        val rv = payload.optBoolean("returnValue", true)
                                        webSocket.close(1000, "done")
                                        if (cont.isActive) {
                                            if (rv) {
                                                cont.resume(onSuccess(payload, negotiatedKey))
                                            } else {
                                                cont.resume(
                                                    TvCommandResult(
                                                        ok = false,
                                                        message = payload.optString("errorText", "رفضت شاشة LG الأمر"),
                                                        updatedToken = negotiatedKey
                                                    )
                                                )
                                            }
                                        }
                                    }
                                }

                                "registered" -> {
                                    val key = payload.optString("client-key").ifBlank { negotiatedKey }
                                    negotiatedKey = key
                                    if (!key.isNullOrBlank()) {
                                        TvPairingVault.saveToken(device, key)
                                    }
                                    TvPairingVault.savePreferredPort(device, endpoint.port)
                                    DebugLogger.net("LgWebOs", "تم قبول client-key وحفظه دائماً (port=${endpoint.port})")

                                    if (isPairing || requestUri == null) {
                                        webSocket.close(1000, "paired")
                                        if (cont.isActive) {
                                            cont.resume(onSuccess(payload, negotiatedKey))
                                        }
                                        return
                                    }

                                    val cmdFrame = JSONObject().apply {
                                        put("type", "request")
                                        put("id", reqId)
                                        put("uri", requestUri)
                                        if (requestPayload != null) {
                                            put("payload", requestPayload)
                                        }
                                    }
                                    webSocket.send(cmdFrame.toString())
                                }

                                "error" -> {
                                    val errTxt = obj.optString("error", "خطأ SSAP من شاشة LG")
                                    webSocket.close(1000, "error")
                                    if (cont.isActive) {
                                        cont.resume(TvCommandResult(ok = false, message = errTxt, updatedToken = negotiatedKey))
                                    }
                                }
                            }
                        } catch (e: Exception) {
                            DebugLogger.error("LgWebOs", "فشل قراءة رد SSAP", e)
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        runCatching { client.connectionPool.evictAll() }
                        if (cont.isActive) {
                            cont.resume(
                                TvCommandResult(
                                    ok = false,
                                    message = "فشل اتصال LG WebSocket: ${LanTlsSupport.formatNetworkError(t)}"
                                )
                            )
                        }
                    }
                })
                cont.invokeOnCancellation { ws.cancel() }
            }
        }
        return result ?: TvCommandResult(
            ok = false,
            message = "انتهت مهلة انتظار شاشة LG (${endpoint.url})",
            updatedToken = negotiatedKey
        )
    }

    private fun buildRegisterManifest(regId: String, savedClientKey: String): JSONObject {
        // Exact standard LG webOS Connect SDK permissions (removing non-standard POWER_OFF!)
        val permissions = JSONArray(
            listOf(
                "LAUNCH",
                "LAUNCH_WEBAPP",
                "APP_TO_APP",
                "CLOSE",
                "TEST_OPEN",
                "TEST_PROTECTED",
                "CONTROL_AUDIO",
                "CONTROL_DISPLAY",
                "CONTROL_INPUT_JOYSTICK",
                "CONTROL_INPUT_MEDIA_RECORDING",
                "CONTROL_INPUT_MEDIA_PLAYBACK",
                "CONTROL_INPUT_TV",
                "CONTROL_POWER",
                "READ_APP_STATUS",
                "READ_CURRENT_CHANNEL",
                "READ_INPUT_DEVICE_LIST",
                "READ_NETWORK_STATE",
                "READ_RUNNING_APPS",
                "READ_TV_CHANNEL_LIST",
                "WRITE_NOTIFICATION_TOAST",
                "READ_POWER_STATE",
                "READ_COUNTRY_INFO"
            )
        )
        val manifest = JSONObject().apply {
            put("manifestVersion", 1)
            put("appVersion", "1.1")
            put("permissions", permissions)
        }
        val payload = JSONObject().apply {
            put("forcePairing", false)
            put("pairingType", "PROMPT")
            put("manifest", manifest)
            if (savedClientKey.isNotBlank()) {
                put("client-key", savedClientKey)
            }
        }
        return JSONObject().apply {
            put("type", "register")
            put("id", regId)
            put("payload", payload)
        }
    }

    private fun parseInputs(payload: JSONObject): List<TvInputOption> {
        val devices = payload.optJSONArray("devices") ?: return emptyList()
        val list = mutableListOf<TvInputOption>()
        for (i in 0 until devices.length()) {
            val d = devices.optJSONObject(i) ?: continue
            val id = d.optString("id")
            if (id.isBlank()) continue
            val label = d.optString("label", id).ifBlank { id }
            list.add(TvInputOption(id = id, label = label))
        }
        return list
    }

    private fun normalizeLgInputId(raw: String): String {
        val cleaned = raw.trim().uppercase().replace(" ", "_")
        return when (cleaned) {
            "HDMI1", "HDMI_1" -> "HDMI_1"
            "HDMI2", "HDMI_2" -> "HDMI_2"
            "HDMI3", "HDMI_3" -> "HDMI_3"
            "HDMI4", "HDMI_4" -> "HDMI_4"
            "AV", "AV1", "AV_1", "COMPOSITE" -> "AV_1"
            else -> raw.trim()
        }
    }
}
