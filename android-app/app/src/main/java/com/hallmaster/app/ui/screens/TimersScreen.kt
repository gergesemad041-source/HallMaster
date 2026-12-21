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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.Computer
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tv
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hallmaster.app.engine.ActiveTvTimer
import com.hallmaster.app.engine.HallForegroundService
import com.hallmaster.app.engine.LivePcTimerUi
import com.hallmaster.app.network.pc.PcProtocol
import com.hallmaster.app.ui.theme.HallColors

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TimersScreen(
    pcTimers: Map<Long, LivePcTimerUi>,
    tvTimers: List<ActiveTvTimer>,
    selectedPcCount: Int,
    totalPcCount: Int,
    selectedTvCount: Int,
    totalTvCount: Int,
    onArmPcTimer: (action: String, totalMinutes: Int) -> Unit,
    onCancelPcTimer: (pcId: Long) -> Unit,
    onArmTvTimer: (totalMinutes: Int) -> Unit,
    onCancelTvTimer: (timerId: String) -> Unit
) {
    var hoursText by remember { mutableStateOf("0") }
    var minutesText by remember { mutableStateOf("30") }
    var pcAction by remember { mutableStateOf(PcProtocol.CMD_SHUTDOWN) }

    val computedMinutes = ((hoursText.toIntOrNull() ?: 0) * 60 + (minutesText.toIntOrNull() ?: 0)).coerceAtLeast(1)

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = HallColors.SurfaceCard,
                shape = RoundedCornerShape(16.dp),
                border = BorderStroke(1.dp, HallColors.Border)
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Timer, contentDescription = null, tint = HallColors.Primary)
                        Spacer(Modifier.width(8.dp))
                        Text("ضبط مؤقت صامت جديد", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = "المؤقتات تعمل بصمت تام بدون أي نوافذ أو تنبيهات على شاشات القاعة أو أجهزة الكمبيوتر.",
                        style = MaterialTheme.typography.bodySmall,
                        color = HallColors.TextMuted
                    )

                    // Quick presets
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(5 to "5 د", 15 to "15 د", 30 to "30 د", 60 to "1 ساعة", 120 to "2 ساعة").forEach { (mins, label) ->
                            FilterChip(
                                selected = computedMinutes == mins,
                                onClick = {
                                    hoursText = (mins / 60).toString()
                                    minutesText = (mins % 60).toString()
                                },
                                label = { Text(label) }
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = hoursText,
                            onValueChange = { hoursText = it.filter { c -> c.isDigit() } },
                            label = { Text("ساعات") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = minutesText,
                            onValueChange = { minutesText = it.filter { c -> c.isDigit() } },
                            label = { Text("دقائق") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = pcAction == PcProtocol.CMD_SHUTDOWN,
                            onClick = { pcAction = PcProtocol.CMD_SHUTDOWN },
                            label = { Text("إغلاق الكمبيوتر") }
                        )
                        FilterChip(
                            selected = pcAction == PcProtocol.CMD_RESTART,
                            onClick = { pcAction = PcProtocol.CMD_RESTART },
                            label = { Text("إعادة تشغيل الكمبيوتر") }
                        )
                    }

                    val pcTargetTxt = if (selectedPcCount > 0) "المحدد ($selectedPcCount)" else "الكل ($totalPcCount)"
                    Button(
                        onClick = { onArmPcTimer(pcAction, computedMinutes) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = HallColors.PrimaryDark)
                    ) {
                        Icon(Icons.Default.Computer, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("تفعيل مؤقت صامت للكمبيوتر — $pcTargetTxt ($computedMinutes د)")
                    }

                    val tvTargetTxt = if (selectedTvCount > 0) "المحدد ($selectedTvCount)" else "الكل ($totalTvCount)"
                    Button(
                        onClick = { onArmTvTimer(computedMinutes) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = HallColors.Secondary)
                    ) {
                        Icon(Icons.Default.Tv, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("تفعيل مؤقت إطفاء صامت للشاشات — $tvTargetTxt ($computedMinutes د)")
                    }
                }
            }
        }

        item {
            Text(
                text = "مؤقتات الكمبيوتر النشطة (${pcTimers.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        if (pcTimers.isEmpty()) {
            item {
                Text("لا توجد مؤقتات نشطة على أجهزة الكمبيوتر حالياً.", color = HallColors.TextMuted, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            items(pcTimers.values.toList(), key = { "pct_${it.pcId}" }) { timer ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = HallColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HallColors.Warning.copy(alpha = 0.6f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(timer.pcName, fontWeight = FontWeight.Bold)
                            val typeAr = if (timer.timerType == PcProtocol.CMD_RESTART) "إعادة تشغيل صامتة" else "إغلاق صامت"
                            Text(
                                text = "$typeAr • المتبقي: ${HallForegroundService.formatSeconds(timer.remainingSeconds)}" +
                                    if (timer.dryRun) " (وضع اختبار)" else "",
                                color = HallColors.Warning,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Button(
                            onClick = { onCancelPcTimer(timer.pcId) },
                            colors = ButtonDefaults.buttonColors(containerColor = HallColors.Danger)
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("إلغاء التايمر")
                        }
                    }
                }
            }
        }

        item {
            Spacer(Modifier.height(4.dp))
            Text(
                text = "مؤقتات الشاشات النشطة في الخلفية (${tvTimers.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }

        if (tvTimers.isEmpty()) {
            item {
                Text("لا توجد مؤقتات شاشات نشطة حالياً.", color = HallColors.TextMuted, style = MaterialTheme.typography.bodySmall)
            }
        } else {
            items(tvTimers, key = { it.id }) { timer ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = HallColors.SurfaceCard,
                    shape = RoundedCornerShape(14.dp),
                    border = BorderStroke(1.dp, HallColors.Secondary.copy(alpha = 0.6f))
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(timer.label, fontWeight = FontWeight.Bold)
                            Text(
                                text = "المتبقي: ${HallForegroundService.formatSeconds(timer.remainingSeconds)} • عدد الشاشات: ${timer.tvIds.size}",
                                color = HallColors.Primary,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        Button(
                            onClick = { onCancelTvTimer(timer.id) },
                            colors = ButtonDefaults.buttonColors(containerColor = HallColors.Danger)
                        ) {
                            Icon(Icons.Default.Cancel, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("إلغاء التايمر")
                        }
                    }
                }
            }
        }
    }
}
