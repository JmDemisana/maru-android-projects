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
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.zIndex
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File

enum class TheaterNavAction {
    ALREADY_IN_THEATER,
    ARMED_PROMPT,
    ENTERED_THEATER,
}

data class TheaterConfirmPrompt(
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
            shape = RoundedCornerShape(6.dp),
            color = Color(0xFF16171F),
            shadowElevation = 0.dp,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = accentColor,
                ) {
                    Text(
                        text = current.keyLabel,
                        color = Color.Black,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Black,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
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
 * Provides the currently active Top Theater Tab (or Back button on sub-screens) so pressing Up
 * from the top of any screen returns to the exact tab you're on instead of jumping randomly.
 */
internal val LocalTheaterTopBarActiveRequester = staticCompositionLocalOf<FocusRequester?> { null }

/**
 * Lets centered/narrow screens (like Social and Account) register a deterministic entry focus target
 * when pressing Down from the Theater Top Bar so horizontal margins never confuse Compose focus search.
 */
@Stable
internal class TheaterContentEntryBridge {
    var onEnterFromTopBar: (() -> Boolean)? = null
}

internal val LocalTheaterContentEntryBridge = staticCompositionLocalOf<TheaterContentEntryBridge?> { null }

@Composable
internal fun RegisterTheaterContentEntry(handler: () -> Boolean) {
    val bridge = LocalTheaterContentEntryBridge.current
    val latestHandler by rememberUpdatedState(handler)
    DisposableEffect(bridge) {
        if (bridge == null) return@DisposableEffect onDispose {}
        val fn: () -> Boolean = { latestHandler() }
        bridge.onEnterFromTopBar = fn
        onDispose {
            if (bridge.onEnterFromTopBar === fn) {
                bridge.onEnterFromTopBar = null
            }
        }
    }
}

/**
 * Remembers the last focused item inside a row, tab strip, or multi-column grid so navigating
 * away (e.g. Up from column 4) and coming back (Down) restores the exact column/item you left.
 */
@Stable
internal class NanamiFocusMemory {
    private val requesters = mutableMapOf<Any, FocusRequester>()
    private var lastRequester: FocusRequester? = null
    private var lastKey: Any? = null

    fun requesterFor(key: Any): FocusRequester = requesters.getOrPut(key) { FocusRequester() }

    fun rememberFocused(key: Any, requester: FocusRequester) {
        lastKey = key
        lastRequester = requester
        requesters[key] = requester
    }

    fun requestKey(key: Any): Boolean {
        val req = requesters[key] ?: return false
        return runCatching {
            req.requestFocus()
            true
        }.getOrDefault(false)
    }

    fun requestLast(): Boolean {
        val req = lastRequester ?: lastKey?.let { requesters[it] } ?: return false
        return runCatching {
            req.requestFocus()
            true
        }.getOrElse {
            lastRequester = null
            false
        }
    }

    fun clear() {
        lastRequester = null
        lastKey = null
        requesters.clear()
    }
}

@Composable
internal fun rememberNanamiFocusMemory(vararg keys: Any?): NanamiFocusMemory =
    remember(*keys) { NanamiFocusMemory() }

internal fun Modifier.nanamiRememberFocus(
    key: Any,
    memory: NanamiFocusMemory?,
): Modifier = if (memory == null) this else composed {
    val requester = remember(memory, key) { memory.requesterFor(key) }
    this
        .focusRequester(requester)
        .onFocusChanged { if (it.isFocused) memory.rememberFocused(key, requester) }
}

internal fun Modifier.nanamiVerticalNav(
    onUp: (() -> Boolean)? = null,
    onDown: (() -> Boolean)? = null,
): Modifier = this.onPreviewKeyEvent { ev ->
    if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
    when (ev.key) {
        Key.DirectionUp -> onUp?.invoke() == true
        Key.DirectionDown -> onDown?.invoke() == true
        else -> false
    }
}

internal fun Modifier.nanamiGridItemFocus(
    cardIndex: Int,
    totalCards: Int,
    itemKey: Any,
    keyForIndex: (Int) -> Any,
    gridState: LazyGridState,
    memory: NanamiFocusMemory?,
    onEscapeUp: (() -> Boolean)? = null,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    val curCardIndex by rememberUpdatedState(cardIndex)
    val curTotalCards by rememberUpdatedState(totalCards)
    val curKeyForIndex by rememberUpdatedState(keyForIndex)
    val curOnEscapeUp by rememberUpdatedState(onEscapeUp)
    val requester = remember(memory, itemKey) { memory?.requesterFor(itemKey) ?: FocusRequester() }

    this
        .focusRequester(requester)
        .onFocusChanged { if (it.isFocused) memory?.rememberFocused(itemKey, requester) }
        .onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown || memory == null) return@onPreviewKeyEvent false
            if (ev.key != Key.DirectionDown && ev.key != Key.DirectionUp) return@onPreviewKeyEvent false

            val visible = gridState.layoutInfo.visibleItemsInfo
            val myInfo = visible.firstOrNull { it.key == itemKey } ?: return@onPreviewKeyEvent false
            if (myInfo.row < 0 || myInfo.column < 0) return@onPreviewKeyEvent false

            val cols = visible
                .asSequence()
                .filter { it.column >= 0 }
                .groupBy { it.row }
                .values
                .maxOfOrNull { rowItems -> rowItems.maxOf { it.column } + 1 }
                ?.coerceAtLeast(1)
                ?: 1

            val headerOffset = (myInfo.index - curCardIndex).coerceAtLeast(0)

            when (ev.key) {
                Key.DirectionUp -> {
                    if (curCardIndex < cols) {
                        return@onPreviewKeyEvent curOnEscapeUp?.invoke() == true
                    }
                    val targetCardIdx = (curCardIndex - cols).coerceAtLeast(0)
                    val targetKey = curKeyForIndex(targetCardIdx)
                    if (memory.requestKey(targetKey)) return@onPreviewKeyEvent true
                    val targetLazyIdx = (headerOffset + targetCardIdx).coerceAtLeast(0)
                    val rowHeight = myInfo.size.height.coerceAtLeast(180)
                    scope.launch {
                        runCatching {
                            val scrolled = gridState.scrollBy(-(rowHeight.toFloat() + 32f))
                            if (scrolled > -10f) gridState.scrollToItem(targetLazyIdx)
                        }
                        withFrameNanos { }
                        if (!memory.requestKey(targetKey)) {
                            runCatching { gridState.scrollToItem(targetLazyIdx) }
                            withFrameNanos { }
                            memory.requestKey(targetKey)
                        }
                    }
                    true
                }
                Key.DirectionDown -> {
                    val lastRow = (curTotalCards - 1) / cols
                    val currentRow = curCardIndex / cols
                    if (currentRow >= lastRow) {
                        return@onPreviewKeyEvent false
                    }
                    val targetCardIdx = (curCardIndex + cols).coerceAtMost(curTotalCards - 1)
                    val targetKey = curKeyForIndex(targetCardIdx)
                    if (memory.requestKey(targetKey)) return@onPreviewKeyEvent true
                    val targetLazyIdx = (headerOffset + targetCardIdx).coerceAtLeast(0)
                    val rowHeight = myInfo.size.height.coerceAtLeast(180)
                    scope.launch {
                        runCatching {
                            val scrolled = gridState.scrollBy(rowHeight.toFloat() + 32f)
                            if (scrolled < 10f) gridState.scrollToItem(targetLazyIdx)
                        }
                        withFrameNanos { }
                        if (!memory.requestKey(targetKey)) {
                            runCatching { gridState.scrollToItem(targetLazyIdx) }
                            withFrameNanos { }
                            memory.requestKey(targetKey)
                        }
                    }
                    true
                }
                else -> false
            }
        }
}

