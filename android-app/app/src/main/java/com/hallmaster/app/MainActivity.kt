package com.hallmaster.app

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import com.hallmaster.app.data.db.PcDeviceEntity
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.ui.components.AddHallDialog
import com.hallmaster.app.ui.components.PcEditorDialog
import com.hallmaster.app.ui.components.TvEditorDialog
import com.hallmaster.app.ui.components.TvPairingDialog
import com.hallmaster.app.ui.components.UniformInputSwitchDialog
import com.hallmaster.app.ui.screens.CloudScheduleScreen
import com.hallmaster.app.ui.screens.DashboardScreen
import com.hallmaster.app.ui.screens.ScenesScreen
import com.hallmaster.app.ui.screens.SettingsDiagnosticsScreen
import com.hallmaster.app.ui.screens.TimersScreen
import com.hallmaster.app.ui.state.HallViewModel
import com.hallmaster.app.ui.theme.HallColors
import com.hallmaster.app.ui.theme.HallMasterTheme

class MainActivity : ComponentActivity() {
    private val viewModel: HallViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            HallMasterTheme {
                HallMasterRoot(viewModel = viewModel)
            }
        }
    }
}

private data class NavTab(val label: String, val icon: ImageVector)

@Composable
private fun HallMasterRoot(viewModel: HallViewModel) {
    val halls by viewModel.halls.collectAsState()
    val activeHallId by viewModel.activeHallId.collectAsState()
    val pcs by viewModel.pcs.collectAsState()
    val tvs by viewModel.tvs.collectAsState()
    val selectedPcIds by viewModel.selectedPcIds.collectAsState()
    val selectedTvIds by viewModel.selectedTvIds.collectAsState()
    val badges by viewModel.badges.collectAsState()
    val livePcTimers by viewModel.livePcTimers.collectAsState()
    val activeTvTimers by viewModel.activeTvTimers.collectAsState()
    val repeatConfig by viewModel.repeatConfig.collectAsState()
    val burstState by viewModel.burstState.collectAsState()
    val intervalLoop by viewModel.intervalLoop.collectAsState()
    val isDiscovering by viewModel.isDiscovering.collectAsState()
    val hallScenes by viewModel.hallScenes.collectAsState()
    val inputScenes by viewModel.inputScenes.collectAsState()
    val mappings by viewModel.inputSceneMappings.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val otaState by viewModel.otaState.collectAsState()
    val logs by viewModel.diagnosticLogs.collectAsState()
    val bondedBt by viewModel.bondedBtDevices.collectAsState()
    val pairingState by viewModel.pairingState.collectAsState()
    val snackbarMsg by viewModel.snackbarMessage.collectAsState()
    val cloudDevices by viewModel.cloudDevices.collectAsState()
    val cloudLoading by viewModel.cloudLoading.collectAsState()
    val cloudBusyMessage by viewModel.cloudBusyMessage.collectAsState()
    val cloudError by viewModel.cloudError.collectAsState()

    var currentTab by remember { mutableIntStateOf(0) }
    var showAddHallDialog by remember { mutableStateOf(false) }
    var editingPc by remember { mutableStateOf<PcDeviceEntity?>(null) }
    var showAddPcDialog by remember { mutableStateOf(false) }
    var editingTv by remember { mutableStateOf<TvDeviceEntity?>(null) }
    var showAddTvDialog by remember { mutableStateOf(false) }
    var showUniformSwitchDialog by remember { mutableStateOf(false) }

    val snackbarHostState = remember { SnackbarHostState() }

    // Request necessary runtime permissions on first launch (Bluetooth + Notifications)
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { }

    LaunchedEffect(Unit) {
        val perms = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            perms.add(Manifest.permission.BLUETOOTH_CONNECT)
            perms.add(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            perms.add(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
            perms.add(Manifest.permission.NEARBY_WIFI_DEVICES)
        }
        if (perms.isNotEmpty()) {
            permissionLauncher.launch(perms.toTypedArray())
        }
    }

    LaunchedEffect(snackbarMsg) {
        snackbarMsg?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.consumeSnackbar()
        }
    }

    val tabs = remember {
        listOf(
            NavTab("القاعة", Icons.Default.Dashboard),
            NavTab("المؤقتات", Icons.Default.Timer),
            NavTab("المشاهد", Icons.Default.Layers),
            NavTab("التشخيص", Icons.Default.Settings),
            NavTab("السحابة", Icons.Default.Cloud)
        )
    }

    Scaffold(
        containerColor = HallColors.Background,
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            NavigationBar(containerColor = HallColors.Surface) {
                tabs.forEachIndexed { idx, tab ->
                    NavigationBarItem(
                        selected = currentTab == idx,
                        onClick = { currentTab = idx },
                        icon = { Icon(tab.icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            when (currentTab) {
                0 -> DashboardScreen(
                    halls = halls,
                    activeHallId = activeHallId,
                    pcs = pcs,
                    tvs = tvs,
                    selectedPcIds = selectedPcIds,
                    selectedTvIds = selectedTvIds,
                    badges = badges,
                    livePcTimers = livePcTimers,
                    repeatConfig = repeatConfig,
                    burstState = burstState,
                    intervalLoop = intervalLoop,
                    isDiscovering = isDiscovering,
                    onSelectHall = viewModel::selectHall,
                    onAddHallClick = { showAddHallDialog = true },
                    onDiscoverClick = viewModel::discoverPcsOnLan,
                    onRefreshClick = viewModel::refreshAllPcsStatus,
                    onToggleSelectAll = viewModel::toggleSelectAll,
                    onRepeatConfigChange = viewModel::updateRepeatConfig,
                    onStopRepeats = viewModel::stopAllRepeats,
                    onTogglePcSelection = viewModel::togglePcSelection,
                    onToggleTvSelection = viewModel::toggleTvSelection,
                    onAddPcClick = {
                        editingPc = null
                        showAddPcDialog = true
                    },
                    onEditPcClick = { pc ->
                        editingPc = pc
                        showAddPcDialog = true
                    },
                    onDeletePcClick = viewModel::deletePc,
                    onBatchPcCommand = viewModel::sendPcCommandToSelected,
                    onSinglePcCommand = viewModel::sendPcCommandToSingle,
                    onAddTvClick = {
                        editingTv = null
                        showAddTvDialog = true
                    },
                    onEditTvClick = { tv ->
                        editingTv = tv
                        showAddTvDialog = true
                    },
                    onDeleteTvClick = viewModel::deleteTv,
                    onPairTvClick = viewModel::startTvPairing,
                    onToggleTvAdb = viewModel::toggleTvAdbFallback,
                    onPowerOffSelectedTvs = viewModel::powerOffSelectedTvs,
                    onOpenUniformInputSwitch = { showUniformSwitchDialog = true },
                    onPowerOffSingleTv = viewModel::powerOffSingleTv,
                    onSwitchTvInput = viewModel::switchInputOnSingleTv,
                    onMuteSingleTv = viewModel::muteSingleTv,
                    onVolumeUpSingleTv = viewModel::volumeUpSingleTv,
                    onVolumeDownSingleTv = viewModel::volumeDownSingleTv,
                    onRefreshTvInputs = viewModel::refreshTvInputs
                )

                1 -> TimersScreen(
                    pcTimers = livePcTimers,
                    tvTimers = activeTvTimers,
                    selectedPcCount = selectedPcIds.size,
                    totalPcCount = pcs.size,
                    selectedTvCount = selectedTvIds.size,
                    totalTvCount = tvs.size,
                    onArmPcTimer = { action, mins -> viewModel.armSilentPcTimer(action, mins) },
                    onCancelPcTimer = viewModel::cancelPcTimer,
                    onArmTvTimer = viewModel::armSilentTvTimer,
                    onCancelTvTimer = viewModel::cancelTvTimer
                )

                2 -> ScenesScreen(
                    hallScenes = hallScenes,
                    inputScenes = inputScenes,
                    mappings = mappings,
                    tvs = tvs,
                    onSaveHallScene = viewModel::saveHallScene,
                    onExecuteHallScene = viewModel::executeHallScene,
                    onDeleteHallScene = viewModel::deleteHallScene,
                    onSaveInputScene = viewModel::saveInputScene,
                    onExecuteInputScene = viewModel::executeInputScene,
                    onDeleteInputScene = viewModel::deleteInputScene
                )

                3 -> SettingsDiagnosticsScreen(
                    halls = halls,
                    settings = settings,
                    otaState = otaState,
                    logs = logs,
                    onDeleteHall = viewModel::deleteHall,
                    onSaveRetrySettings = viewModel::updateRetrySettings,
                    onSaveDefaultPin = viewModel::updateDefaultPin,
                    onSaveGithubRepo = viewModel::updateGithubRepo,
                    onCheckOta = viewModel::checkForOtaUpdate,
                    onDownloadInstallOta = viewModel::downloadAndInstallOta,
                    onClearLogs = viewModel::clearDiagnosticLogs,
                    onNotify = viewModel::postMessage
                )

                4 -> CloudScheduleScreen(
                    settings = settings,
                    devices = cloudDevices,
                    isLoading = cloudLoading,
                    busyMessage = cloudBusyMessage,
                    errorMessage = cloudError,
                    onSaveCloudConfig = viewModel::updateCloudConfig,
                    onRefreshDevices = viewModel::refreshCloudDevices,
                    onUpsertSchedule = viewModel::upsertCloudSchedule,
                    onDeleteSchedule = viewModel::deleteCloudSchedule,
                    onStopAllSchedules = viewModel::stopAllCloudSchedules,
                    onQuickCommand = viewModel::sendQuickCloudCommand,
                    onUninstallAgent = viewModel::uninstallCloudAgent,
                    onRemoveDeviceRecord = viewModel::removeCloudDeviceRecord
                )
            }
        }
    }

    if (showAddHallDialog) {
        AddHallDialog(
            onDismiss = { showAddHallDialog = false },
            onConfirm = { name, desc ->
                viewModel.createHall(name, desc)
                showAddHallDialog = false
            }
        )
    }

    if (showAddPcDialog) {
        PcEditorDialog(
            existing = editingPc,
            defaultPin = settings.defaultConnectionPin,
            bondedBtDevices = bondedBt,
            onRefreshBondedBt = viewModel::refreshBondedBluetoothDevices,
            onDismiss = {
                showAddPcDialog = false
                editingPc = null
            },
            onSave = { name, ip, port, pin, btAddr, btName, mode ->
                viewModel.savePc(
                    existingId = editingPc?.id ?: 0L,
                    name = name,
                    ipAddress = ip,
                    httpPort = port,
                    connectionPin = pin,
                    bluetoothAddress = btAddr,
                    bluetoothName = btName,
                    transportMode = mode
                )
                showAddPcDialog = false
                editingPc = null
            }
        )
    }

    if (showAddTvDialog) {
        TvEditorDialog(
            existing = editingTv,
            onDismiss = {
                showAddTvDialog = false
                editingTv = null
            },
            onSave = { name, brand, ip, port, psk, useAdb ->
                viewModel.saveTv(
                    existingId = editingTv?.id ?: 0L,
                    name = name,
                    brand = brand,
                    ipAddress = ip,
                    port = port,
                    psk = psk,
                    useAdbFallback = useAdb
                )
                showAddTvDialog = false
                editingTv = null
            }
        )
    }

    pairingState?.let { pState ->
        TvPairingDialog(
            state = pState,
            onSubmitPin = viewModel::submitTvPairingPin,
            onDismiss = viewModel::dismissTvPairing
        )
    }

    if (showUniformSwitchDialog) {
        val count = if (selectedTvIds.isEmpty()) tvs.size else selectedTvIds.size
        UniformInputSwitchDialog(
            targetTvCount = count,
            onSelectInput = { inputId ->
                showUniformSwitchDialog = false
                viewModel.switchUniformInputOnSelectedTvs(inputId)
            },
            onDismiss = { showUniformSwitchDialog = false }
        )
    }
}
