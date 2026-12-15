package androidx.compose.ui.platform

import android.content.Context
import androidx.compose.runtime.compositionLocalOf

data class DesktopConfiguration(
    val screenWidthDp: Int = 1440,
    val screenHeightDp: Int = 900,
    val smallestScreenWidthDp: Int = 900,
    val uiMode: Int = 0
)

val LocalContext = compositionLocalOf<Context> { Context() }
val LocalConfiguration = compositionLocalOf { DesktopConfiguration() }
