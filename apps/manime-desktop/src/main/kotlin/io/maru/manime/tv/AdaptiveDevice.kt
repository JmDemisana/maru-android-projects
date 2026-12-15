package io.maru.manime.tv

import android.content.Context
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.io.File

internal enum class NanamiDeviceFormFactor {
    PHONE,
    TABLET,
    TV,
}

internal fun isAndroidTv(context: Context): Boolean = false

@Composable
internal fun rememberDeviceFormFactor(): NanamiDeviceFormFactor = NanamiDeviceFormFactor.TABLET

internal fun computeTvStreamCacheLimitBytes(availableBytes: Long): Long {
    if (availableBytes <= 0L) return 96L * 1024L * 1024L
    return (availableBytes / 5L).coerceIn(96L * 1024L * 1024L, 384L * 1024L * 1024L)
}

internal fun computeTvStreamCacheLimitBytes(cacheDir: File): Long {
    val available = runCatching {
        val target = cacheDir.takeIf { it.exists() } ?: cacheDir.parentFile ?: cacheDir
        target.usableSpace
    }.getOrDefault(0L)
    return computeTvStreamCacheLimitBytes(available)
}

internal fun enforceStreamCacheBudget(rootDir: File, maxBytes: Long) {
    if (!rootDir.exists()) return
    val children = rootDir.listFiles()?.toList().orEmpty()
    if (children.isEmpty()) return
    val entries = children.map { file ->
        file to (if (file.isFile) file.length() else file.walkTopDown().filter { it.isFile }.sumOf { it.length() })
    }.sortedBy { it.first.lastModified() }
    var totalBytes = entries.sumOf { it.second }
    for ((entry, size) in entries) {
        if (totalBytes <= maxBytes) break
        runCatching { entry.deleteRecursively() }
        totalBytes -= size
    }
}

internal fun Modifier.nanamiFocusHighlight(
    accentColor: Color,
    cornerRadius: Dp = 8.dp,
    focusedScale: Float = 1.02f,
    strokeWidth: Dp = 2.dp,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    this
        .onFocusChanged { focused = it.isFocused || it.hasFocus }
        .graphicsLayer {
            val scale = if (focused) focusedScale else 1f
            scaleX = scale
            scaleY = scale
        }
        .drawWithContent {
            drawContent()
            if (focused) {
                val r = cornerRadius.toPx()
                val stroke = strokeWidth.toPx()
                drawRoundRect(
                    color = accentColor,
                    cornerRadius = CornerRadius(r, r),
                    style = Stroke(width = stroke),
                )
            }
        }
}
