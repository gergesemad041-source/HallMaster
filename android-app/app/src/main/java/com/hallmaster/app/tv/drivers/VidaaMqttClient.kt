package com.hallmaster.app.tv.drivers

import com.hallmaster.app.tv.LanTlsSupport
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.EOFException
import java.io.OutputStream
import java.net.InetSocketAddress
import javax.net.ssl.SSLSocket

data class MqttMessage(val topic: String, val payload: String)

/**
 * Pure-Kotlin MQTT 3.1.1 over TLS client tailored for Hisense / Toshiba VIDAA TVs (port 36669).
 * Uses LAN trust-all TLS and standard VIDAA credentials without broken external Android Paho services.
 */
class VidaaMqttSession private constructor(
    private val socket: SSLSocket,
    private val input: DataInputStream,
    private val output: OutputStream
) : Closeable {

    private var packetId = 1

    fun subscribe(topicFilter: String) {
        val pid = packetId++
        val body = ByteArrayOutputStream().apply {
            write((pid shr 8) and 0xFF)
            write(pid and 0xFF)
            writeUtf8(this, topicFilter)
            write(0) // QoS 0
        }.toByteArray()

        writePacket(0x82, body)
        // Consume SUBACK (0x90)
        readPacketUntil(expectedType = 9)
    }

    fun publish(topic: String, payload: String) {
        val body = ByteArrayOutputStream().apply {
            writeUtf8(this, topic)
            write(payload.toByteArray(Charsets.UTF_8))
        }.toByteArray()
        writePacket(0x30, body) // PUBLISH QoS 0
    }

    fun readNextPublish(maxPacketsToScan: Int = 6): MqttMessage? {
        repeat(maxPacketsToScan) {
            val pkt = runCatching { readSinglePacket() }.getOrNull() ?: return null
            if (pkt.type == 3) { // PUBLISH
                return parsePublishBody(pkt.body, pkt.flags)
            }
        }
        return null
    }

    fun disconnectQuietly() {
        runCatching {
            output.write(byteArrayOf(0xE0.toByte(), 0x00))
            output.flush()
        }
        close()
    }

    override fun close() {
        runCatching { socket.close() }
    }

    private fun writePacket(headerByte: Int, body: ByteArray) {
        output.write(headerByte)
        output.write(encodeRemainingLength(body.size))
        output.write(body)
        output.flush()
    }

    private data class RawMqttPacket(val type: Int, val flags: Int, val body: ByteArray)

    private fun readSinglePacket(): RawMqttPacket {
        val first = input.read()
        if (first == -1) throw EOFException("MQTT stream closed")
        val type = (first shr 4) and 0x0F
        val flags = first and 0x0F
        val remLen = readRemainingLength(input)
        val body = ByteArray(remLen)
        if (remLen > 0) input.readFully(body)
        return RawMqttPacket(type, flags, body)
    }

    private fun readPacketUntil(expectedType: Int): RawMqttPacket {
        repeat(6) {
            val pkt = readSinglePacket()
            if (pkt.type == expectedType) return pkt
        }
        error("Did not receive expected MQTT packet type $expectedType")
    }

    private fun parsePublishBody(body: ByteArray, flags: Int): MqttMessage {
        if (body.size < 2) return MqttMessage("", "")
        val tLen = ((body[0].toInt() and 0xFF) shl 8) or (body[1].toInt() and 0xFF)
        val topic = String(body, 2, tLen.coerceAtMost(body.size - 2), Charsets.UTF_8)
        var offset = 2 + tLen
        val qos = (flags shr 1) and 0x03
        if (qos > 0 && offset + 2 <= body.size) {
            offset += 2
        }
        val payload = if (offset < body.size) {
            String(body, offset, body.size - offset, Charsets.UTF_8)
        } else {
            ""
        }
        return MqttMessage(topic, payload)
    }

    companion object {
        fun connect(
            host: String,
            port: Int = 36669,
            clientId: String,
            username: String = "hisenseservice",
            password: String = "multimqttservice",
            timeoutMs: Int = 4500
        ): VidaaMqttSession {
            val sslCtx = LanTlsSupport.createTrustAllSslContext()
            val socket = (sslCtx.socketFactory.createSocket() as SSLSocket).apply {
                LanTlsSupport.bindToLocalLanIfApplicable(this, host)
                connect(InetSocketAddress(host, port), timeoutMs)
                soTimeout = timeoutMs
                startHandshake()
            }
            val input = DataInputStream(socket.inputStream)
            val output = socket.outputStream
            val session = VidaaMqttSession(socket, input, output)

            val body = ByteArrayOutputStream().apply {
                writeUtf8(this, "MQTT")
                write(0x04) // MQTT 3.1.1
                write(0xC2) // CleanSession + Username + Password
                write(0x00)
                write(60) // KeepAlive 60s
                writeUtf8(this, clientId)
                writeUtf8(this, username)
                writeUtf8(this, password)
            }.toByteArray()

            session.writePacket(0x10, body)
            val connack = session.readPacketUntil(expectedType = 2)
            val returnCode = connack.body.getOrNull(1)?.toInt() ?: -1
            if (returnCode != 0) {
                session.close()
                error("VIDAA MQTT CONNACK رفض الاتصال (code=$returnCode)")
            }
            return session
        }

        private fun writeUtf8(out: ByteArrayOutputStream, text: String) {
            val b = text.toByteArray(Charsets.UTF_8)
            out.write((b.size shr 8) and 0xFF)
            out.write(b.size and 0xFF)
            out.write(b)
        }

        private fun encodeRemainingLength(length: Int): ByteArray {
            val out = ByteArrayOutputStream()
            var x = length
            do {
                var encoded = x % 128
                x /= 128
                if (x > 0) encoded = encoded or 0x80
                out.write(encoded)
            } while (x > 0)
            return out.toByteArray()
        }

        private fun readRemainingLength(input: DataInputStream): Int {
            var multiplier = 1
            var value = 0
            while (true) {
                val b = input.read()
                if (b == -1) throw EOFException("Truncated MQTT remaining length")
                value += (b and 127) * multiplier
                multiplier *= 128
                if ((b and 128) == 0) return value
            }
        }
    }
}
