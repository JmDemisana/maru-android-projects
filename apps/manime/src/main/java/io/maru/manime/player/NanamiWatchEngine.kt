package io.maru.manime.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.graphics.drawable.Icon
import android.os.Build
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Extra bottom scroll clearance provided whenever the floating YouTube-style miniplayer is docked,
 * so scrollable tabs and detail screens can always scroll their final items cleanly above the miniplayer.
 */
val LocalNanamiMiniplayerBottomPadding = compositionLocalOf { 0.dp }

/**
 * Shared Activity-level Picture-in-Picture controller for Nanami Anime & Nanami Movies.
 * Enables seamless YouTube-style auto-PiP when the user goes Home (both Android 12+
 * setAutoEnterEnabled and onUserLeaveHint fallback), complete with Play/Pause and +/-10s
 * RemoteActions in the floating OS PiP window.
 */
class NanamiPipController {
    private var registered = false
    private var receiver: BroadcastReceiver? = null
    private var actionIntentName: String = ""

    var isEligible: Boolean = false
        private set
    var isPlaying: Boolean = false
        private set
    var sourceRectHint: Rect? = null
        private set
    var onTogglePlayPause: (() -> Unit)? = null
    var onSeekDelta: ((Long) -> Unit)? = null

    fun register(activity: ComponentActivity) {
        if (registered) return
        actionIntentName = "${activity.packageName}.NANAMI_PIP_CONTROL"
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                if (intent?.action != actionIntentName) return
                when (intent.getStringExtra(EXTRA_CMD)) {
                    CMD_TOGGLE -> onTogglePlayPause?.invoke()
                    CMD_REWIND -> onSeekDelta?.invoke(-10_000L)
                    CMD_FORWARD -> onSeekDelta?.invoke(10_000L)
                }
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                activity,
                rx,
                IntentFilter(actionIntentName),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiver = rx
            registered = true
        }
    }

    fun unregister(activity: ComponentActivity) {
        val rx = receiver ?: return
        receiver = null
        registered = false
        runCatching { activity.unregisterReceiver(rx) }
    }

    fun updateState(
        activity: Activity?,
        eligible: Boolean,
        playing: Boolean,
        sourceRect: Rect? = sourceRectHint
    ) {
        val changed = isEligible != eligible || isPlaying != playing || sourceRectHint != sourceRect
        isEligible = eligible
        isPlaying = playing
        sourceRectHint = sourceRect
        if (changed && activity != null) {
            syncParams(activity)
        }
    }

    fun clear(activity: Activity?) {
        onTogglePlayPause = null
        onSeekDelta = null
        val wasEligible = isEligible
        isEligible = false
        isPlaying = false
        sourceRectHint = null
        if (wasEligible && activity != null) {
            syncParams(activity)
        }
    }

    fun syncParams(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching {
            activity.setPictureInPictureParams(buildParams(activity))
        }
    }

    fun handleUserLeaveHint(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!isEligible || activity.isInPictureInPictureMode) return
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        runCatching {
            activity.enterPictureInPictureMode(buildParams(activity))
        }
    }

    fun enterPipNow(activity: Activity): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false
        if (!activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return false
        return runCatching {
            activity.enterPictureInPictureMode(buildParams(activity))
            true
        }.getOrDefault(false)
    }

    private fun buildParams(activity: Activity): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(Rational(16, 9))
        val rect = sourceRectHint
        if (rect != null && rect.width() > 4 && rect.height() > 4) {
            builder.setSourceRectHint(rect)
        }
        val actionName = actionIntentName.ifBlank { "${activity.packageName}.NANAMI_PIP_CONTROL" }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val rewindIntent = PendingIntent.getBroadcast(
            activity,
            REQ_REWIND,
            Intent(actionName).setPackage(activity.packageName).putExtra(EXTRA_CMD, CMD_REWIND),
            flags
        )
        val toggleIntent = PendingIntent.getBroadcast(
            activity,
            REQ_TOGGLE,
            Intent(actionName).setPackage(activity.packageName).putExtra(EXTRA_CMD, CMD_TOGGLE),
            flags
        )
        val forwardIntent = PendingIntent.getBroadcast(
            activity,
            REQ_FORWARD,
            Intent(actionName).setPackage(activity.packageName).putExtra(EXTRA_CMD, CMD_FORWARD),
            flags
        )
        val actions = listOf(
            RemoteAction(
                Icon.createWithResource(activity, android.R.drawable.ic_media_rew),
                "Back 10s",
                "Rewind 10 seconds",
                rewindIntent
            ),
            RemoteAction(
                Icon.createWithResource(
                    activity,
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
                ),
                if (isPlaying) "Pause" else "Play",
                if (isPlaying) "Pause playback" else "Resume playback",
                toggleIntent
            ),
            RemoteAction(
                Icon.createWithResource(activity, android.R.drawable.ic_media_ff),
                "Forward 10s",
                "Forward 10 seconds",
                forwardIntent
            )
        )
        builder.setActions(actions)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(isEligible)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    companion object {
        private const val EXTRA_CMD = "cmd"
        private const val CMD_TOGGLE = "toggle"
        private const val CMD_REWIND = "rewind"
        private const val CMD_FORWARD = "forward"
        private const val REQ_REWIND = 9101
        private const val REQ_TOGGLE = 9102
        private const val REQ_FORWARD = 9103
    }
}

