package io.maru.manime.tv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.StatFs
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File

internal enum class NanamiDeviceFormFactor {
    PHONE,
    TABLET,
    TV,
}

internal fun isDesktopDevice(): Boolean = false

internal fun isWidescreenWidth(screenWidthDp: Int): Boolean = screenWidthDp >= 840

internal fun Modifier.nanamiDragScroll(
    state: ScrollableState,
    orientation: Orientation,
): Modifier = this

internal fun Modifier.nanamiPagerDragScroll(
    pagerState: PagerState,
): Modifier = this

@Suppress("DEPRECATION")
internal fun isAndroidTv(context: Context): Boolean {
    val uiMode = context.getSystemService(UiModeManager::class.java)?.currentModeType
    if (uiMode == Configuration.UI_MODE_TYPE_TELEVISION) return true
    if ((context.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION) {
        return true
    }
    val pm = context.packageManager
    if (
        pm.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        pm.hasSystemFeature(PackageManager.FEATURE_TELEVISION) ||
        pm.hasSystemFeature("amazon.hardware.fire_tv") ||
        pm.hasSystemFeature("com.google.android.tv")
    ) {
        return true
    }
    val isDesktopAndroid = pm.hasSystemFeature("android.hardware.type.pc") ||
        pm.hasSystemFeature("org.chromium.arc") ||
        pm.hasSystemFeature("org.chromium.arc.device_management")
    return !isDesktopAndroid && !pm.hasSystemFeature(PackageManager.FEATURE_TOUCHSCREEN)
}

@Composable
internal fun rememberDeviceFormFactor(): NanamiDeviceFormFactor {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    return remember(context, configuration.uiMode, configuration.smallestScreenWidthDp) {
        when {
            isAndroidTv(context) -> NanamiDeviceFormFactor.TV
            configuration.smallestScreenWidthDp >= 600 -> NanamiDeviceFormFactor.TABLET
            else -> NanamiDeviceFormFactor.PHONE
        }
    }
}

/**
 * Computes a conservative streaming cache limit for low-storage Android TV devices
 * so temporary torrent caches never exhaust internal flash storage.
 */
internal fun computeTvStreamCacheLimitBytes(availableBytes: Long): Long {
    if (availableBytes <= 0L) return 96L * 1024L * 1024L
    return (availableBytes / 5L).coerceIn(96L * 1024L * 1024L, 384L * 1024L * 1024L)
}

internal fun computeTvStreamCacheLimitBytes(cacheDir: File): Long {
    val available = runCatching {
        val target = cacheDir.takeIf { it.exists() } ?: cacheDir.parentFile ?: cacheDir
        StatFs(target.absolutePath).availableBytes
    }.getOrDefault(0L)
    return computeTvStreamCacheLimitBytes(available)
}

internal fun enforceStreamCacheBudget(rootDir: File, maxBytes: Long) {
    if (!rootDir.exists()) return
    val children = rootDir.listFiles()?.toList().orEmpty()
    if (children.isEmpty()) return
    val entries = children.map { file ->
        file to computeDirectoryBytes(file)
    }.sortedBy { it.first.lastModified() }
    var totalBytes = entries.sumOf { it.second }
    for ((entry, size) in entries) {
        if (totalBytes <= maxBytes) break
        runCatching { entry.deleteRecursively() }
        totalBytes -= size
    }
}

private fun computeDirectoryBytes(file: File): Long {
    if (!file.exists()) return 0L
    if (file.isFile) return file.length()
    return file.walkTopDown().filter { it.isFile }.sumOf { it.length() }
}

/**
 * Adds a sleek, console-style focus ring and gentle lift ONLY while navigating with TV remote,
 * gamepad, or keyboard (InputMode.Keyboard), fading away cleanly during touch/pointer use so
 * there is never an awkward static box left over the UI.
 */
internal fun Modifier.nanamiFocusHighlight(
    accentColor: Color,
    cornerRadius: Dp = 8.dp,
    focusedScale: Float = 1.024f,
    strokeWidth: Dp = 1.8.dp,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val inputMode = LocalInputModeManager.current.inputMode
    val isTv = rememberDeviceFormFactor() == NanamiDeviceFormFactor.TV
    val showRing = focused && (isTv || inputMode == InputMode.Keyboard)
    val scale by animateFloatAsState(
        targetValue = if (showRing) focusedScale else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow),
        label = "focus_scale"
    )
    val ringAlpha by animateFloatAsState(
        targetValue = if (showRing) 1f else 0f,
        animationSpec = tween(durationMillis = 130),
        label = "focus_alpha"
    )
    this
        .onFocusChanged { focused = it.isFocused }
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .drawWithContent {
            drawContent()
            if (ringAlpha > 0.01f) {
                val stroke = strokeWidth.toPx()
                val glowStroke = stroke * 2.0f
                val glowInset = glowStroke / 2f
                val ringInset = stroke / 2f
                val maxR = minOf(size.width, size.height) / 2f
                val r = cornerRadius.toPx().coerceAtMost(maxR)
                val glowR = (r - glowInset).coerceAtLeast(0f)
                val ringR = (r - ringInset).coerceAtLeast(0f)
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.24f * ringAlpha),
                    topLeft = Offset(glowInset, glowInset),
                    size = Size(
                        width = (size.width - glowStroke).coerceAtLeast(0f),
                        height = (size.height - glowStroke).coerceAtLeast(0f)
                    ),
                    cornerRadius = CornerRadius(glowR, glowR),
                    style = Stroke(width = glowStroke),
                )
                drawRoundRect(
                    color = accentColor.copy(alpha = 0.96f * ringAlpha),
                    topLeft = Offset(ringInset, ringInset),
                    size = Size(
                        width = (size.width - stroke).coerceAtLeast(0f),
                        height = (size.height - stroke).coerceAtLeast(0f)
                    ),
                    cornerRadius = CornerRadius(ringR, ringR),
                    style = Stroke(width = stroke),
                )
            }
        }
}
