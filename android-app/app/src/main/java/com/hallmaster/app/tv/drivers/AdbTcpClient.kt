package com.hallmaster.app.tv.drivers

import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.tv.TvCommandResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.DataInputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real ADB-over-TCP binary protocol client (port 5555) for Android TV / Toshiba fallback.
 * Implements 24-byte little-endian ADB framing (CNXN, OPEN, OKAY, WRTE, CLSE).
 */
class AdbTcpClient {
    companion object {
        private const val ADB_CNXN = 0x4E584E43
        private const val ADB_AUTH = 0x48545541
        private const val ADB_OPEN = 0x4E45504F
        private const val ADB_OKAY = 0x59414B4F
        private const val ADB_WRTE = 0x45545257
        private const val ADB_CLSE = 0x45534C43
        private const val ADB_VERSION = 0x01000000
        private const val ADB_MAXDATA = 4096
    }

    suspend fun runShellCommand(ip: String, port: Int = 5555, shellCommand: String): TvCommandResult =
        withContext(Dispatchers.IO) {
            var socket: Socket? = null
            try {
                socket = Socket().apply {
                    com.hallmaster.app.tv.LanTlsSupport.bindToLocalLanIfApplicable(this, ip)
                    connect(InetSocketAddress(ip, port), 3000)
                    soTimeout = 4000
                }
                val input = DataInputStream(socket.getInputStream())
                val output = socket.getOutputStream()

                // 1. Send CNXN handshake
                val banner = "host::features=shell_v2,cmd\u0000".toByteArray(Charsets.UTF_8)
                output.write(packPacket(ADB_CNXN, ADB_VERSION, ADB_MAXDATA, banner))
                output.flush()

                val cnxnResp = readPacket(input)
                if (cnxnResp.command == ADB_AUTH) {
                    return@withContext TvCommandResult(
                        ok = false,
                        message = "شاشة Android TV تطلب الموافقة على تصحيح الشبكة (ADB Authorization) على الشاشة"
                    )
                }
                if (cnxnResp.command != ADB_CNXN) {
                    return@withContext TvCommandResult(
                        ok = false,
                        message = "رد ADB غير متوقع أثناء الاتصال (${cnxnResp.command})"
                    )
                }

                // 2. Open shell stream
                val localId = 1
                val dest = "shell:$shellCommand\u0000".toByteArray(Charsets.UTF_8)
                output.write(packPacket(ADB_OPEN, localId, 0, dest))
                output.flush()

                // 3. Read OKAY / WRTE / CLSE until stream closes
                val outputText = StringBuilder()
                repeat(8) {
                    val pkt = runCatching { readPacket(input) }.getOrNull() ?: return@repeat
                    when (pkt.command) {
                        ADB_OKAY -> Unit
                        ADB_WRTE -> {
                            outputText.append(String(pkt.payload, Charsets.UTF_8))
                            output.write(packPacket(ADB_OKAY, localId, pkt.arg0, ByteArray(0)))
                            output.flush()
                        }
                        ADB_CLSE -> return@repeat
                    }
                }

                DebugLogger.net("AdbTcp", "تم تنفيذ ADB [$shellCommand] على $ip:$port -> ${outputText.toString().trim()}")
                TvCommandResult(ok = true, message = "تم التنفيذ عبر ADB ($shellCommand)")
            } catch (e: Exception) {
                DebugLogger.warn("AdbTcp", "فشل أمر ADB [$shellCommand] على $ip:$port: ${e.message}")
                TvCommandResult(ok = false, message = "فشل اتصال ADB ($ip:$port): ${e.message}")
            } finally {
                runCatching { socket?.close() }
            }
        }

    private fun packPacket(cmd: Int, arg0: Int, arg1: Int, payload: ByteArray): ByteArray {
        var checksum = 0
        for (b in payload) {
            checksum += (b.toInt() and 0xFF)
        }
        val magic = cmd xor -1
        val buf = ByteBuffer.allocate(24 + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        buf.putInt(cmd)
        buf.putInt(arg0)
        buf.putInt(arg1)
        buf.putInt(payload.size)
        buf.putInt(checksum)
        buf.putInt(magic)
        buf.put(payload)
        return buf.array()
    }

    private data class AdbPacket(val command: Int, val arg0: Int, val arg1: Int, val payload: ByteArray)

    private fun readPacket(input: DataInputStream): AdbPacket {
        val header = ByteArray(24)
        input.readFully(header)
        val bb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val cmd = bb.int
        val arg0 = bb.int
        val arg1 = bb.int
        val dataLen = bb.int
        bb.int // checksum
        bb.int // magic
        val payload = if (dataLen > 0) {
            ByteArray(dataLen).also { input.readFully(it) }
        } else {
            ByteArray(0)
        }
        return AdbPacket(cmd, arg0, arg1, payload)
    }
}
