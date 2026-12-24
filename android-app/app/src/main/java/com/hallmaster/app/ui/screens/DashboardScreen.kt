package com.hallmaster.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bedtime
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Input
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeDown
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.hallmaster.app.data.db.HallProfileEntity
import com.hallmaster.app.data.db.PcDeviceEntity
import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.data.db.TvDeviceEntity
import org.json.JSONArray
import com.hallmaster.app.engine.ActiveIntervalLoop
import com.hallmaster.app.engine.BurstRunState
import com.hallmaster.app.engine.DeviceBadgeStatus
import com.hallmaster.app.engine.HallForegroundService
import com.hallmaster.app.engine.LivePcTimerUi
import com.hallmaster.app.engine.RepeatConfig
import com.hallmaster.app.network.pc.PcProtocol
import com.hallmaster.app.ui.components.DeliveryStatusBadge
import com.hallmaster.app.ui.components.LiveStatusHeader
import com.hallmaster.app.ui.components.RepeatModePanel
import com.hallmaster.app.ui.theme.HallColors
import androidx.compose.material.icons.filled.Visibility

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DashboardScreen(
    halls: List<HallProfileEntity>,
    activeHallId: Long,
    pcs: List<PcDeviceEntity>,
    tvs: List<TvDeviceEntity>,
    selectedPcIds: Set<Long>,
    selectedTvIds: Set<Long>,
    badges: Map<String, DeviceBadgeStatus>,
    livePcTimers: Map<Long, LivePcTimerUi>,
    repeatConfig: RepeatConfig,
    burstState: BurstRunState,
    intervalLoop: ActiveIntervalLoop,
    isDiscovering: Boolean,
    onSelectHall: (Long) -> Unit,
    onAddHallClick: () -> Unit,
    onDiscoverClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onToggleSelectAll: () -> Unit,
    onRepeatConfigChange: (RepeatConfig) -> Unit,
    onStopRepeats: () -> Unit,
    onTogglePcSelection: (Long) -> Unit,
    onToggleTvSelection: (Long) -> Unit,
    onAddPcClick: () -> Unit,
    onEditPcClick: (PcDeviceEntity) -> Unit,
    onDeletePcClick: (PcDeviceEntity) -> Unit,
    onBatchPcCommand: (command: String, labelAr: String, params: Map<String, Any?>) -> Unit,
    onSinglePcCommand: (pc: PcDeviceEntity, command: String, labelAr: String, params: Map<String, Any?>) -> Unit,
    onAddTvClick: () -> Unit,
    onEditTvClick: (TvDeviceEntity) -> Unit,
    onDeleteTvClick: (TvDeviceEntity) -> Unit,
    onPairTvClick: (TvDeviceEntity) -> Unit,
    onToggleTvAdb: (TvDeviceEntity) -> Unit,
    onPowerOffSelectedTvs: () -> Unit,
    onOpenUniformInputSwitch: () -> Unit,
    onPowerOffSingleTv: (TvDeviceEntity) -> Unit,
    onSwitchTvInput: (TvDeviceEntity, String) -> Unit,
    onMuteSingleTv: (TvDeviceEntity) -> Unit,
    onVolumeUpSingleTv: (TvDeviceEntity) -> Unit,
    onVolumeDownSingleTv: (TvDeviceEntity) -> Unit,
    onRefreshTvInputs: (TvDeviceEntity) -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            LiveStatusHeader(
                halls = halls,
                activeHallId = activeHallId,
                onlineTvs = tvs.count { it.isOnline },
                totalTvs = tvs.size,
                onlinePcs = pcs.count { it.isOnline },
                totalPcs = pcs.size,
                selectedCount = selectedPcIds.size + selectedTvIds.size,
                totalCount = pcs.size + tvs.size,
                isDiscovering = isDiscovering,
                onSelectHall = onSelectHall,
                onAddHallClick = onAddHallClick,
                onDiscoverClick = onDiscoverClick,
                onRefreshClick = onRefreshClick,
                onToggleSelectAll = onToggleSelectAll
            )
        }

        item {
            RepeatModePanel(
                config = repeatConfig,
                burstState = burstState,
                intervalLoop = intervalLoop,
                onConfigChange = onRepeatConfigChange,
                onStopAllRepeats = onStopRepeats
            )
        }

        // Batch PC Control Deck
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = HallColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HallColors.Border)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    val scopeLabel = if (selectedPcIds.isEmpty()) "كل أجهزة الكمبيوتر (${pcs.size})" else "المحدد (${selectedPcIds.size} كمبيوتر)"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "التحكم السريع — $scopeLabel",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = HallColors.TextPrimary
                        )
                    }

                    // Presentation & Blackout Row
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickActionButton("تعتيم الشاشة", Icons.Default.VisibilityOff, HallColors.Secondary) {
                            onBatchPcCommand(PcProtocol.CMD_BLACKOUT_TOGGLE, "تعتيم الشاشة", mapOf("enabled" to true))
                        }
                        QuickActionButton("فك التعتيم", Icons.Default.Visibility, HallColors.PrimaryDark) {
                            onBatchPcCommand(PcProtocol.CMD_BLACKOUT_TOGGLE, "فك التعتيم", mapOf("enabled" to false))
                        }
                        QuickActionButton("الشريحة التالية", Icons.Default.SkipNext, HallColors.PrimaryDark) {
                            onBatchPcCommand(PcProtocol.CMD_SLIDE_NEXT, "الشريحة التالية", emptyMap())
                        }
                        QuickActionButton("الشريحة السابقة", Icons.Default.SkipPrevious, HallColors.PrimaryDark) {
                            onBatchPcCommand(PcProtocol.CMD_SLIDE_PREV, "الشريحة السابقة", emptyMap())
                        }
                        QuickActionButton("تشغيل/إيقاف", Icons.Default.PlayArrow, HallColors.PrimaryDark) {
                            onBatchPcCommand(PcProtocol.CMD_MEDIA_PLAY_PAUSE, "تشغيل/إيقاف الوسائط", emptyMap())
                        }
                        QuickActionButton("رفع الصوت", Icons.Default.VolumeUp, HallColors.SurfaceElevated) {
                            onBatchPcCommand(PcProtocol.CMD_VOLUME_UP, "رفع الصوت", mapOf("step" to 5))
                        }
                        QuickActionButton("خفض الصوت", Icons.Default.VolumeDown, HallColors.SurfaceElevated) {
                            onBatchPcCommand(PcProtocol.CMD_VOLUME_DOWN, "خفض الصوت", mapOf("step" to 5))
                        }
                        QuickActionButton("كتم الصوت", Icons.Default.VolumeOff, HallColors.SurfaceElevated) {
                            onBatchPcCommand(PcProtocol.CMD_VOLUME_MUTE, "كتم الصوت", emptyMap())
                        }
                    }

                    // Power Row
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        QuickActionButton("قفل", Icons.Default.Lock, HallColors.SurfaceElevated) {
                            onBatchPcCommand(PcProtocol.CMD_LOCK, "قفل الشاشة", emptyMap())
                        }
                        QuickActionButton("سكون", Icons.Default.Bedtime, HallColors.SurfaceElevated) {
                            onBatchPcCommand(PcProtocol.CMD_SLEEP, "وضع السكون", emptyMap())
                        }
                        QuickActionButton("إعادة تشغيل", Icons.Default.RestartAlt, HallColors.Warning) {
                            onBatchPcCommand(PcProtocol.CMD_RESTART, "إعادة تشغيل فورية", mapOf("delay_seconds" to 0))
                        }
                        QuickActionButton("إغلاق الكمبيوتر", Icons.Default.PowerSettingsNew, HallColors.Danger) {
                            onBatchPcCommand(PcProtocol.CMD_SHUTDOWN, "إغلاق فوري للكمبيوتر", mapOf("delay_seconds" to 0))
                        }
                        QuickActionButton("إطفاء الشاشات", Icons.Default.Tv, HallColors.Danger) {
                            onPowerOffSelectedTvs()
                        }
                        QuickActionButton("تبديل موحّد سريع", Icons.Default.Input, HallColors.Secondary) {
                            onOpenUniformInputSwitch()
                        }
                    }
                }
            }
        }

        // PCs Section Header
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Computer, contentDescription = null, tint = HallColors.Primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "أجهزة الكمبيوتر (${pcs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(onClick = onAddPcClick) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إضافة PC")
                }
            }
        }

        if (pcs.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = HallColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HallColors.Border)
                ) {
                    Column(modifier = Modifier.padding(18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("لا توجد أجهزة كمبيوتر مضافة في هذه القاعة بعد", color = HallColors.TextMuted)
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "اضغط \"بحث تلقائي\" لاكتشاف أجهزة HallMaster على الشبكة أو \"إضافة PC\" لإضافة جهاز عبر IP أو البلوتوث.",
                            style = MaterialTheme.typography.bodySmall,
                            color = HallColors.TextMuted
                        )
                    }
                }
            }
        } else {
            items(pcs, key = { "pc_${it.id}" }) { pc ->
                PcDeviceCard(
                    pc = pc,
                    selected = pc.id in selectedPcIds,
                    badge = badges["pc:${pc.id}"],
                    activeTimer = livePcTimers[pc.id],
                    onToggleSelect = { onTogglePcSelection(pc.id) },
                    onEdit = { onEditPcClick(pc) },
                    onDelete = { onDeletePcClick(pc) },
                    onCommand = { cmd, label, params -> onSinglePcCommand(pc, cmd, label, params) }
                )
            }
        }

        // TVs Section Header
        item {
            Spacer(Modifier.height(4.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Tv, contentDescription = null, tint = HallColors.Secondary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "الشاشات الذكية (${tvs.size})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(onClick = onAddTvClick) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إضافة شاشة")
                }
            }
        }

        if (tvs.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = HallColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HallColors.Border)
                ) {
                    Text(
                        text = "اضغط \"بحث تلقائي\" لاكتشاف شاشات LG / Android TV / VIDAA / Samsung / Sony على الواي فاي أو الهوتسبوت، أو أضف شاشة يدوياً.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HallColors.TextMuted,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(tvs, key = { "tv_${it.id}" }) { tv ->
                TvDeviceCard(
                    tv = tv,
                    selected = tv.id in selectedTvIds,
                    badge = badges["tv:${tv.id}"],
                    onToggleSelect = { onToggleTvSelection(tv.id) },
                    onEdit = { onEditTvClick(tv) },
                    onDelete = { onDeleteTvClick(tv) },
                    onPair = { onPairTvClick(tv) },
                    onToggleAdb = { onToggleTvAdb(tv) },
                    onPowerOff = { onPowerOffSingleTv(tv) },
                    onMute = { onMuteSingleTv(tv) },
                    onVolUp = { onVolumeUpSingleTv(tv) },
                    onVolDown = { onVolumeDownSingleTv(tv) },
                    onSwitchInput = { inputId -> onSwitchTvInput(tv, inputId) },
                    onRefreshInputs = { onRefreshTvInputs(tv) }
                )
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}

@Composable
private fun QuickActionButton(
    label: String,
    icon: ImageVector,
    containerColor: Color,
    onClick: () -> Unit
) {
    Button(
        onClick = onClick,
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = Color.White
        ),
        shape = RoundedCornerShape(12.dp)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(6.dp))
        Text(label, style = MaterialTheme.typography.labelLarge)
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PcDeviceCard(
    pc: PcDeviceEntity,
    selected: Boolean,
    badge: DeviceBadgeStatus?,
    activeTimer: LivePcTimerUi?,
    onToggleSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onCommand: (command: String, labelAr: String, params: Map<String, Any?>) -> Unit
) {
    var sliderVol by remember(pc.id, pc.volume) { mutableFloatStateOf(pc.volume.toFloat()) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = HallColors.SurfaceCard,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (selected) HallColors.Primary else HallColors.Border)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Row 1: Checkbox + Online status + PC Name + Delivery Badge + Edit/Delete
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = selected, onCheckedChange = { onToggleSelect() })
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (pc.isOnline) HallColors.Success else HallColors.TextMuted)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = pc.name,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                DeliveryStatusBadge(badge)
                IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "تعديل", tint = HallColors.TextMuted, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = "حذف", tint = HallColors.Danger, modifier = Modifier.size(18.dp))
                }
            }

            // Row 2: IP & Bluetooth cleanly separated (no squeezing or tall wrapping)
            if (pc.ipAddress.isNotBlank() || pc.bluetoothAddress.isNotBlank()) {
                FlowRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (pc.ipAddress.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Wifi, contentDescription = null, modifier = Modifier.size(14.dp), tint = HallColors.Primary)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = "${pc.ipAddress}:${pc.httpPort}",
                                style = MaterialTheme.typography.bodySmall,
                                color = HallColors.TextMuted,
                                maxLines = 1
                            )
                        }
                    }
                    if (pc.bluetoothAddress.isNotBlank()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.Bluetooth, contentDescription = null, modifier = Modifier.size(14.dp), tint = HallColors.Secondary)
                            Spacer(Modifier.width(4.dp))
                            Text(
                                text = pc.bluetoothName.ifBlank { pc.bluetoothAddress },
                                style = MaterialTheme.typography.bodySmall,
                                color = HallColors.TextMuted,
                                maxLines = 1
                            )
                        }
                    }
                }
            }

            if (activeTimer != null) {
                Surface(
                    color = HallColors.Warning.copy(alpha = 0.14f),
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, HallColors.Warning.copy(alpha = 0.5f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val actionTxt = if (activeTimer.timerType == PcProtocol.CMD_RESTART) "إعادة تشغيل صامتة" else "إغلاق صامت"
                        Text(
                            text = "⏳ $actionTxt خلال ${HallForegroundService.formatSeconds(activeTimer.remainingSeconds)}",
                            color = HallColors.Warning,
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold
                        )
                        FilledTonalButton(
                            onClick = { onCommand(PcProtocol.CMD_CANCEL_TIMER, "إلغاء التايمر", emptyMap()) }
                        ) {
                            Text("إلغاء التايمر", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            // Volume slider for individual PC
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                IconButton(onClick = { onCommand(PcProtocol.CMD_VOLUME_MUTE, "كتم الصوت", emptyMap()) }) {
                    Icon(
                        imageVector = if (pc.muted) Icons.Default.VolumeOff else Icons.Default.VolumeUp,
                        contentDescription = "كتم",
                        tint = if (pc.muted) HallColors.Danger else HallColors.Primary
                    )
                }
                Slider(
                    value = sliderVol,
                    onValueChange = { sliderVol = it },
                    onValueChangeFinished = {
                        onCommand(PcProtocol.CMD_SET_VOLUME, "ضبط الصوت", mapOf("level" to sliderVol.toInt()))
                    },
                    valueRange = 0f..100f,
                    modifier = Modifier.weight(1f)
                )
                Text("${sliderVol.toInt()}%", style = MaterialTheme.typography.labelMedium, color = HallColors.TextMuted)
            }

            // Presentation & Media Controls Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalButton(
                    onClick = { onCommand(PcProtocol.CMD_BLACKOUT_TOGGLE, "تعتيم الشاشة", mapOf("enabled" to true)) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.VisibilityOff, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("تعتيم", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
                OutlinedButton(
                    onClick = { onCommand(PcProtocol.CMD_BLACKOUT_TOGGLE, "فك التعتيم", mapOf("enabled" to false)) },
                    modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Icon(Icons.Default.Visibility, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("فك التعتيم", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilledTonalIconButton(onClick = { onCommand(PcProtocol.CMD_SLIDE_PREV, "السابق", emptyMap()) }) {
                    Icon(Icons.Default.SkipPrevious, contentDescription = "السابق")
                }
                FilledTonalIconButton(onClick = { onCommand(PcProtocol.CMD_MEDIA_PLAY_PAUSE, "تشغيل/إيقاف", emptyMap()) }) {
                    Icon(Icons.Default.PlayArrow, contentDescription = "تشغيل/إيقاف")
                }
                FilledTonalIconButton(onClick = { onCommand(PcProtocol.CMD_SLIDE_NEXT, "التالي", emptyMap()) }) {
                    Icon(Icons.Default.SkipNext, contentDescription = "التالي")
                }
            }

            // Power & Lock Row (Lock + Restart + Shutdown, zero text clipping)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { onCommand(PcProtocol.CMD_LOCK, "قفل ${pc.name}", emptyMap()) },
                    modifier = Modifier.weight(0.9f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    Icon(Icons.Default.Lock, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("قفل", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }

                Button(
                    onClick = { onCommand(PcProtocol.CMD_RESTART, "إعادة تشغيل ${pc.name}", mapOf("delay_seconds" to 0)) },
                    modifier = Modifier.weight(1.35f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HallColors.Warning,
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Default.RestartAlt, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إعادة تشغيل", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }

                Button(
                    onClick = { onCommand(PcProtocol.CMD_SHUTDOWN, "إغلاق ${pc.name}", mapOf("delay_seconds" to 0)) },
                    modifier = Modifier.weight(0.95f),
                    shape = RoundedCornerShape(12.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = HallColors.Danger,
                        contentColor = Color.White
                    )
                ) {
                    Icon(Icons.Default.PowerSettingsNew, contentDescription = null, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("إطفاء", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TvDeviceCard(
    tv: TvDeviceEntity,
    selected: Boolean,
    badge: DeviceBadgeStatus?,
    onToggleSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onPair: () -> Unit,
    onToggleAdb: () -> Unit,
    onPowerOff: () -> Unit,
    onMute: () -> Unit,
    onVolUp: () -> Unit,
    onVolDown: () -> Unit,
    onSwitchInput: (String) -> Unit,
    onRefreshInputs: () -> Unit
) {
    val inputs = remember(tv.availableInputsJson) {
        runCatching {
            val arr = JSONArray(tv.availableInputsJson)
            List(arr.length()) { idx -> arr.getString(idx) }
        }.getOrDefault(listOf("HDMI 1", "HDMI 2", "HDMI 3", "HDMI 4", "AV", "TV"))
    }
    val brand = tv.tvBrand()
    val isPaired = tv.pairingToken.isNotBlank()

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = HallColors.SurfaceCard,
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, if (selected) HallColors.Secondary else HallColors.Border)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Checkbox(checked = selected, onCheckedChange = { onToggleSelect() })
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(if (tv.isOnline) HallColors.Success else HallColors.TextMuted)
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = tv.name,
                    fontWeight = FontWeight.Bold,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                DeliveryStatusBadge(badge)
                IconButton(onClick = onEdit, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = "تعديل", tint = HallColors.TextMuted, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = onDelete, modifier = Modifier.size(36.dp)) {
                    Icon(Icons.Default.Delete, contentDescription = "حذف", tint = HallColors.Danger, modifier = Modifier.size(18.dp))
                }
            }
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "${brand.labelAr} • ${tv.ipAddress}:${tv.port}",
                    style = MaterialTheme.typography.bodySmall,
                    color = HallColors.TextMuted,
                    maxLines = 1
                )
                if (isPaired) {
                    Text(
                        text = "• مقترن ✓",
                        style = MaterialTheme.typography.bodySmall,
                        color = HallColors.Success,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1
                    )
                }
            }

            // Quick Input Chips per TV
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                inputs.forEach { inputId ->
                    FilterChip(
                        selected = tv.lastInput.equals(inputId, ignoreCase = true),
                        onClick = { onSwitchInput(inputId) },
                        leadingIcon = { Icon(Icons.Default.Input, contentDescription = null, modifier = Modifier.size(14.dp)) },
                        label = { Text(inputId, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }

            // Controls Row
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    FilledTonalButton(onClick = onPair) {
                        Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (isPaired) "إعادة اقتران" else "اقتران")
                    }
                    if (brand == TvBrand.ANDROID_TV) {
                        FilterChip(
                            selected = tv.useAdbFallback,
                            onClick = onToggleAdb,
                            label = { Text("ADB 5555") }
                        )
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    FilledTonalIconButton(onClick = onRefreshInputs) {
                        Icon(Icons.Default.Refresh, contentDescription = "تحديث المداخل")
                    }
                    FilledTonalIconButton(onClick = onVolDown) {
                        Icon(Icons.Default.VolumeDown, contentDescription = "خفض الصوت")
                    }
                    FilledTonalIconButton(onClick = onMute) {
                        Icon(Icons.Default.VolumeOff, contentDescription = "كتم")
                    }
                    FilledTonalIconButton(onClick = onVolUp) {
                        Icon(Icons.Default.VolumeUp, contentDescription = "رفع الصوت")
                    }
                    FilledTonalIconButton(onClick = onPowerOff) {
                        Icon(Icons.Default.PowerSettingsNew, contentDescription = "إطفاء الشاشة", tint = HallColors.Danger)
                    }
                }
            }
        }
    }
}
