package io.maru.cam.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object CamColors {
    val Bg = Color(0xFF0A0C10)
    val Surface = Color(0xFF131720)
    val SurfaceElevated = Color(0xFF1C2331)
    val Border = Color(0xFF283244)
    val Accent = Color(0xFF38BDF8)
    val AccentSoft = Color(0xFF143146)
    val RecRed = Color(0xFFEF4444)
    val RecRedSoft = Color(0xFF3A1418)
    val Amber = Color(0xFFF59E0B)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
}

private val DarkScheme = darkColorScheme(
    primary = CamColors.Accent,
    onPrimary = Color(0xFF04131E),
    primaryContainer = CamColors.AccentSoft,
    onPrimaryContainer = Color(0xFFE0F2FE),
    secondary = Color(0xFF7DD3FC),
    onSecondary = Color(0xFF062033),
    background = CamColors.Bg,
    onBackground = CamColors.TextPrimary,
    surface = CamColors.Surface,
    onSurface = CamColors.TextPrimary,
    surfaceVariant = CamColors.SurfaceElevated,
    onSurfaceVariant = CamColors.TextSecondary,
    outline = CamColors.Border,
    error = CamColors.RecRed,
    onError = Color.White
)

@Composable
fun MaruCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = DarkScheme,
        content = content
    )
}
