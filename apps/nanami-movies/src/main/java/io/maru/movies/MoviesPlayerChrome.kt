package io.maru.movies

import androidx.compose.animation.*
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.VolumeDown
import androidx.compose.material.icons.automirrored.filled.VolumeMute
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.tv.nanamiFocusHighlight
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal val CinemaRed = NetflixRed

private data class GestureHudState(val isBrightness: Boolean, val fraction: Float)

internal data class MovieSlowBufferUi(
    val visible: Boolean = false,
    val reasonLabel: String = "",
    val speedLabel: String? = null,
    val isDownloading: Boolean = false,
    val downloadPercent: Int? = null,
    val downloadStatusText: String? = null,
    val isOfflineReady: Boolean = false,
)

@Composable
internal fun MoviePlayerChrome(
    title: MovieTitle,
    episode: MovieEpisode?,
    ui: MoviePlaybackUi,
    sourceBadgeLabel: String,
    advisory: MovieContentAdvisory,
    showOpeningAdvisory: Boolean,
    segments: List<MovieSegment>,
    loading: String?,
    loadingProgressPercent: Int = 0,
    rebuffering: Boolean = false,
    problem: String?,
    controls: Boolean,
    locked: Boolean,
    hideChrome: Boolean,
    persistentProgress: Boolean,
    swipeGestures: Boolean,
    skipSegment: MovieSegment?,
    nextCountdown: Int?,
    isTv: Boolean = false,
    slowBufferUi: MovieSlowBufferUi = MovieSlowBufferUi(),
    onDownloadInstead: (() -> Unit)? = null,
    onPlayOffline: (() -> Unit)? = null,
    onDismissSlowBuffer: (() -> Unit)? = null,
    onFastSpeedHold: ((Boolean) -> Unit)? = null,
    onPinchFitMode: ((MovieVideoFit) -> Unit)? = null,
    onScrubChange: (Boolean) -> Unit,
    onCancelNext: () -> Unit,
    onSkipSegment: (MovieSegment) -> Unit,
    onSkip85: () -> Unit,
    onOpenClipStudio: (() -> Unit)? = null,
    onToggleControls: () -> Unit,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onSources: () -> Unit,
    onLock: (() -> Unit)?,
    onPip: (() -> Unit)?,
    onTogglePlayback: () -> Unit,
    onSeek: (Long) -> Unit,
    onPreviousEpisode: (() -> Unit)?,
    onNextEpisode: (() -> Unit)?,
    readBrightness: () -> Float,
    setBrightness: (Float) -> Unit,
    readVolume: () -> Float,
    setVolume: (Float) -> Unit,
    onRetry: () -> Unit,
    retryLabel: String = "Try Again",
    compact: Boolean = false,
    isFullscreen: Boolean = true,
    onToggleFullscreen: (() -> Unit)? = null,
    multiEpisodeCoverage: MultiEpisodeCoverage? = null,
    setNumber: Int? = null,
    nextEpisodeLabel: String? = null,
) {
    val state by rememberUpdatedState(ui)
    val toggleControls by rememberUpdatedState(onToggleControls)
    val togglePlayback by rememberUpdatedState(onTogglePlayback)
    val seek by rememberUpdatedState(onSeek)
    val brightness by rememberUpdatedState(readBrightness)
    val volume by rememberUpdatedState(readVolume)
    val applyBrightness by rememberUpdatedState(setBrightness)
    val applyVolume by rememberUpdatedState(setVolume)
    val fastSpeedHold by rememberUpdatedState(onFastSpeedHold)
    val pinchFit by rememberUpdatedState(onPinchFitMode)
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val sysGestures = WindowInsets.systemGestures
    val edgeTopPx = maxOf(with(density) { 28.dp.toPx() }, sysGestures.getTop(density).toFloat())
    val edgeBottomPx = maxOf(with(density) { 28.dp.toPx() }, sysGestures.getBottom(density).toFloat())
    val edgeStartPx = maxOf(with(density) { 26.dp.toPx() }, sysGestures.getLeft(density, layoutDirection).toFloat())
    val edgeEndPx = maxOf(with(density) { 26.dp.toPx() }, sysGestures.getRight(density, layoutDirection).toFloat())

    var gestureHud by remember { mutableStateOf<GestureHudState?>(null) }
    var hudPulse by remember { mutableIntStateOf(0) }

    // Separate side + visibility + accumulated seconds so badge NEVER teleports or shows "0s" while fading out!
    var doubleTapAccumSec by remember { mutableIntStateOf(10) }
    var doubleTapLeftSide by remember { mutableStateOf(false) }
    var doubleTapVisible by remember { mutableStateOf(false) }
    var doubleTapPulse by remember { mutableIntStateOf(0) }

    // Long-press 2x speed hold state
    var isHolding2x by remember { mutableStateOf(false) }

    // Fullscreen horizontal drag-to-scrub state
    var dragScrubDeltaMs by remember { mutableLongStateOf(0L) }
    var dragScrubTargetMs by remember { mutableLongStateOf(-1L) }

    // Pinch-to-zoom pill feedback
    var zoomLabel by remember { mutableStateOf<String?>(null) }
    var zoomPulse by remember { mutableIntStateOf(0) }

    LaunchedEffect(hudPulse) {
        if (gestureHud == null) return@LaunchedEffect
        delay(900)
        gestureHud = null
    }
    LaunchedEffect(doubleTapPulse) {
        if (!doubleTapVisible) return@LaunchedEffect
        delay(780)
        doubleTapVisible = false
    }
    LaunchedEffect(zoomPulse) {
        if (zoomLabel == null) return@LaunchedEffect
        delay(900)
        zoomLabel = null
    }
    DisposableEffect(Unit) {
        onDispose {
            if (isHolding2x) fastSpeedHold?.invoke(false)
        }
    }

    val isStatusOverlay = !hideChrome && (loading != null || problem != null)
    val showButtons = !compact && !hideChrome && !locked && !isStatusOverlay && (controls || nextCountdown != null)
    val subtitleLine = remember(episode, title, multiEpisodeCoverage, setNumber) {
        if (multiEpisodeCoverage != null && multiEpisodeCoverage.isRemapped) {
            multiEpisodeCoverage.combinedTitleLabel(setNumber)
        } else if (episode != null && setNumber != null) {
            val epName = episode.title.takeIf { it.isNotBlank() && !it.equals("Episode ${episode.episode}", true) }
            if (epName != null) "Set $setNumber · $epName" else "Set $setNumber"
        } else if (episode != null) {
            "Episode ${episode.episode}" + (episode.title.takeIf { it.isNotBlank() && !it.equals("Episode ${episode.episode}", true) }?.let { " • $it" } ?: "")
        } else {
            title.year?.takeIf(String::isNotBlank) ?: "Movie"
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Touch, Double-Tap, Long-Press 2x, Edge-Safe Brightness/Volume, Horizontal Scrub & Pinch-to-Zoom Surface
        if (!hideChrome && !isStatusOverlay) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(locked, compact) {
                        detectTapGestures(
                            onTap = {
                                if (compact) togglePlayback() else toggleControls()
                            },
                            onDoubleTap = { touch ->
                                if (!locked && state.seekable) {
                                    val isLeft = touch.x < size.width / 2f
                                    val deltaMs = if (isLeft) -10_000L else 10_000L
                                    seek(state.position + deltaMs)
                                    val sameSide = doubleTapVisible && doubleTapLeftSide == isLeft
                                    doubleTapLeftSide = isLeft
                                    doubleTapAccumSec = if (sameSide) (doubleTapAccumSec + 10).coerceAtMost(90) else 10
                                    doubleTapVisible = true
                                    doubleTapPulse++
                                }
                            },
                            onLongPress = {
                                if (!locked && state.ready && fastSpeedHold != null) {
                                    isHolding2x = true
                                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                    fastSpeedHold?.invoke(true)
                                }
                            },
                            onPress = {
                                try {
                                    awaitRelease()
                                } finally {
                                    if (isHolding2x) {
                                        isHolding2x = false
                                        fastSpeedHold?.invoke(false)
                                    }
                                }
                            },
                        )
                    }
                    .then(
                        if (!compact) {
                            Modifier
                                .pointerInput(swipeGestures, locked, edgeTopPx, edgeBottomPx, edgeStartPx, edgeEndPx) {
                                    if (!swipeGestures || locked) return@pointerInput
                                    var left = false
                                    var level = 0f
                                    var validStart = false
                                    var lastVolumeBucket = -1
                                    detectVerticalDragGestures(
                                        onDragStart = { start ->
                                            validStart = start.y > edgeTopPx &&
                                                start.y < size.height - edgeBottomPx &&
                                                start.x > edgeStartPx &&
                                                start.x < size.width - edgeEndPx
                                            if (validStart) {
                                                left = start.x < size.width / 2f
                                                level = if (left) brightness() else volume()
                                                lastVolumeBucket = (level * 100f).roundToInt()
                                            }
                                        },
                                        onVerticalDrag = { change, dy ->
                                            if (!validStart) return@detectVerticalDragGestures
                                            change.consume()
                                            level = (level - dy / (size.height.coerceAtLeast(1) * 0.72f)).coerceIn(0f, 1f)
                                            if (left) {
                                                applyBrightness(level)
                                            } else {
                                                val bucket = (level * 40f).roundToInt()
                                                if (bucket != lastVolumeBucket) {
                                                    lastVolumeBucket = bucket
                                                    applyVolume(level)
                                                }
                                            }
                                            gestureHud = GestureHudState(isBrightness = left, fraction = level)
                                            hudPulse++
                                        },
                                        onDragEnd = { validStart = false },
                                        onDragCancel = { validStart = false },
                                    )
                                }
                                .pointerInput(locked, edgeTopPx, edgeBottomPx, edgeStartPx, edgeEndPx) {
                                    if (locked) return@pointerInput
                                    var validScrub = false
                                    var startPosMs = 0L
                                    var totalDx = 0f
                                    detectHorizontalDragGestures(
                                        onDragStart = { start ->
                                            validScrub = state.seekable && state.duration > 0L &&
                                                start.y > edgeTopPx + with(density) { 48.dp.toPx() } &&
                                                start.y < size.height - edgeBottomPx - with(density) { 78.dp.toPx() } &&
                                                start.x > edgeStartPx &&
                                                start.x < size.width - edgeEndPx
                                            if (validScrub) {
                                                startPosMs = state.position
                                                totalDx = 0f
                                                dragScrubDeltaMs = 0L
                                                dragScrubTargetMs = startPosMs
                                                onScrubChange(true)
                                            }
                                        },
                                        onHorizontalDrag = { change, dx ->
                                            if (!validScrub) return@detectHorizontalDragGestures
                                            change.consume()
                                            totalDx += dx
                                            val widthPx = size.width.coerceAtLeast(1).toFloat()
                                            // Full screen width drag = 90 seconds of precision scrubbing
                                            val deltaMs = ((totalDx / widthPx) * 90_000f).toLong()
                                            val target = (startPosMs + deltaMs).coerceIn(0L, state.duration)
                                            dragScrubDeltaMs = target - startPosMs
                                            dragScrubTargetMs = target
                                        },
                                        onDragEnd = {
                                            if (validScrub && dragScrubTargetMs >= 0L) {
                                                seek(dragScrubTargetMs)
                                            }
                                            validScrub = false
                                            dragScrubTargetMs = -1L
                                            dragScrubDeltaMs = 0L
                                            onScrubChange(false)
                                        },
                                        onDragCancel = {
                                            validScrub = false
                                            dragScrubTargetMs = -1L
                                            dragScrubDeltaMs = 0L
                                            onScrubChange(false)
                                        },
                                    )
                                }
                                .pointerInput(locked, pinchFit != null) {
                                    if (locked || pinchFit == null) return@pointerInput
                                    awaitEachGesture {
                                        var cumulativeZoom = 1f
                                        var triggered = false
                                        awaitFirstDown(requireUnconsumed = false)
                                        do {
                                            val event = awaitPointerEvent()
                                            val pressedCount = event.changes.count { it.pressed }
                                            if (pressedCount >= 2) {
                                                val z = event.calculateZoom()
                                                if (z != 1f) {
                                                    cumulativeZoom *= z
                                                    event.changes.forEach { it.consume() }
                                                    if (!triggered && cumulativeZoom >= 1.15f) {
                                                        triggered = true
                                                        pinchFit?.invoke(MovieVideoFit.CROP)
                                                        zoomLabel = "Zoomed to Fill"
                                                        zoomPulse++
                                                    } else if (!triggered && cumulativeZoom <= 0.86f) {
                                                        triggered = true
                                                        pinchFit?.invoke(MovieVideoFit.FIT)
                                                        zoomLabel = "Original Fit"
                                                        zoomPulse++
                                                    }
                                                }
                                            }
                                        } while (event.changes.any { it.pressed })
                                    }
                                }
                        } else Modifier
                    ),
            )
        }

        // Smooth Animated Fullscreen Scrim Gradient
        AnimatedVisibility(
            visible = showButtons,
            enter = fadeIn(tween(190)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.78f),
                            0.30f to Color.Transparent,
                            0.66f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.86f),
                        ),
                    ),
            )
        }

        // Clean Animated Loading / Error Overlay (blocks all touches from leaking beneath!)
        AnimatedVisibility(
            visible = isStatusOverlay,
            enter = fadeIn(tween(180)),
            exit = fadeOut(tween(180)),
            modifier = Modifier.fillMaxSize(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0xFA050507))
                    .then(if (compact) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = if (compact) 4.dp else 8.dp, vertical = if (compact) 2.dp else 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .then(if (compact) Modifier.size(38.dp) else Modifier)
                            .nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                    ) {
                        Icon(
                            imageVector = if (compact) Icons.Default.KeyboardArrowDown else Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = if (compact) "Minimize player" else "Back",
                            tint = Color.White,
                            modifier = Modifier.size(if (compact) 26.dp else 22.dp),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subtitleLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFD0D3DC),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    IconButton(
                        onClick = onSettings,
                        modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "Playback settings", tint = Color.White)
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (loading != null) {
                            CircularProgressIndicator(
                                color = NetflixRed,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(if (compact) 30.dp else 36.dp),
                            )
                            Text(
                                text = loading,
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                textAlign = TextAlign.Center,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (loadingProgressPercent > 0) {
                                val animProgress by animateFloatAsState(
                                    targetValue = (loadingProgressPercent / 100f).coerceIn(0f, 1f),
                                    animationSpec = tween(220),
                                    label = "movie_prebuffer_progress",
                                )
                                LinearProgressIndicator(
                                    progress = { animProgress },
                                    modifier = Modifier
                                        .widthIn(max = 220.dp)
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                    color = NetflixRed,
                                    trackColor = NetflixBorder,
                                )
                            }
                            // Inline slow-buffer actions on loading overlay (Fullscreen only; Portrait shows cleanly below controls)
                            if (!compact && slowBufferUi.visible) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(top = 4.dp),
                                ) {
                                    if (!isTv && onDownloadInstead != null) {
                                        if (slowBufferUi.isOfflineReady && onPlayOffline != null) {
                                            Button(
                                                onClick = onPlayOffline,
                                                colors = ButtonDefaults.buttonColors(containerColor = NetflixMatchGreen, contentColor = Color.Black),
                                                shape = RoundedCornerShape(6.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            ) {
                                                Text("Play Offline Copy", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                            }
                                        } else {
                                            Button(
                                                enabled = !slowBufferUi.isDownloading,
                                                onClick = onDownloadInstead,
                                                colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                                                shape = RoundedCornerShape(6.dp),
                                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                            ) {
                                                Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(15.dp))
                                                Spacer(Modifier.width(5.dp))
                                                Text(
                                                    text = if (slowBufferUi.isDownloading) {
                                                        slowBufferUi.downloadPercent?.let { "Downloading $it%" } ?: "Queued…"
                                                    } else {
                                                        "Download Instead"
                                                    },
                                                    fontWeight = FontWeight.ExtraBold,
                                                    fontSize = 12.sp,
                                                )
                                            }
                                        }
                                    }
                                    OutlinedButton(
                                        onClick = onSources,
                                        border = BorderStroke(1.dp, NetflixBorder),
                                        shape = RoundedCornerShape(6.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                    ) {
                                        Text("Switch Source", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                    }
                                }
                            }
                        } else {
                            Icon(
                                Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = NetflixRed,
                                modifier = Modifier.size(if (compact) 30.dp else 36.dp),
                            )
                            Text(
                                text = problem.orEmpty(),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.padding(top = 4.dp),
                            ) {
                                Button(
                                    onClick = onRetry,
                                    modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                                    shape = RoundedCornerShape(6.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 7.dp),
                                ) {
                                    Text(retryLabel, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                                }
                                if (!isTv && onDownloadInstead != null && !slowBufferUi.isOfflineReady) {
                                    OutlinedButton(
                                        enabled = !slowBufferUi.isDownloading,
                                        onClick = onDownloadInstead,
                                        border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.7f)),
                                        shape = RoundedCornerShape(6.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                                        modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp),
                                    ) {
                                        Text(
                                            text = if (slowBufferUi.isDownloading) {
                                                slowBufferUi.downloadPercent?.let { "Downloading $it%" } ?: "Queued…"
                                            } else {
                                                "Download Instead"
                                            },
                                            color = Color.White,
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 12.sp,
                                        )
                                    }
                                }
                                if (slowBufferUi.isOfflineReady && onPlayOffline != null) {
                                    Button(
                                        onClick = onPlayOffline,
                                        colors = ButtonDefaults.buttonColors(containerColor = NetflixMatchGreen, contentColor = Color.Black),
                                        shape = RoundedCornerShape(6.dp),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                                        modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                                    ) {
                                        Text("Play Offline Copy", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                    }
                                }
                                OutlinedButton(
                                    onClick = onSources,
                                    border = BorderStroke(1.dp, NetflixBorder),
                                    shape = RoundedCornerShape(6.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 7.dp),
                                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp),
                                ) {
                                    Text("Sources", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (!isStatusOverlay) {
            // Animated Fullscreen Top Player Header
            AnimatedVisibility(
                visible = showButtons,
                enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { -it / 3 },
                exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { -it / 3 },
                modifier = Modifier.align(Alignment.TopCenter),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = title.title,
                            style = MaterialTheme.typography.titleSmall,
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = subtitleLine,
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFFD2D5DF),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (!isTv && onOpenClipStudio != null && ui.ready && ui.duration > 0L) {
                        IconButton(
                            onClick = onOpenClipStudio,
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                        ) {
                            Icon(Icons.Default.ContentCut, contentDescription = "Clip Studio", tint = Color.White)
                        }
                    }
                    if (onPip != null) {
                        IconButton(
                            onClick = onPip,
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                        ) {
                            Icon(Icons.Default.PictureInPictureAlt, contentDescription = "Picture in picture", tint = Color.White)
                        }
                    }
                    if (onLock != null) {
                        IconButton(
                            onClick = onLock,
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                        ) {
                            Icon(Icons.Default.LockOpen, contentDescription = "Lock controls", tint = Color.White)
                        }
                    }
                    IconButton(
                        onClick = onSettings,
                        modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                    ) {
                        Icon(Icons.Default.Settings, contentDescription = "Playback settings", tint = Color.White)
                    }
                }
            }

            // Netflix 4-Second Opening Content Advisory Banner (Top-Left)
            MovieOpeningAdvisory(
                advisory = advisory,
                visible = !hideChrome && showOpeningAdvisory,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .then(
                        if (compact) Modifier
                        else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Start))
                    )
                    .padding(
                        top = if (showButtons) 60.dp else (if (compact) 10.dp else 18.dp),
                        start = if (compact) 10.dp else 16.dp,
                    ),
            )

            // Screen Lock Shield Button
            AnimatedVisibility(
                visible = !hideChrome && locked && controls && onLock != null,
                enter = fadeIn(tween(150)) + scaleIn(tween(150)),
                exit = fadeOut(tween(150)),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.End))
                    .padding(16.dp),
            ) {
                Surface(
                    onClick = { onLock?.invoke() },
                    shape = CircleShape,
                    color = Color(0xE014151A),
                    border = BorderStroke(1.dp, NetflixRed),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Default.Lock, contentDescription = "Unlock", tint = NetflixRed, modifier = Modifier.size(18.dp))
                        Text("Tap to Unlock", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }

            // Mid-Playback Rebuffering Indicator (visible even when controls are open; stays clear of center Play button!)
            AnimatedVisibility(
                visible = !hideChrome && rebuffering && !showButtons && nextCountdown == null,
                enter = fadeIn(tween(140)),
                exit = fadeOut(tween(140)),
                modifier = Modifier.align(Alignment.Center),
            ) {
                CircularProgressIndicator(
                    color = NetflixRed,
                    strokeWidth = 3.dp,
                    modifier = Modifier.size(34.dp),
                )
            }

            // Animated Center Transport Row (Fullscreen)
            AnimatedVisibility(
                visible = showButtons && nextCountdown == null,
                enter = fadeIn(tween(160)) + scaleIn(tween(180), initialScale = 0.94f),
                exit = fadeOut(tween(150)) + scaleOut(tween(150), targetScale = 0.96f),
                modifier = Modifier.align(Alignment.Center),
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onPreviousEpisode != null) {
                        MovieTransportButton(Icons.Default.SkipPrevious, "Previous episode", onPreviousEpisode)
                    }
                    MovieTransportButton(
                        Icons.Default.Replay10,
                        "Back 10 seconds",
                        { onSeek(ui.position - 10_000L) },
                        enabled = ui.seekable,
                    )
                    MovieTransportButton(
                        icon = if (ui.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        label = if (ui.playing) "Pause" else "Play",
                        onClick = onTogglePlayback,
                        primary = true,
                        isBuffering = rebuffering,
                    )
                    MovieTransportButton(
                        Icons.Default.Forward10,
                        "Forward 10 seconds",
                        { onSeek(ui.position + 10_000L) },
                        enabled = ui.seekable,
                    )
                    if (onNextEpisode != null) {
                        MovieTransportButton(Icons.Default.SkipNext, "Next episode", onNextEpisode)
                    }
                }
            }
        }

        // Animated Fullscreen Bottom Timeline + Strictly Controls-Bound +85s Skip Pill
        AnimatedVisibility(
            visible = !isStatusOverlay && showButtons && ui.duration > 0L && ui.ready,
            enter = fadeIn(tween(180)) + slideInVertically(tween(180)) { it / 3 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 3 },
            modifier = Modifier.align(Alignment.BottomCenter),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(bottom = 4.dp),
            ) {
                // High-contrast +85s skip pill strictly bound to fullscreen media controls (disappears when controls hide!)
                if (ui.seekable && nextCountdown == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            onClick = onSkip85,
                            shape = RoundedCornerShape(20.dp),
                            color = Color(0xD815151C),
                            border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.85f)),
                            modifier = Modifier
                                .heightIn(min = 38.dp)
                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.FastForward,
                                    contentDescription = null,
                                    tint = NetflixRed,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "+85s",
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.5.sp,
                                )
                            }
                        }
                    }
                }

                MoviePlayerTimeline(
                    positionMs = ui.position,
                    bufferedMs = ui.buffered,
                    durationMs = ui.duration,
                    isSeekable = ui.seekable,
                    sourceLabel = sourceBadgeLabel,
                    segments = segments,
                    onScrub = onScrubChange,
                    onSeek = onSeek,
                    onOpenSources = onSources,
                    compact = false,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = onToggleFullscreen,
                )
            }
        }

        // 3-Layer Zero-Recomposition Persistent Bottom Progress Bar (Track + Buffered + Played)
        AnimatedVisibility(
            visible = !compact && !isStatusOverlay && !hideChrome && persistentProgress && !showButtons && ui.duration > 0L,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(140)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth(),
        ) {
            MoviePersistentMiniProgressBar(
                positionMs = ui.position,
                bufferedMs = ui.buffered,
                durationMs = ui.duration,
            )
        }

        // Fullscreen Non-Blocking Slow-Buffering "Download Instead" Banner
        AnimatedVisibility(
            visible = !compact && !hideChrome && !locked && !isStatusOverlay && slowBufferUi.visible && nextCountdown == null,
            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
            exit = fadeOut(tween(160)) + slideOutVertically(tween(160)) { it / 2 },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = if (showButtons) 128.dp else 18.dp,
                ),
        ) {
            MovieSlowBufferBanner(
                ui = slowBufferUi,
                showDownloadAction = !isTv && onDownloadInstead != null,
                onDownloadInstead = { onDownloadInstead?.invoke() },
                onPlayOffline = { onPlayOffline?.invoke() },
                onSwitchSource = onSources,
                onDismiss = { onDismissSlowBuffer?.invoke() },
            )
        }

        // Animated Netflix Skip Intro / Recap / Credits Button (Fullscreen; never overlaps Up Next!)
        AnimatedVisibility(
            visible = !compact && !hideChrome && !locked && skipSegment != null && nextCountdown == null && loading == null && problem == null,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(200)) { it / 3 },
            exit = fadeOut(tween(150)) + slideOutHorizontally(tween(150)) { it / 3 },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                .padding(end = 18.dp, bottom = if (showButtons) 132.dp else 22.dp),
        ) {
            val seg = skipSegment
            if (seg != null) {
                Surface(
                    onClick = { onSkipSegment(seg) },
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xF2FFFFFF),
                    shadowElevation = 6.dp,
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(Icons.Default.SkipNext, contentDescription = null, tint = Color.Black, modifier = Modifier.size(20.dp))
                        Text(
                            text = seg.type.action.uppercase(Locale.ROOT),
                            color = Color.Black,
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 12.5.sp,
                            letterSpacing = 0.5.sp,
                        )
                    }
                }
            }
        }

        // Animated Up Next Episode Countdown Card (Fullscreen)
        AnimatedVisibility(
            visible = !compact && !hideChrome && nextCountdown != null && onNextEpisode != null,
            enter = fadeIn(tween(200)) + slideInHorizontally(tween(220)) { it / 3 },
            exit = fadeOut(tween(160)) + slideOutHorizontally(tween(160)) { it / 3 },
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                .padding(end = 18.dp, bottom = if (showButtons) 94.dp else 24.dp),
        ) {
            val countdown = nextCountdown
            if (countdown != null && onNextEpisode != null) {
                Surface(
                    color = Color(0xF2121217),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, NetflixRed),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Column {
                            Text(
                                text = nextEpisodeLabel ?: "Next Episode",
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                style = MaterialTheme.typography.labelLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text("Starting in ${countdown}s", color = NetflixTextMuted, style = MaterialTheme.typography.labelSmall)
                        }
                        Button(
                            onClick = onNextEpisode,
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NetflixWhite, contentColor = Color.Black),
                            shape = RoundedCornerShape(4.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        ) {
                            Text("Play Now", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                        }
                        IconButton(
                            onClick = onCancelNext,
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                        ) {
                            Icon(Icons.Default.Close, contentDescription = "Cancel autoplay", tint = Color.White)
                        }
                    }
                }
            }
        }

        // Brightness / Volume Top Pill HUD (positioned cleanly below header!)
        MovieGestureHud(
            isBrightness = gestureHud?.isBrightness ?: true,
            fraction = gestureHud?.fraction ?: 0.5f,
            visible = !hideChrome && !locked && gestureHud != null,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(top = 64.dp),
        )

        // Long-Press 2x Speed Pill
        AnimatedVisibility(
            visible = !hideChrome && !locked && isHolding2x,
            enter = fadeIn(tween(110)) + scaleIn(tween(120), initialScale = 0.9f),
            exit = fadeOut(tween(130)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .then(if (compact) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top)))
                .padding(top = if (compact) 12.dp else 20.dp),
        ) {
            Surface(
                color = Color(0xE8121218),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, NetflixRed),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Icon(Icons.Default.FastForward, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(16.dp))
                    Text("2× Speed", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                }
            }
        }

        // Fullscreen Horizontal Scrub Live HUD
        AnimatedVisibility(
            visible = !hideChrome && !locked && dragScrubTargetMs >= 0L,
            enter = fadeIn(tween(100)) + scaleIn(tween(100), initialScale = 0.92f),
            exit = fadeOut(tween(120)),
            modifier = Modifier.align(Alignment.Center),
        ) {
            val deltaSec = (dragScrubDeltaMs / 1000L).toInt()
            val sign = if (deltaSec >= 0) "+" else ""
            Surface(
                color = Color(0xEC101016),
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, NetflixRed),
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "$sign${deltaSec}s",
                        color = NetflixRed,
                        fontWeight = FontWeight.Black,
                        fontSize = 16.sp,
                    )
                    Text(
                        text = "${movieTime(dragScrubTargetMs.coerceAtLeast(0L))} / ${movieTime(ui.duration)}",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 12.5.sp,
                    )
                }
            }
        }

        // Pinch-to-Zoom Fit/Crop Pill
        AnimatedVisibility(
            visible = !hideChrome && !locked && zoomLabel != null,
            enter = fadeIn(tween(120)) + scaleIn(tween(120), initialScale = 0.92f),
            exit = fadeOut(tween(160)),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(top = 64.dp),
        ) {
            Surface(
                color = Color(0xE8121218),
                shape = RoundedCornerShape(20.dp),
                border = BorderStroke(1.dp, NetflixBorder),
            ) {
                Text(
                    text = zoomLabel.orEmpty(),
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.5.sp,
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                )
            }
        }

        // Accumulating Double-Tap +/-10s/20s/30s Badge (stable side + no "0s" flash!)
        MovieDoubleTapBadge(
            seconds = doubleTapAccumSec,
            isLeftSide = doubleTapLeftSide,
            visible = !hideChrome && !locked && doubleTapVisible,
            modifier = Modifier
                .align(if (doubleTapLeftSide) Alignment.CenterStart else Alignment.CenterEnd)
                .padding(horizontal = if (compact) 26.dp else 48.dp),
        )
    }
}

