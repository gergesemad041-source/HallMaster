package com.hallmaster.app.engine

import com.hallmaster.app.data.prefs.AppSettingsStore
import com.hallmaster.app.diagnostics.DebugLogger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class DeliveryPhase {
    IDLE,
    SENDING,
    RETRYING,
    SUCCESS,
    FAILED
}

data class DeviceBadgeStatus(
    val deviceKey: String, // e.g. "pc:1" or "tv:3"
    val phase: DeliveryPhase,
    val label: String,
    val detail: String = "",
    val updatedAt: Long = System.currentTimeMillis()
)

enum class RepeatMode(val labelAr: String) {
    SINGLE("إرسال مرة واحدة"),
    BURST("تكرار متتابع (Burst)"),
    INTERVAL("تكرار دوري مستمر (Interval)")
}

data class RepeatConfig(
    val mode: RepeatMode = RepeatMode.SINGLE,
    val burstCount: Int = 3,
    val burstIntervalSec: Int = 3,
    val loopIntervalSec: Int = 30
)

data class BurstRunState(
    val active: Boolean = false,
    val actionLabel: String = "",
    val currentIteration: Int = 0,
    val totalIterations: Int = 0
)

data class CommandTarget(
    val key: String,
    val displayName: String,
    val execute: suspend () -> Pair<Boolean, String>
)

class RetryRepeatEngine(private val settingsStore: AppSettingsStore) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var activeBurstJob: Job? = null

    private val _badges = MutableStateFlow<Map<String, DeviceBadgeStatus>>(emptyMap())
    val badges: StateFlow<Map<String, DeviceBadgeStatus>> = _badges.asStateFlow()

    private val _repeatConfig = MutableStateFlow(RepeatConfig())
    val repeatConfig: StateFlow<RepeatConfig> = _repeatConfig.asStateFlow()

    private val _burstState = MutableStateFlow(BurstRunState())
    val burstState: StateFlow<BurstRunState> = _burstState.asStateFlow()

    fun updateRepeatConfig(config: RepeatConfig) {
        _repeatConfig.value = config.copy(
            burstCount = config.burstCount.coerceIn(2, 20),
            burstIntervalSec = config.burstIntervalSec.coerceIn(1, 300),
            loopIntervalSec = config.loopIntervalSec.coerceIn(5, 3600)
        )
    }

    fun clearBadges() {
        _badges.value = emptyMap()
    }

    fun stopBurst() {
        activeBurstJob?.cancel()
        activeBurstJob = null
        _burstState.value = BurstRunState(active = false)
    }

    /**
     * Executes a single wave across all targets concurrently with Smart Auto-Retry
     * (retries ONLY failed targets up to configured attempts with configured delay).
     */
    suspend fun executeWithAutoRetry(
        actionLabel: String,
        targets: List<CommandTarget>
    ): Map<String, Boolean> = coroutineScope {
        if (targets.isEmpty()) return@coroutineScope emptyMap()
        val cfg = settingsStore.settings.value
        val maxAttempts = cfg.retryAttempts.coerceIn(1, 10)
        val delayMs = cfg.retryDelayMs.coerceIn(300L, 10_000L)

        DebugLogger.info(
            "RetryEngine",
            "تنفيذ [$actionLabel] على ${targets.size} جهاز (إعادة المحاولة حتى $maxAttempts مرات بفاصل ${delayMs}ms)"
        )

        val results = targets.map { target ->
            async {
                var succeeded = false
                var lastMsg = ""
                for (attempt in 1..maxAttempts) {
                    setBadge(
                        target.key,
                        if (attempt == 1) DeliveryPhase.SENDING else DeliveryPhase.RETRYING,
                        if (attempt == 1) "جاري الإرسال..." else "إعادة المحاولة ($attempt/$maxAttempts)...",
                        actionLabel
                    )
                    val (ok, msg) = try {
                        target.execute()
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        false to (e.message ?: "خطأ غير متوقع")
                    }
                    lastMsg = msg
                    if (ok) {
                        succeeded = true
                        setBadge(target.key, DeliveryPhase.SUCCESS, "تم ✓", msg)
                        DebugLogger.info("RetryEngine", "نجح [$actionLabel] على ${target.displayName}: $msg")
                        break
                    } else {
                        DebugLogger.warn(
                            "RetryEngine",
                            "فشلت المحاولة $attempt/$maxAttempts لـ [$actionLabel] على ${target.displayName}: $msg"
                        )
                        if (attempt < maxAttempts) {
                            setBadge(
                                target.key,
                                DeliveryPhase.RETRYING,
                                "إعادة المحاولة...",
                                msg
                            )
                            delay(delayMs)
                        }
                    }
                }
                if (!succeeded) {
                    setBadge(target.key, DeliveryPhase.FAILED, "فشل ✗", lastMsg)
                }
                target.key to succeeded
            }
        }.awaitAll().toMap()

        results
    }

    /**
     * Runs a Burst Repeat sequence (N waves separated by X seconds).
     */
    fun launchBurst(
        actionLabel: String,
        count: Int,
        intervalSec: Int,
        targetsProvider: suspend () -> List<CommandTarget>
    ) {
        stopBurst()
        val safeCount = count.coerceIn(2, 20)
        val safeIntervalMs = intervalSec.coerceIn(1, 300) * 1000L
        activeBurstJob = scope.launch {
            try {
                for (i in 1..safeCount) {
                    _burstState.value = BurstRunState(
                        active = true,
                        actionLabel = actionLabel,
                        currentIteration = i,
                        totalIterations = safeCount
                    )
                    val targets = targetsProvider()
                    executeWithAutoRetry("$actionLabel ($i/$safeCount)", targets)
                    if (i < safeCount) {
                        delay(safeIntervalMs)
                    }
                }
            } finally {
                _burstState.value = BurstRunState(active = false)
            }
        }
    }

    private fun setBadge(key: String, phase: DeliveryPhase, label: String, detail: String) {
        val updated = _badges.value.toMutableMap()
        updated[key] = DeviceBadgeStatus(
            deviceKey = key,
            phase = phase,
            label = label,
            detail = detail
        )
        _badges.value = updated
    }
}
