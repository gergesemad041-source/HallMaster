package com.hallmaster.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.DeleteForever
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.StopCircle
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.VolumeOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hallmaster.app.data.prefs.AppSettings
import com.hallmaster.app.network.cloud.CloudPcRecord
import com.hallmaster.app.network.cloud.CloudScheduleRule
import com.hallmaster.app.ui.theme.HallColors
import java.time.LocalDate
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Visibility

private val ACTION_LABELS = mapOf(
    "shutdown" to "إطفاء كامل",
    "restart" to "إعادة تشغيل",
    "sleep" to "سكون",
    "lock" to "قفل ويندوز",
    "blackout_on" to "تعتيم الشاشة",
    "blackout_off" to "إلغاء التعتيم",
    "blackout_toggle" to "تبديل التعتيم",
    "volume_mute" to "كتم الصوت",
    "volume_unmute" to "إلغاء الكتم"
)

private val WEEKDAY_OPTIONS = listOf(
    5 to "السبت",
    6 to "الأحد",
    0 to "الإثنين",
    1 to "الثلاثاء",
    2 to "الأربعاء",
    3 to "الخميس",
    4 to "الجمعة"
)

private val WEEKDAY_MAP = WEEKDAY_OPTIONS.toMap()

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun CloudScheduleScreen(
    settings: AppSettings,
    devices: List<CloudPcRecord>,
    isLoading: Boolean,
    busyMessage: String?,
    errorMessage: String?,
    onSaveCloudConfig: (String, String, String) -> Unit,
    onRefreshDevices: () -> Unit,
    onUpsertSchedule: (String, CloudScheduleRule) -> Unit,
    onDeleteSchedule: (String, String) -> Unit,
    onStopAllSchedules: (String) -> Unit,
    onQuickCommand: (String, String) -> Unit,
    onUninstallAgent: (String, String) -> Unit,
    onRemoveDeviceRecord: (String) -> Unit
) {
    var selectedDeviceId by remember { mutableStateOf<String?>(null) }
    var showConfigEditor by remember(settings.vaultKey) { mutableStateOf(settings.vaultKey.length < 24) }
    var editingRule by remember { mutableStateOf<CloudScheduleRule?>(null) }
    var showRuleDialog by remember { mutableStateOf(false) }
    var copyRuleTarget by remember { mutableStateOf<CloudScheduleRule?>(null) }
    var showUninstallDialog by remember { mutableStateOf(false) }

    LaunchedEffect(settings.firebaseUrl, settings.vaultKey) {
        if (settings.firebaseUrl.isNotBlank() && settings.vaultKey.length >= 24) {
            onRefreshDevices()
        }
    }

    val selectedDevice = devices.find { it.deviceId == selectedDeviceId }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp)
    ) {
        // Top Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectedDevice != null) {
                    IconButton(onClick = { selectedDeviceId = null }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "رجوع", tint = HallColors.Primary)
                    }
                } else {
                    Icon(Icons.Default.Cloud, contentDescription = null, tint = HallColors.Primary)
                    Spacer(Modifier.width(8.dp))
                }
                Column {
                    Text(
                        text = selectedDevice?.displayName ?: "التحكم السحابي والجداول",
                        color = HallColors.TextPrimary,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (selectedDevice != null) "إدارة مستقلة لجداول هذا الجهاز" else "تحكم وإيقاف عن بُعد من أي شبكة",
                        color = HallColors.TextMuted,
                        fontSize = 12.sp
                    )
                }
            }
            Row {
                IconButton(onClick = { showConfigEditor = !showConfigEditor }) {
                    Icon(Icons.Default.Settings, contentDescription = "إعدادات السحابة", tint = HallColors.TextMuted)
                }
                IconButton(onClick = onRefreshDevices, enabled = !isLoading) {
                    Icon(Icons.Default.Refresh, contentDescription = "تحديث", tint = HallColors.Primary)
                }
            }
        }

        if (isLoading || busyMessage != null) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = HallColors.Primary)
            if (busyMessage != null) {
                Text(busyMessage, color = HallColors.Primary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
            }
        }

        if (!errorMessage.isNullOrBlank()) {
            Spacer(Modifier.height(8.dp))
            Surface(
                color = HallColors.Danger.copy(alpha = 0.18f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = errorMessage,
                    color = Color(0xFFFCA5A5),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(10.dp)
                )
            }
        }

        if (showConfigEditor) {
            Spacer(Modifier.height(10.dp))
            CloudConfigCard(
                settings = settings,
                onSave = { fb, vk, pin ->
                    onSaveCloudConfig(fb, vk, pin)
                    showConfigEditor = false
                }
            )
        }

        Spacer(Modifier.height(10.dp))

        if (selectedDevice == null) {
            // Device List
            if (devices.isEmpty() && !isLoading) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Computer, contentDescription = null, tint = HallColors.TextMuted, modifier = Modifier.size(48.dp))
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = if (settings.vaultKey.length < 24)
                                "أدخل مفتاح الخزنة (Vault Key) و Admin PIN للاتصال بأجهزتك"
                            else
                                "لا توجد أجهزة مسجّلة على السحابة بعد",
                            color = HallColors.TextMuted,
                            fontSize = 14.sp
                        )
                    }
                }
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(devices, key = { it.deviceId }) { pc ->
                        CloudPcListCard(
                            pc = pc,
                            onOpen = { selectedDeviceId = pc.deviceId },
                            onQuickStopAll = { onStopAllSchedules(pc.deviceId) },
                            onRemoveRecord = { onRemoveDeviceRecord(pc.deviceId) }
                        )
                    }
                }
            }
        } else {
            // Selected Device Detail + Independent Mix Schedules
            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = HallColors.SurfaceCard),
                        border = BorderStroke(1.dp, HallColors.Border)
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OnlineStatusBadge(selectedDevice)
                                Text(
                                    text = "آخر ظهور: ${formatRelativeTime(selectedDevice.lastSeenEpoch)}",
                                    color = HallColors.TextMuted,
                                    fontSize = 12.sp
                                )
                            }
                            Spacer(Modifier.height(10.dp))
                            Button(
                                onClick = { onStopAllSchedules(selectedDevice.deviceId) },
                                colors = ButtonDefaults.buttonColors(containerColor = HallColors.Danger),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Icon(Icons.Default.StopCircle, contentDescription = null)
                                Spacer(Modifier.width(6.dp))
                                Text("إيقاف كل الجداول على هذا الجهاز فوراً", fontWeight = FontWeight.Bold)
                            }
                            Spacer(Modifier.height(10.dp))
                            Text("أوامر فورية عن بُعد:", color = HallColors.TextMuted, fontSize = 12.sp)
                            Spacer(Modifier.height(6.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                QuickRemoteBtn("تعتيم", Icons.Default.VisibilityOff) { onQuickCommand(selectedDevice.deviceId, "blackout_on") }
                                QuickRemoteBtn("فك التعتيم", Icons.Default.Visibility) { onQuickCommand(selectedDevice.deviceId, "blackout_off") }
                                QuickRemoteBtn("السابق", Icons.Default.SkipPrevious) { onQuickCommand(selectedDevice.deviceId, "slide_prev") }
                                QuickRemoteBtn("تشغيل/إيقاف", Icons.Default.PlayArrow) { onQuickCommand(selectedDevice.deviceId, "media_play_pause") }
                                QuickRemoteBtn("التالي", Icons.Default.SkipNext) { onQuickCommand(selectedDevice.deviceId, "slide_next") }
                                QuickRemoteBtn("كتم", Icons.Default.VolumeOff) { onQuickCommand(selectedDevice.deviceId, "volume_mute") }
                                QuickRemoteBtn("قفل", Icons.Default.Lock) { onQuickCommand(selectedDevice.deviceId, "lock") }
                                QuickRemoteBtn("إعادة تشغيل", Icons.Default.RestartAlt) { onQuickCommand(selectedDevice.deviceId, "restart") }
                                QuickRemoteBtn("إطفاء", Icons.Default.PowerSettingsNew, danger = true) { onQuickCommand(selectedDevice.deviceId, "shutdown") }
                            }
                        }
                    }
                }

                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "جداول هذا الجهاز (${selectedDevice.schedules.size})",
                            color = HallColors.TextPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp
                        )
                        Button(
                            onClick = {
                                editingRule = null
                                showRuleDialog = true
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = HallColors.Primary)
                        ) {
                            Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("جدول جديد", fontWeight = FontWeight.Bold)
                        }
                    }
                }

                if (selectedDevice.schedules.isEmpty()) {
                    item {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = HallColors.SurfaceCard),
                            border = BorderStroke(1.dp, HallColors.Border),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "لا توجد جداول على هذا الجهاز. اضغط «جدول جديد» لتحديد اليوم والوقت وميكس الأوامر.",
                                color = HallColors.TextMuted,
                                fontSize = 13.sp,
                                modifier = Modifier.padding(14.dp)
                            )
                        }
                    }
                } else {
                    items(selectedDevice.schedules, key = { it.id }) { rule ->
                        ScheduleRuleCard(
                            rule = rule,
                            canCopy = devices.size > 1,
                            onToggle = {
                                onUpsertSchedule(selectedDevice.deviceId, rule.copy(enabled = !rule.enabled))
                            },
                            onEdit = {
                                editingRule = rule
                                showRuleDialog = true
                            },
                            onCopy = { copyRuleTarget = rule },
                            onDelete = { onDeleteSchedule(selectedDevice.deviceId, rule.id) }
                        )
                    }
                }

                item {
                    Spacer(Modifier.height(6.dp))
                    Card(
                        colors = CardDefaults.cardColors(containerColor = HallColors.SurfaceCard),
                        border = BorderStroke(1.dp, HallColors.Danger.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(Modifier.padding(14.dp)) {
                            Text("منطقة الأمان — إزالة البرنامج عن بُعد", color = Color(0xFFF87171), fontWeight = FontWeight.Bold, fontSize = 14.sp)
                            Text(
                                "سيتم إيقاف الخدمة وحذف Micro Soft بالكامل من هذا الكمبيوتر (يتطلب Admin PIN).",
                                color = HallColors.TextMuted,
                                fontSize = 12.sp
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedButton(
                                onClick = { showUninstallDialog = true },
                                border = BorderStroke(1.dp, HallColors.Danger),
                                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFF87171))
                            ) {
                                Icon(Icons.Default.DeleteForever, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("إلغاء تثبيت البرنامج نهائياً")
                            }
                        }
                    }
                }
            }
        }
    }

    if (showRuleDialog && selectedDevice != null) {
        ScheduleBuilderDialog(
            initial = editingRule,
            onDismiss = {
                showRuleDialog = false
                editingRule = null
            },
            onSave = { rule ->
                showRuleDialog = false
                editingRule = null
                onUpsertSchedule(selectedDevice.deviceId, rule)
            }
        )
    }

    if (copyRuleTarget != null && selectedDevice != null) {
        val others = devices.filter { it.deviceId != selectedDevice.deviceId && !it.uninstalled }
        AlertDialog(
            onDismissRequest = { copyRuleTarget = null },
            containerColor = HallColors.Surface,
            title = { Text("نسخ الجدول لجهاز آخر", color = HallColors.TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    others.forEach { targetPc ->
                        OutlinedButton(
                            onClick = {
                                val cloned = copyRuleTarget!!.copy(id = "")
                                copyRuleTarget = null
                                onUpsertSchedule(targetPc.deviceId, cloned)
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(targetPc.displayName, color = HallColors.TextPrimary)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { copyRuleTarget = null }) { Text("إغلاق") }
            }
        )
    }

    if (showUninstallDialog && selectedDevice != null) {
        var confirmPin by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showUninstallDialog = false },
            containerColor = HallColors.Surface,
            title = { Text("تأكيد إلغاء التثبيت عن بُعد", color = Color(0xFFF87171)) },
            text = {
                Column {
                    Text(
                        "أدخل Admin PIN لإزالة Micro Soft نهائياً من «${selectedDevice.displayName}»:",
                        color = HallColors.TextPrimary,
                        fontSize = 13.sp
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = confirmPin,
                        onValueChange = { confirmPin = it },
                        label = { Text("Admin PIN") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (confirmPin.length >= 4) {
                            showUninstallDialog = false
                            onUninstallAgent(selectedDevice.deviceId, confirmPin.trim())
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = HallColors.Danger)
                ) { Text("إزالة نهائياً") }
            },
            dismissButton = {
                TextButton(onClick = { showUninstallDialog = false }) { Text("إلغاء") }
            }
        )
    }
}

@Composable
private fun CloudConfigCard(
    settings: AppSettings,
    onSave: (String, String, String) -> Unit
) {
    var fbUrl by remember(settings.firebaseUrl) { mutableStateOf(settings.firebaseUrl) }
    var vaultKey by remember(settings.vaultKey) { mutableStateOf(settings.vaultKey) }
    var adminPin by remember(settings.defaultAdminPin) { mutableStateOf(settings.defaultAdminPin) }

    Card(
        colors = CardDefaults.cardColors(containerColor = HallColors.SurfaceCard),
        border = BorderStroke(1.dp, HallColors.Primary.copy(alpha = 0.4f))
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("إعدادات الربط السحابي (تُحفظ مرة واحدة)", color = HallColors.Primary, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            OutlinedTextField(
                value = fbUrl,
                onValueChange = { fbUrl = it },
                label = { Text("Firebase Realtime DB URL") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = vaultKey,
                onValueChange = { vaultKey = it },
                label = { Text("Vault Key (من ملف vault_key.txt)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = adminPin,
                onValueChange = { adminPin = it },
                label = { Text("Admin PIN الافتراضي للأجهزة") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                onClick = { onSave(fbUrl, vaultKey, adminPin) },
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("حفظ واتصال بالسحابة", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun CloudPcListCard(
    pc: CloudPcRecord,
    onOpen: () -> Unit,
    onQuickStopAll: () -> Unit,
    onRemoveRecord: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = HallColors.SurfaceCard),
        border = BorderStroke(1.dp, if (pc.isLiveOnline) HallColors.Success.copy(alpha = 0.45f) else HallColors.Border),
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onOpen() }
    ) {
        Column(Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Computer, contentDescription = null, tint = HallColors.Primary)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(pc.displayName, color = HallColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(pc.hostname, color = HallColors.TextMuted, fontSize = 12.sp)
                    }
                }
                OnlineStatusBadge(pc)
            }
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "جداول نشطة: ${pc.activeSchedulesCount} / ${pc.schedules.size} • ${formatRelativeTime(pc.lastSeenEpoch)}",
                    color = HallColors.TextMuted,
                    fontSize = 12.sp
                )
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (pc.activeSchedulesCount > 0) {
                        TextButton(onClick = onQuickStopAll) {
                            Text("إيقاف الجداول", color = HallColors.Danger, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (pc.uninstalled) {
                        IconButton(onClick = onRemoveRecord) {
                            Icon(Icons.Default.Delete, contentDescription = "حذف السجل", tint = HallColors.TextMuted, modifier = Modifier.size(18.dp))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OnlineStatusBadge(pc: CloudPcRecord) {
    val (bg, fg, label) = when {
        pc.uninstalled -> Triple(HallColors.Danger.copy(alpha = 0.2f), Color(0xFFFCA5A5), "تمت الإزالة")
        pc.isLiveOnline -> Triple(HallColors.Success.copy(alpha = 0.2f), Color(0xFF4ADE80), "متصل الآن")
        else -> Triple(HallColors.SurfaceElevated, HallColors.TextMuted, "غير متصل")
    }
    Surface(color = bg, shape = RoundedCornerShape(999.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(fg))
            Spacer(Modifier.width(6.dp))
            Text(label, color = fg, fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun QuickRemoteBtn(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    danger: Boolean = false,
    onClick: () -> Unit
) {
    OutlinedButton(
        onClick = onClick,
        border = BorderStroke(1.dp, if (danger) HallColors.Danger else HallColors.Border),
        colors = ButtonDefaults.outlinedButtonColors(contentColor = if (danger) Color(0xFFF87171) else HallColors.TextPrimary)
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(4.dp))
        Text(label, fontSize = 12.sp)
    }
}

@Composable
private fun ScheduleRuleCard(
    rule: CloudScheduleRule,
    canCopy: Boolean,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val whenText = when (rule.scheduleMode) {
        "date" -> "يوم: ${rule.startDate}"
        "date_range" -> "من ${rule.startDate} إلى ${rule.endDate}"
        "weekdays" -> "أيام: ${rule.weekdays.mapNotNull { WEEKDAY_MAP[it] }.joinToString("، ")}"
        else -> rule.startDate
    }
    val sep = if (rule.actionMode == "simultaneous") " + " else " ← "
    val actsText = rule.actions.joinToString(sep) { ACTION_LABELS[it] ?: it }
    val runsText = if (rule.maxRuns > 0) "${rule.state.windowRuns}/${rule.maxRuns}" else "${rule.state.windowRuns} (مفتوح)"

    Card(
        colors = CardDefaults.cardColors(containerColor = HallColors.SurfaceCard),
        border = BorderStroke(1.dp, if (rule.enabled) HallColors.Primary.copy(alpha = 0.5f) else HallColors.Border),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(rule.name, color = HallColors.TextPrimary, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                Surface(
                    color = if (rule.enabled) HallColors.Success.copy(alpha = 0.2f) else HallColors.SurfaceElevated,
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(
                        text = if (rule.enabled) "مفعّل" else "متوقف",
                        color = if (rule.enabled) Color(0xFF4ADE80) else HallColors.TextMuted,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp)
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            Text("$whenText  |  ${rule.startTime} ← ${rule.endTime}", color = HallColors.TextMuted, fontSize = 12.sp)
            Text("كل ${rule.intervalMinutes} دقيقة  |  المرات: $runsText", color = HallColors.TextMuted, fontSize = 12.sp)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "الميكس (${if (rule.actionMode == "simultaneous") "معاً" else "متسلسل"}): $actsText",
                color = HallColors.Primary,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium
            )
            if (rule.state.lastResult.isNotBlank()) {
                Text("آخر تنفيذ: ${rule.state.lastResult}", color = HallColors.TextMuted, fontSize = 11.sp)
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = HallColors.Border)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = onToggle) {
                    Icon(if (rule.enabled) Icons.Default.Pause else Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(if (rule.enabled) "إيقاف" else "تشغيل", color = if (rule.enabled) HallColors.Warning else HallColors.Success)
                }
                TextButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("تعديل")
                }
                if (canCopy) {
                    TextButton(onClick = onCopy) {
                        Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("نسخ")
                    }
                }
                Spacer(Modifier.weight(1f))
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "حذف", tint = HallColors.Danger, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun ScheduleBuilderDialog(
    initial: CloudScheduleRule?,
    onDismiss: () -> Unit,
    onSave: (CloudScheduleRule) -> Unit
) {
    val today = remember { LocalDate.now().toString() }
    var name by remember { mutableStateOf(initial?.name ?: "جدول القاعة") }
    var mode by remember { mutableStateOf(initial?.scheduleMode ?: "date") }
    var startDate by remember { mutableStateOf(initial?.startDate?.ifBlank { today } ?: today) }
    var endDate by remember { mutableStateOf(initial?.endDate?.ifBlank { today } ?: today) }
    val selectedWeekdays = remember { mutableStateListOf<Int>().apply { addAll(initial?.weekdays ?: emptyList()) } }
    var startTime by remember { mutableStateOf(initial?.startTime ?: "17:00") }
    var endTime by remember { mutableStateOf(initial?.endTime ?: "19:00") }
    var intervalStr by remember { mutableStateOf((initial?.intervalMinutes ?: 2.0).toString()) }
    var maxRunsStr by remember { mutableStateOf((initial?.maxRuns ?: 0).toString()) }
    var actionMode by remember { mutableStateOf(initial?.actionMode ?: "sequence") }
    val selectedActions = remember { mutableStateListOf<String>().apply { addAll(initial?.actions ?: listOf("shutdown")) } }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = HallColors.Surface,
        title = {
            Text(
                text = if (initial == null) "إضافة جدول تلقائي / ميكس" else "تعديل الجدول",
                color = HallColors.TextPrimary,
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم الجدول") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Text("نظام اليوم:", color = HallColors.TextMuted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(selected = mode == "date", onClick = { mode = "date" }, label = { Text("يوم محدد") })
                    FilterChip(selected = mode == "date_range", onClick = { mode = "date_range" }, label = { Text("فترة تواريخ") })
                    FilterChip(selected = mode == "weekdays", onClick = { mode = "weekdays" }, label = { Text("أيام أسبوعية") })
                }

                if (mode != "weekdays") {
                    OutlinedTextField(
                        value = startDate,
                        onValueChange = { startDate = it },
                        label = { Text(if (mode == "date") "التاريخ (YYYY-MM-DD)" else "تاريخ البداية (YYYY-MM-DD)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (mode == "date_range") {
                    OutlinedTextField(
                        value = endDate,
                        onValueChange = { endDate = it },
                        label = { Text("تاريخ النهاية (YYYY-MM-DD)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (mode == "weekdays") {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        WEEKDAY_OPTIONS.forEach { (code, label) ->
                            val picked = code in selectedWeekdays
                            FilterChip(
                                selected = picked,
                                onClick = {
                                    if (picked) selectedWeekdays.remove(code) else selectedWeekdays.add(code)
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = startTime,
                        onValueChange = { startTime = it },
                        label = { Text("البداية HH:MM") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = endTime,
                        onValueChange = { endTime = it },
                        label = { Text("النهاية HH:MM") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = intervalStr,
                        onValueChange = { intervalStr = it },
                        label = { Text("كل (دقيقة)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = maxRunsStr,
                        onValueChange = { maxRunsStr = it },
                        label = { Text("عدد المرات (0=مفتوح)") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text("طريقة تنفيذ الميكس:", color = HallColors.TextMuted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    FilterChip(
                        selected = actionMode == "sequence",
                        onClick = { actionMode = "sequence" },
                        label = { Text("بالترتيب (أمر كل مرة)") }
                    )
                    FilterChip(
                        selected = actionMode == "simultaneous",
                        onClick = { actionMode = "simultaneous" },
                        label = { Text("معاً في نفس اللحظة") }
                    )
                }

                Text("اضغط لإضافة أوامر للميكس:", color = HallColors.TextMuted, fontSize = 12.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    ACTION_LABELS.forEach { (key, label) ->
                        OutlinedButton(onClick = { selectedActions.add(key) }) {
                            Text("+ $label", fontSize = 11.sp)
                        }
                    }
                }

                Text("الأوامر المختارة (اضغط للحذف):", color = HallColors.Primary, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                if (selectedActions.isEmpty()) {
                    Text("لم يتم اختيار أوامر بعد", color = HallColors.Danger, fontSize = 12.sp)
                } else {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        selectedActions.forEachIndexed { idx, act ->
                            Surface(
                                color = HallColors.PrimaryDark,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.clickable { selectedActions.removeAt(idx) }
                            ) {
                                Text(
                                    text = "${idx + 1}. ${ACTION_LABELS[act] ?: act} ×",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                    }
                }

                if (validationError != null) {
                    Text(validationError!!, color = HallColors.Danger, fontSize = 12.sp)
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                if (selectedActions.isEmpty()) {
                    validationError = "اختر أمر واحد على الأقل"
                    return@Button
                }
                if (mode == "weekdays" && selectedWeekdays.isEmpty()) {
                    validationError = "اختر يوم واحد من الأسبوع على الأقل"
                    return@Button
                }
                val interval = intervalStr.toDoubleOrNull()
                if (interval == null || interval < 0.1) {
                    validationError = "أدخل مدة تكرار صحيحة بالدقائق"
                    return@Button
                }
                val maxRuns = (maxRunsStr.toIntOrNull() ?: 0).coerceAtLeast(0)
                onSave(
                    CloudScheduleRule(
                        id = initial?.id ?: "",
                        name = name.trim().ifBlank { "جدول تلقائي" },
                        enabled = initial?.enabled ?: true,
                        scheduleMode = mode,
                        startDate = startDate.trim(),
                        endDate = if (mode == "date") startDate.trim() else endDate.trim(),
                        weekdays = selectedWeekdays.sorted(),
                        startTime = startTime.trim(),
                        endTime = endTime.trim(),
                        intervalMinutes = interval,
                        maxRuns = maxRuns,
                        actionMode = actionMode,
                        actions = selectedActions.toList()
                    )
                )
            }) { Text("حفظ الجدول") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

private fun formatRelativeTime(epochSec: Long): String {
    if (epochSec <= 0L) return "غير معروف"
    val diff = (System.currentTimeMillis() / 1000L) - epochSec
    return when {
        diff < 15 -> "الآن"
        diff < 60 -> "منذ $diff ثانية"
        diff < 3600 -> "منذ ${diff / 60} دقيقة"
        diff < 86400 -> "منذ ${diff / 3600} ساعة"
        else -> "منذ ${diff / 86400} يوم"
    }
}