val LocalNanamiPipController = staticCompositionLocalOf<NanamiPipController?> { null }

enum class WatchOrientationMode {
    AUTO,
    LOCKED_LANDSCAPE,
    LOCKED_PORTRAIT
}

/**
 * Coordinates orientation, immersive system bars, and screen wake lock cleanly across:
 * - Expanded Portrait watch mode (video top + info bottom, system bars visible, allows auto-rotate)
 * - Fullscreen Landscape watch mode (immersive hidden system bars, sensor landscape)
 * - Minimized Miniplayer (phone portrait browsing orientation, system bars visible)
 * - Android TV (always fullscreen)
 */
@Composable
fun NanamiWatchWindowEffect(
    activity: Activity?,
    isTv: Boolean,
    isInPip: Boolean,
    isMinimized: Boolean,
    isFullscreen: Boolean,
    orientationMode: WatchOrientationMode,
    keepScreenOn: Boolean
) {
    if (activity == null) return

    // Capture baseline Activity settings once while watch session is mounted
    val baseline = remember(activity) {
        val window = activity.window
        val decor = window.decorView
        val controller = WindowCompat.getInsetsController(window, decor)
        val insets = ViewCompat.getRootWindowInsets(decor)
        WindowBaseline(
            orientation = activity.requestedOrientation,
            brightness = window.attributes.screenBrightness,
            systemBarsBehavior = controller.systemBarsBehavior,
            statusVisible = insets?.isVisible(WindowInsetsCompat.Type.statusBars()) != false,
            navVisible = insets?.isVisible(WindowInsetsCompat.Type.navigationBars()) != false
        )
    }

    LaunchedEffect(activity, isTv, isInPip, isMinimized, isFullscreen, orientationMode, keepScreenOn) {
        val window = activity.window
        val controller = WindowCompat.getInsetsController(window, window.decorView)

        if (keepScreenOn && !isInPip) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }

        if (isInPip) return@LaunchedEffect

        val isPhone = activity.resources.configuration.smallestScreenWidthDp in 1..599
        if (!isTv && !activity.isInMultiWindowMode) {
            activity.requestedOrientation = when {
                isMinimized -> if (isPhone) ActivityInfo.SCREEN_ORIENTATION_PORTRAIT else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
                orientationMode == WatchOrientationMode.LOCKED_LANDSCAPE -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                orientationMode == WatchOrientationMode.LOCKED_PORTRAIT -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
            }
        }

        if (isTv || (isFullscreen && !isMinimized)) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    DisposableEffect(activity, isTv) {
        onDispose {
            val window = activity.window
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            val lp = window.attributes
            lp.screenBrightness = baseline.brightness
            window.attributes = lp
            if (!isTv) {
                activity.requestedOrientation = baseline.orientation
            }
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            controller.systemBarsBehavior = baseline.systemBarsBehavior
            val mask = (if (baseline.statusVisible) WindowInsetsCompat.Type.statusBars() else 0) or
                (if (baseline.navVisible) WindowInsetsCompat.Type.navigationBars() else 0)
            if (mask != 0) controller.show(mask)
        }
    }
}