internal fun Modifier.nanamiRemoteSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float,
    accentColor: Color,
    onStepChange: (Float) -> Unit,
    onStepCommit: ((Float) -> Unit)? = null,
): Modifier = composed {
    val focusManager = LocalFocusManager.current
    val curValue by rememberUpdatedState(value)
    val curRange by rememberUpdatedState(valueRange)
    val curStep by rememberUpdatedState(step)
    val curOnChange by rememberUpdatedState(onStepChange)
    val curOnCommit by rememberUpdatedState(onStepCommit)
    this
        .nanamiFocusHighlight(accentColor, cornerRadius = 8.dp, focusedScale = 1f, matchDescendants = true)
        .onPreviewKeyEvent { ev ->
            if (ev.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
            when (ev.key) {
                Key.DirectionUp -> {
                    focusManager.moveFocus(FocusDirection.Up)
                    true
                }
                Key.DirectionDown -> {
                    focusManager.moveFocus(FocusDirection.Down)
                    true
                }
                Key.DirectionLeft -> {
                    val next = (curValue - curStep).coerceIn(curRange.start, curRange.endInclusive)
                    curOnChange(next)
                    curOnCommit?.invoke(next)
                    true
                }
                Key.DirectionRight -> {
                    val next = (curValue + curStep).coerceIn(curRange.start, curRange.endInclusive)
                    curOnChange(next)
                    curOnCommit?.invoke(next)
                    true
                }
                else -> false
            }
        }
}

@Composable
internal fun rememberShowFocusCursor(focused: Boolean): Boolean {
    val inputMode = LocalInputModeManager.current.inputMode
    val isTheater = rememberIsTheaterMode()
    return focused && (isTheater || inputMode == InputMode.Keyboard)
}

internal fun Modifier.nanamiPosterFocusFrame(
    active: Boolean,
    accentColor: Color,
    cornerRadius: Dp = 4.dp,
): Modifier = composed {
    val ringAlpha by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = tween(durationMillis = 100),
        label = "poster_focus_alpha"
    )
    val nudge by animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.70f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "poster_focus_nudge"
    )
    this
        .zIndex(if (active) 1f else 0f)
        .graphicsLayer {
            val maxDim = maxOf(size.width, size.height).coerceAtLeast(1f)
            val popPx = 7.dp.toPx()
            val adaptiveScale = 1f + (popPx / maxDim).coerceIn(0.015f, 0.055f) * nudge
            scaleX = adaptiveScale
            scaleY = adaptiveScale
        }
        .drawWithContent {
            drawContent()
            if (ringAlpha > 0.01f) {
                val minDim = minOf(size.width, size.height)
                val outerStroke = if (minDim <= 110.dp.toPx()) 2.4.dp.toPx() else 3.dp.toPx()
                val innerStroke = if (minDim <= 110.dp.toPx()) 1.4.dp.toPx() else 1.7.dp.toPx()
                val maxR = minDim / 2f
                val r = cornerRadius.toPx().coerceAtMost(maxR)

                val outerInset = outerStroke / 2f
                val outerR = (r - outerInset).coerceAtLeast(0f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.98f * ringAlpha),
                    topLeft = Offset(outerInset, outerInset),
                    size = Size(
                        width = (size.width - outerStroke).coerceAtLeast(0f),
                        height = (size.height - outerStroke).coerceAtLeast(0f)
                    ),
                    cornerRadius = CornerRadius(outerR, outerR),
                    style = Stroke(width = outerStroke),
                )

                val innerColor = if (accentColor == Color.White) Color.Black else accentColor
                val innerOffset = outerStroke + (innerStroke / 2f)
                val innerW = size.width - (outerStroke * 2f) - innerStroke
                val innerH = size.height - (outerStroke * 2f) - innerStroke
                if (innerW > 2f && innerH > 2f) {
                    val innerR = (r - innerOffset).coerceAtLeast(0f)
                    drawRoundRect(
                        color = innerColor.copy(alpha = 0.98f * ringAlpha),
                        topLeft = Offset(innerOffset, innerOffset),
                        size = Size(width = innerW, height = innerH),
                        cornerRadius = CornerRadius(innerR, innerR),
                        style = Stroke(width = innerStroke),
                    )
                }
            }
        }
}

