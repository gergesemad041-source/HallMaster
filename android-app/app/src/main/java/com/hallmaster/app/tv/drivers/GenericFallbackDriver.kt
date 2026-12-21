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

/**
 * Generic fallback driver for unlisted smart TVs supporting:
 * 1. ADB-over-TCP (port 5555) when `useAdbFallback` is enabled or port == 5555
 * 2. Custom HTTP endpoint profile (if `device.psk` holds a base URL / endpoint path)
 * 3. Standard UPnP / DLNA SOAP (RenderingControl SetMute / SetVolume & AVTransport Stop)
 */
class GenericFallbackDriver : TvDriver {
    override val pairingRequirement: PairingRequirement = PairingRequirement.NONE

    private val adbClient = AdbTcpClient()
    private val httpClient = LanTlsSupport.createLanOkHttpClient(connectTimeoutSec = 3, readTimeoutSec = 5)
    private val xmlMedia = "text/xml; charset=utf-8".toMediaType()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    override suspend fun pair(
        device: TvDeviceEntity,
        pin: String?,
        onStatusMessage: (String) -> Unit
    ): TvCommandResult {
        return TvCommandResult(
            ok = true,
            message = "الشاشة جاهزة للتحكم عبر UPnP/HTTP/ADB بدون اقتران مسبق"
        )
    }

    override suspend fun powerOff(device: TvDeviceEntity): TvCommandResult {
        if (device.useAdbFallback || device.port == 5555) {
            return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent KEYCODE_POWER")
        }
        customHttpDispatch(device, "powerOff", null)?.let { return it }
        // UPnP AVTransport Stop fallback, then ADB 5555 attempt
        val upnp = sendUpnpSoap(
            ip = device.ipAddress,
            port = if (device.port > 0) device.port else 80,
            path = "/upnp/control/AVTransport1",
            service = "urn:schemas-upnp-org:service:AVTransport:1",
            action = "Stop",
            innerXml = "<InstanceID>0</InstanceID>"
        )
        if (upnp.ok) return upnp
        return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent KEYCODE_POWER")
    }

    override suspend fun listInputs(device: TvDeviceEntity): Result<List<TvInputOption>> =
        Result.success(
            listOf(
                TvInputOption("HDMI 1", "HDMI 1"),
                TvInputOption("HDMI 2", "HDMI 2"),
                TvInputOption("HDMI 3", "HDMI 3"),
                TvInputOption("HDMI 4", "HDMI 4"),
                TvInputOption("AV", "AV"),
                TvInputOption("TV", "TV")
            )
        )

    override suspend fun switchInput(device: TvDeviceEntity, inputId: String): TvCommandResult {
        if (device.useAdbFallback || device.port == 5555) {
            val key = when (inputId.trim().uppercase().replace(" ", "")) {
                "HDMI1" -> "243"
                "HDMI2" -> "244"
                "HDMI3" -> "245"
                "HDMI4" -> "246"
                "AV" -> "247"
                else -> "178"
            }
            return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent $key")
        }
        customHttpDispatch(device, "switchInput", inputId)?.let { return it }
        return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent 178")
    }

    override suspend fun setMute(device: TvDeviceEntity, mute: Boolean): TvCommandResult {
        if (device.useAdbFallback || device.port == 5555) {
            return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent KEYCODE_VOLUME_MUTE")
        }
        customHttpDispatch(device, "mute", mute.toString())?.let { return it }
        return sendUpnpSoap(
            ip = device.ipAddress,
            port = if (device.port > 0) device.port else 80,
            path = "/upnp/control/RenderingControl1",
            service = "urn:schemas-upnp-org:service:RenderingControl:1",
            action = "SetMute",
            innerXml = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredMute>${if (mute) 1 else 0}</DesiredMute>"
        )
    }

