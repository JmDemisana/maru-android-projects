package io.maru.cam.ui

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * 1:1 Maru Study dark_corporate design tokens:
 * 0dp sharp corners, acrylic dark panels, hairline borders, single sapphire accent.
 */
object CamColors {
    val PageTop = Color(0xFF18191A)
    val PageMid = Color(0xFF111315)
    val PageBottom = Color(0xFF0B0D0F)

    val Panel = Color(0xEB202327)
    val PanelSolid = Color(0xFF202327)
    val PanelAlt = Color(0xFF242526)
    val PanelDeep = Color(0xFF111213)

    val BorderSoft = Color(0xFF3A3B3C)
    val BorderStrong = Color(0xFF4B4C4E)

    val Accent = Color(0xFF2A7FFF)
    val AccentDeep = Color(0xFF2374E1)
    val AccentSoft = Color(0x6B2374E1)
    val AccentBorder = Color(0xB83E8FFF)

    val TextPrimary = Color(0xFFE4E6EB)
    val TextSecondary = Color(0xFFB0B3B8)
    val TextFaint = Color(0xFF82858B)

    val Danger = Color(0xFFFF8D8D)
    val DangerBg = Color(0x38DC2626)
    val DangerBorder = Color(0x99FF8D8D)
    val Amber = Color(0xFFF5C065)
    val Success = Color(0xFF6FCF97)

    val SquareShape = RoundedCornerShape(0.dp)
}

private val MaruStudyDarkScheme = darkColorScheme(
    primary = CamColors.Accent,
    onPrimary = Color.White,
    secondary = CamColors.AccentDeep,
    onSecondary = Color.White,
    background = CamColors.PageMid,
    onBackground = CamColors.TextPrimary,
    surface = CamColors.PanelSolid,
    onSurface = CamColors.TextPrimary,
    surfaceVariant = CamColors.PanelAlt,
    onSurfaceVariant = CamColors.TextSecondary,
    outline = CamColors.BorderSoft,
    error = CamColors.Danger,
    onError = Color.Black
)

@Composable
fun MaruCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = MaruStudyDarkScheme,
        content = content
    )
}