@Composable
internal fun MovieSlowBufferBanner(
    ui: MovieSlowBufferUi,
    showDownloadAction: Boolean,
    onDownloadInstead: () -> Unit,
    onPlayOffline: () -> Unit,
    onSwitchSource: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = Color(0xEE13131A),
        border = BorderStroke(1.dp, if (ui.isOfflineReady) NetflixMatchGreen else NetflixRed.copy(alpha = 0.8f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (ui.isOfflineReady) Icons.Default.DownloadDone else Icons.Default.Speed,
                contentDescription = null,
                tint = if (ui.isOfflineReady) NetflixMatchGreen else NetflixRed,
                modifier = Modifier.size(18.dp),
            )
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
                Text(
                    text = when {
                        ui.isOfflineReady -> "Offline copy ready!"
                        ui.isDownloading -> ui.downloadStatusText ?: ui.downloadPercent?.let { "Downloading offline copy ($it%)…" } ?: "Downloading offline copy…"
                        ui.speedLabel != null -> "Buffering slowly (${ui.speedLabel})"
                        else -> ui.reasonLabel.ifBlank { "Stream buffering slowly" }
                    },
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                    fontSize = 12.sp,
                    lineHeight = 15.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!ui.isOfflineReady && !ui.isDownloading) {
                    Text(
                        text = if (showDownloadAction) "Download for smooth offline playback or try another source." else "Try switching to another video source.",
                        color = NetflixTextMuted,
                        fontSize = 10.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (ui.isOfflineReady) {
                Button(
                    onClick = onPlayOffline,
                    colors = ButtonDefaults.buttonColors(containerColor = NetflixMatchGreen, contentColor = Color.Black),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Play Offline", fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                }
            } else {
                if (showDownloadAction && !ui.isDownloading) {
                    Button(
                        onClick = onDownloadInstead,
                        colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                        shape = RoundedCornerShape(6.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp),
                    ) {
                        Text("Download", fontWeight = FontWeight.ExtraBold, fontSize = 11.5.sp)
                    }
                }
                OutlinedButton(
                    onClick = onSwitchSource,
                    border = BorderStroke(1.dp, NetflixBorder),
                    shape = RoundedCornerShape(6.dp),
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 4.dp),
                    modifier = Modifier.height(32.dp),
                ) {
                    Text("Sources", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.sp)
                }
            }
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(28.dp),
            ) {
                Icon(Icons.Default.Close, contentDescription = "Dismiss", tint = NetflixTextMuted, modifier = Modifier.size(16.dp))
            }
        }
    }
}

