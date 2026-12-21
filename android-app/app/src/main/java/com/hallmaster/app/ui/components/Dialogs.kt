package com.hallmaster.app.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hallmaster.app.data.db.PcDeviceEntity
import com.hallmaster.app.data.db.PcTransportMode
import com.hallmaster.app.data.db.TvBrand
import com.hallmaster.app.data.db.TvDeviceEntity
import com.hallmaster.app.network.pc.BondedBluetoothDevice
import com.hallmaster.app.tv.PairingRequirement
import com.hallmaster.app.ui.state.TvPairingUiState
import com.hallmaster.app.ui.theme.HallColors

@Composable
fun AddHallDialog(
    initialName: String = "",
    initialDesc: String = "",
    title: String = "إضافة قاعة جديدة",
    onDismiss: () -> Unit,
    onConfirm: (String, String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    var desc by remember { mutableStateOf(initialDesc) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم القاعة (مثال: القاعة الرئيسية)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = desc,
                    onValueChange = { desc = it },
                    label = { Text("وصف مختصر (اختياري)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(name, desc) },
                enabled = name.isNotBlank()
            ) { Text("حفظ") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
fun PcEditorDialog(
    existing: PcDeviceEntity?,
    defaultPin: String,
    bondedBtDevices: List<BondedBluetoothDevice>,
    onRefreshBondedBt: () -> Unit,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        ip: String,
        port: Int,
        pin: String,
        btAddress: String,
        btName: String,
        mode: PcTransportMode
    ) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var ip by remember { mutableStateOf(existing?.ipAddress ?: "") }
    var port by remember { mutableStateOf((existing?.httpPort ?: 8765).toString()) }
    var pin by remember { mutableStateOf(existing?.connectionPin ?: defaultPin) }
    var btAddress by remember { mutableStateOf(existing?.bluetoothAddress ?: "") }
    var btName by remember { mutableStateOf(existing?.bluetoothName ?: "") }
    var mode by remember { mutableStateOf(existing?.transportMode() ?: PcTransportMode.AUTO) }
    var showBtPicker by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "إضافة جهاز كمبيوتر" else "تعديل ${existing.name}", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم الكمبيوتر (مثال: كمبيوتر المنصة)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { ip = it },
                        label = { Text("عنوان IP (LAN/Hotspot)") },
                        singleLine = true,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.filter { c -> c.isDigit() } },
                        label = { Text("المنفذ") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                OutlinedTextField(
                    value = pin,
                    onValueChange = { pin = it },
                    label = { Text("رمز الاتصال (Connection PIN)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = btAddress,
                    onValueChange = { btAddress = it },
                    label = { Text("عنوان بلوتوث MAC (اختياري للتحكم بالبلوتوث)") },
                    placeholder = { Text("AA:BB:CC:DD:EE:FF") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = {
                        onRefreshBondedBt()
                        showBtPicker = true
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        if (btName.isNotBlank()) "جهاز البلوتوث المرتبط: $btName (تغيير)"
                        else "اختيار من أجهزة البلوتوث المقترنة"
                    )
                }
                Text("طريقة الاتصال المفضلة:", style = MaterialTheme.typography.labelMedium, color = HallColors.TextMuted)
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    PcTransportMode.entries.forEach { m ->
                        FilterChip(
                            selected = mode == m,
                            onClick = { mode = m },
                            label = { Text(m.labelAr) }
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        name,
                        ip,
                        port.toIntOrNull() ?: 8765,
                        pin,
                        btAddress,
                        btName,
                        mode
                    )
                },
                enabled = name.isNotBlank() && (ip.isNotBlank() || btAddress.isNotBlank())
            ) { Text("حفظ") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )

    if (showBtPicker) {
        AlertDialog(
            onDismissRequest = { showBtPicker = false },
            title = { Text("الأجهزة المقترنة عبر البلوتوث") },
            text = {
                if (bondedBtDevices.isEmpty()) {
                    Text(
                        "لم يتم العثور على أجهزة بلوتوث مقترنة (أو البلوتوث مغلق / الإذن غير ممنوح). قم بإقران الكمبيوتر من إعدادات بلوتوث الهاتف أولاً.",
                        color = HallColors.TextMuted
                    )
                } else {
                    LazyColumn(modifier = Modifier.height(260.dp)) {
                        items(bondedBtDevices) { dev ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        btAddress = dev.address
                                        btName = dev.name
                                        if (name.isBlank()) name = dev.name
                                        showBtPicker = false
                                    }
                                    .padding(vertical = 10.dp)
                            ) {
                                Text(dev.name, fontWeight = FontWeight.SemiBold)
                                Text(dev.address, style = MaterialTheme.typography.bodySmall, color = HallColors.TextMuted)
                            }
                            HorizontalDivider(color = HallColors.Border)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showBtPicker = false }) { Text("إغلاق") }
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TvEditorDialog(
    existing: TvDeviceEntity?,
    onDismiss: () -> Unit,
    onSave: (
        name: String,
        brand: TvBrand,
        ip: String,
        port: Int,
        psk: String,
        useAdbFallback: Boolean
    ) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var brand by remember { mutableStateOf(existing?.tvBrand() ?: TvBrand.LG_WEBOS) }
    var ip by remember { mutableStateOf(existing?.ipAddress ?: "") }
    var port by remember { mutableStateOf((existing?.port ?: brand.defaultPort).toString()) }
    var psk by remember { mutableStateOf(existing?.psk ?: "0000") }
    var useAdb by remember { mutableStateOf(existing?.useAdbFallback ?: false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "إضافة شاشة ذكية" else "تعديل ${existing.name}", fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("اسم الشاشة (مثال: الشاشة اليمنى)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("نوع / نظام الشاشة:", style = MaterialTheme.typography.labelMedium, color = HallColors.TextMuted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    TvBrand.entries.forEach { b ->
                        FilterChip(
                            selected = brand == b,
                            onClick = {
                                brand = b
                                port = b.defaultPort.toString()
                            },
                            label = { Text(b.labelAr) }
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { ip = it },
                        label = { Text("عنوان IP") },
                        singleLine = true,
                        modifier = Modifier.weight(2f)
                    )
                    OutlinedTextField(
                        value = port,
                        onValueChange = { port = it.filter { c -> c.isDigit() } },
                        label = { Text("المنفذ") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (brand == TvBrand.SONY_BRAVIA) {
                    OutlinedTextField(
                        value = psk,
                        onValueChange = { psk = it },
                        label = { Text("Pre-Shared Key (PSK)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (brand == TvBrand.GENERIC) {
                    OutlinedTextField(
                        value = psk,
                        onValueChange = { psk = it },
                        label = { Text("رابط HTTP مخصص (اختياري) أو اتركه لـ UPnP/ADB") },
                        placeholder = { Text("http://192.168.1.50:8080/control") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (brand == TvBrand.ANDROID_TV || brand == TvBrand.GENERIC) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = useAdb, onCheckedChange = { useAdb = it })
                        Text("استخدام ADB-over-TCP (منفذ 5555) كبديل")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(
                        name,
                        brand,
                        ip,
                        port.toIntOrNull() ?: brand.defaultPort,
                        psk,
                        useAdb
                    )
                },
                enabled = name.isNotBlank() && ip.isNotBlank()
            ) { Text("حفظ") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("إلغاء") }
        }
    )
}

@Composable
fun TvPairingDialog(
    state: TvPairingUiState,
    onSubmitPin: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var pin by remember(state.tv.id) { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("اقتران شاشة ${state.tv.name}", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = state.statusMessage,
                    color = if (state.completed) HallColors.Success else HallColors.TextPrimary
                )
                if (state.inProgress) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        Text("جاري التواصل مع الشاشة...", style = MaterialTheme.typography.bodySmall, color = HallColors.TextMuted)
                    }
                }
                if (state.requirement == PairingRequirement.ENTER_PIN && !state.completed) {
                    OutlinedTextField(
                        value = pin,
                        onValueChange = { pin = it.trim() },
                        label = {
                            Text(
                                when (state.tv.tvBrand()) {
                                    TvBrand.ANDROID_TV -> "رمز الاقتران (6 خانات HEX)"
                                    TvBrand.SONY_BRAVIA -> "مفتاح PSK (الافتراضي 0000)"
                                    else -> "رمز PIN (4 أرقام)"
                                }
                            )
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            if (state.requirement == PairingRequirement.ENTER_PIN && !state.completed) {
                TextButton(
                    onClick = { onSubmitPin(pin) },
                    enabled = pin.isNotBlank() && !state.inProgress
                ) { Text("تأكيد الاقتران") }
            } else {
                TextButton(onClick = onDismiss) { Text("إغلاق") }
            }
        },
        dismissButton = {
            if (!state.completed) {
                TextButton(onClick = onDismiss) { Text("إلغاء") }
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UniformInputSwitchDialog(
    targetTvCount: Int,
    onSelectInput: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val standardInputs = listOf("HDMI 1", "HDMI 2", "HDMI 3", "HDMI 4", "AV", "TV")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("تبديل موحّد سريع ($targetTvCount شاشات)", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "اختر المنفذ لتطبيقه على جميع الشاشات المحددة في نفس اللحظة:",
                    style = MaterialTheme.typography.bodySmall,
                    color = HallColors.TextMuted
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    standardInputs.forEach { inputId ->
                        OutlinedButton(onClick = { onSelectInput(inputId) }) {
                            Text(inputId, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("إغلاق") }
        }
    )
}
