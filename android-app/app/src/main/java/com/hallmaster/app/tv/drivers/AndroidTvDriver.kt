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
import java.io.Closeable
import java.math.BigInteger
import java.net.InetSocketAddress
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLSocket

/**
 * Real Android TV / Google TV driver supporting:
 * 1. Android TV Remote Protocol v2 (Mutual TLS + varint-framed Protobuf on ports 6467 pairing / 6466 remote)
 * 2. Optional ADB-over-TCP fallback (port 5555) for direct keyevents & HDMI switching on Toshiba/generic Android TVs.
 */
class AndroidTvDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.ENTER_PIN

    private val adbClient = AdbTcpClient()
    private val activePairingSessions = ConcurrentHashMap<Long, PairingSession>()

    companion object {
        const val DEFAULT_REMOTE_PORT = 6466
        const val DEFAULT_PAIRING_PORT = 6467
        const val DEFAULT_ADB_PORT = 5555

        const val KEYCODE_VOLUME_UP = 24
        const val KEYCODE_VOLUME_DOWN = 25
        const val KEYCODE_POWER = 26
        const val KEYCODE_VOLUME_MUTE = 164
        const val KEYCODE_TV_INPUT = 178
        const val KEYCODE_SLEEP = 223
        const val KEYCODE_TV_INPUT_HDMI_1 = 243
        const val KEYCODE_TV_INPUT_HDMI_2 = 244
        const val KEYCODE_TV_INPUT_HDMI_3 = 245
        const val KEYCODE_TV_INPUT_HDMI_4 = 246
        const val KEYCODE_TV_INPUT_COMPOSITE_1 = 247

        val STANDARD_INPUTS = listOf(
            TvInputOption("HDMI 1", "HDMI 1"),
            TvInputOption("HDMI 2", "HDMI 2"),
            TvInputOption("HDMI 3", "HDMI 3"),
            TvInputOption("HDMI 4", "HDMI 4"),
            TvInputOption("AV", "AV"),
            TvInputOption("SOURCE", "قائمة المداخل (Source)")
        )
    }

    private class PairingSession(
        val socket: SSLSocket,
        val clientCert: X509Certificate?,
        val serverCert: X509Certificate?
    ) : Closeable {
        override fun close() {
            runCatching { socket.close() }
        }
    }

    /**
     * Step 1 of Android TV Remote v2 pairing: opens TLS :6467 and negotiates PairingRequest ->
     * PairingOption -> PairingConfiguration so the TV displays the 6-character HEX PIN on screen.
     */
    suspend fun initiatePairingPrompt(device: TvDeviceEntity): TvCommandResult = withContext(Dispatchers.IO) {
        activePairingSessions.remove(device.id)?.close()
        try {
            val (sslCtx, clientCert) = LanTlsSupport.createAndroidTvMutualTlsContext()
            val socket = (sslCtx.socketFactory.createSocket() as SSLSocket).apply {
                LanTlsSupport.bindToLocalLanIfApplicable(this, device.ipAddress)
                    connect(InetSocketAddress(device.ipAddress, DEFAULT_PAIRING_PORT), 4000)
                soTimeout = 15_000
                startHandshake()
            }
            val serverCert = runCatching { socket.session.peerCertificates.firstOrNull() as? X509Certificate }.getOrNull()
            val input = socket.inputStream
            val output = socket.outputStream

            // 1. PairingRequest (field 10)
            val reqBody = AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldString(1, "com.hallmaster.app"),
                AndroidTvProtoCodec.fieldString(2, "HallMaster")
            )
            val msg1 = AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldVarint(1, 2),
                AndroidTvProtoCodec.fieldVarint(2, 200),
                AndroidTvProtoCodec.fieldBytes(10, reqBody)
            )
            AndroidTvProtoCodec.writeFramed(output, msg1)
            val ack1 = AndroidTvProtoCodec.readFramed(input)
                ?: error("أغلقت شاشة Android TV اتصال الاقتران بعد PairingRequest")
            val fields1 = AndroidTvProtoCodec.decodeFields(ack1)
            if (11 !in fields1) error("لم يتم استلام PairingRequestAck")

            // 2. PairingOption (field 20: HEXADECIMAL length 6, ROLE_TYPE_INPUT=1)
            val encoding = AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldVarint(1, 3), // ENCODING_TYPE_HEXADECIMAL
                AndroidTvProtoCodec.fieldVarint(2, 6)
            )
            val optBody = AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldBytes(1, encoding),
                AndroidTvProtoCodec.fieldVarint(3, 1) // ROLE_TYPE_INPUT
            )
            val msg2 = AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldVarint(1, 2),
                AndroidTvProtoCodec.fieldVarint(2, 200),
                AndroidTvProtoCodec.fieldBytes(20, optBody)
            )
            AndroidTvProtoCodec.writeFramed(output, msg2)
            val ack2 = AndroidTvProtoCodec.readFramed(input)
                ?: error("أغلقت شاشة Android TV اتصال الاقتران بعد PairingOption")
            if (20 !in AndroidTvProtoCodec.decodeFields(ack2)) error("لم يتم استلام PairingOption من الشاشة")

            // 3. PairingConfiguration (field 30) -> TV displays 6-char HEX PIN on screen!
            val cfgBody = AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldBytes(1, encoding),
                AndroidTvProtoCodec.fieldVarint(2, 1)
            )
            val msg3 = AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldVarint(1, 2),
                AndroidTvProtoCodec.fieldVarint(2, 200),
                AndroidTvProtoCodec.fieldBytes(30, cfgBody)
            )
            AndroidTvProtoCodec.writeFramed(output, msg3)
            val ack3 = AndroidTvProtoCodec.readFramed(input)
                ?: error("أغلقت الشاشة اتصال الاقتران بعد PairingConfiguration")
            if (31 !in AndroidTvProtoCodec.decodeFields(ack3)) error("لم يتم استلام PairingConfigurationAck")

            activePairingSessions[device.id] = PairingSession(socket, clientCert, serverCert)
            DebugLogger.info("AndroidTv", "الشاشة ${device.name} تعرض الآن رمز الاقتران على TLS:6467")
            TvCommandResult(ok = true, message = "أدخل رمز الاقتران الظاهر على شاشة Android TV")
        } catch (e: Exception) {
            DebugLogger.error("AndroidTv", "فشل بدء اقتران Android TV على ${device.ipAddress}:6467", e)
            TvCommandResult(ok = false, message = "فشل بدء الاقتران مع Android TV: ${e.message}")
        }
    }

    /**
     * Step 2 of Android TV Remote v2 pairing: sends PairingSecret derived from mutual TLS certificates
     * + entered 6-char HEX PIN and validates PairingSecretAck (STATUS_OK=200).
     */
    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val cleanPin = pin?.trim()?.uppercase().orEmpty()
        if (cleanPin.isBlank()) {
            return@withContext initiatePairingPrompt(device)
        }

        // If no open pairing session exists yet (e.g., direct PIN entry against simulator), open one first
        var session = activePairingSessions.remove(device.id)
        if (session == null) {
            val init = initiatePairingPrompt(device)
            if (!init.ok) return@withContext init
            session = activePairingSessions.remove(device.id)
                ?: return@withContext TvCommandResult(ok = false, message = "تعذر فتح جلسة الاقتران")
        }

        session.use { s ->
            try {
                val secretBytes = computePairingSecret(cleanPin, s.clientCert, s.serverCert)
                val secretMsg = AndroidTvProtoCodec.concat(
                    AndroidTvProtoCodec.fieldVarint(1, 2),
                    AndroidTvProtoCodec.fieldVarint(2, 200),
                    AndroidTvProtoCodec.fieldBytes(40, AndroidTvProtoCodec.fieldBytes(1, secretBytes))
                )
                AndroidTvProtoCodec.writeFramed(s.socket.outputStream, secretMsg)
                val ackRaw = AndroidTvProtoCodec.readFramed(s.socket.inputStream)
                    ?: error("انقطع الاتصال قبل استلام تأكيد الاقتران")
                val fields = AndroidTvProtoCodec.decodeFields(ackRaw)
                val status = (fields[2]?.firstOrNull() as? Long) ?: 400L
                if (status == 200L && 41 in fields) {
                    DebugLogger.info("AndroidTv", "تم الاقتران بشاشة Android TV (${device.name}) بنجاح!")
                    TvCommandResult(
                        ok = true,
                        message = "تم الاقتران بشاشة Android TV بنجاح",
                        updatedToken = "paired_v2_${System.currentTimeMillis()}"
                    )
                } else {
                    TvCommandResult(ok = false, message = "رمز الاقتران غير صحيح (status=$status)")
                }
            } catch (e: Exception) {
                DebugLogger.error("AndroidTv", "فشل إرسال PairingSecret إلى ${device.ipAddress}", e)
                TvCommandResult(ok = false, message = "فشل إتمام الاقتران: ${e.message}")
            }
        }
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult {
        if (shouldUseAdb(device)) {
            return adbClient.runShellCommand(device.ipAddress, DEFAULT_ADB_PORT, "input keyevent KEYCODE_SLEEP")
        }
        return sendRemoteKey(device, KEYCODE_POWER, "إطفاء الشاشة")
    }

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> {
        return Result.success(STANDARD_INPUTS)
    }

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult {
        val keycode = inputToKeycode(inputId)
        if (shouldUseAdb(device)) {
            return adbClient.runShellCommand(device.ipAddress, DEFAULT_ADB_PORT, "input keyevent $keycode")
        }
        return sendRemoteKey(device, keycode, "تبديل المدخل إلى $inputId")
    }

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult {
        if (shouldUseAdb(device)) {
            return adbClient.runShellCommand(device.ipAddress, DEFAULT_ADB_PORT, "input keyevent KEYCODE_VOLUME_MUTE")
        }
        return sendRemoteKey(device, KEYCODE_VOLUME_MUTE, "كتم الصوت")
    }

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult {
        if (shouldUseAdb(device)) {
            val clamped = volume.coerceIn(0, 100)
            return adbClient.runShellCommand(
                device.ipAddress,
                DEFAULT_ADB_PORT,
                "cmd media_session volume --stream 3 --set $clamped"
            )
        }
        return sendRemoteVolume(device, volume.coerceIn(0, 100))
    }

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult {
        if (shouldUseAdb(device)) {
            return adbClient.runShellCommand(device.ipAddress, DEFAULT_ADB_PORT, "input keyevent KEYCODE_VOLUME_UP")
        }
        return sendRemoteKey(device, KEYCODE_VOLUME_UP, "رفع الصوت")
    }

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult {
        if (shouldUseAdb(device)) {
            return adbClient.runShellCommand(device.ipAddress, DEFAULT_ADB_PORT, "input keyevent KEYCODE_VOLUME_DOWN")
        }
        return sendRemoteKey(device, KEYCODE_VOLUME_DOWN, "خفض الصوت")
    }

    private fun shouldUseAdb(device: TvDeviceEntity): Boolean =
        device.useAdbFallback || device.port == DEFAULT_ADB_PORT

    private suspend fun sendRemoteKey(device: TvDeviceEntity, keycode: Int, labelAr: String): TvCommandResult =
        withContext(Dispatchers.IO) {
            val port = if (device.port > 0 && device.port != DEFAULT_ADB_PORT && device.port != DEFAULT_PAIRING_PORT) device.port else DEFAULT_REMOTE_PORT
            var socket: SSLSocket? = null
            try {
                val (sslCtx, _) = LanTlsSupport.createAndroidTvMutualTlsContext()
                socket = (sslCtx.socketFactory.createSocket() as SSLSocket).apply {
                    LanTlsSupport.bindToLocalLanIfApplicable(this, device.ipAddress)
                    connect(InetSocketAddress(device.ipAddress, port), 3500)
                    soTimeout = 4500
                    startHandshake()
                }
                val input = socket.inputStream
                val output = socket.outputStream

                completeRemoteV2Handshake(input, output)

                // 4. Send RemoteKeyInject (field 10: key_code=1, direction=3 SHORT)
                val keyInject = AndroidTvProtoCodec.fieldBytes(
                    10,
                    AndroidTvProtoCodec.concat(
                        AndroidTvProtoCodec.fieldVarint(1, keycode.toLong()),
                        AndroidTvProtoCodec.fieldVarint(2, 3) // SHORT press
                    )
                )
                AndroidTvProtoCodec.writeFramed(output, keyInject)
                output.flush()
                Thread.sleep(70)

                DebugLogger.net("AndroidTv", "تم إرسال RemoteKeyInject($keycode) إلى ${device.ipAddress}:$port")
                TvCommandResult(ok = true, message = "تم $labelAr (Android TV Remote v2)")
            } catch (e: Exception) {
                DebugLogger.warn("AndroidTv", "فشل Remote v2 على ${device.ipAddress}:$port: ${e.message}")
                TvCommandResult(ok = false, message = "فشل اتصال Android TV ($port): ${e.message}")
            } finally {
                runCatching { socket?.close() }
            }
        }

    private suspend fun sendRemoteVolume(device: TvDeviceEntity, volume: Int): TvCommandResult =
        withContext(Dispatchers.IO) {
            val port = if (device.port > 0 && device.port != DEFAULT_ADB_PORT && device.port != DEFAULT_PAIRING_PORT) device.port else DEFAULT_REMOTE_PORT
            var socket: SSLSocket? = null
            try {
                val (sslCtx, _) = LanTlsSupport.createAndroidTvMutualTlsContext()
                socket = (sslCtx.socketFactory.createSocket() as SSLSocket).apply {
                    LanTlsSupport.bindToLocalLanIfApplicable(this, device.ipAddress)
                    connect(InetSocketAddress(device.ipAddress, port), 3500)
                    soTimeout = 4500
                    startHandshake()
                }
                completeRemoteV2Handshake(socket.inputStream, socket.outputStream)

                val volMsg = AndroidTvProtoCodec.fieldBytes(
                    50,
                    AndroidTvProtoCodec.concat(
                        AndroidTvProtoCodec.fieldVarint(4, 100),
                        AndroidTvProtoCodec.fieldVarint(5, volume.toLong()),
                        AndroidTvProtoCodec.fieldVarint(8, 0)
                    )
                )
                AndroidTvProtoCodec.writeFramed(socket.outputStream, volMsg)
                socket.outputStream.flush()
                Thread.sleep(70)
                TvCommandResult(ok = true, message = "تم ضبط الصوت على $volume")
            } catch (e: Exception) {
                TvCommandResult(ok = false, message = "فشل ضبط الصوت: ${e.message}")
            } finally {
                runCatching { socket?.close() }
            }
        }

    private fun computePairingSecret(
        hexPin: String,
        clientCert: X509Certificate?,
        serverCert: X509Certificate?
    ): ByteArray {
        val cPub = clientCert?.publicKey as? RSAPublicKey
        val sPub = serverCert?.publicKey as? RSAPublicKey
        if (cPub == null || sPub == null || hexPin.length < 4) {
            return hexPin.toByteArray(Charsets.UTF_8)
        }
        return runCatching {
            val md = MessageDigest.getInstance("SHA-256")
            md.update(stripLeadingZero(cPub.modulus))
            md.update(stripLeadingZero(cPub.publicExponent))
            md.update(stripLeadingZero(sPub.modulus))
            md.update(stripLeadingZero(sPub.publicExponent))
            // Per Android TV Remote v2 Polo spec: second part of 6-hex PIN (last 4 hex chars = 2 bytes)
            val suffixHex = if (hexPin.length >= 6) hexPin.substring(2, 6) else hexPin
            md.update(hexToBytes(suffixHex))
            md.digest()
        }.getOrElse { hexPin.toByteArray(Charsets.UTF_8) }
    }

    private fun stripLeadingZero(bi: BigInteger): ByteArray {
        val raw = bi.toByteArray()
        return if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
    }

    private fun hexToBytes(hex: String): ByteArray {
        val clean = if (hex.length % 2 == 0) hex else "0$hex"
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    private fun inputToKeycode(inputId: String): Int {
        val norm = inputId.trim().uppercase().replace("_", " ")
        return when {
            norm.contains("HDMI 1") || norm == "HDMI1" -> KEYCODE_TV_INPUT_HDMI_1
            norm.contains("HDMI 2") || norm == "HDMI2" -> KEYCODE_TV_INPUT_HDMI_2
            norm.contains("HDMI 3") || norm == "HDMI3" -> KEYCODE_TV_INPUT_HDMI_3
            norm.contains("HDMI 4") || norm == "HDMI4" -> KEYCODE_TV_INPUT_HDMI_4
            norm == "AV" || norm.contains("COMPOSITE") -> KEYCODE_TV_INPUT_COMPOSITE_1
            else -> KEYCODE_TV_INPUT
        }
    }

    private fun completeRemoteV2Handshake(input: java.io.InputStream, output: java.io.OutputStream) {
        val devInfo = AndroidTvProtoCodec.concat(
            AndroidTvProtoCodec.fieldString(1, "HallMaster"),
            AndroidTvProtoCodec.fieldString(2, "HallMaster"),
            AndroidTvProtoCodec.fieldVarint(3, 1),
            AndroidTvProtoCodec.fieldString(4, "1.0"),
            AndroidTvProtoCodec.fieldString(5, "com.hallmaster.app"),
            AndroidTvProtoCodec.fieldString(6, "1.1.2")
        )
        val cfgMsg = AndroidTvProtoCodec.fieldBytes(
            1,
            AndroidTvProtoCodec.concat(
                AndroidTvProtoCodec.fieldVarint(1, 622),
                AndroidTvProtoCodec.fieldBytes(2, devInfo)
            )
        )
        val setActive = AndroidTvProtoCodec.fieldBytes(2, AndroidTvProtoCodec.fieldVarint(1, 622))
        var sentConfig = false
        for (step in 0 until 8) {
            val frame = AndroidTvProtoCodec.readFramed(input) ?: break
            val fields = AndroidTvProtoCodec.decodeFields(frame)
            if (8 in fields) {
                val pingBody = fields[8]?.firstOrNull() as? ByteArray ?: ByteArray(0)
                AndroidTvProtoCodec.writeFramed(output, AndroidTvProtoCodec.fieldBytes(9, pingBody))
                output.flush()
            }
            if (1 in fields && !sentConfig) {
                AndroidTvProtoCodec.writeFramed(output, cfgMsg)
                output.flush()
                sentConfig = true
            }
            if (2 in fields) {
                AndroidTvProtoCodec.writeFramed(output, setActive)
                output.flush()
                return
            }
        }
        if (!sentConfig) {
            AndroidTvProtoCodec.writeFramed(output, cfgMsg)
        }
        AndroidTvProtoCodec.writeFramed(output, setActive)
        output.flush()
    }

}
