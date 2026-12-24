package com.hallmaster.app.ui.state

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hallmaster.app.HallMasterApp
import com.hallmaster.app.data.db.HallProfileEntity
import com.hallmaster.app.data.db.HallSceneEntity
import com.hallmaster.app.data.db.InputSceneEntity
import com.hallmaster.app.data.db.InputSceneMappingEntity
import com.hallmaster.app.data.db.PcDeviceEntity
import com.hallmaster.app.data.db.PcTransportMode
import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.data.prefs.AppSettings
import com.hallmaster.app.tv.PairingRequirement
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.diagnostics.DiagnosticEntry
import com.hallmaster.app.engine.ActiveIntervalLoop
import com.hallmaster.app.engine.ActiveTvTimer
import com.hallmaster.app.engine.BackgroundWorkRegistry
import com.hallmaster.app.engine.BurstRunState
import com.hallmaster.app.engine.CommandTarget
import com.hallmaster.app.engine.DeviceBadgeStatus
import com.hallmaster.app.engine.HallForegroundService
import com.hallmaster.app.engine.LivePcTimerUi
import com.hallmaster.app.engine.RepeatConfig
import com.hallmaster.app.engine.RepeatMode
import com.hallmaster.app.network.ota.OtaReleaseInfo
import com.hallmaster.app.network.pc.BondedBluetoothDevice
import com.hallmaster.app.network.cloud.CloudPcClient
import com.hallmaster.app.network.cloud.CloudPcRecord
import com.hallmaster.app.network.cloud.CloudScheduleRule
import com.hallmaster.app.network.pc.PcProtocol
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.io.File

data class OtaUiState(
    val checking: Boolean = false,
    val downloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val releaseInfo: OtaReleaseInfo? = null,
    val downloadedFile: File? = null,
    val statusMessage: String = ""
)

