package com.hallmaster.app.network.cloud

import com.google.gson.Gson
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.UUID
import java.util.concurrent.TimeUnit

data class CloudScheduleState(
    val windowKey: String = "",
    val windowRuns: Int = 0,
    val stepIndex: Int = 0,
    val totalRuns: Int = 0,
    val lastAction: String = "",
    val lastResult: String = ""
)

data class CloudScheduleRule(
    val id: String = "",
    val name: String = "جدول تلقائي",
    val enabled: Boolean = true,
    val scheduleMode: String = "date", // date | date_range | weekdays
    val startDate: String = "",
    val endDate: String = "",
    val weekdays: List<Int> = emptyList(), // 0=Mon..6=Sun
    val startTime: String = "17:00",
    val endTime: String = "19:00",
    val intervalMinutes: Double = 2.0,
    val maxRuns: Int = 0,
    val actionMode: String = "sequence", // sequence | simultaneous
    val actions: List<String> = emptyList(),
    val state: CloudScheduleState = CloudScheduleState()
) {
    fun toWireMap(): Map<String, Any?> = mapOf(
        "id" to id.ifBlank { null },
        "name" to name,
        "enabled" to enabled,
        "schedule_mode" to scheduleMode,
        "start_date" to startDate,
        "end_date" to endDate,
        "weekdays" to weekdays,
        "start_time" to startTime,
        "end_time" to endTime,
        "interval_minutes" to intervalMinutes,
        "max_runs" to maxRuns,
        "action_mode" to actionMode,
        "actions" to actions
    )
}

data class CloudPcRecord(
    val deviceId: String,
    val displayName: String,
    val hostname: String,
    val agentVersion: String,
    val onlineFlag: Boolean,
    val uninstalled: Boolean,
    val lastSeenEpoch: Long,
    val activeSchedulesCount: Int,
    val pendingCommandsCount: Int,
    val schedules: List<CloudScheduleRule>
) {
    val isLiveOnline: Boolean
        get() {
            if (uninstalled || !onlineFlag) return false
            val nowSec = System.currentTimeMillis() / 1000L
            return (nowSec - lastSeenEpoch) <= 95L
        }
}

data class CloudActionResult(
    val ok: Boolean,
    val queuedOffline: Boolean = false,
    val message: String
)

class CloudPcClient {
    private val gson = Gson()
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private fun vaultBase(firebaseUrl: String, vaultKey: String): String {
        val cleanUrl = firebaseUrl.trim().trimEnd('/')
        val cleanKey = vaultKey.trim()
        return "$cleanUrl/vaults/$cleanKey/devices"
    }