/**
 * Adds a crisp, flat high-contrast focus frame with size-adaptive cursor thickness and nudge
 * ONLY while navigating with TV remote, gamepad, or keyboard (InputMode.Keyboard).
 */
internal fun Modifier.nanamiFocusHighlight(
    accentColor: Color,
    cornerRadius: Dp = 8.dp,
    @Suppress("UNUSED_PARAMETER") focusedScale: Float = 1.0f,
    strokeWidth: Dp = 1.8.dp,
    matchDescendants: Boolean = false,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val isTheater = rememberIsTheaterMode()
    val showRing = rememberShowFocusCursor(focused)
    val ringAlpha by animateFloatAsState(
        targetValue = if (showRing) 1f else 0f,
        animationSpec = tween(durationMillis = 100),
        label = "focus_alpha"
    )
    val nudge by animateFloatAsState(
        targetValue = if (showRing) 1f else 0f,
        animationSpec = spring(
            dampingRatio = 0.72f,
            stiffness = Spring.StiffnessMedium
        ),
        label = "focus_nudge"
    )
    this
        .zIndex(if (showRing) 1f else 0f)
        .onFocusChanged { focused = if (matchDescendants) it.hasFocus else it.isFocused }
        .drawWithContent {
            drawContent()
            if (ringAlpha > 0.01f) {
                val minDim = minOf(size.width, size.height)
                val outerStroke = when {
                    minDim <= 40.dp.toPx() -> 2.0.dp.toPx()
                    minDim <= 72.dp.toPx() -> if (isTheater) 2.4.dp.toPx() else 2.0.dp.toPx()
                    else -> if (isTheater) maxOf(strokeWidth.toPx(), 2.8.dp.toPx()) else maxOf(strokeWidth.toPx(), 2.2.dp.toPx())
                }
                val innerStroke = when {
                    minDim <= 40.dp.toPx() -> 1.0.dp.toPx()
                    minDim <= 72.dp.toPx() -> if (isTheater) 1.3.dp.toPx() else 1.1.dp.toPx()
                    else -> if (isTheater) 1.6.dp.toPx() else 1.2.dp.toPx()
                }
                val maxR = minDim / 2f
                val r = cornerRadius.toPx().coerceAtMost(maxR)

                drawRoundRect(
                    color = Color.White.copy(alpha = (if (isTheater) 0.12f else 0.07f) * ringAlpha),
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = CornerRadius(r, r),
                )

                val outerInset = outerStroke / 2f
                val outerR = (r - outerInset).coerceAtLeast(0f)
                drawRoundRect(
                    color = Color.White.copy(alpha = 0.98f * ringAlpha),
                    topLeft = Offset(outerInset, outerInset),
                    size = Size(
                        width = (size.width - outerStroke).coerceAtLeast(0f),
                        height = (size.height - outerStroke).coerceAtLeast(0f)
                    ),
                    cornerRadius = CornerRadius(outerR, outerR),
                    style = Stroke(width = outerStroke),
                )

                val innerColor = if (accentColor == Color.White) Color.Black else accentColor
                val innerOffset = outerStroke + (innerStroke / 2f)
                val innerW = size.width - (outerStroke * 2f) - innerStroke
                val innerH = size.height - (outerStroke * 2f) - innerStroke
                if (innerW > 2f && innerH > 2f) {
                    val innerR = (r - innerOffset).coerceAtLeast(0f)
                    drawRoundRect(
                        color = innerColor.copy(alpha = 0.98f * ringAlpha),
                        topLeft = Offset(innerOffset, innerOffset),
                        size = Size(width = innerW, height = innerH),
                        cornerRadius = CornerRadius(innerR, innerR),
                        style = Stroke(width = innerStroke),
                    )
                }
            }
        }
        .graphicsLayer {
            val w = size.width
            val h = size.height
            if (w > 1f && h > 1f && nudge > 0.001f) {
                val isWideRow = w > 340.dp.toPx() && w > h * 2.4f
                if (isWideRow) {
                    translationX = 4.dp.toPx() * nudge
                } else {
                    val maxDim = maxOf(w, h)
                    val popPx = if (maxDim <= 56.dp.toPx()) 3.dp.toPx() else 2.5.dp.toPx()
                    val innerScale = 1f + (popPx / maxDim).coerceIn(0.008f, 0.08f) * nudge
                    scaleX = innerScale
                    scaleY = innerScale
                }
            }
        }
}