    override suspend fun setVolume(device: TvDeviceEntity, volume: Int): TvCommandResult {
        val clamped = volume.coerceIn(0, 100)
        if (device.useAdbFallback || device.port == 5555) {
            return adbClient.runShellCommand(device.ipAddress, 5555, "cmd media_session volume --stream 3 --set $clamped")
        }
        customHttpDispatch(device, "setVolume", clamped.toString())?.let { return it }
        return sendUpnpSoap(
            ip = device.ipAddress,
            port = if (device.port > 0) device.port else 80,
            path = "/upnp/control/RenderingControl1",
            service = "urn:schemas-upnp-org:service:RenderingControl:1",
            action = "SetVolume",
            innerXml = "<InstanceID>0</InstanceID><Channel>Master</Channel><DesiredVolume>$clamped</DesiredVolume>"
        )
    }

    override suspend fun volumeUp(device: TvDeviceEntity): TvCommandResult {
        if (device.useAdbFallback || device.port == 5555) {
            return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent KEYCODE_VOLUME_UP")
        }
        customHttpDispatch(device, "volumeUp", null)?.let { return it }
        return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent KEYCODE_VOLUME_UP")
    }

    override suspend fun volumeDown(device: TvDeviceEntity): TvCommandResult {
        if (device.useAdbFallback || device.port == 5555) {
            return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent KEYCODE_VOLUME_DOWN")
        }
        customHttpDispatch(device, "volumeDown", null)?.let { return it }
        return adbClient.runShellCommand(device.ipAddress, 5555, "input keyevent KEYCODE_VOLUME_DOWN")
    }

    private suspend fun customHttpDispatch(
        device: TvDeviceEntity,
        command: String,
        value: String?
    ): TvCommandResult? = withContext(Dispatchers.IO) {
        val customBase = device.psk.trim()
        if (!customBase.startsWith("http://") && !customBase.startsWith("https://")) {
            return@withContext null
        }
        val body = """{"command":"$command","value":"${value.orEmpty()}"}"""
        val req = Request.Builder()
            .url(customBase)
            .post(body.toRequestBody(jsonMedia))
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                DebugLogger.net("GenericTv", "Custom HTTP [$command] -> $customBase (HTTP ${resp.code})")
                if (resp.isSuccessful) {
                    TvCommandResult(ok = true, message = "تم إرسال $command عبر HTTP المخصص")
                } else {
                    TvCommandResult(ok = false, message = "رد HTTP غير ناجح (${resp.code})")
                }
            }
        } catch (e: Exception) {
            DebugLogger.warn("GenericTv", "فشل Custom HTTP إلى $customBase: ${e.message}")
            TvCommandResult(ok = false, message = "فشل اتصال HTTP المخصص: ${e.message}")
        }
    }

    private suspend fun sendUpnpSoap(
        ip: String,
        port: Int,
        path: String,
        service: String,
        action: String,
        innerXml: String
    ): TvCommandResult = withContext(Dispatchers.IO) {
        val soap = """<?xml version="1.0" encoding="utf-8"?>
<s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" s:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/">
  <s:Body>
    <u:$action xmlns:u="$service">$innerXml</u:$action>
  </s:Body>
</s:Envelope>"""
        val url = "http://$ip:$port$path"
        val req = Request.Builder()
            .url(url)
            .header("SOAPACTION", "\"$service#$action\"")
            .post(soap.toRequestBody(xmlMedia))
            .build()
        try {
            httpClient.newCall(req).execute().use { resp ->
                DebugLogger.net("GenericTv", "UPnP SOAP $action -> $url (HTTP ${resp.code})")
                if (resp.isSuccessful) {
                    TvCommandResult(ok = true, message = "تم تنفيذ $action عبر UPnP")
                } else {
                    TvCommandResult(ok = false, message = "فشل UPnP SOAP (HTTP ${resp.code})")
                }
            }
        } catch (e: Exception) {
            TvCommandResult(ok = false, message = "تعذر تنفيذ UPnP SOAP: ${e.message}")
        }
    }
}
