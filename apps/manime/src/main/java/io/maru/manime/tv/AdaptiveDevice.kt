package io.maru.manime.tv

import android.app.UiModeManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.StatFs
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

internal enum class TheaterNavAction {
    ALREADY_IN_THEATER,
    ARMED_PROMPT,
    ENTERED_THEATER,
}

internal data class TheaterConfirmPrompt(
    val keyId: String,
    val keyLabel: String,
    val armedAtMs: Long,
)

/**
 * Shared Theater Mode (10-foot TV remote UI) state across Android & Android TV.
 * Automatically ON on Android TV; on Tablets/Phones with a keyboard/gamepad/remote,
 * pressing any navigation key arms a confirmation toast and pressing the same key again enters Theater Mode.
 */
object NanamiTheaterModeState {
    private const val CONFIRM_WINDOW_MS = 4_000L

    private val _isTheaterMode = MutableStateFlow(false)
    val isTheaterMode: StateFlow<Boolean> = _isTheaterMode.asStateFlow()

    private val _confirmPrompt = MutableStateFlow<TheaterConfirmPrompt?>(null)
    val confirmPrompt: StateFlow<TheaterConfirmPrompt?> = _confirmPrompt.asStateFlow()

    @Volatile
    private var lockedOnTv: Boolean = false

    fun syncTvDefault(isTv: Boolean) {
        lockedOnTv = isTv
        if (isTv && !_isTheaterMode.value) {
            _isTheaterMode.value = true
            _confirmPrompt.value = null
        }
    }

    fun onNavigationKeyPressed(
        keyId: String,
        keyLabel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): TheaterNavAction {
        if (_isTheaterMode.value) return TheaterNavAction.ALREADY_IN_THEATER
        val prev = _confirmPrompt.value
        if (prev != null && prev.keyId == keyId && (nowMs - prev.armedAtMs) in 0L..CONFIRM_WINDOW_MS) {
            _confirmPrompt.value = null
            _isTheaterMode.value = true
            return TheaterNavAction.ENTERED_THEATER
        }
        _confirmPrompt.value = TheaterConfirmPrompt(keyId = keyId, keyLabel = keyLabel, armedAtMs = nowMs)
        return TheaterNavAction.ARMED_PROMPT
    }

    fun clearPendingPrompt() {
        if (_confirmPrompt.value != null) _confirmPrompt.value = null
    }

    fun exitTheaterMode() {
        _confirmPrompt.value = null
        if (!lockedOnTv && _isTheaterMode.value) {
            _isTheaterMode.value = false
        }
    }

    internal fun resetForTests() {
        lockedOnTv = false
        _confirmPrompt.value = null
        _isTheaterMode.value = false
    }
}

@Composable
internal fun rememberIsTheaterMode(): Boolean {
    val isTv = rememberDeviceFormFactor() == NanamiDeviceFormFactor.TV
    val mode by NanamiTheaterModeState.isTheaterMode.collectAsState()
    LaunchedEffect(isTv) {
        NanamiTheaterModeState.syncTvDefault(isTv)
    }
    return isTv || mode
}

@Composable
internal fun NanamiTheaterConfirmBanner(
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    val prompt by NanamiTheaterModeState.confirmPrompt.collectAsState()
    LaunchedEffect(prompt?.armedAtMs) {
        if (prompt != null) {
            delay(4_000L)
            NanamiTheaterModeState.clearPendingPrompt()
        }
    }
    AnimatedVisibility(
        visible = prompt != null,
        enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
        exit = fadeOut(tween(160)) + slideOutVertically(tween(180)) { it / 2 },
        modifier = modifier,
    ) {
        val current = prompt ?: return@AnimatedVisibility
        Surface(
            shape = RoundedCornerShape(999.dp),
            color = Color(0xF212131A),
            border = BorderStroke(1.2.dp, accentColor.copy(alpha = 0.85f)),
            shadowElevation = 18.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = accentColor.copy(alpha = 0.2f),
                    border = BorderStroke(1.dp, accentColor.copy(alpha = 0.7f)),
                ) {
                    Text(
                        text = current.keyLabel,
                        color = accentColor,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
                Text(
                    text = "Press ${current.keyLabel} again to enter Theater Mode",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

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
    val isTheater = rememberIsTheaterMode()
    val showRing = focused && (isTheater || inputMode == InputMode.Keyboard)
    val effectiveScale = if (isTheater && focusedScale > 1.001f) maxOf(focusedScale, 1.045f) else focusedScale
    val scale by animateFloatAsState(
        targetValue = if (showRing) effectiveScale else 1f,
        animationSpec = spring(
            dampingRatio = if (isTheater) Spring.DampingRatioLowBouncy else Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "focus_scale"
    )
    val ringAlpha by animateFloatAsState(
        targetValue = if (showRing) 1f else 0f,
        animationSpec = tween(durationMillis = 140),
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
