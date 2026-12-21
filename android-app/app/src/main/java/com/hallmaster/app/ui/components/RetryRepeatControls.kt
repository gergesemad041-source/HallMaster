package com.hallmaster.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.StopCircle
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hallmaster.app.engine.ActiveIntervalLoop
import com.hallmaster.app.engine.BurstRunState
import com.hallmaster.app.engine.DeliveryPhase
import com.hallmaster.app.engine.DeviceBadgeStatus
import com.hallmaster.app.engine.RepeatConfig
import com.hallmaster.app.engine.RepeatMode
import com.hallmaster.app.ui.theme.HallColors

@Composable
fun RepeatModePanel(
    config: RepeatConfig,
    burstState: BurstRunState,
    intervalLoop: ActiveIntervalLoop,
    onConfigChange: (RepeatConfig) -> Unit,
    onStopAllRepeats: () -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (burstState.active || intervalLoop.active) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = Color(0xFF3B1E1E),
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, HallColors.Danger)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val title = if (intervalLoop.active) {
                            "تكرار دوري نشط: ${intervalLoop.actionLabel}"
                        } else {
                            "تكرار متتابع نشط: ${burstState.actionLabel}"
                        }
                        val sub = if (intervalLoop.active) {
                            "الدفعة #${intervalLoop.executionCount} • كل ${intervalLoop.intervalSeconds} ثانية"
                        } else {
                            "التكرار ${burstState.currentIteration} من ${burstState.totalIterations}"
                        }
                        Text(title, color = HallColors.TextPrimary, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.bodyMedium)
                        Text(sub, color = HallColors.Warning, style = MaterialTheme.typography.bodySmall)
                    }
                    Button(
                        onClick = onStopAllRepeats,
                        colors = ButtonDefaults.buttonColors(containerColor = HallColors.Danger)
                    ) {
                        Icon(Icons.Default.StopCircle, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("إيقاف التكرار")
                    }
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = HallColors.SurfaceCard,
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, HallColors.Border),
            onClick = { expanded = !expanded }
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Repeat, contentDescription = null, tint = HallColors.Primary, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("وضع تكرار الأمر:", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Text(
                        text = when (config.mode) {
                            RepeatMode.SINGLE -> "مرة واحدة (مع Auto-Retry)"
                            RepeatMode.BURST -> "متتابع (${config.burstCount}× كل ${config.burstIntervalSec}ث)"
                            RepeatMode.INTERVAL -> "مستمر (كل ${config.loopIntervalSec}ث)"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = if (config.mode == RepeatMode.SINGLE) HallColors.TextMuted else HallColors.Primary
                    )
                }

                if (expanded) {
                    Spacer(Modifier.height(10.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RepeatMode.entries.forEach { mode ->
                            FilterChip(
                                selected = config.mode == mode,
                                onClick = { onConfigChange(config.copy(mode = mode)) },
                                label = {
                                    Text(
                                        when (mode) {
                                            RepeatMode.SINGLE -> "مرة واحدة"
                                            RepeatMode.BURST -> "متتابع"
                                            RepeatMode.INTERVAL -> "مستمر"
                                        }
                                    )
                                }
                            )
                        }
                    }

                    if (config.mode == RepeatMode.BURST) {
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = config.burstCount.toString(),
                                onValueChange = { v ->
                                    v.toIntOrNull()?.let { onConfigChange(config.copy(burstCount = it)) }
                                },
                                label = { Text("عدد المرات (N)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = config.burstIntervalSec.toString(),
                                onValueChange = { v ->
                                    v.toIntOrNull()?.let { onConfigChange(config.copy(burstIntervalSec = it)) }
                                },
                                label = { Text("الفاصل (ثانية)") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    } else if (config.mode == RepeatMode.INTERVAL) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedTextField(
                            value = config.loopIntervalSec.toString(),
                            onValueChange = { v ->
                                v.toIntOrNull()?.let { onConfigChange(config.copy(loopIntervalSec = it)) }
                            },
                            label = { Text("إعادة الإرسال كل (ثانية) حتى الإيقاف") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DeliveryStatusBadge(badge: DeviceBadgeStatus?) {
    if (badge == null || badge.phase == DeliveryPhase.IDLE) return
    val bg = when (badge.phase) {
        DeliveryPhase.SUCCESS -> HallColors.Success.copy(alpha = 0.18f)
        DeliveryPhase.RETRYING, DeliveryPhase.SENDING -> HallColors.Warning.copy(alpha = 0.18f)
        DeliveryPhase.FAILED -> HallColors.Danger.copy(alpha = 0.22f)
        DeliveryPhase.IDLE -> Color.Transparent
    }
    val fg = when (badge.phase) {
        DeliveryPhase.SUCCESS -> HallColors.Success
        DeliveryPhase.RETRYING, DeliveryPhase.SENDING -> HallColors.Warning
        DeliveryPhase.FAILED -> HallColors.Danger
        DeliveryPhase.IDLE -> HallColors.TextMuted
    }
    Surface(
        color = bg,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, fg.copy(alpha = 0.5f))
    ) {
        Text(
            text = badge.label,
            color = fg,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}
