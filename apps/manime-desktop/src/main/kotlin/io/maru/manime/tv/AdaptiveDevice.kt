package io.maru.manime.tv

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FloatExponentialDecaySpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDecay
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
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs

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
 * Tracks Theater Mode (Crunchyroll/Netflix TV remote UI) on Desktop.
 * Pressing any navigation key arms a confirmation pill; pressing the same key again
 * enters Theater Mode. Clicking anywhere with a mouse smoothly exits back to Desktop UI.
 */
object NanamiTheaterModeState {
    private const val CONFIRM_WINDOW_MS = 4_000L

    private val _isTheaterMode = MutableStateFlow(false)
    val isTheaterMode: StateFlow<Boolean> = _isTheaterMode.asStateFlow()

    private val _confirmPrompt = MutableStateFlow<TheaterConfirmPrompt?>(null)
    val confirmPrompt: StateFlow<TheaterConfirmPrompt?> = _confirmPrompt.asStateFlow()

    fun syncTvDefault(isTv: Boolean) {
        if (isTv && !_isTheaterMode.value) {
            _isTheaterMode.value = true
            _confirmPrompt.value = null
            DesktopNavFocusState.enterNavMode()
        }
    }

    fun onNavigationKeyPressed(
        keyId: String,
        keyLabel: String,
        nowMs: Long = System.currentTimeMillis(),
    ): TheaterNavAction {
        if (_isTheaterMode.value) {
            DesktopNavFocusState.enterNavMode()
            return TheaterNavAction.ALREADY_IN_THEATER
        }
        val prev = _confirmPrompt.value
        if (prev != null && prev.keyId == keyId && (nowMs - prev.armedAtMs) in 0L..CONFIRM_WINDOW_MS) {
            _confirmPrompt.value = null
            _isTheaterMode.value = true
            DesktopNavFocusState.enterNavMode()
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
        if (_isTheaterMode.value) {
            _isTheaterMode.value = false
        }
        DesktopNavFocusState.exitNavMode()
    }

    internal fun resetForTests() {
        _confirmPrompt.value = null
        _isTheaterMode.value = false
        DesktopNavFocusState.exitNavMode()
    }
}

@Composable
internal fun rememberIsTheaterMode(): Boolean {
    val mode by NanamiTheaterModeState.isTheaterMode.collectAsState()
    return mode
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

/**
 * Tracks whether Desktop is currently in keyboard/gamepad/remote navigation mode
 * vs mouse pointer mode so the focus halo appears ONLY during controller/key navigation
 * and fades away immediately when moving the mouse.
 */
object DesktopNavFocusState {
    private val _isNavMode = MutableStateFlow(false)
    val isNavMode: StateFlow<Boolean> = _isNavMode.asStateFlow()

    fun enterNavMode() {
        if (!_isNavMode.value) _isNavMode.value = true
    }

    fun exitNavMode() {
        if (_isNavMode.value) _isNavMode.value = false
    }
}

internal enum class NanamiDeviceFormFactor {
    PHONE,
    TABLET,
    TV,
}

internal fun isAndroidTv(context: Context): Boolean = false

internal fun isDesktopDevice(): Boolean = true

internal fun isWidescreenWidth(screenWidthDp: Int): Boolean = screenWidthDp >= 840

@Composable
internal fun rememberDeviceFormFactor(): NanamiDeviceFormFactor = NanamiDeviceFormFactor.TABLET

/**
 * Simulates silky touchscreen grab-and-drag scrolling + inertial fling with a mouse on Desktop,
 * while preserving crisp normal clicks (movement within 7px slop never gets consumed).
 */
internal fun Modifier.nanamiDragScroll(
    state: ScrollableState,
    orientation: Orientation,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    var flingJob by remember { mutableStateOf<Job?>(null) }

    this.pointerInput(state, orientation) {
        val slop = 7f
        val decay = FloatExponentialDecaySpec(frictionMultiplier = 1.65f)
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Mouse) return@awaitEachGesture
            flingJob?.cancel()
            flingJob = null

            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var dragging = false
            var totalX = 0f
            var totalY = 0f

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                    if (dragging) {
                        // Consume release so dragging across a poster/button never fires an accidental click
                        change.consume()
                        val velocity = tracker.calculateVelocity()
                        val rawV = if (orientation == Orientation.Horizontal) velocity.x else velocity.y
                        val v = rawV.coerceIn(-4500f, 4500f)
                        if (abs(v) > 90f) {
                            flingJob = scope.launch {
                                runCatching {
                                    state.scroll {
                                        var prev = 0f
                                        animateDecay(initialValue = 0f, initialVelocity = -v, animationSpec = decay) { value, _ ->
                                            val d = value - prev
                                            prev = value
                                            if (abs(d) > 0.05f) scrollBy(d)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    break
                }

                val delta = change.positionChange()
                totalX += delta.x
                totalY += delta.y
                tracker.addPosition(change.uptimeMillis, change.position)

                if (!dragging) {
                    val primary = if (orientation == Orientation.Horizontal) abs(totalX) else abs(totalY)
                    val cross = if (orientation == Orientation.Horizontal) abs(totalY) else abs(totalX)
                    if (primary > slop && primary > cross * 1.15f) {
                        dragging = true
                        val initialStep = if (orientation == Orientation.Horizontal) -totalX else -totalY
                        change.consume()
                        scope.launch { state.scrollBy(initialStep) }
                    } else if (cross > slop * 1.6f && cross > primary * 1.4f) {
                        // User is dragging along the perpendicular axis; yield cleanly to parent/child
                        break
                    }
                } else {
                    val step = if (orientation == Orientation.Horizontal) -delta.x else -delta.y
                    change.consume()
                    if (abs(step) > 0.05f) {
                        scope.launch { state.scrollBy(step) }
                    }
                }
            }
        }
    }
}

/**
 * Simulates touchscreen horizontal swipe with mouse drag on HorizontalPager (Hero Spotlight, My Lists).
 */
internal fun Modifier.nanamiPagerDragScroll(
    pagerState: PagerState,
): Modifier = composed {
    val scope = rememberCoroutineScope()
    this.pointerInput(pagerState) {
        val slop = 9f
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (down.type != PointerType.Mouse) return@awaitEachGesture
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, down.position)
            var dragging = false
            var totalX = 0f
            var totalY = 0f

            while (true) {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                if (change.changedToUpIgnoreConsumed() || !change.pressed) {
                    if (dragging) {
                        change.consume()
                        val vx = tracker.calculateVelocity().x
                        val count = pagerState.pageCount
                        if (count > 1) {
                            val current = pagerState.currentPage
                            val target = when {
                                vx < -320f || totalX < -size.width * 0.16f -> (current + 1).coerceAtMost(count - 1)
                                vx > 320f || totalX > size.width * 0.16f -> (current - 1).coerceAtLeast(0)
                                else -> current
                            }
                            scope.launch { runCatching { pagerState.animateScrollToPage(target) } }
                        }
                    }
                    break
                }

                val delta = change.positionChange()
                totalX += delta.x
                totalY += delta.y
                tracker.addPosition(change.uptimeMillis, change.position)

                if (!dragging) {
                    if (abs(totalX) > slop && abs(totalX) > abs(totalY) * 1.25f) {
                        dragging = true
                        change.consume()
                        scope.launch { pagerState.scrollBy(-totalX) }
                    } else if (abs(totalY) > slop * 1.5f && abs(totalY) > abs(totalX) * 1.3f) {
                        break
                    }
                } else {
                    change.consume()
                    if (abs(delta.x) > 0.05f) {
                        scope.launch { pagerState.scrollBy(-delta.x) }
                    }
                }
            }
        }
    }
}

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
    focusedScale: Float = 1.022f,
    strokeWidth: Dp = 1.8.dp,
): Modifier = composed {
    var focused by remember { mutableStateOf(false) }
    val navMode by DesktopNavFocusState.isNavMode.collectAsState()
    val isTheater by NanamiTheaterModeState.isTheaterMode.collectAsState()
    val showRing = focused && (navMode || isTheater)
    val effectiveScale = if (isTheater && focusedScale > 1.001f) maxOf(focusedScale, 1.032f) else focusedScale
    val scale by animateFloatAsState(
        targetValue = if (showRing) effectiveScale else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMediumLow
        ),
        label = "desk_focus_scale"
    )
    val ringAlpha by animateFloatAsState(
        targetValue = if (showRing) 1f else 0f,
        animationSpec = tween(durationMillis = 100),
        label = "desk_focus_alpha"
    )
    this
        .onFocusChanged { focused = it.isFocused }
        .drawWithContent {
            drawContent()
            if (ringAlpha > 0.01f) {
                val outerStroke = if (isTheater) maxOf(strokeWidth.toPx(), 2.8.dp.toPx()) else maxOf(strokeWidth.toPx(), 2.2.dp.toPx())
                val innerStroke = if (isTheater) 1.6.dp.toPx() else 1.2.dp.toPx()
                val maxR = minOf(size.width, size.height) / 2f
                val r = cornerRadius.toPx().coerceAtMost(maxR)

                // Flat light-up surface wash so dark rows, tabs, and icons stand out instantly
                drawRoundRect(
                    color = Color.White.copy(alpha = (if (isTheater) 0.13f else 0.08f) * ringAlpha),
                    topLeft = Offset.Zero,
                    size = size,
                    cornerRadius = CornerRadius(r, r),
                )

                // Crisp flat pure white outer frame (always unscaled inside bounds, never clipped)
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

                // Crisp flat inner accent keyline (black separator when accent is white)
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
            val allowZoom = focusedScale > 1.001f && size.width <= 320.dp.toPx()
            val applied = if (allowZoom) scale else 1f
            scaleX = applied
            scaleY = applied
        }
}
