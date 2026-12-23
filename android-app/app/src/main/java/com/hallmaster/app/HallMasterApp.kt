package com.hallmaster.app

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import com.hallmaster.app.data.db.HallMasterDatabase
import com.hallmaster.app.data.prefs.AppSettingsStore
import com.hallmaster.app.data.repository.HallRepository
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.engine.RetryRepeatEngine
import com.hallmaster.app.engine.TimerCoordinator
import com.hallmaster.app.network.discovery.UniversalDiscoveryEngine
import com.hallmaster.app.network.ota.GitHubOtaUpdater
import com.hallmaster.app.network.pc.PcBluetoothClient
import com.hallmaster.app.network.pc.PcControllerManager
import com.hallmaster.app.network.pc.PcLanClient
import com.hallmaster.app.network.pc.PcUdpDiscovery
import com.hallmaster.app.tv.TvControllerManager

class HallMasterApp : Application() {
    lateinit var database: HallMasterDatabase
        private set
    lateinit var settingsStore: AppSettingsStore
        private set
    lateinit var repository: HallRepository
        private set
    lateinit var pcManager: PcControllerManager
        private set
    lateinit var tvManager: TvControllerManager
        private set
    lateinit var discoveryEngine: UniversalDiscoveryEngine
        private set
    lateinit var retryEngine: RetryRepeatEngine
        private set
    lateinit var timerCoordinator: TimerCoordinator
        private set
    lateinit var otaUpdater: GitHubOtaUpdater
        private set

    override fun onCreate() {
        super.onCreate()
        com.hallmaster.app.tv.TvPairingVault.init(this)
        createNotificationChannels()

        database = HallMasterDatabase.getInstance(this)
        settingsStore = AppSettingsStore(this)
        repository = HallRepository(database)
        pcManager = PcControllerManager(
            repository = repository,
            udpDiscovery = PcUdpDiscovery(this),
            lanClient = PcLanClient(),
            bluetoothClient = PcBluetoothClient(this)
        )
        tvManager = TvControllerManager(repository)
        discoveryEngine = UniversalDiscoveryEngine(this, repository, pcManager.udpDiscovery)
        retryEngine = RetryRepeatEngine(settingsStore)
        timerCoordinator = TimerCoordinator(this, pcManager, retryEngine)
        otaUpdater = GitHubOtaUpdater(this)

        DebugLogger.info("App", "تم تشغيل HallMaster v${BuildConfig.VERSION_NAME} بنجاح (وضع أوفلاين جاهز)")
    }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_BACKGROUND_TASKS,
                getString(R.string.notif_channel_timers),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notif_channel_timers_desc)
                setShowBadge(false)
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    companion object {
        const val CHANNEL_BACKGROUND_TASKS = "hallmaster_bg_tasks"
    }
}
