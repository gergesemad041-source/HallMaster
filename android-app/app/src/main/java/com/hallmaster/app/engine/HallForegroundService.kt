package com.hallmaster.app.engine

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import java.util.Locale
import com.hallmaster.app.HallMasterApp
import com.hallmaster.app.MainActivity
import com.hallmaster.app.R
import com.hallmaster.app.diagnostics.DebugLogger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class ActiveTvTimer(
    val id: String,
    val label: String,
    val tvIds: List<Long>,
    val totalSeconds: Int,
    val remainingSeconds: Int,
    val targetEpochMs: Long
)

data class ActiveIntervalLoop(
    val active: Boolean = false,
    val actionLabel: String = "",
    val intervalSeconds: Int = 30,
    val executionCount: Int = 0,
    val nextTickEpochMs: Long = 0L
)

/**
 * Shared in-process bridge between UI/Coordinator and HallForegroundService.
 * Holds live countdown state for Silent TV Timers and Interval Enforcement Loops.
 */
object BackgroundWorkRegistry {
    private val _tvTimers = MutableStateFlow<List<ActiveTvTimer>>(emptyList())
    val tvTimers: StateFlow<List<ActiveTvTimer>> = _tvTimers.asStateFlow()

    private val _intervalLoop = MutableStateFlow(ActiveIntervalLoop())
    val intervalLoop: StateFlow<ActiveIntervalLoop> = _intervalLoop.asStateFlow()

    @Volatile
    var tvTimerCallback: (suspend (ActiveTvTimer) -> Unit)? = null

    @Volatile
    var intervalLoopCallback: (suspend () -> Unit)? = null

    internal fun setTvTimers(list: List<ActiveTvTimer>) {
        _tvTimers.value = list
    }

    internal fun setIntervalLoop(loop: ActiveIntervalLoop) {
        _intervalLoop.value = loop
    }

    fun hasActiveWork(): Boolean = _tvTimers.value.isNotEmpty() || _intervalLoop.value.active
}