data class TvPairingUiState(
    val tv: TvDeviceEntity,
    val requirement: PairingRequirement,
    val inProgress: Boolean = false,
    val statusMessage: String = "",
    val completed: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class HallViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as HallMasterApp
    private val repository = app.repository
    private val settingsStore = app.settingsStore
    private val pcManager = app.pcManager
    private val tvManager = app.tvManager
    private val discoveryEngine = app.discoveryEngine
    private val retryEngine = app.retryEngine
    private val timerCoordinator = app.timerCoordinator
    private val otaUpdater = app.otaUpdater

    val settings: StateFlow<AppSettings> = settingsStore.settings

    val halls: StateFlow<List<HallProfileEntity>> = repository.observeHalls()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val activeHallId: StateFlow<Long> = settings
        .map { it.activeHallId }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 1L)

    val pcs: StateFlow<List<PcDeviceEntity>> = activeHallId
        .flatMapLatest { repository.observePcs(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val tvs: StateFlow<List<TvDeviceEntity>> = activeHallId
        .flatMapLatest { repository.observeTvs(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val inputScenes: StateFlow<List<InputSceneEntity>> = activeHallId
        .flatMapLatest { repository.observeInputScenes(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val inputSceneMappings: StateFlow<List<InputSceneMappingEntity>> = repository.observeAllMappings()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val hallScenes: StateFlow<List<HallSceneEntity>> = activeHallId
        .flatMapLatest { repository.observeHallScenes(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val badges: StateFlow<Map<String, DeviceBadgeStatus>> = retryEngine.badges
    val repeatConfig: StateFlow<RepeatConfig> = retryEngine.repeatConfig
    val burstState: StateFlow<BurstRunState> = retryEngine.burstState
    val livePcTimers: StateFlow<Map<Long, LivePcTimerUi>> = timerCoordinator.livePcTimers
    val activeTvTimers: StateFlow<List<ActiveTvTimer>> = timerCoordinator.tvTimers
    val intervalLoop: StateFlow<ActiveIntervalLoop> = timerCoordinator.intervalLoop
    val diagnosticLogs: StateFlow<List<DiagnosticEntry>> = DebugLogger.entries

    private val _selectedPcIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedPcIds: StateFlow<Set<Long>> = _selectedPcIds.asStateFlow()

    private val _selectedTvIds = MutableStateFlow<Set<Long>>(emptySet())
    val selectedTvIds: StateFlow<Set<Long>> = _selectedTvIds.asStateFlow()

    private val _isDiscovering = MutableStateFlow(false)
    val isDiscovering: StateFlow<Boolean> = _isDiscovering.asStateFlow()

    private val _snackbarMessage = MutableStateFlow<String?>(null)
    val snackbarMessage: StateFlow<String?> = _snackbarMessage.asStateFlow()

    private val _bondedBtDevices = MutableStateFlow<List<BondedBluetoothDevice>>(emptyList())
    val bondedBtDevices: StateFlow<List<BondedBluetoothDevice>> = _bondedBtDevices.asStateFlow()

    private val _otaState = MutableStateFlow(OtaUiState())
    val otaState: StateFlow<OtaUiState> = _otaState.asStateFlow()

    private val _pairingState = MutableStateFlow<TvPairingUiState?>(null)
    val pairingState: StateFlow<TvPairingUiState?> = _pairingState.asStateFlow()

    init {
        viewModelScope.launch {
            val defaultHall = repository.ensureDefaultHall()
            val savedHallId = settingsStore.settings.value.activeHallId
            val all = repository.getAllHalls()
            if (all.none { it.id == savedHallId }) {
                settingsStore.setActiveHallId(defaultHall.id)
            }
        }
        // Wire silent TV timer completion directly to real TV drivers via RetryRepeatEngine
        BackgroundWorkRegistry.tvTimerCallback = { timer ->
            val hallTvs = repository.getTvs(activeHallId.value).filter { it.id in timer.tvIds }
            DebugLogger.info(
                "TvTimer",
                "تنفيذ إطفاء الشاشات الصامت [${timer.label}] على ${hallTvs.size} شاشة"
            )
            val targets = hallTvs.map { tv ->
                CommandTarget(key = "tv:${tv.id}", displayName = tv.name) {
                    val r = tvManager.powerOff(tv)
                    r.ok to r.message
                }
            }
            val results = retryEngine.executeWithAutoRetry("تايمر صامت: ${timer.label}", targets)
            val okCount = results.values.count { it }
            _snackbarMessage.value = "انتهى المؤقت الصامت: تم إطفاء $okCount من ${results.size} شاشة"
        }
    }

    fun consumeSnackbar() {
        _snackbarMessage.value = null
    }

    fun postMessage(msg: String) {
        _snackbarMessage.value = msg
    }

    // ---- Hall Profiles CRUD ----

    fun selectHall(hallId: Long) {
        settingsStore.setActiveHallId(hallId)
        _selectedPcIds.value = emptySet()
        _selectedTvIds.value = emptySet()
        retryEngine.clearBadges()
    }

    fun createHall(name: String, description: String) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val id = repository.createHall(name, description)
            selectHall(id)
            DebugLogger.info("Halls", "تم إنشاء قاعة جديدة: $name")
            _snackbarMessage.value = "تم إنشاء القاعة \"$name\""
        }
    }

    fun renameHall(hall: HallProfileEntity, newName: String, newDesc: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            repository.updateHall(hall.copy(name = newName.trim(), description = newDesc.trim()))
            _snackbarMessage.value = "تم تحديث بيانات القاعة"
        }
    }

    fun deleteHall(hall: HallProfileEntity) {
        viewModelScope.launch {
            if (halls.value.size <= 1) {
                _snackbarMessage.value = "لا يمكن حذف القاعة الوحيدة الموجودة"
                return@launch
            }
            repository.deleteHall(hall)
            val fallback = repository.ensureDefaultHall()
            selectHall(fallback.id)
            _snackbarMessage.value = "تم حذف القاعة \"${hall.name}\""
        }
    }

    // ---- Selection ----

    fun togglePcSelection(pcId: Long) {
        val set = _selectedPcIds.value.toMutableSet()
        if (!set.add(pcId)) set.remove(pcId)
        _selectedPcIds.value = set
    }

    fun toggleTvSelection(tvId: Long) {
        val set = _selectedTvIds.value.toMutableSet()
        if (!set.add(tvId)) set.remove(tvId)
        _selectedTvIds.value = set
    }

    fun toggleSelectAll() {
        val allPcIds = pcs.value.map { it.id }.toSet()
        val allTvIds = tvs.value.map { it.id }.toSet()
        val allSelected = _selectedPcIds.value == allPcIds && _selectedTvIds.value == allTvIds &&
            (allPcIds.isNotEmpty() || allTvIds.isNotEmpty())
        if (allSelected) {
            _selectedPcIds.value = emptySet()
            _selectedTvIds.value = emptySet()
        } else {
            _selectedPcIds.value = allPcIds
            _selectedTvIds.value = allTvIds
        }
    }

    // ---- Universal Discovery (SSDP + mDNS + UDP 8766 + Subnet Port Fingerprinting) ----

    fun discoverPcsOnLan() {
        discoverAllDevices()
    }

    fun discoverAllDevices() {
        if (_isDiscovering.value) return
        viewModelScope.launch {
            _isDiscovering.value = true
            try {
                val hallId = activeHallId.value
                val defaultPin = settings.value.defaultConnectionPin
                val summary = discoveryEngine.discoverAll(hallId, defaultPin)

                // Sync live status + silent timers from all PCs in hall
                val results = pcManager.refreshAllInHall(hallId)
                val currentPcs = repository.getPcs(hallId).associateBy { it.id }
                results.forEach { (id, res) ->
                    val entity = currentPcs[id]
                    if (entity != null && res.telemetry != null) {
                        timerCoordinator.syncPcTimerFromTelemetry(entity, res.telemetry.timer)
                    }
                }

                _snackbarMessage.value = if (summary.discoveredTvs.isEmpty() && summary.discoveredPcs.isEmpty()) {
                    "اكتمل البحث على ${summary.interfacesFound} واجهة — لم يتم رصد أجهزة جديدة"
                } else {
                    "تم اكتشاف ${summary.discoveredTvs.size} شاشة و ${summary.discoveredPcs.size} كمبيوتر"
                }
            } finally {
                _isDiscovering.value = false
            }
        }
    }

    fun refreshAllPcsStatus() {
        viewModelScope.launch {
            val hallId = activeHallId.value
            val results = pcManager.refreshAllInHall(hallId)
            val currentPcs = repository.getPcs(hallId).associateBy { it.id }
            results.forEach { (id, res) ->
                val entity = currentPcs[id]
                if (entity != null && res.telemetry != null) {
                    timerCoordinator.syncPcTimerFromTelemetry(entity, res.telemetry.timer)
                }
            }
            val onlineCount = results.values.count { it.ok }
            _snackbarMessage.value = "تم تحديث الحالة: $onlineCount / ${results.size} كمبيوتر متصل"
        }
    }

    fun refreshBondedBluetoothDevices() {
        _bondedBtDevices.value = pcManager.bluetoothClient.listBondedDevices()
    }

    fun savePc(
        existingId: Long = 0L,
        name: String,
        ipAddress: String,
        httpPort: Int,
        connectionPin: String,
        bluetoothAddress: String,
        bluetoothName: String,
        transportMode: PcTransportMode
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            val hallId = activeHallId.value
            val prev = if (existingId > 0L) repository.getPcById(existingId) else null
            val deviceId = prev?.deviceId ?: "manual-${System.currentTimeMillis()}"
            val entity = (prev ?: PcDeviceEntity(hallId = hallId, deviceId = deviceId, name = name.trim())).copy(
                name = name.trim(),
                ipAddress = ipAddress.trim(),
                httpPort = httpPort.coerceIn(1, 65535),
                connectionPin = connectionPin.trim().ifBlank { settings.value.defaultConnectionPin },
                bluetoothAddress = bluetoothAddress.trim(),
                bluetoothName = bluetoothName.trim(),
                preferredTransport = transportMode.name
            )
            val rowId = repository.savePc(entity)
            val saved = entity.copy(id = if (entity.id == 0L) rowId else entity.id)
            DebugLogger.info("PC", "تم حفظ جهاز الكمبيوتر: ${saved.name} (${saved.ipAddress}:${saved.httpPort} | BT=${saved.bluetoothAddress})")
            val res = pcManager.refreshStatus(saved)
            res.telemetry?.let { timerCoordinator.syncPcTimerFromTelemetry(saved, it.timer) }
            _snackbarMessage.value = "تم حفظ \"${saved.name}\""
        }
    }

    fun deletePc(pc: PcDeviceEntity) {
        viewModelScope.launch {
            repository.deletePc(pc)
            _selectedPcIds.value = _selectedPcIds.value - pc.id
            _snackbarMessage.value = "تم حذف \"${pc.name}\""
        }
    }

    // ---- TV CRUD, Pairing & Control (Phase 3: LG webOS, Android TV + ADB, VIDAA) ----

    fun saveTv(
        existingId: Long = 0L,
        name: String,
        brand: TvBrand,
        ipAddress: String,
        port: Int,
        psk: String,
        useAdbFallback: Boolean
    ) {
        if (name.isBlank() || ipAddress.isBlank()) return
        viewModelScope.launch {
            val hallId = activeHallId.value
            val prev = if (existingId > 0L) tvs.value.firstOrNull { it.id == existingId } else null
            val identity = prev?.identityKey ?: "${brand.name.lowercase()}:${ipAddress.trim()}"
            val entity = (prev ?: TvDeviceEntity(
                hallId = hallId,
                identityKey = identity,
                brand = brand.name,
                name = name.trim(),
                ipAddress = ipAddress.trim(),
                port = port
            )).copy(
                name = name.trim(),
                brand = brand.name,
                ipAddress = ipAddress.trim(),
                port = port.coerceIn(1, 65535),
                psk = psk.trim().ifBlank { "0000" },
                useAdbFallback = useAdbFallback
            )
            repository.saveTv(entity)
            DebugLogger.info("TV", "تم حفظ الشاشة: ${entity.name} (${brand.labelAr} @ ${entity.ipAddress}:${entity.port})")
            _snackbarMessage.value = "تم حفظ الشاشة \"${entity.name}\""
        }
    }

    fun deleteTv(tv: TvDeviceEntity) {
        viewModelScope.launch {
            repository.deleteTv(tv)
            _selectedTvIds.value = _selectedTvIds.value - tv.id
            _snackbarMessage.value = "تم حذف الشاشة \"${tv.name}\""
        }
    }

    fun toggleTvAdbFallback(tv: TvDeviceEntity) {
        viewModelScope.launch {
            val next = !tv.useAdbFallback
            repository.saveTv(tv.copy(useAdbFallback = next))
            _snackbarMessage.value = if (next) {
                "تم تفعيل وضع ADB (5555) لشاشة ${tv.name}"
            } else {
                "تم إيقاف وضع ADB والعودة إلى Remote v2 لشاشة ${tv.name}"
            }
        }
    }

    fun startTvPairing(tv: TvDeviceEntity) {
        val driver = tvManager.registry.driverFor(tv.tvBrand())
        val req = driver.pairingRequirement
        _pairingState.value = TvPairingUiState(
            tv = tv,
            requirement = req,
            inProgress = true,
            statusMessage = when (req) {
                PairingRequirement.CONFIRM_ON_TV -> "جاري إرسال طلب الاقتران... اضغط \"موافق / سماح\" على الشاشة"
                PairingRequirement.ENTER_PIN -> "جاري تجهيز الاقتران مع الشاشة..."
                PairingRequirement.NONE -> "جاري التحقق من الاتصال..."
            }
        )

        viewModelScope.launch {
            if (req == PairingRequirement.CONFIRM_ON_TV || req == PairingRequirement.NONE) {
                val res = tvManager.pair(tv) { statusMsg ->
                    _pairingState.value = _pairingState.value?.copy(statusMessage = statusMsg)
                }
                _pairingState.value = _pairingState.value?.copy(
                    inProgress = false,
                    completed = res.ok,
                    statusMessage = res.message
                )
            } else {
                val init = tvManager.initiatePairingPromptIfNeeded(tv)
                _pairingState.value = _pairingState.value?.copy(
                    inProgress = false,
                    statusMessage = init.message
                )
            }
        }
    }

    fun submitTvPairingPin(pin: String) {
        val current = _pairingState.value ?: return
        _pairingState.value = current.copy(inProgress = true, statusMessage = "جاري التحقق من الرمز...")
        viewModelScope.launch {
            val res = tvManager.pair(current.tv, pin = pin)
            _pairingState.value = current.copy(
                inProgress = false,
                completed = res.ok,
                statusMessage = res.message
            )
            if (res.ok) {
                _snackbarMessage.value = res.message
            }
        }
    }

    fun dismissTvPairing() {
        _pairingState.value = null
    }

    fun powerOffSelectedTvs() {
        val selectedIds = _selectedTvIds.value
        val targets = if (selectedIds.isEmpty()) tvs.value else tvs.value.filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            _snackbarMessage.value = "لا توجد شاشات مضافة في هذه القاعة"
            return
        }
        dispatchTvAction(targets, "إطفاء الشاشات", honorRepeatMode = true) { tv ->
            val r = tvManager.powerOff(tv)
            r.ok to r.message
        }
    }

    fun powerOffSingleTv(tv: TvDeviceEntity) {
        dispatchTvAction(listOf(tv), "إطفاء ${tv.name}", honorRepeatMode = true) { target ->
            val r = tvManager.powerOff(target)
            r.ok to r.message
        }
    }

    fun switchInputOnSingleTv(tv: TvDeviceEntity, inputId: String) {
        dispatchTvAction(listOf(tv), "تبديل ${tv.name} -> $inputId", honorRepeatMode = true) { target ->
            val r = tvManager.switchInput(target, inputId)
            r.ok to r.message
        }
    }

    /**
     * Quick Uniform Switch: switches all selected TVs (or all hall TVs if none selected)
     * to the exact same input port concurrently via RetryRepeatEngine.
     */
    fun switchUniformInputOnSelectedTvs(inputId: String) {
        val selectedIds = _selectedTvIds.value
        val targets = if (selectedIds.isEmpty()) tvs.value else tvs.value.filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            _snackbarMessage.value = "لا توجد شاشات مضافة في هذه القاعة"
            return
        }
        dispatchTvAction(targets, "تبديل موحّد -> $inputId", honorRepeatMode = true) { target ->
            val r = tvManager.switchInput(target, inputId)
            r.ok to r.message
        }
    }

    fun muteSingleTv(tv: TvDeviceEntity) {
        dispatchTvAction(listOf(tv), "كتم ${tv.name}", honorRepeatMode = false) { target ->
            val r = tvManager.setMute(target, true)
            r.ok to r.message
        }
    }

    fun volumeUpSingleTv(tv: TvDeviceEntity) {
        dispatchTvAction(listOf(tv), "رفع صوت ${tv.name}", honorRepeatMode = false) { target ->
            val r = tvManager.volumeUp(target)
            r.ok to r.message
        }
    }

    fun volumeDownSingleTv(tv: TvDeviceEntity) {
        dispatchTvAction(listOf(tv), "خفض صوت ${tv.name}", honorRepeatMode = false) { target ->
            val r = tvManager.volumeDown(target)
            r.ok to r.message
        }
    }

    fun refreshTvInputs(tv: TvDeviceEntity) {
        viewModelScope.launch {
            val res = tvManager.fetchInputs(tv)
            res.onSuccess { list ->
                _snackbarMessage.value = "تم تحديث ${list.size} مدخل لشاشة ${tv.name}"
            }.onFailure { err ->
                _snackbarMessage.value = err.message ?: "تعذر جلب المداخل"
            }
        }
    }

    private fun dispatchTvAction(
        targetTvs: List<TvDeviceEntity>,
        labelAr: String,
        honorRepeatMode: Boolean,
        action: suspend (TvDeviceEntity) -> Pair<Boolean, String>
    ) {
        val tvIds = targetTvs.map { it.id }

        suspend fun buildTargets(): List<CommandTarget> {
            val fresh = repository.getTvs(activeHallId.value).filter { it.id in tvIds }
            return fresh.map { tv ->
                CommandTarget(key = "tv:${tv.id}", displayName = tv.name) {
                    action(tv)
                }
            }
        }

        val repeat = repeatConfig.value
        if (!honorRepeatMode || repeat.mode == RepeatMode.SINGLE) {
            viewModelScope.launch {
                val res = retryEngine.executeWithAutoRetry(labelAr, buildTargets())
                val okCount = res.values.count { it }
                _snackbarMessage.value = "$labelAr: نجح على $okCount من ${res.size}"
            }
            return
        }

        when (repeat.mode) {
            RepeatMode.BURST -> {
                retryEngine.launchBurst(
                    actionLabel = labelAr,
                    count = repeat.burstCount,
                    intervalSec = repeat.burstIntervalSec,
                    targetsProvider = { buildTargets() }
                )
                _snackbarMessage.value = "بدء تكرار متتابع ($labelAr): ${repeat.burstCount} مرات كل ${repeat.burstIntervalSec}ث"
            }
            RepeatMode.INTERVAL -> {
                BackgroundWorkRegistry.intervalLoopCallback = {
                    retryEngine.executeWithAutoRetry("تكرار دوري: $labelAr", buildTargets())
                }
                HallForegroundService.startIntervalEnforcement(app, labelAr, repeat.loopIntervalSec)
                _snackbarMessage.value = "تم تفعيل التكرار المستمر ($labelAr) كل ${repeat.loopIntervalSec}ث"
            }
            RepeatMode.SINGLE -> Unit
        }
    }

    // ---- PC Command Execution (Single / Multi / Auto-Retry / Burst / Interval Loop) ----

    fun updateRepeatConfig(config: RepeatConfig) {
        retryEngine.updateRepeatConfig(config)
    }

    fun stopAllRepeats() {
        retryEngine.stopBurst()
        HallForegroundService.stopIntervalEnforcement(app)
        _snackbarMessage.value = "تم إيقاف التكرار"
    }

    fun sendPcCommandToSingle(
        pc: PcDeviceEntity,
        command: String,
        labelAr: String,
        params: Map<String, Any?> = emptyMap()
    ) {
        dispatchPcAction(listOf(pc), command, labelAr, params, honorRepeatMode = true)
    }

    fun sendPcCommandToSelected(
        command: String,
        labelAr: String,
        params: Map<String, Any?> = emptyMap()
    ) {
        val selectedIds = _selectedPcIds.value
        val targets = if (selectedIds.isEmpty()) pcs.value else pcs.value.filter { it.id in selectedIds }
        if (targets.isEmpty()) {
            _snackbarMessage.value = "لا توجد أجهزة كمبيوتر مضافة في هذه القاعة"
            return
        }
        dispatchPcAction(targets, command, labelAr, params, honorRepeatMode = true)
    }

    private fun dispatchPcAction(
        targetPcs: List<PcDeviceEntity>,
        command: String,
        labelAr: String,
        params: Map<String, Any?>,
        honorRepeatMode: Boolean
    ) {
        val pcIds = targetPcs.map { it.id }

        suspend fun buildTargets(): List<CommandTarget> {
            val fresh = repository.getPcs(activeHallId.value).filter { it.id in pcIds }
            return fresh.map { pc ->
                CommandTarget(key = "pc:${pc.id}", displayName = pc.name) {
                    val resp = pcManager.sendCommand(pc, command, params)
                    if (resp.ok && resp.timer != null) {
                        timerCoordinator.syncPcTimerFromTelemetry(pc, resp.timer)
                    }
                    resp.ok to resp.message
                }
            }
        }

        val repeat = repeatConfig.value
        if (!honorRepeatMode || repeat.mode == RepeatMode.SINGLE) {
            viewModelScope.launch {
                val res = retryEngine.executeWithAutoRetry(labelAr, buildTargets())
                val okCount = res.values.count { it }
                _snackbarMessage.value = "$labelAr: نجح على $okCount من ${res.size}"
            }
            return
        }

        when (repeat.mode) {
            RepeatMode.BURST -> {
                retryEngine.launchBurst(
                    actionLabel = labelAr,
                    count = repeat.burstCount,
                    intervalSec = repeat.burstIntervalSec,
                    targetsProvider = { buildTargets() }
                )
                _snackbarMessage.value = "بدء تكرار متتابع ($labelAr): ${repeat.burstCount} مرات كل ${repeat.burstIntervalSec}ث"
            }
            RepeatMode.INTERVAL -> {
                BackgroundWorkRegistry.intervalLoopCallback = {
                    retryEngine.executeWithAutoRetry("تكرار دوري: $labelAr", buildTargets())
                }
                HallForegroundService.startIntervalEnforcement(app, labelAr, repeat.loopIntervalSec)
                _snackbarMessage.value = "تم تفعيل التكرار المستمر ($labelAr) كل ${repeat.loopIntervalSec}ث"
            }
            RepeatMode.SINGLE -> Unit
        }
    }

    // ---- Silent Timers ----

    fun armSilentPcTimer(action: String, totalMinutes: Int, targetSelectedOnly: Boolean = true) {
        val delaySeconds = (totalMinutes.coerceAtLeast(1)) * 60
        val selectedIds = _selectedPcIds.value
        val targetPcs = if (targetSelectedOnly && selectedIds.isNotEmpty()) {
            pcs.value.filter { it.id in selectedIds }
        } else {
            pcs.value
        }
        if (targetPcs.isEmpty()) {
            _snackbarMessage.value = "أضف جهاز كمبيوتر أولاً لضبط التايمر الصامت"
            return
        }
        viewModelScope.launch {
            timerCoordinator.armPcTimers(targetPcs, action, delaySeconds)
            val label = if (action == PcProtocol.CMD_RESTART) "إعادة تشغيل" else "إغلاق"
            _snackbarMessage.value = "تم تفعيل تايمر $label صامت (${totalMinutes} دقيقة) على ${targetPcs.size} كمبيوتر"
        }
    }

    fun cancelPcTimer(pcId: Long) {
        viewModelScope.launch {
            val pc = repository.getPcById(pcId) ?: return@launch
            timerCoordinator.cancelPcTimer(pc)
            _snackbarMessage.value = "تم إلغاء التايمر الصامت على ${pc.name}"
        }
    }

    fun armSilentTvTimer(totalMinutes: Int) {
        val delaySeconds = (totalMinutes.coerceAtLeast(1)) * 60
        val selectedIds = _selectedTvIds.value
        val targetTvs = if (selectedIds.isNotEmpty()) {
            tvs.value.filter { it.id in selectedIds }
        } else {
            tvs.value
        }
        if (targetTvs.isEmpty()) {
            _snackbarMessage.value = "لا توجد شاشات مضافة بعد لضبط تايمر الشاشات"
            return
        }
        timerCoordinator.armTvSilentTimer(targetTvs, delaySeconds)
        _snackbarMessage.value = "تم تفعيل تايمر إطفاء صامت (${totalMinutes} دقيقة) لعدد ${targetTvs.size} شاشة"
    }

    fun cancelTvTimer(timerId: String) {
        timerCoordinator.cancelTvTimer(timerId)
        _snackbarMessage.value = "تم إلغاء مؤقت الشاشات الصامت"
    }

    // ---- Scenes CRUD & Parallel Execution (Heterogeneous Input Scenes + Unified Hall Scenes) ----

    fun saveHallScene(
        existingId: Long = 0L,
        name: String,
        powerOffTvs: Boolean,
        pcAction: String,
        mutePcs: Boolean,
        pcDelayMinutes: Int,
        inputSceneId: Long?
    ) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.saveHallScene(
                HallSceneEntity(
                    id = existingId,
                    hallId = activeHallId.value,
                    name = name.trim(),
                    powerOffTvs = powerOffTvs,
                    pcAction = pcAction,
                    mutePcs = mutePcs,
                    pcDelayMinutes = pcDelayMinutes.coerceAtLeast(0),
                    inputSceneId = inputSceneId
                )
            )
            _snackbarMessage.value = "تم حفظ مشهد القاعة \"$name\""
        }
    }

    fun deleteHallScene(scene: HallSceneEntity) {
        viewModelScope.launch {
            repository.deleteHallScene(scene)
            _snackbarMessage.value = "تم حذف المشهد \"${scene.name}\""
        }
    }

    /**
     * Executes a Unified Hall Scene combining TV power/input-scene actions and PC power/blackout/mute
     * actions concurrently using RetryRepeatEngine and Silent Timers.
     */
    fun executeHallScene(scene: HallSceneEntity) {
        val selectedPcSet = _selectedPcIds.value
        val targetPcs = if (selectedPcSet.isEmpty()) pcs.value else pcs.value.filter { it.id in selectedPcSet }
        val selectedTvSet = _selectedTvIds.value
        val targetTvs = if (selectedTvSet.isEmpty()) tvs.value else tvs.value.filter { it.id in selectedTvSet }

        DebugLogger.info("HallScene", "تشغيل مشهد القاعة الموحّد: ${scene.name}")

        // 1. TV side (either power off selected TVs OR run linked Heterogeneous Input Scene)
        if (scene.powerOffTvs && targetTvs.isNotEmpty()) {
            dispatchTvAction(targetTvs, "مشهد ${scene.name}: إطفاء الشاشات", honorRepeatMode = false) { tv ->
                val r = tvManager.powerOff(tv)
                r.ok to r.message
            }
        } else if (scene.inputSceneId != null) {
            val linkedInputScene = inputScenes.value.firstOrNull { it.id == scene.inputSceneId }
            if (linkedInputScene != null) {
                executeInputScene(linkedInputScene)
            }
        }

        // 2. PC side (immediate / timed silent shutdown, restart, sleep, blackout + optional mute)
        if (targetPcs.isNotEmpty()) {
            if (scene.mutePcs) {
                dispatchPcAction(
                    targetPcs,
                    PcProtocol.CMD_VOLUME_MUTE,
                    "مشهد ${scene.name}: كتم الكمبيوتر",
                    mapOf("muted" to true),
                    honorRepeatMode = false
                )
            }
            when (scene.pcAction) {
                "SHUTDOWN" -> {
                    if (scene.pcDelayMinutes > 0) {
                        armSilentPcTimer(PcProtocol.CMD_SHUTDOWN, scene.pcDelayMinutes, targetSelectedOnly = selectedPcSet.isNotEmpty())
                    } else {
                        dispatchPcAction(targetPcs, PcProtocol.CMD_SHUTDOWN, "مشهد ${scene.name}: إغلاق PC", emptyMap(), false)
                    }
                }
                "RESTART" -> {
                    if (scene.pcDelayMinutes > 0) {
                        armSilentPcTimer(PcProtocol.CMD_RESTART, scene.pcDelayMinutes, targetSelectedOnly = selectedPcSet.isNotEmpty())
                    } else {
                        dispatchPcAction(targetPcs, PcProtocol.CMD_RESTART, "مشهد ${scene.name}: إعادة تشغيل PC", emptyMap(), false)
                    }
                }
                "SLEEP" -> dispatchPcAction(targetPcs, PcProtocol.CMD_SLEEP, "مشهد ${scene.name}: سكون PC", emptyMap(), false)
                "BLACKOUT" -> dispatchPcAction(
                    targetPcs,
                    PcProtocol.CMD_BLACKOUT_TOGGLE,
                    "مشهد ${scene.name}: تعتيم PC",
                    mapOf("enabled" to true),
                    false
                )
            }
        }

        if (targetPcs.isEmpty() && targetTvs.isEmpty()) {
            _snackbarMessage.value = "لا توجد أجهزة في هذه القاعة لتشغيل المشهد \"${scene.name}\""
        }
    }

    fun saveInputScene(existingId: Long = 0L, name: String, mappings: Map<Long, String>) {
        if (name.isBlank()) return
        viewModelScope.launch {
            repository.saveInputScene(activeHallId.value, name, mappings, existingId = existingId)
            _snackbarMessage.value = "تم حفظ مشهد المداخل \"$name\""
        }
    }

    fun deleteInputScene(scene: InputSceneEntity) {
        viewModelScope.launch {
            repository.deleteInputScene(scene)
            _snackbarMessage.value = "تم حذف مشهد المداخل \"${scene.name}\""
        }
    }

    /**
     * Executes a Heterogeneous Input Scene: sends EACH TV its own independently mapped port
     * concurrently, hooked into RetryRepeatEngine (supports Auto-Retry + Burst + Interval Loop).
     */
    fun executeInputScene(scene: InputSceneEntity) {
        viewModelScope.launch {
            val mappings = repository.getSceneMappings(scene.id)
            if (mappings.isEmpty()) {
                _snackbarMessage.value = "المشهد \"${scene.name}\" لا يحتوي على شاشات مربوطة"
                return@launch
            }
            val mapByTvId = mappings.associate { it.tvDeviceId to it.targetInput }
            val selectedTvSet = _selectedTvIds.value
            val hallTvs = repository.getTvs(activeHallId.value)
            val targetTvs = hallTvs.filter { tv ->
                tv.id in mapByTvId && (selectedTvSet.isEmpty() || tv.id in selectedTvSet)
            }
            if (targetTvs.isEmpty()) {
                _snackbarMessage.value = "لا توجد شاشات مطابقة للمشهد \"${scene.name}\""
                return@launch
            }

            DebugLogger.info(
                "InputScene",
                "تشغيل مشهد المداخل المتباينة [${scene.name}]: ${targetTvs.joinToString { "${it.name}->${mapByTvId[it.id]}" }}"
            )
            dispatchTvAction(targetTvs, "مشهد مداخل: ${scene.name}", honorRepeatMode = true) { tv ->
                val targetPort = mapByTvId[tv.id] ?: return@dispatchTvAction (false to "لم يتم تحديد منفذ")
                val r = tvManager.switchInput(tv, targetPort)
                r.ok to r.message
            }
        }
    }

    // ---- Settings & Diagnostics & OTA ----

    fun updateRetrySettings(attempts: Int, delayMs: Long) {
        settingsStore.updateRetryConfig(attempts, delayMs)
        _snackbarMessage.value = "تم حفظ إعدادات إعادة المحاولة ($attempts محاولات / ${delayMs}ms)"
    }

    fun updateDefaultPin(pin: String) {
        if (pin.trim().length < 4) {
            _snackbarMessage.value = "رمز الاتصال يجب أن يكون 4 أرقام أو أحرف على الأقل"
            return
        }
        settingsStore.setDefaultConnectionPin(pin)
        _snackbarMessage.value = "تم حفظ رمز الاتصال الافتراضي"
    }

    fun updateGithubRepo(repo: String) {
        settingsStore.setGithubRepo(repo)
        _snackbarMessage.value = "تم حفظ مستودع التحديثات"
    }

    fun clearDiagnosticLogs() {
        DebugLogger.clear()
        _snackbarMessage.value = "تم مسح سجل التشخيص"
    }

    fun checkForOtaUpdate() {
        val repo = settings.value.githubRepo
        viewModelScope.launch {
            _otaState.value = _otaState.value.copy(checking = true, statusMessage = "جاري فحص التحديثات من GitHub...")
            val result = otaUpdater.checkLatestRelease(repo)
            result.onSuccess { info ->
                _otaState.value = OtaUiState(
                    checking = false,
                    releaseInfo = info,
                    statusMessage = if (info.isNewer) {
                        "يتوفر إصدار جديد: ${info.tagName}"
                    } else {
                        "أنت تستخدم أحدث إصدار (${info.tagName})"
                    }
                )
            }.onFailure { err ->
                _otaState.value = OtaUiState(
                    checking = false,
                    statusMessage = err.message ?: "تعذر فحص التحديثات"
                )
            }
        }
    }

    fun downloadAndInstallOta() {
        val release = _otaState.value.releaseInfo ?: return
        if (!otaUpdater.canInstallPackages()) {
            _snackbarMessage.value = "يرجى تفعيل إذن تثبيت التطبيقات من هذا المصدر ثم المحاولة مجدداً"
            otaUpdater.openInstallPermissionSettings()
            return
        }
        viewModelScope.launch {
            _otaState.value = _otaState.value.copy(
                downloading = true,
                downloadProgress = 0f,
                statusMessage = "جاري تنزيل ${release.apkFileName}..."
            )
            val result = otaUpdater.downloadApk(release) { progress ->
                _otaState.value = _otaState.value.copy(downloadProgress = progress)
            }
            result.onSuccess { file ->
                _otaState.value = _otaState.value.copy(
                    downloading = false,
                    downloadProgress = 1f,
                    downloadedFile = file,
                    statusMessage = "اكتمل التنزيل — جاري فتح المثبّت..."
                )
                otaUpdater.launchApkInstaller(file)
            }.onFailure { err ->
                _otaState.value = _otaState.value.copy(
                    downloading = false,
                    statusMessage = "فشل التنزيل: ${err.message}"
                )
            }
        }
    }

    // ── Cloud Remote Control & Per-PC Mix Schedules (v1.1.0) ─────────────────────────
    private val cloudClient = CloudPcClient()

    private val _cloudDevices = MutableStateFlow<List<CloudPcRecord>>(emptyList())
    val cloudDevices: StateFlow<List<CloudPcRecord>> = _cloudDevices.asStateFlow()

    private val _cloudLoading = MutableStateFlow(false)
    val cloudLoading: StateFlow<Boolean> = _cloudLoading.asStateFlow()

    private val _cloudBusyMessage = MutableStateFlow<String?>(null)
    val cloudBusyMessage: StateFlow<String?> = _cloudBusyMessage.asStateFlow()

    private val _cloudError = MutableStateFlow<String?>(null)
    val cloudError: StateFlow<String?> = _cloudError.asStateFlow()

    fun updateCloudConfig(firebaseUrl: String, vaultKey: String, defaultAdminPin: String) {
        settingsStore.setCloudConfig(firebaseUrl, vaultKey, defaultAdminPin)
        _snackbarMessage.value = "تم حفظ إعدادات السحابة"
        refreshCloudDevices()
    }

    fun refreshCloudDevices() {
        val cfg = settings.value
        if (cfg.firebaseUrl.isBlank() || cfg.vaultKey.length < 24) {
            _cloudError.value = "أدخل Vault Key (24 حرفاً على الأقل) للاتصال بالسحابة."
            return
        }
        viewModelScope.launch {
            _cloudLoading.value = true
            _cloudError.value = null
            val res = cloudClient.fetchDevices(cfg.firebaseUrl, cfg.vaultKey)
            res.onSuccess { list ->
                _cloudDevices.value = list
            }.onFailure { err ->
                _cloudError.value = err.message ?: "تعذر الاتصال بالسحابة"
            }
            _cloudLoading.value = false
        }
    }

    private fun dispatchCloudCommand(
        deviceId: String,
        busyText: String,
        payload: Map<String, Any?>
    ) {
        val cfg = settings.value
        if (cfg.firebaseUrl.isBlank() || cfg.vaultKey.length < 24) {
            _snackbarMessage.value = "يرجى ضبط إعدادات السحابة أولاً"
            return
        }
        viewModelScope.launch {
            _cloudBusyMessage.value = busyText
            val res = cloudClient.sendCommandAndWaitAck(
                firebaseUrl = cfg.firebaseUrl,
                vaultKey = cfg.vaultKey,
                deviceId = deviceId,
                payload = payload
            )
            _cloudBusyMessage.value = null
            _snackbarMessage.value = res.message
            refreshCloudDevices()
        }
    }

    fun upsertCloudSchedule(deviceId: String, rule: CloudScheduleRule) {
        val pin = settings.value.defaultAdminPin
        if (pin.length < 4) {
            _snackbarMessage.value = "أدخل Admin PIN في إعدادات السحابة أولاً"
            return
        }
        dispatchCloudCommand(
            deviceId = deviceId,
            busyText = "جاري حفظ الجدول على الجهاز...",
            payload = mapOf(
                "command" to "upsert_schedule",
                "admin_pin" to pin,
                "rule" to rule.toWireMap()
            )
        )
    }

    fun deleteCloudSchedule(deviceId: String, scheduleId: String) {
        val pin = settings.value.defaultAdminPin
        if (pin.length < 4) {
            _snackbarMessage.value = "أدخل Admin PIN في إعدادات السحابة أولاً"
            return
        }
        dispatchCloudCommand(
            deviceId = deviceId,
            busyText = "جاري حذف الجدول...",
            payload = mapOf(
                "command" to "delete_schedule",
                "admin_pin" to pin,
                "id" to scheduleId
            )
        )
    }

    fun stopAllCloudSchedules(deviceId: String) {
        val pin = settings.value.defaultAdminPin
        if (pin.length < 4) {
            _snackbarMessage.value = "أدخل Admin PIN في إعدادات السحابة أولاً"
            return
        }
        dispatchCloudCommand(
            deviceId = deviceId,
            busyText = "جاري إرسال أمر إيقاف كل الجداول...",
            payload = mapOf(
                "command" to "stop_all_schedules",
                "admin_pin" to pin
            )
        )
    }

    fun sendQuickCloudCommand(deviceId: String, command: String) {
        val _hmResolvedCmd = when (command) {
            "blackout_on", "blackout_off" -> "blackout_toggle"
            else -> command
        }
        val _hmExtraParams: Map<String, Any?> = when (command) {
            "blackout_on" -> mapOf("enabled" to true)
            "blackout_off" -> mapOf("enabled" to false)
            else -> emptyMap()
        }
        val cfg = settings.value
        dispatchCloudCommand(
            deviceId = deviceId,
            busyText = "جاري إرسال الأمر عن بُعد...",
            payload = run {
            val _hmMap = mutableMapOf<String, Any?>(
                "command" to _hmResolvedCmd,
                "pin" to cfg.defaultConnectionPin,
                "admin_pin" to cfg.defaultAdminPin
            )
            if (_hmExtraParams.isNotEmpty()) _hmMap["params"] = _hmExtraParams
            _hmMap
        }
        )
    }

    fun uninstallCloudAgent(deviceId: String, adminPin: String) {
        dispatchCloudCommand(
            deviceId = deviceId,
            busyText = "جاري إرسال أمر الإزالة النهائية...",
            payload = mapOf(
                "command" to "uninstall_agent",
                "admin_pin" to adminPin
            )
        )
    }

    fun removeCloudDeviceRecord(deviceId: String) {
        val cfg = settings.value
        viewModelScope.launch {
            cloudClient.deleteDeviceRecord(cfg.firebaseUrl, cfg.vaultKey, deviceId)
            refreshCloudDevices()
        }
    }
}