private data class WindowBaseline(
    val orientation: Int,
    val brightness: Float,
    val systemBarsBehavior: Int,
    val statusVisible: Boolean,
    val navVisible: Boolean
)

/**
 * YouTube-style Watch Overlay + Draggable Miniplayer container.
 * Keeps `videoContent` mounted in a SINGLE tree slot across Expanded Portrait,
 * Fullscreen Landscape, Minimized Miniplayer, and OS PiP so ExoPlayer's TextureView
 * never flashes, reloads, or loses frames.
 */
@Composable
fun NanamiWatchLayout(
    isTv: Boolean,
    isInPip: Boolean,
    isMinimized: Boolean,
    onMinimizedChange: (Boolean) -> Unit,
    isFullscreen: Boolean,
    onRequestFullscreen: (Boolean) -> Unit,
    canDragMinimize: Boolean,
    bottomNavClearance: Dp,
    accentColor: Color,
    backgroundColor: Color,
    surfaceColor: Color,
    borderColor: Color,
    mutedTextColor: Color,
    title: String,
    subtitle: String,
    isPlaying: Boolean,
    isBuffering: Boolean,
    progressFraction: Float,
    onTogglePlayPause: () -> Unit,
    onClose: () -> Unit,
    onVideoBoundsChanged: (Rect) -> Unit = {},
    videoContent: @Composable (isMini: Boolean, isCompactPortrait: Boolean) -> Unit,
    portraitInfoContent: @Composable () -> Unit,
    fullOverlayContent: @Composable () -> Unit = {}
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    val expandAnim = remember { Animatable(if (isMinimized) 0f else 1f) }
    val dismissOffsetX = remember { Animatable(0f) }
    var isDraggingVertical by remember { mutableStateOf(false) }

    val latestIsMinimized by rememberUpdatedState(isMinimized)
    val latestOnMinimizedChange by rememberUpdatedState(onMinimizedChange)
    val latestOnRequestFullscreen by rememberUpdatedState(onRequestFullscreen)
    val latestOnClose by rememberUpdatedState(onClose)

    LaunchedEffect(isMinimized, isInPip, isFullscreen) {
        if (!isDraggingVertical) {
            dismissOffsetX.snapTo(0f)
            val target = if (isMinimized && !isInPip && !isTv) 0f else 1f
            if (abs(expandAnim.value - target) > 0.005f) {
                expandAnim.animateTo(
                    targetValue = target,
                    animationSpec = spring(
                        dampingRatio = 0.90f,
                        stiffness = Spring.StiffnessMediumLow
                    )
                )
            } else {
                expandAnim.snapTo(target)
            }
        }
    }

    val showPureFullVideo = isInPip || isTv || (isFullscreen && !isMinimized && !isDraggingVertical)

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val screenW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val screenH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val statusTopPx = WindowInsets.statusBars.getTop(density).toFloat()
        val navBottomPx = WindowInsets.navigationBars.getBottom(density).toFloat()

        val expX = 0f
        val expY = statusTopPx
        val expW = screenW
        val expH = (screenW * 9f / 16f).coerceAtMost(screenH * 0.44f).coerceAtLeast(with(density) { 180.dp.toPx() })

        val miniMarginH = with(density) { 10.dp.toPx() }
        val miniCardH = with(density) { 68.dp.toPx() }
        val maxMiniW = with(density) { 420.dp.toPx() }
        val miniCardW = (screenW - miniMarginH * 2f).coerceAtMost(maxMiniW).coerceAtLeast(with(density) { 240.dp.toPx() })
        val miniCardX = if (screenW > with(density) { 520.dp.toPx() }) {
            screenW - miniCardW - with(density) { 16.dp.toPx() }
        } else {
            miniMarginH
        }
        val miniBottomOffset = navBottomPx + with(density) { bottomNavClearance.toPx() }
        val miniCardY = (screenH - miniBottomOffset - miniCardH).coerceAtLeast(statusTopPx + with(density) { 12.dp.toPx() })
        val miniVideoW = with(density) { 120.dp.toPx() }
        val miniVideoH = miniCardH

        val dragTravelPx = (miniCardY - expY).coerceAtLeast(with(density) { 180.dp.toPx() })
        val t = if (showPureFullVideo) 1f else expandAnim.value.coerceIn(0f, 1f)
        val isMiniNow = !showPureFullVideo && t < 0.22f

        val videoX = if (showPureFullVideo) 0f else lerpFloat(miniCardX + dismissOffsetX.value, expX, t)
        val videoY = if (showPureFullVideo) 0f else lerpFloat(miniCardY, expY, t)
        val videoW = if (showPureFullVideo) screenW else lerpFloat(miniVideoW, expW, t)
        val videoH = if (showPureFullVideo) screenH else lerpFloat(miniVideoH, expH, t)
        val cornerRadiusDp = if (showPureFullVideo) 0.dp else lerpFloat(12f, 0f, t).dp

        // 1. Background Scrim & Touch Shield (ONLY absorbs background touches when expanded/dragging!)
        if (showPureFullVideo || t > 0.02f) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(if (showPureFullVideo) Color.Black else backgroundColor.copy(alpha = t))
                    .then(
                        if (showPureFullVideo || t > 0.08f) {
                            Modifier.pointerInput(Unit) {
                                awaitEachGesture {
                                    while (true) {
                                        val event = awaitPointerEvent()
                                        event.changes.forEach { it.consume() }
                                    }
                                }
                            }
                        } else Modifier
                    )
            )
            // Solid black status bar backdrop above the 16:9 portrait video
            if (!showPureFullVideo && statusTopPx > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(with(density) { statusTopPx.toDp() })
                        .background(Color.Black.copy(alpha = t))
                )
            }
        }

        // 2. Portrait Info Sheet below the 16:9 video
        if (!showPureFullVideo && t > 0.06f) {
            val infoTopPx = expY + expH + (1f - t) * (screenH * 0.28f)
            val infoHeightPx = (screenH - (expY + expH)).coerceAtLeast(0f)
            val infoAlpha = ((t - 0.32f) / 0.68f).coerceIn(0f, 1f)
            Box(
                modifier = Modifier
                    .offset { IntOffset(0, infoTopPx.roundToInt()) }
                    .fillMaxWidth()
                    .height(with(density) { infoHeightPx.toDp() })
                    .graphicsLayer { alpha = infoAlpha }
                    .background(backgroundColor)
            ) {
                portraitInfoContent()
            }
        }

        // 3. Minimized Floating Miniplayer Card (slides & fades smoothly in/out; drag up to expand, swipe left/right to close!)
        if (!showPureFullVideo && t < 0.90f) {
            val dismissProgress = (abs(dismissOffsetX.value) / (miniCardW * 0.75f)).coerceIn(0f, 0.9f)
            val miniAlpha = ((1f - (t / 0.55f).coerceIn(0f, 1f)) * (1f - dismissProgress)).coerceIn(0f, 1f)
            Surface(
                shape = RoundedCornerShape(12.dp),
                color = surfaceColor,
                border = BorderStroke(1.dp, borderColor),
                shadowElevation = 12.dp,
                modifier = Modifier
                    .offset { IntOffset((miniCardX + dismissOffsetX.value).roundToInt(), miniCardY.roundToInt()) }
                    .width(with(density) { miniCardW.toDp() })
                    .height(with(density) { miniCardH.toDp() })
                    .graphicsLayer { alpha = miniAlpha }
                    .then(
                        if (isMiniNow) {
                            Modifier
                                .pointerInput(miniCardW) {
                                    detectHorizontalDragGestures(
                                        onHorizontalDrag = { change, dragAmount ->
                                            change.consume()
                                            scope.launch {
                                                dismissOffsetX.snapTo(dismissOffsetX.value + dragAmount)
                                            }
                                        },
                                        onDragEnd = {
                                            if (abs(dismissOffsetX.value) > miniCardW * 0.30f) {
                                                latestOnClose()
                                            } else {
                                                scope.launch {
                                                    dismissOffsetX.animateTo(
                                                        0f,
                                                        spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMedium)
                                                    )
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            scope.launch { dismissOffsetX.animateTo(0f) }
                                        }
                                    )
                                }
                                .pointerInput(dragTravelPx) {
                                    var totalUpDrag = 0f
                                    detectVerticalDragGestures(
                                        onDragStart = {
                                            totalUpDrag = 0f
                                            isDraggingVertical = true
                                        },
                                        onVerticalDrag = { change, dragAmount ->
                                            change.consume()
                                            totalUpDrag += dragAmount
                                            val next = (expandAnim.value - dragAmount / dragTravelPx).coerceIn(0f, 1f)
                                            scope.launch { expandAnim.snapTo(next) }
                                        },
                                        onDragEnd = {
                                            isDraggingVertical = false
                                            val shouldExpand = expandAnim.value > 0.22f || totalUpDrag < -with(density) { 48.dp.toPx() }
                                            if (shouldExpand) {
                                                latestOnMinimizedChange(false)
                                                scope.launch {
                                                    expandAnim.animateTo(1f, spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow))
                                                }
                                            } else {
                                                latestOnMinimizedChange(true)
                                                scope.launch {
                                                    expandAnim.animateTo(0f, spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow))
                                                }
                                            }
                                        },
                                        onDragCancel = {
                                            isDraggingVertical = false
                                            scope.launch { expandAnim.animateTo(0f) }
                                        }
                                    )
                                }
                        } else Modifier
                    )
            ) {
                Box(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        // Reserve exact 16:9 slot for the live video window rendered on top
                        Spacer(modifier = Modifier.width(120.dp).fillMaxHeight())
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .clickable(enabled = isMiniNow) { latestOnMinimizedChange(false) }
                                .padding(horizontal = 10.dp),
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = title,
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = subtitle,
                                color = mutedTextColor,
                                fontSize = 11.5.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = onTogglePlayPause,
                            modifier = Modifier.size(40.dp)
                        ) {
                            if (isBuffering) {
                                CircularProgressIndicator(
                                    color = accentColor,
                                    strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp)
                                )
                            } else {
                                Icon(
                                    imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (isPlaying) "Pause" else "Play",
                                    tint = Color.White,
                                    modifier = Modifier.size(23.dp)
                                )
                            }
                        }
                        IconButton(
                            onClick = onClose,
                            modifier = Modifier
                                .padding(end = 4.dp)
                                .size(38.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Close miniplayer",
                                tint = mutedTextColor,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    // Slim accent playback progress line along the bottom of the miniplayer
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .height(2.5.dp)
                            .background(Color(0x28FFFFFF))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(progressFraction.coerceIn(0f, 1f))
                                .fillMaxHeight()
                                .background(accentColor)
                        )
                    }
                }
            }
        }

        // 4. Unified Single Video Surface Container (NEVER remounted across Portrait / Fullscreen / Mini / PiP!)
        val videoShape = if (isMiniNow) {
            RoundedCornerShape(topStart = cornerRadiusDp, bottomStart = cornerRadiusDp)
        } else {
            RoundedCornerShape(cornerRadiusDp)
        }
        Box(
            modifier = Modifier
                .offset { IntOffset(videoX.roundToInt(), videoY.roundToInt()) }
                .width(with(density) { videoW.toDp() })
                .height(with(density) { videoH.toDp() })
                .clip(videoShape)
                .background(Color.Black)
                .onGloballyPositioned { coords ->
                    val b = coords.boundsInWindow()
                    if (b.width > 4f && b.height > 4f) {
                        onVideoBoundsChanged(
                            Rect(
                                b.left.roundToInt(),
                                b.top.roundToInt(),
                                b.right.roundToInt(),
                                b.bottom.roundToInt()
                            )
                        )
                    }
                }
                .then(
                    if (!showPureFullVideo && canDragMinimize) {
                        Modifier.pointerInput(dragTravelPx, isMiniNow) {
                            var cumulativeDy = 0f
                            detectVerticalDragGestures(
                                onDragStart = {
                                    cumulativeDy = 0f
                                    isDraggingVertical = true
                                },
                                onVerticalDrag = { change, dragAmount ->
                                    change.consume()
                                    cumulativeDy += dragAmount
                                    if (!latestIsMinimized && expandAnim.value >= 0.99f && cumulativeDy < 0f) {
                                        // User is swiping UP on the expanded portrait video -> prepare fullscreen
                                    } else {
                                        val next = (expandAnim.value - dragAmount / dragTravelPx).coerceIn(0f, 1f)
                                        scope.launch { expandAnim.snapTo(next) }
                                    }
                                },
                                onDragEnd = {
                                    isDraggingVertical = false
                                    val upThreshold = -with(density) { 68.dp.toPx() }
                                    val downThreshold = with(density) { 56.dp.toPx() }
                                    when {
                                        !latestIsMinimized && expandAnim.value >= 0.98f && cumulativeDy <= upThreshold -> {
                                            latestOnRequestFullscreen(true)
                                        }
                                        !latestIsMinimized && (expandAnim.value < 0.72f || cumulativeDy >= downThreshold) -> {
                                            latestOnMinimizedChange(true)
                                            scope.launch {
                                                expandAnim.animateTo(0f, spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow))
                                            }
                                        }
                                        latestIsMinimized && (expandAnim.value > 0.24f || cumulativeDy <= -with(density) { 48.dp.toPx() }) -> {
                                            latestOnMinimizedChange(false)
                                            scope.launch {
                                                expandAnim.animateTo(1f, spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow))
                                            }
                                        }
                                        else -> {
                                            val settleTarget = if (latestIsMinimized) 0f else 1f
                                            scope.launch {
                                                expandAnim.animateTo(settleTarget, spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow))
                                            }
                                        }
                                    }
                                },
                                onDragCancel = {
                                    isDraggingVertical = false
                                    val settleTarget = if (latestIsMinimized) 0f else 1f
                                    scope.launch { expandAnim.animateTo(settleTarget) }
                                }
                            )
                        }
                    } else Modifier
                )
        ) {
            videoContent(isMiniNow, !showPureFullVideo && !isMiniNow)

            // In miniplayer mode, tapping the live video thumbnail expands back to portrait watch view!
            if (isMiniNow) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(Unit) {
                            detectTapGestures(onTap = { latestOnMinimizedChange(false) })
                        }
                )
            }
        }

        // 5. Full-screen overlays (Settings Sheet, Clip Studio, etc.) — always unclipped full screen
        if (!isMiniNow && !isInPip) {
            fullOverlayContent()
        }
    }
}

private fun lerpFloat(start: Float, stop: Float, fraction: Float): Float =
    start + (stop - start) * fraction
