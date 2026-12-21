package com.hallmaster.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Input
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hallmaster.app.data.db.HallSceneEntity
import com.hallmaster.app.data.db.InputSceneEntity
import com.hallmaster.app.data.db.InputSceneMappingEntity
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.ui.theme.HallColors
import org.json.JSONArray

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ScenesScreen(
    hallScenes: List<HallSceneEntity>,
    inputScenes: List<InputSceneEntity>,
    mappings: List<InputSceneMappingEntity>,
    tvs: List<TvDeviceEntity>,
    onSaveHallScene: (
        existingId: Long,
        name: String,
        powerOffTvs: Boolean,
        pcAction: String,
        mutePcs: Boolean,
        pcDelayMinutes: Int,
        inputSceneId: Long?
    ) -> Unit,
    onExecuteHallScene: (HallSceneEntity) -> Unit,
    onDeleteHallScene: (HallSceneEntity) -> Unit,
    onSaveInputScene: (existingId: Long, name: String, mappings: Map<Long, String>) -> Unit,
    onExecuteInputScene: (InputSceneEntity) -> Unit,
    onDeleteInputScene: (InputSceneEntity) -> Unit
) {
    var showHallSceneDialog by remember { mutableStateOf(false) }
    var editingHallScene by remember { mutableStateOf<HallSceneEntity?>(null) }

    var showInputSceneDialog by remember { mutableStateOf(false) }
    var editingInputScene by remember { mutableStateOf<InputSceneEntity?>(null) }

    val tvById = remember(tvs) { tvs.associateBy { it.id } }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // ---- Section 1: Heterogeneous Input Scenes (Different Ports per TV in One Tap) ----
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Input, contentDescription = null, tint = HallColors.Secondary)
                    Spacer(Modifier.width(8.dp))
                    Text("مشاهد المداخل المتباينة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        editingInputScene = null
                        showInputSceneDialog = true
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("مشهد مداخل")
                }
            }
        }

        if (inputScenes.isEmpty()) {
            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = HallColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HallColors.Border)
                ) {
                    Text(
                        text = "أنشئ مشهد مداخل مثل \"وضع الكمبيوتر\" أو \"وضع الرسيفر/الكاميرا\" وحدد لكل شاشة منفذها المستقل (مثلاً شاشة 1 -> HDMI 1، شاشة 2 -> HDMI 3، شاشة 3 -> AV) لتبديلها جميعاً بضغطة واحدة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HallColors.TextMuted,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }
        } else {
            items(inputScenes, key = { "is_${it.id}" }) { scene ->
                val sceneMaps = mappings.filter { it.sceneId == scene.id }
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = HallColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HallColors.Border)
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(scene.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                                Text(
                                    "عدد الشاشات المربوطة: ${sceneMaps.size}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = HallColors.TextMuted
                                )
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Button(
                                    onClick = { onExecuteInputScene(scene) },
                                    colors = ButtonDefaults.buttonColors(containerColor = HallColors.Secondary)
                                ) {
                                    Icon(Icons.Default.PlayCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("تشغيل")
                                }
                                IconButton(
                                    onClick = {
                                        editingInputScene = scene
                                        showInputSceneDialog = true
                                    }
                                ) {
                                    Icon(Icons.Default.Edit, contentDescription = "تعديل", tint = HallColors.TextMuted)
                                }
                                IconButton(onClick = { onDeleteInputScene(scene) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "حذف", tint = HallColors.Danger)
                                }
                            }
                        }

                        if (sceneMaps.isNotEmpty()) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                sceneMaps.forEach { m ->
                                    val tvName = tvById[m.tvDeviceId]?.name ?: "شاشة #${m.tvDeviceId}"
                                    Surface(
                                        color = HallColors.SurfaceElevated,
                                        shape = RoundedCornerShape(8.dp)
                                    ) {
                                        Text(
                                            text = "$tvName ← ${m.targetInput}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = HallColors.Primary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // ---- Section 2: Unified Hall Scenes (TVs + PCs Together) ----
        item {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.Layers, contentDescription = null, tint = HallColors.Primary)
                    Spacer(Modifier.width(8.dp))
                    Text("مشاهد القاعة الموحدة", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                }
                OutlinedButton(
                    onClick = {
                        editingHallScene = null
                        showHallSceneDialog = true
                    }
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("مشهد قاعة")
                }
            }
        }

        items(hallScenes, key = { "hs_${it.id}" }) { scene ->
            val linkedInputName = inputScenes.firstOrNull { it.id == scene.inputSceneId }?.name
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = HallColors.SurfaceCard,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, HallColors.Border)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(scene.name, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                        val tvPart = when {
                            scene.powerOffTvs -> "إطفاء الشاشات"
                            linkedInputName != null -> "مداخل: $linkedInputName"
                            else -> "بدون إجراء للشاشات"
                        }
                        val pcActionLabel = when (scene.pcAction) {
                            "SHUTDOWN" -> if (scene.pcDelayMinutes > 0) "إغلاق PC صامت بعد ${scene.pcDelayMinutes}د" else "إغلاق PC فوراً"
                            "RESTART" -> if (scene.pcDelayMinutes > 0) "إعادة تشغيل PC بعد ${scene.pcDelayMinutes}د" else "إعادة تشغيل PC فوراً"
                            "SLEEP" -> "سكون للكمبيوتر"
                            "BLACKOUT" -> "تعتيم شاشات الكمبيوتر"
                            else -> "بدون إجراء على PC"
                        }
                        val muteTxt = if (scene.mutePcs) " + كتم الصوت" else ""
                        Text("$tvPart • $pcActionLabel$muteTxt", style = MaterialTheme.typography.bodySmall, color = HallColors.TextMuted)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            onClick = { onExecuteHallScene(scene) },
                            colors = ButtonDefaults.buttonColors(containerColor = HallColors.PrimaryDark)
                        ) {
                            Icon(Icons.Default.PlayCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("تشغيل")
                        }
                        IconButton(
                            onClick = {
                                editingHallScene = scene
                                showHallSceneDialog = true
                            }
                        ) {
                            Icon(Icons.Default.Edit, contentDescription = "تعديل", tint = HallColors.TextMuted)
                        }
                        IconButton(onClick = { onDeleteHallScene(scene) }) {
                            Icon(Icons.Default.Delete, contentDescription = "حذف", tint = HallColors.Danger)
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(16.dp)) }
    }

    if (showInputSceneDialog) {
        val existingMappings = remember(editingInputScene, mappings) {
            val sid = editingInputScene?.id ?: -1L
            mappings.filter { it.sceneId == sid }.associate { it.tvDeviceId to it.targetInput }
        }
        InputSceneEditorDialog(
            existing = editingInputScene,
            initialMappings = existingMappings,
            tvs = tvs,
            onDismiss = {
                showInputSceneDialog = false
                editingInputScene = null
            },
            onSave = { name, map ->
                onSaveInputScene(editingInputScene?.id ?: 0L, name, map)
                showInputSceneDialog = false
                editingInputScene = null
            }
        )
    }

    if (showHallSceneDialog) {
        HallSceneEditorDialog(
            existing = editingHallScene,
            inputScenes = inputScenes,
            onDismiss = {
                showHallSceneDialog = false
                editingHallScene = null
            },
            onSave = { name, powerOffTvs, pcAction, mutePcs, delayMin, inputSceneId ->
                onSaveHallScene(
                    editingHallScene?.id ?: 0L,
                    name,
                    powerOffTvs,
                    pcAction,
                    mutePcs,
                    delayMin,
                    inputSceneId
                )
                showHallSceneDialog = false
                editingHallScene = null
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InputSceneEditorDialog(
    existing: InputSceneEntity?,
    initialMappings: Map<Long, String>,
    tvs: List<TvDeviceEntity>,
    onDismiss: () -> Unit,
    onSave: (name: String, mappings: Map<Long, String>) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    val selectedMap = remember {
        mutableStateMapOf<Long, String>().apply {
            putAll(initialMappings)
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (existing == null) "إنشاء مشهد مداخل متباينة" else "تعديل ${existing.name}",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم المشهد (مثال: وضع الكمبيوتر / الرسيفر)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (tvs.isEmpty()) {
                    Text(
                        "أضف أو اكتشف شاشات في القاعة أولاً لتعيين منفذ كل شاشة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HallColors.Warning
                    )
                } else {
                    Text(
                        "اختر المنفذ المستقل لكل شاشة:",
                        style = MaterialTheme.typography.labelMedium,
                        color = HallColors.TextMuted
                    )
                    tvs.forEach { tv ->
                        val available = remember(tv.availableInputsJson) {
                            runCatching {
                                val arr = JSONArray(tv.availableInputsJson)
                                List(arr.length()) { idx -> arr.getString(idx) }
                            }.getOrDefault(listOf("HDMI 1", "HDMI 2", "HDMI 3", "HDMI 4", "AV", "TV"))
                        }
                        val currentPort = selectedMap[tv.id] ?: ""
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(tv.name, fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.bodyMedium)
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                FilterChip(
                                    selected = currentPort.isBlank(),
                                    onClick = { selectedMap.remove(tv.id) },
                                    label = { Text("تجاهل") }
                                )
                                available.forEach { portOpt ->
                                    FilterChip(
                                        selected = currentPort == portOpt,
                                        onClick = { selectedMap[tv.id] = portOpt },
                                        label = { Text(portOpt) }
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = HallColors.Border)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(name, selectedMap.toMap()) },
                enabled = name.isNotBlank() && selectedMap.isNotEmpty()
            ) { Text("حفظ المشهد") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HallSceneEditorDialog(
    existing: HallSceneEntity?,
    inputScenes: List<InputSceneEntity>,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        powerOffTvs: Boolean,
        pcAction: String,
        mutePcs: Boolean,
        delayMinutes: Int,
        inputSceneId: Long?
    ) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var powerOffTvs by remember { mutableStateOf(existing?.powerOffTvs ?: true) }
    var selectedInputSceneId by remember { mutableStateOf(existing?.inputSceneId) }
    var pcAction by remember { mutableStateOf(existing?.pcAction ?: "SHUTDOWN") }
    var mutePcs by remember { mutableStateOf(existing?.mutePcs ?: false) }
    var delayMin by remember { mutableStateOf((existing?.pcDelayMinutes ?: 0).toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                if (existing == null) "إنشاء مشهد قاعة موحّد" else "تعديل ${existing.name}",
                fontWeight = FontWeight.Bold
            )
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم المشهد (مثال: إنهاء القاعة / وضع الاستراحة)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = powerOffTvs,
                        onCheckedChange = {
                            powerOffTvs = it
                            if (it) selectedInputSceneId = null
                        }
                    )
                    Text("إطفاء الشاشات المختارة")
                }

                if (!powerOffTvs && inputScenes.isNotEmpty()) {
                    Text("أو تشغيل مشهد مداخل على الشاشات:", style = MaterialTheme.typography.labelMedium, color = HallColors.TextMuted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilterChip(
                            selected = selectedInputSceneId == null,
                            onClick = { selectedInputSceneId = null },
                            label = { Text("لا شيء") }
                        )
                        inputScenes.forEach { isc ->
                            FilterChip(
                                selected = selectedInputSceneId == isc.id,
                                onClick = { selectedInputSceneId = isc.id },
                                label = { Text(isc.name) }
                            )
                        }
                    }
                }

                Text("إجراء أجهزة الكمبيوتر:", style = MaterialTheme.typography.labelMedium, color = HallColors.TextMuted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    listOf(
                        "SHUTDOWN" to "إغلاق",
                        "RESTART" to "إعادة تشغيل",
                        "BLACKOUT" to "تعتيم",
                        "SLEEP" to "سكون",
                        "NONE" to "لا شيء"
                    ).forEach { (code, lbl) ->
                        FilterChip(selected = pcAction == code, onClick = { pcAction = code }, label = { Text(lbl) })
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = mutePcs, onCheckedChange = { mutePcs = it })
                    Text("كتم صوت أجهزة الكمبيوتر")
                }

                if (pcAction == "SHUTDOWN" || pcAction == "RESTART") {
                    OutlinedTextField(
                        value = delayMin,
                        onValueChange = { delayMin = it.filter { c -> c.isDigit() } },
                        label = { Text("تأخير صامت بالدقائق (0 = فوري)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        name,
                        powerOffTvs,
                        pcAction,
                        mutePcs,
                        delayMin.toIntOrNull() ?: 0,
                        if (powerOffTvs) null else selectedInputSceneId
                    )
                },
                enabled = name.isNotBlank()
            ) { Text("حفظ") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}
