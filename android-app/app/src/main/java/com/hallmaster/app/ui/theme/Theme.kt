package com.hallmaster.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

object HallColors {
    val Background = Color(0xFF0B1120)
    val Surface = Color(0xFF111827)
    val SurfaceCard = Color(0xFF172033)
    val SurfaceElevated = Color(0xFF1E293B)
    val Primary = Color(0xFF38BDF8)
    val PrimaryDark = Color(0xFF0284C7)
    val Secondary = Color(0xFF818CF8)
    val Success = Color(0xFF10B981)
    val Warning = Color(0xFFF59E0B)
    val Danger = Color(0xFFEF4444)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextMuted = Color(0xFF94A3B8)
    val Border = Color(0xFF283548)
}

private val HallDarkColorScheme = darkColorScheme(
    primary = HallColors.Primary,
    onPrimary = Color(0xFF042F49),
    primaryContainer = Color(0xFF0C4A6E),
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = HallColors.Secondary,
    onSecondary = Color(0xFF1E1B4B),
    background = HallColors.Background,
    onBackground = HallColors.TextPrimary,
    surface = HallColors.Surface,
    onSurface = HallColors.TextPrimary,
    surfaceVariant = HallColors.SurfaceCard,
    onSurfaceVariant = HallColors.TextMuted,
    error = HallColors.Danger,
    onError = Color.White,
    outline = HallColors.Border
)

@Composable
fun HallMasterTheme(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = HallDarkColorScheme,
            content = content
        )
    }
}