@Composable
private fun MoviePersistentMiniProgressBar(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    modifier: Modifier = Modifier,
) {
    Canvas(
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp),
    ) {
        val played = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        val buffered = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
        drawRect(color = Color(0x30FFFFFF), size = size)
        if (buffered > 0f) {
            drawRect(color = Color(0x70FFFFFF), size = Size(size.width * buffered, size.height))
        }
        if (played > 0f) {
            drawRect(color = NetflixRed, size = Size(size.width * played, size.height))
        }
    }
}

@Composable
internal fun MovieTransportButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    primary: Boolean = false,
    compact: Boolean = false,
    isBuffering: Boolean = false,
) {
    val buttonSize = when {
        primary && compact -> 48.dp
        primary -> 64.dp
        compact -> 38.dp
        else -> 46.dp
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(buttonSize)
            .nanamiFocusHighlight(NetflixRed, cornerRadius = buttonSize / 2)
            .background(
                color = if (primary) NetflixRed else Color(0x8A0D0E12),
                shape = CircleShape,
            )
            .pressableClick(enabled = enabled, pressedScale = 0.90f, applyFocusHighlight = false, onClick = onClick),
    ) {
        if (primary && isBuffering) {
            CircularProgressIndicator(
                color = Color.White,
                strokeWidth = if (compact) 2.5.dp else 3.dp,
                modifier = Modifier.size(if (compact) 24.dp else 30.dp),
            )
        } else {
            Icon(
                imageVector = icon,
                contentDescription = label,
                tint = if (enabled) Color.White else Color(0x55FFFFFF),
                modifier = Modifier.size(
                    when {
                        primary && compact -> 26.dp
                        primary -> 34.dp
                        compact -> 20.dp
                        else -> 24.dp
                    },
                ),
            )
        }
    }
}

