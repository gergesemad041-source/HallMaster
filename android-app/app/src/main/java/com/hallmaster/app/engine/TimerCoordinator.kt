package com.hallmaster.app.engine

import android.content.Context
import com.hallmaster.app.data.db.PcDeviceEntity
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.network.pc.PcControllerManager
import com.hallmaster.app.network.pc.PcProtocol
import com.hallmaster.app.network.pc.PcTimerSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class LivePcTimerUi(
    val pcId: Long,
    val pcName: String,
    val timerType: String, // "shutdown" | "restart"
    val totalSeconds: Int,
    val remainingSeconds: Int,
    val dryRun: Boolean
)

class TimerCoordinator(
    private val context: Context,
    private val pcManager: PcControllerManager,
    private val retryEngine: RetryRepeatEngine
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _livePcTimers = MutableStateFlow<Map<Long, LivePcTimerUi>>(emptyMap())
    val livePcTimers: StateFlow<Map<Long, LivePcTimerUi>> = _livePcTimers.asStateFlow()

    val tvTimers: StateFlow<List<ActiveTvTimer>> = BackgroundWorkRegistry.tvTimers
    val intervalLoop: StateFlow<ActiveIntervalLoop> = BackgroundWorkRegistry.intervalLoop

    init {
        // Local 1-second smooth countdown tick synced with HallMasterService's silent timer
        scope.launch {
            while (isActive) {
                delay(1000L)
                val current = _livePcTimers.value
                if (current.isNotEmpty()) {
                    val updated = mutableMapOf<Long, LivePcTimerUi>()
                    current.forEach { (id, timer) ->
                        val nextRem = (timer.remainingSeconds - 1).coerceAtLeast(0)
                        if (nextRem > 0) {
                            updated[id] = timer.copy(remainingSeconds = nextRem)
                        }
                    }
                    _livePcTimers.value = updated
                }
            }
        }
    }

    fun syncPcTimerFromTelemetry(pc: PcDeviceEntity, snapshot: PcTimerSnapshot) {
        val current = _livePcTimers.value.toMutableMap()
        if (snapshot.active && snapshot.remainingSeconds > 0) {
            current[pc.id] = LivePcTimerUi(
                pcId = pc.id,
                pcName = pc.name,
                timerType = snapshot.timerType ?: PcProtocol.CMD_SHUTDOWN,
                totalSeconds = snapshot.totalSeconds,
                remainingSeconds = snapshot.remainingSeconds,
                dryRun = snapshot.dryRun
            )
        } else {
            current.remove(pc.id)
        }
        _livePcTimers.value = current
    }

    suspend fun armPcTimers(
        pcs: List<PcDeviceEntity>,
        action: String, // "shutdown" or "restart"
        delaySeconds: Int
    ) {
        val actionAr = if (action == PcProtocol.CMD_RESTART) "إعادة تشغيل صامتة" else "إغلاق صامت"
        val targets = pcs.map { pc ->
            CommandTarget(
                key = "pc:${pc.id}",
                displayName = pc.name
            ) {
                val resp = pcManager.sendCommand(
                    pc,
                    action,
                    mapOf("delay_seconds" to delaySeconds)
                )
                if (resp.ok && resp.timer != null) {
                    syncPcTimerFromTelemetry(pc, resp.timer)
                }
                resp.ok to resp.message
            }
        }
        retryEngine.executeWithAutoRetry("$actionAr (${HallForegroundService.formatSeconds(delaySeconds)})", targets)
    }

    suspend fun cancelPcTimer(pc: PcDeviceEntity) {
        val targets = listOf(
            CommandTarget(key = "pc:${pc.id}", displayName = pc.name) {
                val resp = pcManager.sendCommand(pc, PcProtocol.CMD_CANCEL_TIMER)
                if (resp.ok) {
                    val current = _livePcTimers.value.toMutableMap()
                    current.remove(pc.id)
                    _livePcTimers.value = current
                }
                resp.ok to resp.message
            }
        )
        retryEngine.executeWithAutoRetry("إلغاء تايمر الكمبيوتر", targets)
    }

    fun armTvSilentTimer(tvs: List<TvDeviceEntity>, delaySeconds: Int) {
        if (tvs.isEmpty()) return
        val label = if (tvs.size == 1) "إطفاء ${tvs.first().name}" else "إطفاء ${tvs.size} شاشات"
        DebugLogger.info("TimerCoordinator", "جدولة تايمر صامت للشاشات [$label] بعد ${delaySeconds}ث")
        HallForegroundService.scheduleTvTimer(
            context = context,
            label = label,
            tvIds = tvs.map { it.id },
            delaySeconds = delaySeconds
        )
    }

    fun cancelTvTimer(timerId: String? = null) {
        HallForegroundService.cancelTvTimer(context, timerId)
    }
}
