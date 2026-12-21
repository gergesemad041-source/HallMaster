package com.hallmaster.app.network.pc

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.hallmaster.app.diagnostics.DebugLogger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.ConcurrentHashMap

data class BondedBluetoothDevice(
    val name: String,
    val address: String
)

class PcBluetoothClient(private val context: Context) {
    private val deviceLocks = ConcurrentHashMap<String, Mutex>()

    private fun adapter(): BluetoothAdapter? {
        val manager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
        return manager?.adapter
    }

    fun hasConnectPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    fun isBluetoothEnabled(): Boolean {
        if (!hasConnectPermission()) return false
        return runCatching { adapter()?.isEnabled == true }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun listBondedDevices(): List<BondedBluetoothDevice> {
        if (!hasConnectPermission()) {
            DebugLogger.warn("PcBluetooth", "إذن BLUETOOTH_CONNECT غير ممنوح")
            return emptyList()
        }
        val bt = adapter() ?: return emptyList()
        if (!bt.isEnabled) return emptyList()
        return bt.bondedDevices.orEmpty()
            .map { dev ->
                BondedBluetoothDevice(
                    name = dev.name ?: "جهاز بلوتوث",
                    address = dev.address
                )
            }
            .sortedBy { it.name.lowercase() }
    }

    @SuppressLint("MissingPermission")
    suspend fun sendCommand(
        bluetoothAddress: String,
        pin: String,
        command: String,
        params: Map<String, Any?> = emptyMap()
    ): PcCommandResult = withContext(Dispatchers.IO) {
        if (bluetoothAddress.isBlank()) {
            return@withContext PcCommandResult(
                ok = false,
                command = command,
                message = "لا يوجد عنوان بلوتوث مرتبط بهذا الكمبيوتر",
                transportUsed = "bluetooth",
                errorCode = "NO_BT_ADDRESS"
            )
        }
        if (!hasConnectPermission()) {
            return@withContext PcCommandResult(
                ok = false,
                command = command,
                message = "يرجى منح إذن البلوتوث (BLUETOOTH_CONNECT) أولاً",
                transportUsed = "bluetooth",
                errorCode = "BT_PERMISSION_DENIED"
            )
        }
        val bt = adapter()
        if (bt == null || !bt.isEnabled) {
            return@withContext PcCommandResult(
                ok = false,
                command = command,
                message = "البلوتوث مغلق على الهاتف",
                transportUsed = "bluetooth",
                errorCode = "BT_DISABLED"
            )
        }

        val lock = deviceLocks.computeIfAbsent(bluetoothAddress) { Mutex() }
        lock.withLock {
            var socket: BluetoothSocket? = null
            try {
                val device = bt.getRemoteDevice(bluetoothAddress)
                runCatching { if (bt.isDiscovering) bt.cancelDiscovery() }

                socket = try {
                    device.createRfcommSocketToServiceRecord(PcProtocol.BLUETOOTH_SERVICE_UUID).also {
                        it.connect()
                    }
                } catch (secureErr: Exception) {
                    DebugLogger.warn(
                        "PcBluetooth",
                        "فشل RFCOMM الآمن مع $bluetoothAddress، جاري تجربة Insecure RFCOMM: ${secureErr.message}"
                    )
                    device.createInsecureRfcommSocketToServiceRecord(PcProtocol.BLUETOOTH_SERVICE_UUID).also {
                        it.connect()
                    }
                }

                val payload = PcProtocol.buildCommandJson(command = command, pin = pin, params = params) + "\n"
                socket.outputStream.write(payload.toByteArray(Charsets.UTF_8))
                socket.outputStream.flush()

                val reader = BufferedReader(InputStreamReader(socket.inputStream, Charsets.UTF_8))
                val line = reader.readLine()
                if (line.isNullOrBlank()) {
                    PcCommandResult(
                        ok = false,
                        command = command,
                        message = "انقطع اتصال البلوتوث قبل استلام الرد",
                        transportUsed = "bluetooth",
                        errorCode = "BT_EOF"
                    )
                } else {
                    DebugLogger.net("PcBluetooth", "رد RFCOMM من $bluetoothAddress [$command]: $line")
                    PcResponseParser.parse(line, "bluetooth", command)
                }
            } catch (e: Exception) {
                DebugLogger.error("PcBluetooth", "فشل إرسال [$command] عبر البلوتوث إلى $bluetoothAddress", e)
                PcCommandResult(
                    ok = false,
                    command = command,
                    message = "فشل اتصال البلوتوث RFCOMM: ${e.message}",
                    transportUsed = "bluetooth",
                    errorCode = "BT_CONNECT_ERROR"
                )
            } finally {
                runCatching { socket?.close() }
            }
        }
    }
}