@Composable
internal fun MoviePlayerTimeline(
    positionMs: Long,
    bufferedMs: Long,
    durationMs: Long,
    isSeekable: Boolean,
    sourceLabel: String,
    segments: List<MovieSegment>,
    onScrub: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onOpenSources: () -> Unit,
    compact: Boolean = false,
    isFullscreen: Boolean = true,
    onToggleFullscreen: (() -> Unit)? = null,
    showSourceBadge: Boolean = true,
) {
    var scrubFraction by remember { mutableFloatStateOf(-1f) }
    var settledTargetMs by remember { mutableLongStateOf(-1L) }
    var showRemaining by remember { mutableStateOf(false) }
    var barWidthPx by remember { mutableIntStateOf(0) }
    var bubbleWidthPx by remember { mutableIntStateOf(0) }

    val haptic = LocalHapticFeedback.current
    val latestEnd by rememberUpdatedState(durationMs)
    val latestOnScrub by rememberUpdatedState(onScrub)
    val latestOnSeek by rememberUpdatedState(onSeek)

    LaunchedEffect(settledTargetMs) {
        val target = settledTargetMs
        if (target < 0L) return@LaunchedEffect
        delay(1800)
        if (settledTargetMs == target) settledTargetMs = -1L
    }
    LaunchedEffect(positionMs) {
        if (settledTargetMs >= 0L && abs(positionMs - settledTargetMs) <= 1500L) {
            settledTargetMs = -1L
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            if (scrubFraction >= 0f) latestOnScrub(false)
        }
    }

    val effectiveCurrentMs = when {
        scrubFraction >= 0f && durationMs > 0L -> (scrubFraction * durationMs).toLong()
        settledTargetMs >= 0L -> settledTargetMs
        else -> positionMs
    }
    val activeFraction = when {
        scrubFraction >= 0f -> scrubFraction.coerceIn(0f, 1f)
        durationMs > 0L -> (effectiveCurrentMs.toFloat() / durationMs).coerceIn(0f, 1f)
        else -> 0f
    }
    val bufferedFraction = if (durationMs > 0L) (bufferedMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val isScrubbingNow = scrubFraction >= 0f

    val trackHeight by animateDpAsState(
        targetValue = if (isScrubbingNow) 7.dp else 4.dp,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "movie_seek_track_h",
    )
    val thumbDiameter by animateDpAsState(
        targetValue = when {
            !isSeekable || durationMs <= 0L -> 0.dp
            isScrubbingNow -> 18.dp
            else -> 13.dp
        },
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMedium),
        label = "movie_seek_thumb_d",
    )

    val density = LocalDensity.current
    val horizontalInsetPx = with(density) { 10.dp.toPx() }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = if (compact) 8.dp else 16.dp),
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            androidx.compose.animation.AnimatedVisibility(
                visible = isScrubbingNow && durationMs > 0L && barWidthPx > 0,
                enter = fadeIn(tween(110)) + scaleIn(tween(110), initialScale = 0.88f),
                exit = fadeOut(tween(110)) + scaleOut(tween(110), targetScale = 0.88f),
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .onSizeChanged { bubbleWidthPx = it.width }
                    .offset {
                        val usable = (barWidthPx - horizontalInsetPx * 2f).coerceAtLeast(1f)
                        val thumbX = horizontalInsetPx + usable * activeFraction
                        val bubbleHalfPx = if (bubbleWidthPx > 0) bubbleWidthPx / 2f else with(density) { 36.dp.toPx() }
                        val clampedX = thumbX.coerceIn(bubbleHalfPx, (barWidthPx - bubbleHalfPx).coerceAtLeast(bubbleHalfPx))
                        val yOffsetPx = with(density) { (-30).dp.roundToPx() }
                        IntOffset((clampedX - bubbleHalfPx).roundToInt(), yOffsetPx)
                    },
            ) {
                Surface(
                    color = Color(0xF0141418),
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, NetflixRed),
                ) {
                    Text(
                        text = movieTime(effectiveCurrentMs),
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 12.sp,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    )
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .onSizeChanged { barWidthPx = it.width }
                    .pointerInput(isSeekable) {
                        if (!isSeekable) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown(requireUnconsumed = false)
                            if (latestEnd <= 0L) return@awaitEachGesture
                            down.consume()

                            fun xToFraction(x: Float): Float {
                                val usable = (size.width - horizontalInsetPx * 2f).coerceAtLeast(1f)
                                return ((x - horizontalInsetPx) / usable).coerceIn(0f, 1f)
                            }

                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            latestOnScrub(true)
                            scrubFraction = xToFraction(down.position.x)

                            var pointerId = down.id
                            var cancelled = false
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId }
                                    ?: event.changes.firstOrNull()
                                    ?: run {
                                        cancelled = true
                                        break
                                    }
                                pointerId = change.id
                                if (!change.pressed) {
                                    if (change.isConsumed || event.type != PointerEventType.Release) {
                                        cancelled = true
                                    } else {
                                        change.consume()
                                    }
                                    break
                                }
                                scrubFraction = xToFraction(change.position.x)
                                change.consume()
                            }

                            val finalFraction = scrubFraction
                            val dur = latestEnd
                            if (!cancelled && finalFraction >= 0f && dur > 0L) {
                                val targetMs = (finalFraction * dur).toLong().coerceIn(0L, dur)
                                settledTargetMs = targetMs
                                latestOnSeek(targetMs)
                            }
                            scrubFraction = -1f
                            latestOnScrub(false)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val trackH = trackHeight.toPx()
                    val left = horizontalInsetPx
                    val right = (size.width - horizontalInsetPx).coerceAtLeast(left + 1f)
                    val usableWidth = right - left
                    val top = (size.height - trackH) / 2f
                    val corner = CornerRadius(trackH / 2f, trackH / 2f)

                    drawRoundRect(
                        color = Color(0x42FFFFFF),
                        topLeft = Offset(left, top),
                        size = Size(usableWidth, trackH),
                        cornerRadius = corner,
                    )

                    if (bufferedFraction > 0f) {
                        drawRoundRect(
                            color = Color(0x85FFFFFF),
                            topLeft = Offset(left, top),
                            size = Size(usableWidth * bufferedFraction, trackH),
                            cornerRadius = corner,
                        )
                    }

                    if (durationMs > 0L && segments.isNotEmpty()) {
                        for (seg in segments) {
                            val sFrac = (seg.start.toFloat() / durationMs).coerceIn(0f, 1f)
                            val eFrac = (seg.end.toFloat() / durationMs).coerceIn(sFrac, 1f)
                            if (eFrac > sFrac) {
                                drawRoundRect(
                                    color = NetflixGold.copy(alpha = 0.90f),
                                    topLeft = Offset(left + usableWidth * sFrac, top),
                                    size = Size((usableWidth * (eFrac - sFrac)).coerceAtLeast(3f), trackH),
                                    cornerRadius = corner,
                                )
                            }
                        }
                    }

                    if (activeFraction > 0f) {
                        drawRoundRect(
                            color = NetflixRed,
                            topLeft = Offset(left, top),
                            size = Size(usableWidth * activeFraction, trackH),
                            cornerRadius = corner,
                        )
                    }

                    val radius = thumbDiameter.toPx() / 2f
                    if (radius > 0f) {
                        val cx = left + usableWidth * activeFraction
                        val cy = size.height / 2f
                        if (isScrubbingNow) {
                            drawCircle(
                                color = NetflixRed.copy(alpha = 0.32f),
                                radius = radius * 1.55f,
                                center = Offset(cx, cy),
                            )
                        }
                        drawCircle(
                            color = NetflixRed,
                            radius = radius,
                            center = Offset(cx, cy),
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 10.dp, end = if (onToggleFullscreen != null) 4.dp else 6.dp, bottom = if (compact) 4.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val remainingMs = (durationMs - effectiveCurrentMs).coerceAtLeast(0L)
            val timeText = if (showRemaining && durationMs > 0L) {
                "${movieTime(effectiveCurrentMs)} / -${movieTime(remainingMs)}"
            } else {
                "${movieTime(effectiveCurrentMs)} / ${movieTime(durationMs)}"
            }
            Text(
                text = timeText,
                color = Color.White,
                fontWeight = FontWeight.SemiBold,
                style = MaterialTheme.typography.labelMedium,
                modifier = Modifier.clickable { showRemaining = !showRemaining },
            )

            Spacer(Modifier.weight(1f))

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (showSourceBadge && sourceLabel.isNotBlank()) {
                    Text(
                        text = sourceLabel,
                        color = Color(0xFFD5D8E2),
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        modifier = Modifier
                            .clickable(onClick = onOpenSources)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                    )
                }
                if (onToggleFullscreen != null) {
                    IconButton(
                        onClick = onToggleFullscreen,
                        modifier = Modifier
                            .size(34.dp)
                            .nanamiFocusHighlight(NetflixRed, cornerRadius = 17.dp),
                    ) {
                        Icon(
                            imageVector = if (isFullscreen) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                            contentDescription = if (isFullscreen) "Exit fullscreen" else "Fullscreen",
                            tint = Color.White,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MovieOpeningAdvisory(
    advisory: MovieContentAdvisory,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(tween(260)) { -it / 2 } + fadeIn(tween(220)),
        exit = fadeOut(tween(320)),
        modifier = modifier,
    ) {
        Surface(
            color = Color(0xCC09090C),
            shape = RoundedCornerShape(topEnd = 6.dp, bottomEnd = 6.dp, topStart = 2.dp, bottomStart = 2.dp),
        ) {
            Row(
                modifier = Modifier.height(IntrinsicSize.Min),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .width(4.dp)
                        .fillMaxHeight()
                        .background(NetflixRed),
                )
                Column(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 9.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = "RATED ${advisory.ratingBadge}",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.5.sp,
                        letterSpacing = 0.6.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (advisory.warnings.isNotEmpty()) {
                        Text(
                            text = advisory.warningsText,
                            color = Color(0xFFD5D8E2),
                            fontWeight = FontWeight.Medium,
                            fontSize = 11.5.sp,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MovieGestureHud(
    isBrightness: Boolean,
    fraction: Float,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(120)) + scaleIn(tween(120), initialScale = 0.92f),
        exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.92f),
        modifier = modifier,
    ) {
        val clamped = fraction.coerceIn(0f, 1f)
        val pct = (clamped * 100).roundToInt()
        val icon = if (isBrightness) {
            if (clamped < 0.35f) Icons.Default.BrightnessLow
            else if (clamped < 0.7f) Icons.Default.BrightnessMedium
            else Icons.Default.BrightnessHigh
        } else {
            when {
                clamped <= 0.01f -> Icons.AutoMirrored.Filled.VolumeMute
                clamped < 0.5f -> Icons.AutoMirrored.Filled.VolumeDown
                else -> Icons.AutoMirrored.Filled.VolumeUp
            }
        }

        Surface(
            color = Color(0xE8121218),
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, NetflixBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(icon, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(20.dp))
                Box(
                    modifier = Modifier
                        .width(110.dp)
                        .height(5.dp)
                        .background(Color(0x3DFFFFFF), RoundedCornerShape(3.dp)),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(clamped)
                            .fillMaxHeight()
                            .background(NetflixRed, RoundedCornerShape(3.dp)),
                    )
                }
                Text(
                    text = "$pct%",
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 12.sp,
                    modifier = Modifier.widthIn(min = 34.dp),
                    textAlign = TextAlign.End,
                )
            }
        }
    }
}

@Composable
private fun MovieDoubleTapBadge(
    seconds: Int,
    isLeftSide: Boolean,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(100)) + scaleIn(tween(140), initialScale = 0.85f),
        exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.9f),
        modifier = modifier,
    ) {
        Surface(
            color = Color(0xCC0D0E12),
            shape = RoundedCornerShape(28.dp),
            border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.75f)),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isLeftSide) {
                    Icon(Icons.Default.FastRewind, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(20.dp))
                }
                Text(
                    text = if (isLeftSide) "-${seconds}s" else "+${seconds}s",
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 14.sp,
                )
                if (!isLeftSide) {
                    Icon(Icons.Default.FastForward, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

internal fun movieTime(ms: Long): String {
    val seconds = ms.coerceAtLeast(0) / 1_000
    val minutes = seconds / 60
    return if (minutes >= 60) String.format(Locale.ROOT, "%d:%02d:%02d", minutes / 60, minutes % 60, seconds % 60)
    else String.format(Locale.ROOT, "%d:%02d", minutes, seconds % 60)
}