    suspend fun fetchDevices(firebaseUrl: String, vaultKey: String): Result<List<CloudPcRecord>> =
        withContext(Dispatchers.IO) {
            runCatching {
                require(firebaseUrl.isNotBlank()) { "رابط Firebase فارغ" }
                require(vaultKey.trim().length >= 24) { "مفتاح الخزنة (Vault Key) يجب أن يكون 24 حرفاً على الأقل" }

                val url = "${vaultBase(firebaseUrl, vaultKey)}.json"
                val req = Request.Builder().url(url).get().build()
                http.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        error("خطأ من السحابة: HTTP ${resp.code}")
                    }
                    val body = resp.body?.string()?.trim().orEmpty()
                    if (body.isEmpty() || body == "null") {
                        return@runCatching emptyList()
                    }
                    val root = JsonParser.parseString(body)
                    if (!root.isJsonObject) return@runCatching emptyList()
                    val obj = root.asJsonObject
                    val list = mutableListOf<CloudPcRecord>()
                    for ((devId, elem) in obj.entrySet()) {
                        if (!elem.isJsonObject) continue
                        list.add(parseDevice(devId, elem.asJsonObject))
                    }
                    list.sortedWith(
                        compareByDescending<CloudPcRecord> { it.isLiveOnline }
                            .thenByDescending { it.lastSeenEpoch }
                            .thenBy { it.displayName.lowercase() }
                    )
                }
            }
        }

    suspend fun sendCommandAndWaitAck(
        firebaseUrl: String,
        vaultKey: String,
        deviceId: String,
        payload: Map<String, Any?>,
        waitSeconds: Int = 12
    ): CloudActionResult = withContext(Dispatchers.IO) {
        try {
            val base = "${vaultBase(firebaseUrl, vaultKey)}/$deviceId"
            val cmdId = "cmd_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
            val jsonBody = gson.toJson(payload).toRequestBody(jsonMedia)

            val putReq = Request.Builder()
                .url("$base/commands/$cmdId.json")
                .put(jsonBody)
                .build()
            http.newCall(putReq).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext CloudActionResult(false, false, "فشل إرسال الأمر للسحابة (HTTP ${resp.code})")
                }
            }

            // Poll for real-time ACK from PC agent
            repeat(waitSeconds) {
                delay(1000L)
                val ackReq = Request.Builder().url("$base/acks/$cmdId.json").get().build()
                http.newCall(ackReq).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val txt = resp.body?.string()?.trim().orEmpty()
                        if (txt.isNotEmpty() && txt != "null") {
                            val ackObj = JsonParser.parseString(txt).asJsonObject
                            val ok = ackObj.get("ok")?.asBoolean ?: false
                            val msg = ackObj.get("message")?.asString ?: if (ok) "تم التنفيذ بنجاح" else "فشل التنفيذ"
                            // Best-effort cleanup of consumed ACK
                            runCatching {
                                http.newCall(Request.Builder().url("$base/acks/$cmdId.json").delete().build())
                                    .execute().close()
                            }
                            return@withContext CloudActionResult(ok = ok, queuedOffline = false, message = msg)
                        }
                    }
                }
            }

            CloudActionResult(
                ok = true,
                queuedOffline = true,
                message = "الجهاز غير متصل حالياً — تم حفظ الأمر بالسحابة وسينفذ فور تشغيل الكمبيوتر."
            )
        } catch (e: Exception) {
            CloudActionResult(false, false, "خطأ في الاتصال بالسحابة: ${e.message ?: "غير معروف"}")
        }
    }

    suspend fun deleteDeviceRecord(firebaseUrl: String, vaultKey: String, deviceId: String): Boolean =
        withContext(Dispatchers.IO) {
            runCatching {
                val url = "${vaultBase(firebaseUrl, vaultKey)}/$deviceId.json"
                http.newCall(Request.Builder().url(url).delete().build()).execute().use { it.isSuccessful }
            }.getOrDefault(false)
        }

    private fun parseDevice(devId: String, node: JsonObject): CloudPcRecord {
        val info = node.get("info")?.takeIf { it.isJsonObject }?.asJsonObject
        val displayName = info.str("display_name").ifBlank { info.str("hostname").ifBlank { devId.take(12) } }
        val hostname = info.str("hostname").ifBlank { displayName }
        val version = info.str("agent_version").ifBlank { "1.1.0" }
        val online = info.bool("online", false)
        val uninstalled = info.bool("uninstalled", false)
        val lastSeen = info.long("last_seen", 0L)

        val schedules = parseSchedules(node.get("schedules"))
        val activeCount = schedules.count { it.enabled }
        val pendingCommands = node.get("commands")?.takeIf { it.isJsonObject }?.asJsonObject?.size() ?: 0

        return CloudPcRecord(
            deviceId = devId,
            displayName = displayName,
            hostname = hostname,
            agentVersion = version,
            onlineFlag = online,
            uninstalled = uninstalled,
            lastSeenEpoch = lastSeen,
            activeSchedulesCount = activeCount,
            pendingCommandsCount = pendingCommands,
            schedules = schedules
        )
    }

    private fun parseSchedules(elem: JsonElement?): List<CloudScheduleRule> {
        if (elem == null || elem.isJsonNull) return emptyList()
        val items = mutableListOf<JsonObject>()
        if (elem.isJsonArray) {
            elem.asJsonArray.forEach { if (it.isJsonObject) items.add(it.asJsonObject) }
        } else if (elem.isJsonObject) {
            elem.asJsonObject.entrySet().forEach { (_, v) -> if (v.isJsonObject) items.add(v.asJsonObject) }
        }
        return items.mapNotNull { o ->
            val id = o.str("id")
            if (id.isBlank()) return@mapNotNull null
            val stObj = o.get("state")?.takeIf { it.isJsonObject }?.asJsonObject
            val wds = mutableListOf<Int>()
            o.get("weekdays")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach {
                runCatching { wds.add(it.asInt) }
            }
            val acts = mutableListOf<String>()
            o.get("actions")?.takeIf { it.isJsonArray }?.asJsonArray?.forEach {
                runCatching { acts.add(it.asString) }
            }
            CloudScheduleRule(
                id = id,
                name = o.str("name").ifBlank { "جدول" },
                enabled = o.bool("enabled", true),
                scheduleMode = o.str("schedule_mode").ifBlank { "date" },
                startDate = o.str("start_date"),
                endDate = o.str("end_date"),
                weekdays = wds,
                startTime = o.str("start_time").ifBlank { "17:00" },
                endTime = o.str("end_time").ifBlank { "19:00" },
                intervalMinutes = o.dbl("interval_minutes", 2.0),
                maxRuns = o.int("max_runs", 0),
                actionMode = o.str("action_mode").ifBlank { "sequence" },
                actions = acts,
                state = CloudScheduleState(
                    windowKey = stObj.str("window_key"),
                    windowRuns = stObj.int("window_runs", 0),
                    stepIndex = stObj.int("step_index", 0),
                    totalRuns = stObj.int("total_runs", 0),
                    lastAction = stObj.str("last_action"),
                    lastResult = stObj.str("last_result")
                )
            )
        }
    }

    private fun JsonObject?.str(k: String): String =
        runCatching { this?.get(k)?.takeIf { !it.isJsonNull }?.asString ?: "" }.getOrDefault("")

    private fun JsonObject?.bool(k: String, def: Boolean): Boolean =
        runCatching { this?.get(k)?.takeIf { !it.isJsonNull }?.asBoolean ?: def }.getOrDefault(def)

    private fun JsonObject?.int(k: String, def: Int): Int =
        runCatching { this?.get(k)?.takeIf { !it.isJsonNull }?.asInt ?: def }.getOrDefault(def)

    private fun JsonObject?.long(k: String, def: Long): Long =
        runCatching { this?.get(k)?.takeIf { !it.isJsonNull }?.asLong ?: def }.getOrDefault(def)

    private fun JsonObject?.dbl(k: String, def: Double): Double =
        runCatching { this?.get(k)?.takeIf { !it.isJsonNull }?.asDouble ?: def }.getOrDefault(def)
}
