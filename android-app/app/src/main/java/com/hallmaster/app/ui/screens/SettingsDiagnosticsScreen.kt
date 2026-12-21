package com.hallmaster.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hallmaster.app.BuildConfig
import com.hallmaster.app.data.db.HallProfileEntity
import com.hallmaster.app.data.prefs.AppSettings
import com.hallmaster.app.diagnostics.DebugLogger
import com.hallmaster.app.diagnostics.DiagnosticEntry
import com.hallmaster.app.diagnostics.LogLevel
import com.hallmaster.app.ui.state.OtaUiState
import com.hallmaster.app.ui.theme.HallColors

@Composable
fun SettingsDiagnosticsScreen(
    halls: List<HallProfileEntity>,
    settings: AppSettings,
    otaState: OtaUiState,
    logs: List<DiagnosticEntry>,
    onDeleteHall: (HallProfileEntity) -> Unit,
    onSaveRetrySettings: (attempts: Int, delayMs: Long) -> Unit,
    onSaveDefaultPin: (String) -> Unit,
    onSaveGithubRepo: (String) -> Unit,
    onCheckOta: () -> Unit,
    onDownloadInstallOta: () -> Unit,
    onClearLogs: () -> Unit,
    onNotify: (String) -> Unit
) {
    val context = LocalContext.current
    var retryAttempts by remember(settings.retryAttempts) { mutableStateOf(settings.retryAttempts.toString()) }
    var retryDelayMs by remember(settings.retryDelayMs) { mutableStateOf(settings.retryDelayMs.toString()) }
    var defaultPin by remember(settings.defaultConnectionPin) { mutableStateOf(settings.defaultConnectionPin) }
    var githubRepo by remember(settings.githubRepo) { mutableStateOf(settings.githubRepo) }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Retry & Default PIN Settings
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = HallColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HallColors.Border)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("إعدادات إعادة المحاولة التلقائية والأمان", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = retryAttempts,
                            onValueChange = { retryAttempts = it.filter { c -> c.isDigit() } },
                            label = { Text("عدد المحاولات") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = retryDelayMs,
                            onValueChange = { retryDelayMs = it.filter { c -> c.isDigit() } },
                            label = { Text("الفاصل (مللي ثانية)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        onClick = {
                            onSaveRetrySettings(
                                retryAttempts.toIntOrNull() ?: 3,
                                retryDelayMs.toLongOrNull() ?: 1500L
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("حفظ إعدادات إعادة المحاولة") }

                    HorizontalDivider(color = HallColors.Border)

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = defaultPin,
                            onValueChange = { defaultPin = it },
                            label = { Text("رمز الاتصال الافتراضي للـ PC") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { onSaveDefaultPin(defaultPin) }) { Text("حفظ") }
                    }
                }
            }
        }

        // Hall Profiles Management
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = HallColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HallColors.Border)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("إدارة ملفات القاعات (${halls.size})", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    halls.forEach { hall ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(hall.name, fontWeight = FontWeight.SemiBold)
                                if (hall.description.isNotBlank()) {
                                    Text(hall.description, style = MaterialTheme.typography.bodySmall, color = HallColors.TextMuted)
                                }
                            }
                            if (halls.size > 1) {
                                IconButton(onClick = { onDeleteHall(hall) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "حذف القاعة", tint = HallColors.Danger)
                                }
                            }
                        }
                    }
                }
            }
        }

        // Online OTA Update Checker (GitHub Releases)
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = HallColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HallColors.Border)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.SystemUpdate, contentDescription = null, tint = HallColors.Primary)
                        Spacer(Modifier.width(8.dp))
                        Text("التحديثات أونلاين (GitHub Releases OTA)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    }
                    Text(
                        text = "الإصدار الحالي: v${BuildConfig.VERSION_NAME} (بناء ${BuildConfig.VERSION_CODE})",
                        style = MaterialTheme.typography.bodySmall,
                        color = HallColors.TextMuted
                    )
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = githubRepo,
                            onValueChange = { githubRepo = it },
                            label = { Text("مستودع GitHub (owner/repo)") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { onSaveGithubRepo(githubRepo) }) { Text("حفظ") }
                    }

                    Button(
                        onClick = onCheckOta,
                        enabled = !otaState.checking && !otaState.downloading,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = HallColors.PrimaryDark)
                    ) {
                        Text(if (otaState.checking) "جاري فحص التحديثات..." else "فحص وجود تحديث جديد")
                    }

                    if (otaState.statusMessage.isNotBlank()) {
                        Text(otaState.statusMessage, style = MaterialTheme.typography.bodySmall, color = HallColors.Primary)
                    }

                    if (otaState.downloading) {
                        LinearProgressIndicator(
                            progress = { otaState.downloadProgress },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    val release = otaState.releaseInfo
                    if (release != null && release.isNewer && !otaState.downloading) {
                        Button(
                            onClick = onDownloadInstallOta,
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.buttonColors(containerColor = HallColors.Success)
                        ) {
                            Text("تنزيل وتثبيت ${release.tagName} الآن")
                        }
                    }
                }
            }
        }

        // Diagnostics Log Export Section
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = HallColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HallColors.Border)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("تصدير سجل التشخيص (${logs.size} سجل)", fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = {
                                DebugLogger.copyToClipboard(context)
                                onNotify("تم نسخ سجل التشخيص إلى الحافظة")
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("نسخ السجل")
                        }
                        Button(
                            onClick = { DebugLogger.shareLogFile(context) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(containerColor = HallColors.PrimaryDark)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("مشاركة")
                        }
                        OutlinedButton(onClick = onClearLogs) {
                            Text("مسح")
                        }
                    }
                }
            }
        }

        // Recent Diagnostic Entries (newest first)
        items(logs.asReversed().take(80)) { entry ->
            val color = when (entry.level) {
                LogLevel.ERROR -> HallColors.Danger
                LogLevel.WARN -> HallColors.Warning
                LogLevel.NET -> HallColors.Primary
                LogLevel.INFO -> HallColors.TextMuted
            }
            Text(
                text = entry.formatLine(),
                color = color,
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                modifier = Modifier.padding(horizontal = 4.dp)
            )
        }

        item { Spacer(Modifier.height(16.dp)) }
    }
}
