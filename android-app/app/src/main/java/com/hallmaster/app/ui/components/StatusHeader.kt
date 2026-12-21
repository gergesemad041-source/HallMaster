package com.hallmaster.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.filled.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.hallmaster.app.data.db.HallProfileEntity
import com.hallmaster.app.ui.theme.HallColors

@Composable
fun LiveStatusHeader(
    halls: List<HallProfileEntity>,
    activeHallId: Long,
    onlineTvs: Int,
    totalTvs: Int,
    onlinePcs: Int,
    totalPcs: Int,
    selectedCount: Int,
    totalCount: Int,
    isDiscovering: Boolean,
    onSelectHall: (Long) -> Unit,
    onAddHallClick: () -> Unit,
    onDiscoverClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onToggleSelectAll: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }
    val currentHall = halls.firstOrNull { it.id == activeHallId } ?: halls.firstOrNull()

    Surface(
        modifier = Modifier.fillMaxWidth(),
        color = HallColors.SurfaceCard,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, HallColors.Border)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Box {
                    TextButton(onClick = { menuExpanded = true }) {
                        Text(
                            text = currentHall?.name ?: "القاعة الرئيسية",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = HallColors.TextPrimary
                        )
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = "تبديل القاعة",
                            tint = HallColors.Primary
                        )
                    }
                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false }
                    ) {
                        halls.forEach { hall ->
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = hall.name,
                                        fontWeight = if (hall.id == activeHallId) FontWeight.Bold else FontWeight.Normal
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onSelectHall(hall.id)
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text("+ إضافة قاعة جديدة", color = HallColors.Primary) },
                            leadingIcon = { Icon(Icons.Default.Add, contentDescription = null, tint = HallColors.Primary) },
                            onClick = {
                                menuExpanded = false
                                onAddHallClick()
                            }
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onRefreshClick, enabled = !isDiscovering) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "تحديث الحالة",
                            tint = HallColors.TextMuted
                        )
                    }
                    FilledTonalButton(
                        onClick = onDiscoverClick,
                        enabled = !isDiscovering
                    ) {
                        if (isDiscovering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = HallColors.Primary
                            )
                            Spacer(Modifier.width(6.dp))
                            Text("جاري البحث...")
                        } else {
                            Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("بحث تلقائي")
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(if (onlinePcs > 0 || onlineTvs > 0) HallColors.Success else HallColors.TextMuted)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "متصل: $onlineTvs/$totalTvs شاشات | $onlinePcs/$totalPcs كمبيوتر",
                        style = MaterialTheme.typography.bodyMedium,
                        color = HallColors.TextPrimary,
                        fontWeight = FontWeight.Medium
                    )
                }

                val allSelected = totalCount > 0 && selectedCount == totalCount
                TextButton(onClick = onToggleSelectAll, enabled = totalCount > 0) {
                    Icon(
                        imageVector = if (allSelected) Icons.Default.CheckBox else Icons.Default.CheckBoxOutlineBlank,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = HallColors.Primary
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = if (selectedCount > 0) "محدد ($selectedCount)" else "تحديد الكل",
                        color = HallColors.Primary
                    )
                }
            }
        }
    }
}
