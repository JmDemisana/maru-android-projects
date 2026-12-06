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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import io.maru.manime.tv.nanamiFocusHighlight
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal val CinemaRed = NetflixRed

private data class GestureHudState(val isBrightness: Boolean, val fraction: Float)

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
    onScrubChange: (Boolean) -> Unit,
    onCancelNext: () -> Unit,
    onSkipSegment: (MovieSegment) -> Unit,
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
    nextEpisodeLabel: String? = null,
    tools: @Composable (Boolean) -> Unit,
) {
    val state by rememberUpdatedState(ui)
    val toggleControls by rememberUpdatedState(onToggleControls)
    val seek by rememberUpdatedState(onSeek)
    val brightness by rememberUpdatedState(readBrightness)
    val volume by rememberUpdatedState(readVolume)
    val applyBrightness by rememberUpdatedState(setBrightness)
    val applyVolume by rememberUpdatedState(setVolume)

    var gestureHud by remember { mutableStateOf<GestureHudState?>(null) }
    var doubleTapDeltaSec by remember { mutableIntStateOf(0) }
    var hudPulse by remember { mutableIntStateOf(0) }
    var doubleTapPulse by remember { mutableIntStateOf(0) }
    var sawVideo by remember(title.imdbId, episode?.id) { mutableStateOf(false) }

    LaunchedEffect(ui.ready, ui.position) {
        if (ui.ready && ui.position > 0) sawVideo = true
    }
    LaunchedEffect(hudPulse) {
        if (gestureHud == null) return@LaunchedEffect
        delay(900)
        gestureHud = null
    }
    LaunchedEffect(doubleTapPulse) {
        if (doubleTapDeltaSec == 0) return@LaunchedEffect
        delay(800)
        doubleTapDeltaSec = 0
    }

    val isStatusOverlay = !hideChrome && (loading != null || problem != null)
    val showButtons = !compact && !hideChrome && !locked && !isStatusOverlay && (controls || nextCountdown != null)
    val activePartIdx = multiEpisodeCoverage?.takeIf { it.isMultiEpisode && ui.duration > 0L }
        ?.activePartIndex(ui.position, ui.duration) ?: 0
    val subtitleLine = remember(episode, title, multiEpisodeCoverage, activePartIdx, ui.duration > 0L) {
        if (multiEpisodeCoverage != null && multiEpisodeCoverage.isMultiEpisode) {
            if (ui.duration > 0L) {
                multiEpisodeCoverage.liveNowLabel(ui.position, ui.duration)
            } else {
                multiEpisodeCoverage.badgeLabel() + (multiEpisodeCoverage.segmentLabel?.let { " • $it" } ?: "")
            }
        } else if (episode != null) {
            "Episode ${episode.episode}" + (episode.title.takeIf { it.isNotBlank() && !it.equals("Episode ${episode.episode}", true) }?.let { " • $it" } ?: "")
        } else {
            title.year?.takeIf(String::isNotBlank) ?: "Movie"
        }
    }

    Box(Modifier.fillMaxSize()) {
        // Touch & Vertical Gesture Surface (absorbs taps in locked mode too so nothing ever leaks beneath!)
        if (!hideChrome && !isStatusOverlay) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(locked, compact) {
                        detectTapGestures(
                            onTap = {
                                if (compact) onTogglePlayback() else toggleControls()
                            },
                            onDoubleTap = { touch ->
                                if (!locked && state.seekable) {
                                    val forward = touch.x >= size.width / 2f
                                    seek(state.position + if (forward) 10_000L else -10_000L)
                                    doubleTapDeltaSec = if (forward) 10 else -10
                                    doubleTapPulse++
                                }
                            },
                        )
                    }
                    .then(
                        if (!compact) {
                            Modifier.pointerInput(swipeGestures, locked) {
                                if (!swipeGestures || locked) return@pointerInput
                                var left = false
                                var level = 0f
                                detectVerticalDragGestures(
                                    onDragStart = { start ->
                                        left = start.x < size.width / 2f
                                        level = if (left) brightness() else volume()
                                    },
                                    onVerticalDrag = { change, dy ->
                                        change.consume()
                                        level = (level - dy / (size.height.coerceAtLeast(1) * 0.72f)).coerceIn(0f, 1f)
                                        if (left) applyBrightness(level) else applyVolume(level)
                                        gestureHud = GestureHudState(isBrightness = left, fraction = level)
                                        hudPulse++
                                    },
                                )
                            }
                        } else Modifier
                    ),
            )
        }

        if (showButtons) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color.Black.copy(alpha = 0.76f),
                            0.30f to Color.Transparent,
                            0.68f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.84f),
                        ),
                    ),
            )
        }

        // Clean Pitch-Black Loading / Problem Layout (blocks all touches from leaking to screens beneath!)
        if (isStatusOverlay) {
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
                        .padding(horizontal = 24.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        if (loading != null) {
                            CircularProgressIndicator(
                                color = NetflixRed,
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(36.dp),
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = loading,
                                color = Color.White,
                                style = MaterialTheme.typography.titleSmall,
                                textAlign = TextAlign.Center,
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
                                        .height(4.dp),
                                    color = NetflixRed,
                                    trackColor = NetflixBorder,
                                )
                            }
                        } else {
                            Icon(
                                Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = NetflixRed,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = problem.orEmpty(),
                                color = Color.White,
                                textAlign = TextAlign.Center,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Spacer(Modifier.height(4.dp))
                            Button(
                                onClick = onRetry,
                                modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = NetflixRed,
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(6.dp),
                            ) {
                                Text(retryLabel, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }
                }
            }
        } else {
            // Top Player Header (when video is ready)
            Row(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .then(
                        if (compact) Modifier
                        else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                    )
                    .padding(horizontal = if (compact) 4.dp else 8.dp, vertical = if (compact) 2.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showButtons) {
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
                } else {
                    Spacer(Modifier.weight(1f))
                }

                tools(showButtons && ui.ready)

                if (showButtons) {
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
                    .padding(top = if (showButtons) (if (compact) 42.dp else 60.dp) else (if (compact) 10.dp else 18.dp), start = if (compact) 10.dp else 16.dp),
            )

            // Screen Lock Shield Button (auto-hides with controls so video stays unobstructed, tap anywhere to reveal!)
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

            // Subtle Mid-Playback Rebuffering Indicator (never covers seekbar or flashes black loading screen!)
            if (!hideChrome && rebuffering && !showButtons && nextCountdown == null) {
                CircularProgressIndicator(
                    color = NetflixRed,
                    strokeWidth = 3.dp,
                    modifier = Modifier
                        .align(Alignment.Center)
                        .size(34.dp),
                )
            }

            if (showButtons && nextCountdown == null) {
                Row(
                    modifier = Modifier.align(Alignment.Center),
                    horizontalArrangement = Arrangement.spacedBy(if (compact) 14.dp else 28.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onPreviousEpisode != null) {
                        MovieTransportButton(Icons.Default.SkipPrevious, "Previous episode", onPreviousEpisode, compact = compact)
                    }
                    MovieTransportButton(Icons.Default.Replay10, "Back 10 seconds", { onSeek(ui.position - 10_000L) }, enabled = ui.seekable, compact = compact)
                    MovieTransportButton(
                        icon = if (ui.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                        label = if (ui.playing) "Pause" else "Play",
                        onClick = onTogglePlayback,
                        primary = true,
                        compact = compact,
                    )
                    MovieTransportButton(Icons.Default.Forward10, "Forward 10 seconds", { onSeek(ui.position + 10_000L) }, enabled = ui.seekable, compact = compact)
                    if (onNextEpisode != null) {
                        MovieTransportButton(Icons.Default.SkipNext, "Next episode", onNextEpisode, compact = compact)
                    }
                }
            }
        }

        // Custom 60fps Canvas Seekbar & Bottom Bar (identical engine to Nanami Anime!)
        if (!isStatusOverlay && showButtons && ui.duration > 0L && ui.ready) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .then(
                        if (compact) Modifier
                        else Modifier.windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    )
                    .padding(bottom = if (compact) 2.dp else 4.dp),
            ) {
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
                    compact = compact,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = onToggleFullscreen,
                )
            }
        } else if (!compact && !isStatusOverlay && !hideChrome && persistentProgress && ui.duration > 0L) {
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(Color(0x28FFFFFF)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth((ui.position.toFloat() / ui.duration).coerceIn(0f, 1f))
                        .fillMaxHeight()
                        .background(NetflixRed),
                )
            }
        }

        // Netflix Skip Intro / Recap / Credits Button (Fullscreen landscape only; Portrait shows cleanly below video!)
        if (!compact && !hideChrome && !locked && skipSegment != null && loading == null && problem == null) {
            Surface(
                onClick = { onSkipSegment(skipSegment) },
                shape = RoundedCornerShape(4.dp),
                color = Color(0xF2FFFFFF),
                shadowElevation = 6.dp,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                    .padding(end = 18.dp, bottom = if (showButtons) 88.dp else 22.dp)
                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(Icons.Default.SkipNext, contentDescription = null, tint = Color.Black, modifier = Modifier.size(20.dp))
                    Text(
                        text = skipSegment.type.action.uppercase(Locale.ROOT),
                        color = Color.Black,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 12.5.sp,
                        letterSpacing = 0.5.sp,
                    )
                }
            }
        }

        // Up Next Episode Countdown Card (Fullscreen landscape only; Portrait shows cleanly below video!)
        if (!compact && !hideChrome && nextCountdown != null && onNextEpisode != null) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.End))
                    .padding(end = 18.dp, bottom = if (showButtons) 88.dp else 24.dp),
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
                        Text(nextEpisodeLabel ?: "Next Episode", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge)
                        Text("Starting in ${nextCountdown}s", color = NetflixTextMuted, style = MaterialTheme.typography.labelSmall)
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

        // Brightness / Volume Top Pill HUD
        MovieGestureHud(
            isBrightness = gestureHud?.isBrightness ?: true,
            fraction = gestureHud?.fraction ?: 0.5f,
            visible = !hideChrome && !locked && gestureHud != null,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                .padding(top = 56.dp),
        )

        // Double-Tap +/-10s Badge
        MovieDoubleTapBadge(
            deltaSeconds = doubleTapDeltaSec,
            visible = !hideChrome && !locked && doubleTapDeltaSec != 0,
            modifier = Modifier.align(if (doubleTapDeltaSec >= 0) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(horizontal = 44.dp),
        )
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
            .pressableClick(enabled = enabled, pressedScale = 0.90f, onClick = onClick),
    ) {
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
                    .offset {
                        val usable = (barWidthPx - horizontalInsetPx * 2f).coerceAtLeast(1f)
                        val thumbX = horizontalInsetPx + usable * activeFraction
                        val bubbleHalfPx = with(density) { 34.dp.toPx() }
                        val clampedX = thumbX.coerceIn(bubbleHalfPx, (barWidthPx - bubbleHalfPx).coerceAtLeast(bubbleHalfPx))
                        IntOffset((clampedX - bubbleHalfPx).roundToInt(), with(density) { (-26).dp.roundToPx() })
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

                            latestOnScrub(true)
                            scrubFraction = xToFraction(down.position.x)

                            var pointerId = down.id
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == pointerId }
                                    ?: event.changes.firstOrNull()
                                    ?: break
                                pointerId = change.id
                                if (!change.pressed) {
                                    change.consume()
                                    break
                                }
                                scrubFraction = xToFraction(change.position.x)
                                change.consume()
                            }

                            val finalFraction = scrubFraction
                            val dur = latestEnd
                            if (finalFraction >= 0f && dur > 0L) {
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

                    // IntroDB Intro / Recap / Credits Gold Chapter Markers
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
    deltaSeconds: Int,
    visible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = visible && deltaSeconds != 0,
        enter = fadeIn(tween(100)) + scaleIn(tween(140), initialScale = 0.85f),
        exit = fadeOut(tween(180)) + scaleOut(tween(180), targetScale = 0.9f),
        modifier = modifier,
    ) {
        val isForward = deltaSeconds > 0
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
                if (!isForward) {
                    Icon(Icons.Default.FastRewind, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(20.dp))
                }
                Text(
                    text = if (isForward) "+${deltaSeconds}s" else "${deltaSeconds}s",
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 14.sp,
                )
                if (isForward) {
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