class HallForegroundService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var tickJob: Job? = null
    private var intervalJob: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val fgType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
        } else {
            0
        }
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification("جاري تشغيل مهام الخلفية الصامتة..."),
            fgType
        )
        startTimerTicker()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_TV_TIMER -> {
                val id = intent.getStringExtra(EXTRA_TIMER_ID) ?: System.currentTimeMillis().toString()
                val label = intent.getStringExtra(EXTRA_LABEL) ?: "إطفاء الشاشات"
                val tvIds = intent.getLongArrayExtra(EXTRA_TV_IDS)?.toList().orEmpty()
                val seconds = intent.getIntExtra(EXTRA_SECONDS, 60).coerceAtLeast(1)
                val targetEpoch = System.currentTimeMillis() + seconds * 1000L

                val current = BackgroundWorkRegistry.tvTimers.value.filterNot { it.id == id }.toMutableList()
                current.add(
                    ActiveTvTimer(
                        id = id,
                        label = label,
                        tvIds = tvIds,
                        totalSeconds = seconds,
                        remainingSeconds = seconds,
                        targetEpochMs = targetEpoch
                    )
                )
                BackgroundWorkRegistry.setTvTimers(current)
                DebugLogger.info("ForegroundService", "تم تفعيل مؤقت شاشات صامت [$label] لمدة ${seconds}ث")
                updateNotification()
            }

            ACTION_CANCEL_TV_TIMER -> {
                val id = intent.getStringExtra(EXTRA_TIMER_ID)
                val remaining = if (id.isNullOrBlank()) {
                    emptyList()
                } else {
                    BackgroundWorkRegistry.tvTimers.value.filterNot { it.id == id }
                }
                BackgroundWorkRegistry.setTvTimers(remaining)
                DebugLogger.info("ForegroundService", "تم إلغاء مؤقت الشاشات الصامت")
                stopIfIdle()
            }

            ACTION_START_INTERVAL_LOOP -> {
                val label = intent.getStringExtra(EXTRA_LABEL) ?: "تكرار أمر"
                val intervalSec = intent.getIntExtra(EXTRA_SECONDS, 30).coerceAtLeast(5)
                startIntervalLoop(label, intervalSec)
            }

            ACTION_STOP_INTERVAL_LOOP -> {
                stopIntervalLoop()
                stopIfIdle()
            }

            ACTION_STOP_ALL -> {
                BackgroundWorkRegistry.setTvTimers(emptyList())
                stopIntervalLoop()
                stopSelf()
            }
        }
        return START_STICKY
    }

    private fun startTimerTicker() {
        if (tickJob?.isActive == true) return
        tickJob = serviceScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val current = BackgroundWorkRegistry.tvTimers.value
                if (current.isNotEmpty()) {
                    val stillRunning = mutableListOf<ActiveTvTimer>()
                    val expired = mutableListOf<ActiveTvTimer>()
                    for (t in current) {
                        val rem = ((t.targetEpochMs - now + 999L) / 1000L).toInt().coerceAtLeast(0)
                        if (rem <= 0) {
                            expired.add(t.copy(remainingSeconds = 0))
                        } else {
                            stillRunning.add(t.copy(remainingSeconds = rem))
                        }
                    }
                    BackgroundWorkRegistry.setTvTimers(stillRunning)
                    for (done in expired) {
                        DebugLogger.info("ForegroundService", "انتهى المؤقت الصامت [${done.label}] — جاري التنفيذ")
                        launch {
                            runCatching { BackgroundWorkRegistry.tvTimerCallback?.invoke(done) }
                                .onFailure { DebugLogger.error("ForegroundService", "خطأ تنفيذ مؤقت الشاشات", it) }
                        }
                    }
                    updateNotification()
                    if (stillRunning.isEmpty() && !BackgroundWorkRegistry.intervalLoop.value.active) {
                        stopSelf()
                    }
                }
                delay(1000L)
            }
        }
    }

    private fun startIntervalLoop(label: String, intervalSec: Int) {
        intervalJob?.cancel()
        DebugLogger.info("ForegroundService", "بدء حلقة التكرار المستمر [$label] كل ${intervalSec}ث")
        intervalJob = serviceScope.launch {
            var count = 0
            while (isActive) {
                count++
                val nextAt = System.currentTimeMillis() + intervalSec * 1000L
                BackgroundWorkRegistry.setIntervalLoop(
                    ActiveIntervalLoop(
                        active = true,
                        actionLabel = label,
                        intervalSeconds = intervalSec,
                        executionCount = count,
                        nextTickEpochMs = nextAt
                    )
                )
                updateNotification()
                runCatching { BackgroundWorkRegistry.intervalLoopCallback?.invoke() }
                    .onFailure { DebugLogger.error("ForegroundService", "خطأ في دورة التكرار المستمر", it) }
                delay(intervalSec * 1000L)
            }
        }
    }

    private fun stopIntervalLoop() {
        intervalJob?.cancel()
        intervalJob = null
        if (BackgroundWorkRegistry.intervalLoop.value.active) {
            DebugLogger.info("ForegroundService", "تم إيقاف حلقة التكرار المستمر")
        }
        BackgroundWorkRegistry.setIntervalLoop(ActiveIntervalLoop(active = false))
    }

    private fun stopIfIdle() {
        if (!BackgroundWorkRegistry.hasActiveWork()) {
            stopSelf()
        } else {
            updateNotification()
        }
    }

    private fun updateNotification() {
        val timers = BackgroundWorkRegistry.tvTimers.value
        val loop = BackgroundWorkRegistry.intervalLoop.value
        val parts = mutableListOf<String>()
        if (timers.isNotEmpty()) {
            val soonest = timers.minByOrNull { it.remainingSeconds }!!
            parts.add("مؤقت صامت (${soonest.label}): ${formatSeconds(soonest.remainingSeconds)}")
        }
        if (loop.active) {
            parts.add("تكرار مستمر (${loop.actionLabel}): #${loop.executionCount} كل ${loop.intervalSeconds}ث")
        }
        val text = if (parts.isEmpty()) "HallMaster جاهز" else parts.joinToString(" • ")
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val stopAllIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, HallForegroundService::class.java).apply { action = ACTION_STOP_ALL },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, HallMasterApp.CHANNEL_BACKGROUND_TASKS)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle("HallMaster — مهام القاعة النشطة")
            .setContentText(contentText)
            .setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(openIntent)
            .addAction(0, "إيقاف الكل", stopAllIntent)
            .build()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_ID = 4401

        const val ACTION_START_TV_TIMER = "com.hallmaster.action.START_TV_TIMER"
        const val ACTION_CANCEL_TV_TIMER = "com.hallmaster.action.CANCEL_TV_TIMER"
        const val ACTION_START_INTERVAL_LOOP = "com.hallmaster.action.START_INTERVAL_LOOP"
        const val ACTION_STOP_INTERVAL_LOOP = "com.hallmaster.action.STOP_INTERVAL_LOOP"
        const val ACTION_STOP_ALL = "com.hallmaster.action.STOP_ALL"

        const val EXTRA_TIMER_ID = "timer_id"
        const val EXTRA_LABEL = "label"
        const val EXTRA_TV_IDS = "tv_ids"
        const val EXTRA_SECONDS = "seconds"

        fun startServiceCompat(context: Context, intent: Intent) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        fun scheduleTvTimer(context: Context, label: String, tvIds: List<Long>, delaySeconds: Int) {
            val intent = Intent(context, HallForegroundService::class.java).apply {
                action = ACTION_START_TV_TIMER
                putExtra(EXTRA_TIMER_ID, "tv_${System.currentTimeMillis()}")
                putExtra(EXTRA_LABEL, label)
                putExtra(EXTRA_TV_IDS, tvIds.toLongArray())
                putExtra(EXTRA_SECONDS, delaySeconds)
            }
            startServiceCompat(context, intent)
        }

        fun cancelTvTimer(context: Context, timerId: String? = null) {
            val intent = Intent(context, HallForegroundService::class.java).apply {
                action = ACTION_CANCEL_TV_TIMER
                if (timerId != null) putExtra(EXTRA_TIMER_ID, timerId)
            }
            context.startService(intent)
        }

        fun startIntervalEnforcement(context: Context, label: String, intervalSeconds: Int) {
            val intent = Intent(context, HallForegroundService::class.java).apply {
                action = ACTION_START_INTERVAL_LOOP
                putExtra(EXTRA_LABEL, label)
                putExtra(EXTRA_SECONDS, intervalSeconds)
            }
            startServiceCompat(context, intent)
        }

        fun stopIntervalEnforcement(context: Context) {
            val intent = Intent(context, HallForegroundService::class.java).apply {
                action = ACTION_STOP_INTERVAL_LOOP
            }
            context.startService(intent)
        }

        fun formatSeconds(totalSec: Int): String {
            val s = totalSec.coerceAtLeast(0)
            val h = s / 3600
            val m = (s % 3600) / 60
            val rem = s % 60
            return if (h > 0) {
                String.format(Locale.US, "%02d:%02d:%02d", h, m, rem)
            } else {
                String.format(Locale.US, "%02d:%02d", m, rem)
            }
        }
    }
}
