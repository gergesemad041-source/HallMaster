package com.hallmaster.app.tv.drivers

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream

/**
 * Wire-compatible Protobuf encoder/decoder for Android TV Remote Protocol v2
 * (pairingmessage.proto on TLS :6467 & remotemessage.proto on TLS :6466).
 */
object AndroidTvProtoCodec {

    fun encodeVarint(value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        var v = value
        while (true) {
            val b = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v != 0L) {
                out.write(b or 0x80)
            } else {
                out.write(b)
                break
            }
        }
        return out.toByteArray()
    }

    fun fieldVarint(fieldNum: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(encodeVarint(((fieldNum shl 3) or 0).toLong()))
        out.write(encodeVarint(value))
        return out.toByteArray()
    }

    fun fieldBytes(fieldNum: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(encodeVarint(((fieldNum shl 3) or 2).toLong()))
        out.write(encodeVarint(data.size.toLong()))
        out.write(data)
        return out.toByteArray()
    }

    fun fieldString(fieldNum: Int, value: String): ByteArray =
        fieldBytes(fieldNum, value.toByteArray(Charsets.UTF_8))

    fun concat(vararg chunks: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        chunks.forEach { out.write(it) }
        return out.toByteArray()
    }

    fun writeFramed(output: OutputStream, payload: ByteArray) {
        output.write(encodeVarint(payload.size.toLong()))
        output.write(payload)
        output.flush()
    }

    fun readFramed(input: InputStream): ByteArray? {
        var shift = 0
        var length = 0
        while (true) {
            val b = input.read()
            if (b == -1) return null
            length = length or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) break
            shift += 7
            if (shift > 35) throw EOFException("Malformed varint length")
        }
        if (length == 0) return ByteArray(0)
        val buf = ByteArray(length)
        var offset = 0
        while (offset < length) {
            val r = input.read(buf, offset, length - offset)
            if (r == -1) throw EOFException("Truncated protobuf frame")
            offset += r
        }
        return buf
    }

    fun decodeFields(buf: ByteArray): Map<Int, List<Any>> {
        val map = LinkedHashMap<Int, MutableList<Any>>()
        var i = 0
        val n = buf.size
        while (i < n) {
            val (tag, nextIdx) = readVarintFromArray(buf, i)
            i = nextIdx
            val fieldNum = (tag ushr 3).toInt()
            val wireType = (tag and 0x07L).toInt()
            when (wireType) {
                0 -> {
                    val (v, ni) = readVarintFromArray(buf, i)
                    i = ni
                    map.getOrPut(fieldNum) { mutableListOf() }.add(v)
                }
                2 -> {
                    val (lenLong, ni) = readVarintFromArray(buf, i)
                    val len = lenLong.toInt()
                    i = ni
                    val slice = buf.copyOfRange(i, (i + len).coerceAtMost(n))
                    i += len
                    map.getOrPut(fieldNum) { mutableListOf() }.add(slice)
                }
                5 -> i += 4
                1 -> i += 8
                else -> break
            }
        }
        return map
    }

    private fun readVarintFromArray(buf: ByteArray, startIdx: Int): Pair<Long, Int> {
        var idx = startIdx
        var shift = 0
        var result = 0L
        while (idx < buf.size) {
            val b = buf[idx].toInt() and 0xFF
            idx++
            result = result or ((b and 0x7F).toLong() shl shift)
            if ((b and 0x80) == 0) return result to idx
            shift += 7
        }
        throw EOFException("Truncated varint in protobuf buffer")
    }
}
