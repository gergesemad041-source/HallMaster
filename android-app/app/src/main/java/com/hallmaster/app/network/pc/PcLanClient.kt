package com.hallmaster.app.network.pc

import com.hallmaster.app.diagnostics.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

class PcLanClient {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient = OkHttpClient.Builder()
        .socketFactory(com.hallmaster.app.tv.LanTlsSupport.lanBoundSocketFactory)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    suspend fun sendCommandHttp(
        ipAddress: String,
        port: Int,
        pin: String,
        command: String,
        params: Map<String, Any?> = emptyMap()
    ): PcCommandResult = withContext(Dispatchers.IO) {
        if (ipAddress.isBlank()) {
            return@withContext PcCommandResult(
                ok = false,
                command = command,
                message = "لا يوجد عنوان IP لهذا الكمبيوتر",
                transportUsed = "wifi",
                errorCode = "NO_IP"
            )
        }

        val url = "http://$ipAddress:$port/api/command"
        val payload = PcProtocol.buildCommandJson(command = command, pin = pin, params = params)
        val req = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(jsonMediaType))
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                val bodyStr = resp.body?.string().orEmpty()
                if (bodyStr.isBlank()) {
                    PcCommandResult(
                        ok = false,
                        command = command,
                        message = "رد فارغ (HTTP ${resp.code})",
                        transportUsed = "wifi",
                        errorCode = "HTTP_${resp.code}"
                    )
                } else {
                    PcResponseParser.parse(bodyStr, "wifi", command)
                }
            }
        } catch (e: Exception) {
            DebugLogger.warn("PcLanClient", "فشل HTTP [$command] -> $ipAddress:$port: ${e.message}")
            PcCommandResult(
                ok = false,
                command = command,
                message = "تعذر الاتصال عبر الشبكة: ${e.message}",
                transportUsed = "wifi",
                errorCode = "NETWORK_ERROR"
            )
        }
    }

    suspend fun sendCommandWebSocket(
        ipAddress: String,
        port: Int,
        pin: String,
        command: String,
        params: Map<String, Any?> = emptyMap(),
        timeoutMs: Long = 4500L
    ): PcCommandResult = withContext(Dispatchers.IO) {
        val url = "ws://$ipAddress:$port/ws"
        val payload = PcProtocol.buildCommandJson(command = command, pin = pin, params = params)

        val result = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<PcCommandResult> { cont ->
                val req = Request.Builder().url(url).build()
                val ws = client.newWebSocket(req, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        webSocket.send(payload)
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        webSocket.close(1000, "done")
                        if (cont.isActive) {
                            cont.resume(PcResponseParser.parse(text, "ws", command))
                        }
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        if (cont.isActive) {
                            cont.resume(
                                PcCommandResult(
                                    ok = false,
                                    command = command,
                                    message = "فشل WebSocket: ${t.message}",
                                    transportUsed = "ws",
                                    errorCode = "WS_ERROR"
                                )
                            )
                        }
                    }
                })
                cont.invokeOnCancellation { ws.cancel() }
            }
        }

        result ?: PcCommandResult(
            ok = false,
            command = command,
            message = "انتهت مهلة WebSocket",
            transportUsed = "ws",
            errorCode = "WS_TIMEOUT"
        )
    }

    suspend fun pingHealth(ipAddress: String, port: Int): Boolean = withContext(Dispatchers.IO) {
        if (ipAddress.isBlank()) return@withContext false
        val req = Request.Builder().url("http://$ipAddress:$port/health").get().build()
        runCatching {
            client.newCall(req).execute().use { it.isSuccessful }
        }.getOrDefault(false)
    }
}
