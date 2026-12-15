package io.maru.movies.desktop.ui

import android.content.SharedPreferences
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.onPointerEvent
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.desktop.engine.MpvPlaybackState
import io.maru.manime.desktop.engine.RenderedVideoFrame
import io.maru.manime.tv.DesktopNavFocusState
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.rememberIsTheaterMode
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.movies.*
import io.maru.movies.desktop.MovieWatchSessionState
import io.maru.movies.desktop.MoviesDesktopPlaybackController
import io.maru.movies.desktop.engine.MoviesDesktopPlatform
import kotlinx.coroutines.delay
import java.awt.Cursor
import java.awt.MouseInfo
import java.awt.Rectangle
import java.io.File
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
internal fun MoviesMpvVideoSurface(
    frame: RenderedVideoFrame?,
    videoFitMode: String = "FIT",
    onViewportChanged: (Int, Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .background(Color.Black)
            .onGloballyPositioned { coords ->
                val w = coords.size.width
                val h = coords.size.height
                if (w > 64 && h > 64) onViewportChanged(w, h)
            }
    ) {
        if (frame != null) {
            val seq = frame.frameNumber
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (seq < 0L) return@Canvas
                val imgW = frame.width.toFloat().coerceAtLeast(1f)
                val imgH = frame.height.toFloat().coerceAtLeast(1f)
                val boxW = size.width
                val boxH = size.height
                if (boxW <= 1f || boxH <= 1f) return@Canvas

                val (dstW, dstH) = when (videoFitMode) {
                    "STRETCH" -> boxW.roundToInt().coerceAtLeast(1) to boxH.roundToInt().coerceAtLeast(1)
                    "CROP" -> {
                        val s = maxOf(boxW / imgW, boxH / imgH)
                        (imgW * s).roundToInt().coerceAtLeast(1) to (imgH * s).roundToInt().coerceAtLeast(1)
                    }
                    else -> {
                        val s = min(boxW / imgW, boxH / imgH)
                        (imgW * s).roundToInt().coerceAtLeast(1) to (imgH * s).roundToInt().coerceAtLeast(1)
                    }
                }
                val offX = ((boxW - dstW) / 2f).roundToInt()
                val offY = ((boxH - dstH) / 2f).roundToInt()
                drawImage(
                    image = frame.image,
                    dstOffset = IntOffset(offX, offY),
                    dstSize = IntSize(dstW, dstH),
                    filterQuality = FilterQuality.Medium
                )
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MoviesTheaterWatchView(
    controller: MoviesDesktopPlaybackController,
    session: MovieWatchSessionState,
    brandIcon: ImageBitmap?,
    showDesktopPhoneDock: Boolean,
    persistentDurationLine: Boolean,
    onFullscreenControlsVisibilityChanged: (Boolean) -> Unit,
    onOpenTitleDetail: (MovieTitle) -> Unit,
    onBackClick: () -> Unit,
    onSystemVolumeUp: () -> Unit,
    onSystemVolumeDown: () -> Unit
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    val streamStatus by controller.streamStatus.collectAsState()
    val downloads by controller.downloads.collectAsState()
    val isTheaterMode = rememberIsTheaterMode()
    val showDock = showDesktopPhoneDock && !isTheaterMode

    val currentDownload = remember(downloads, session.title.imdbId, session.currentEpisode?.id) {
        val k = downloadKey(session.title.imdbId, session.currentEpisode)
        downloads.firstOrNull { it.key == k }
    }
    val completedKeys = remember(downloads, session.title.imdbId) {
        downloads.filter { it.title.imdbId == session.title.imdbId && it.state == MovieDownloadState.COMPLETE }
            .mapTo(mutableSetOf()) { it.key }
    }

    var lastPointerPos by remember { mutableStateOf<Offset?>(null) }
    var showRemainingTime by remember { mutableStateOf(false) }
    val playPauseFocusRequester = remember { FocusRequester() }

    val fullscreenControlsVisible = session.fullscreenControlsVisible
    val isLoadingStage = !mpvState.loaded &&
        (session.resolvingStreams || streamStatus.isBuffering || (mpvState.buffering && session.resolveError == null && mpvState.error == null))
    val activeError = session.resolveError ?: mpvState.error

    LaunchedEffect(isTheaterMode) {
        if (isTheaterMode && !session.isVideoFullscreen) {
            controller.setVideoFullscreen(true)
        }
    }

    LaunchedEffect(session.isVideoFullscreen) {
        lastPointerPos = null
        controller.showFullscreenControls()
    }

    LaunchedEffect(session.isVideoFullscreen, fullscreenControlsVisible, session.clipStudioOpen, session.settingsSheetOpen, session.theaterEpisodesOpen) {
        val visible = !session.isVideoFullscreen || fullscreenControlsVisible || session.clipStudioOpen || session.settingsSheetOpen || session.theaterEpisodesOpen
        onFullscreenControlsVisibilityChanged(visible)
    }

    LaunchedEffect(session.isVideoFullscreen, fullscreenControlsVisible, session.settingsSheetOpen, session.clipStudioOpen, session.theaterEpisodesOpen) {
        if (DesktopNavFocusState.isNavMode.value && !session.settingsSheetOpen && !session.clipStudioOpen && !session.theaterEpisodesOpen) {
            if (!session.isVideoFullscreen || fullscreenControlsVisible) {
                delay(45L)
                runCatching { playPauseFocusRequester.requestFocus() }
            }
        }
    }

    LaunchedEffect(
        session.isVideoFullscreen,
        fullscreenControlsVisible,
        session.fullscreenControlsTick,
        mpvState.paused,
        session.settingsSheetOpen,
        session.clipStudioOpen,
        session.theaterEpisodesOpen,
        activeError
    ) {
        if (!session.isVideoFullscreen || !fullscreenControlsVisible) return@LaunchedEffect
        if (!mpvState.paused && !session.settingsSheetOpen && !session.clipStudioOpen && !session.theaterEpisodesOpen && activeError == null) {
            delay(2_200L)
            controller.hideFullscreenControls()
        }
    }

    val activeSegment = remember(session.segments, mpvState.positionSec, mpvState.durationSec) {
        val posMs = (mpvState.positionSec * 1000.0).roundToLong()
        val durMs = (mpvState.durationSec * 1000.0).roundToLong()
        session.segments.firstOrNull { it.at(posMs, durMs) }
    }

    val currentEpIdx = remember(session.episodes, session.currentEpisode) {
        val id = session.currentEpisode?.id ?: return@remember -1
        session.episodes.indexOfFirst { it.id == id }
    }
    val hasPrevEp = currentEpIdx > 0
    val hasNextEp = currentEpIdx >= 0 && currentEpIdx < session.episodes.lastIndex

    Row(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onPointerEvent(PointerEventType.Move) { ev ->
                    if (session.isVideoFullscreen) {
                        val pos = ev.changes.firstOrNull()?.position ?: return@onPointerEvent
                        val prev = lastPointerPos
                        if (prev == null) {
                            lastPointerPos = pos
                        } else if (abs(pos.x - prev.x) + abs(pos.y - prev.y) > 6f) {
                            lastPointerPos = pos
                            controller.showFullscreenControls()
                        }
                    }
                }
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.Black)
                        .pointerInput(session.isVideoFullscreen, fullscreenControlsVisible, mpvState.loaded, session.clipStudioOpen) {
                            detectTapGestures(
                                onTap = {
                                    if (session.clipStudioOpen) return@detectTapGestures
                                    if (session.isVideoFullscreen) {
                                        if (fullscreenControlsVisible) controller.hideFullscreenControls()
                                        else controller.showFullscreenControls()
                                    } else if (mpvState.loaded) {
                                        controller.mpv.togglePlayPause()
                                    }
                                },
                                onDoubleTap = { if (!session.clipStudioOpen) controller.toggleVideoFullscreen() }
                            )
                        }
                        .onPointerEvent(PointerEventType.Scroll) { ev ->
                            val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (dy != 0f) {
                                if (dy < 0f) onSystemVolumeUp() else onSystemVolumeDown()
                            }
                        }
                ) {
                    MoviesMpvVideoSurface(
                        frame = frame,
                        videoFitMode = session.videoFitMode,
                        onViewportChanged = { w, h -> controller.mpv.setRenderTargetSize(w, h) },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Opening Content Advisory Strip
                    androidx.compose.animation.AnimatedVisibility(
                        visible = session.showAdvisory && session.advisory != null && mpvState.loaded && !session.clipStudioOpen,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = if (session.isVideoFullscreen && showDock) 94.dp else 20.dp, top = 20.dp)
                    ) {
                        session.advisory?.let { adv ->
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = Color(0xCC0D0E13),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                            ) {
                                NetflixAdvisoryRow(advisory = adv, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                            }
                        }
                    }

                    // Active IntroDB Skip Intro / Recap / Credits Pill
                    androidx.compose.animation.AnimatedVisibility(
                        visible = activeSegment != null && mpvState.loaded && !session.clipStudioOpen,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 22.dp, bottom = if (session.isVideoFullscreen && fullscreenControlsVisible) 118.dp else 22.dp)
                    ) {
                        activeSegment?.let { seg ->
                            Button(
                                onClick = { controller.mpv.seekAbsolute(seg.end / 1000.0) },
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                                modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 999.dp)
                            ) {
                                Icon(Icons.Filled.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(seg.type.action, fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                            }
                        }
                    }

                    // Loading / Prebuffer OR Error Overlay
                    if ((isLoadingStage || activeError != null) && !session.clipStudioOpen) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(Color(0xC8000000)),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.widthIn(max = 460.dp).padding(24.dp)
                            ) {
                                if (activeError != null) {
                                    Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(40.dp))
                                    Text(activeError, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = { controller.retrySources() },
                                            colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                                            modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 8.dp)
                                        ) { Text("Retry", fontWeight = FontWeight.ExtraBold) }
                                        OutlinedButton(
                                            onClick = { controller.openSettingsSheet(sourcesFirst = true) },
                                            border = BorderStroke(1.dp, NetflixBorder),
                                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp)
                                        ) { Text("Switch Source", color = Color.White, fontWeight = FontWeight.Bold) }
                                    }
                                } else {
                                    CircularProgressIndicator(color = NetflixRed, strokeWidth = 3.dp, modifier = Modifier.size(38.dp))
                                    val primaryMsg = when {
                                        session.resolvingStreams -> session.resolveMessage
                                        streamStatus.isBuffering -> streamStatus.statusMessage
                                        else -> "Preparing video..."
                                    }
                                    Text(primaryMsg, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    val speedStr = if (streamStatus.downloadSpeedKbps > 1024) {
                                        String.format(Locale.US, "%.1f MB/s", streamStatus.downloadSpeedKbps / 1024.0)
                                    } else if (streamStatus.downloadSpeedKbps > 0) "${streamStatus.downloadSpeedKbps} KB/s" else null
                                    val subLine = listOfNotNull(
                                        speedStr,
                                        streamStatus.connectedPeers.takeIf { it > 0 }?.let { "$it peers" }
                                    ).joinToString(" • ")
                                    if (subLine.isNotBlank()) {
                                        Text(subLine, color = NetflixTextMuted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    if (streamStatus.isBuffering && streamStatus.progressPercent in 1..99) {
                                        LinearProgressIndicator(
                                            progress = { streamStatus.progressPercent / 100f },
                                            color = NetflixRed,
                                            trackColor = NetflixCardBg,
                                            modifier = Modifier.width(240.dp).height(5.dp).clip(CircleShape)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Docked Clip Studio Overlay (works cleanly in BOTH Theater & Fullscreen!)
                    if (session.clipStudioOpen) {
                        MoviesClipOverlay(
                            controller = controller,
                            session = session,
                            mpvState = mpvState,
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = if (session.isVideoFullscreen && showDock) 78.dp else 0.dp)
                        )
                    }

                    // Fullscreen Overlays: Phone Dock (Desktop only) + Subtle Hint Pill + Controls OR Thin 2.5dp Bar
                    if (session.isVideoFullscreen) {
                        if (showDock) {
                            MoviesFullscreenPhoneDockOverlay(
                                visible = fullscreenControlsVisible || session.clipStudioOpen,
                                brandIcon = brandIcon,
                                onVolumeUp = onSystemVolumeUp,
                                onVolumeDown = onSystemVolumeDown,
                                onBack = onBackClick,
                                onPip = { controller.togglePip() },
                                onExitFullscreen = { controller.toggleVideoFullscreen() },
                                modifier = Modifier.align(Alignment.CenterStart)
                            )
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = fullscreenControlsVisible && !session.clipStudioOpen && !session.settingsSheetOpen && !session.theaterEpisodesOpen && activeError == null,
                            enter = fadeIn(tween(180)),
                            exit = fadeOut(tween(140)),
                            modifier = Modifier
                                .align(Alignment.TopCenter)
                                .padding(top = 14.dp, start = if (showDock) 78.dp else 0.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(999.dp),
                                color = Color(0xAA0C0D12),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f))
                            ) {
                                Text(
                                    text = if (isTheaterMode) {
                                        "Arrow keys or OK for controls • Back to close"
                                    } else {
                                        "Click video to hide controls & sidebar • Move mouse or press any key to show"
                                    },
                                    color = Color(0xFFD5D9E6),
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 5.dp)
                                )
                            }
                        }

                        if (persistentDurationLine && !fullscreenControlsVisible && !session.clipStudioOpen && mpvState.durationSec > 0.0) {
                            val frac = (mpvState.positionSec / mpvState.durationSec).toFloat().coerceIn(0f, 1f)
                            val bufFrac = (mpvState.bufferedSec / mpvState.durationSec).toFloat().coerceIn(frac, 1f)
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(2.5.dp)
                                    .background(Color.White.copy(alpha = 0.18f))
                            ) {
                                Box(Modifier.fillMaxWidth(bufFrac).fillMaxHeight().background(Color.White.copy(alpha = 0.35f)))
                                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(NetflixRed))
                            }
                        }

                        androidx.compose.animation.AnimatedVisibility(
                            visible = fullscreenControlsVisible && !session.clipStudioOpen,
                            enter = slideInVertically(tween(200)) { it / 3 } + fadeIn(tween(180)),
                            exit = slideOutVertically(tween(180)) { it / 3 } + fadeOut(tween(150)),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(start = if (showDock) 78.dp else 0.dp)
                        ) {
                            MoviesPlayerControlDeck(
                                controller = controller,
                                session = session,
                                mpvState = mpvState,
                                currentDownload = currentDownload,
                                hasPrevEp = hasPrevEp,
                                hasNextEp = hasNextEp,
                                showRemainingTime = showRemainingTime,
                                playPauseFocusRequester = playPauseFocusRequester,
                                onToggleRemainingTime = { showRemainingTime = !showRemainingTime },
                                onOpenSourcePicker = { controller.openSettingsSheet(sourcesFirst = true) },
                                isFullscreenOverlay = true
                            )
                        }
                    }
                }

                if (!session.isVideoFullscreen && !session.clipStudioOpen) {
                    MoviesPlayerControlDeck(
                        controller = controller,
                        session = session,
                        mpvState = mpvState,
                        currentDownload = currentDownload,
                        hasPrevEp = hasPrevEp,
                        hasNextEp = hasNextEp,
                        showRemainingTime = showRemainingTime,
                        playPauseFocusRequester = playPauseFocusRequester,
                        onToggleRemainingTime = { showRemainingTime = !showRemainingTime },
                        onOpenSourcePicker = { controller.openSettingsSheet(sourcesFirst = true) },
                        isFullscreenOverlay = false
                    )
                }
            }

            // Unified 1:1 Mobile Playback Settings Sheet
            androidx.compose.animation.AnimatedVisibility(
                visible = session.settingsSheetOpen,
                enter = slideInHorizontally(tween(220)) { it } + fadeIn(tween(180)),
                exit = slideOutHorizontally(tween(180)) { it } + fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                MoviesDesktopPlaybackSettingsSheet(
                    controller = controller,
                    session = session,
                    mpvState = mpvState,
                    onClose = { controller.toggleSettingsSheet() }
                )
            }

            // Slide-Over Episodes Drawer in Theater Mode Fullscreen
            androidx.compose.animation.AnimatedVisibility(
                visible = session.isVideoFullscreen && isTheaterMode && session.theaterEpisodesOpen && session.episodes.isNotEmpty(),
                enter = slideInHorizontally(tween(220)) { it } + fadeIn(tween(180)),
                exit = slideOutHorizontally(tween(180)) { it } + fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                MoviesEpisodeDrawer(
                    controller = controller,
                    session = session,
                    completedKeys = completedKeys,
                    onOpenTitleDetail = onOpenTitleDetail
                )
            }
        }

        // Collapsible 360dp Episode / Info Drawer
        AnimatedVisibility(
            visible = !session.isVideoFullscreen && session.drawerOpen && session.episodes.isNotEmpty(),
            enter = slideInHorizontally(tween(240)) { it } + expandHorizontally(tween(240)) + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(200)) { it } + shrinkHorizontally(tween(200)) + fadeOut(tween(150))
        ) {
            MoviesEpisodeDrawer(
                controller = controller,
                session = session,
                completedKeys = completedKeys,
                onOpenTitleDetail = onOpenTitleDetail
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun MoviesPlayerControlDeck(
    controller: MoviesDesktopPlaybackController,
    session: MovieWatchSessionState,
    mpvState: MpvPlaybackState,
    currentDownload: MovieDownload?,
    hasPrevEp: Boolean,
    hasNextEp: Boolean,
    showRemainingTime: Boolean,
    playPauseFocusRequester: FocusRequester,
    onToggleRemainingTime: () -> Unit,
    onOpenSourcePicker: () -> Unit,
    isFullscreenOverlay: Boolean
) {
    val duration = mpvState.durationSec.coerceAtLeast(0.0)
    val position = mpvState.positionSec.coerceIn(0.0, duration.coerceAtLeast(0.0))
    val buffered = mpvState.bufferedSec.coerceIn(position, duration.coerceAtLeast(position))

    var hoverFraction by remember { mutableStateOf<Float?>(null) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var seekbarFocused by remember { mutableStateOf(false) }
    var barWidthPx by remember { mutableStateOf(1f) }

    val deckBg = if (isFullscreenOverlay) {
        Brush.verticalGradient(listOf(Color.Transparent, Color(0xD80A0A0E), Color(0xF50A0A0E)))
    } else {
        Brush.verticalGradient(listOf(NetflixSurface, NetflixSurface))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(deckBg)
            .focusGroup()
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (isFullscreenOverlay) {
            val subtitle = session.currentEpisode?.let { " • S${it.season}:E${it.episode} ${it.title}" }.orEmpty()
            Text(
                text = "${session.title.title}$subtitle",
                color = Color.White,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // Interactive Seekbar (Mouse Drag/Click + 6-Button Remote Left/Right Scrubbing!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp, focusedScale = 1f)
                .onFocusChanged { seekbarFocused = it.isFocused }
                .focusable()
                .onKeyEvent { ev ->
                    if (ev.type != KeyEventType.KeyDown || duration <= 0.0) return@onKeyEvent false
                    when (ev.key) {
                        Key.DirectionLeft -> {
                            controller.mpv.seekRelative(-10.0)
                            controller.pingFullscreenControls()
                            true
                        }
                        Key.DirectionRight -> {
                            controller.mpv.seekRelative(10.0)
                            controller.pingFullscreenControls()
                            true
                        }
                        Key.Enter, Key.NumPadEnter -> {
                            controller.mpv.togglePlayPause()
                            controller.pingFullscreenControls()
                            true
                        }
                        else -> false
                    }
                }
                .onGloballyPositioned { barWidthPx = it.size.width.toFloat().coerceAtLeast(1f) }
                .onPointerEvent(PointerEventType.Move) { ev ->
                    val x = ev.changes.firstOrNull()?.position?.x ?: return@onPointerEvent
                    hoverFraction = (x / barWidthPx).coerceIn(0f, 1f)
                }
                .onPointerEvent(PointerEventType.Exit) { hoverFraction = null }
                .pointerInput(duration) {
                    detectTapGestures { offset ->
                        if (duration > 0.0) {
                            val frac = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            controller.mpv.seekAbsolute(duration * frac)
                        }
                    }
                }
                .pointerInput(duration) {
                    detectHorizontalDragGestures(
                        onDragStart = { offset ->
                            if (duration > 0.0) dragFraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                        },
                        onHorizontalDrag = { change, _ ->
                            if (duration > 0.0) {
                                change.consume()
                                val frac = (change.position.x / size.width.toFloat()).coerceIn(0f, 1f)
                                dragFraction = frac
                                hoverFraction = frac
                            }
                        },
                        onDragEnd = {
                            val target = dragFraction
                            dragFraction = null
                            if (target != null && duration > 0.0) controller.mpv.seekAbsolute(duration * target)
                        },
                        onDragCancel = { dragFraction = null }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val baseProg = if (duration > 0.0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
            val progFrac = dragFraction ?: baseProg
            val bufFrac = if (duration > 0.0) (buffered / duration).toFloat().coerceIn(progFrac, 1f) else 0f
            val isActive = dragFraction != null || hoverFraction != null || seekbarFocused

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .height(if (isActive) 7.dp else 5.dp)
                    .clip(CircleShape)
            ) {
                drawRect(color = Color.White.copy(alpha = 0.18f))
                if (bufFrac > 0f) {
                    drawRect(color = Color.White.copy(alpha = 0.34f), size = size.copy(width = size.width * bufFrac))
                }
                if (duration > 0.0) {
                    session.segments.forEach { seg ->
                        val startX = ((seg.start / 1000.0) / duration).toFloat().coerceIn(0f, 1f) * size.width
                        val endX = ((seg.end / 1000.0) / duration).toFloat().coerceIn(0f, 1f) * size.width
                        if (endX > startX) {
                            drawRect(color = NetflixGold.copy(alpha = 0.85f), topLeft = Offset(startX, 0f), size = size.copy(width = endX - startX))
                        }
                    }
                }
                if (progFrac > 0f) {
                    drawRect(color = NetflixRed, size = size.copy(width = size.width * progFrac))
                }
            }

            if (isActive && duration > 0.0) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(((barWidthPx * progFrac) - 7f).roundToInt().coerceIn(0, (barWidthPx - 14f).roundToInt().coerceAtLeast(0)), 0) }
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(NetflixRed)
                        .border(1.5.dp, Color.White, CircleShape)
                )
            }
        }

        // Transport Row (Zero internal volume slider; 100% 6-button remote navigable!)
        val isTheaterMode = rememberIsTheaterMode()
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!isTheaterMode) {
                    MoviesDeckIconButton(Icons.Filled.KeyboardArrowDown, "Minimize to Miniplayer") { controller.minimize() }
                }
                if (hasPrevEp) {
                    MoviesDeckIconButton(Icons.Filled.SkipPrevious, "Previous Episode") { controller.playPreviousEpisode() }
                }
                MoviesDeckIconButton(Icons.Filled.Replay10, "Back 10s (J)") { controller.mpv.seekRelative(-10.0) }

                val showPlaySpinner = mpvState.loaded && mpvState.buffering && !mpvState.paused
                Surface(
                    shape = CircleShape,
                    color = NetflixRed,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .focusRequester(playPauseFocusRequester)
                        .nanamiFocusHighlight(Color.White, cornerRadius = 22.dp)
                        .clickable { controller.mpv.togglePlayPause() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (showPlaySpinner) {
                            CircularProgressIndicator(color = Color.White, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                        } else {
                            Icon(
                                imageVector = if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                contentDescription = "Play / Pause",
                                tint = Color.White,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }

                MoviesDeckIconButton(Icons.Filled.Forward10, "Forward 10s (L)") { controller.mpv.seekRelative(10.0) }
                if (hasNextEp) {
                    MoviesDeckIconButton(Icons.Filled.SkipNext, "Next Episode") { controller.playNextEpisode() }
                }

                val timeLabel = if (showRemainingTime && duration > 0.0) {
                    "-${formatMoviesClockSec((duration - position).coerceAtLeast(0.0))} / ${formatMoviesClockSec(duration)}"
                } else {
                    "${formatMoviesClockSec(position)} / ${formatMoviesClockSec(duration)}"
                }
                Text(
                    text = timeLabel,
                    color = Color(0xFFE0E3EC),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp, focusedScale = 1f)
                        .clickable(onClick = onToggleRemainingTime)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Surface(
                    shape = CircleShape,
                    color = Color.White.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    modifier = Modifier
                        .clip(CircleShape)
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1f)
                        .clickable { controller.mpv.seekRelative(85.0) }
                ) {
                    Text(
                        text = "+85s",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                MoviesDeckIconButton(Icons.Filled.Settings, "Playback Settings", active = session.settingsSheetOpen) {
                    controller.toggleSettingsSheet()
                }
                if (!session.isVideoFullscreen && session.episodes.isNotEmpty()) {
                    MoviesDeckIconButton(Icons.Filled.ViewSidebar, "Episodes", active = session.drawerOpen) {
                        controller.toggleDrawer()
                    }
                } else if (isTheaterMode && session.episodes.isNotEmpty()) {
                    MoviesDeckIconButton(Icons.Filled.ViewSidebar, "Episodes", active = session.theaterEpisodesOpen) {
                        controller.toggleTheaterEpisodes()
                    }
                }
                MoviesDeckIconButton(Icons.Filled.ContentCut, "Save Clip", active = session.clipStudioOpen) {
                    controller.openClipStudio()
                }
                if (!isTheaterMode) {
                    MoviesDeckIconButton(Icons.Filled.PictureInPictureAlt, "Picture-in-Picture") { controller.togglePip() }
                }
                if (session.isVideoFullscreen) {
                    MoviesDeckIconButton(
                        Icons.Filled.VisibilityOff,
                        if (isTheaterMode) "Hide Controls" else "Hide Controls & Sidebar"
                    ) {
                        controller.hideFullscreenControls()
                    }
                }
                if (!isTheaterMode) {
                    MoviesDeckIconButton(
                        icon = if (session.isVideoFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                        tooltip = "Video Fullscreen (F)"
                    ) { controller.toggleVideoFullscreen() }
                }
                MoviesDeckIconButton(Icons.Filled.Close, "Close Player") { controller.closeSession() }
            }
        }

        // Below-Controls Slow-Buffering "Download Instead" -> "Play Offline Copy" Bar
        val showOfflineReady = !session.isOfflineFile && currentDownload?.state == MovieDownloadState.COMPLETE
        val showSlowBar = !session.isOfflineFile && !session.slowBufferingDismissed &&
            (session.slowBufferingDetected || currentDownload != null)

        if (showOfflineReady) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = NetflixMatchGreen.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, NetflixMatchGreen.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Filled.OfflinePin, contentDescription = null, tint = NetflixMatchGreen, modifier = Modifier.size(18.dp))
                    Text(
                        text = "Offline copy finished downloading! Switch for instant zero-buffer playback.",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { controller.switchToOfflineCopyNow() },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = NetflixMatchGreen, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 8.dp)
                    ) { Text("Play Offline Copy", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                }
            }
        } else if (showSlowBar) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = NetflixRed.copy(alpha = 0.14f),
                border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.48f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Filled.DownloadForOffline, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(18.dp))
                    val pct = currentDownload?.progress?.fraction?.times(100)?.roundToInt()
                    Text(
                        text = if (currentDownload != null) {
                            "Downloading offline copy${pct?.let { " ($it%)" }.orEmpty()} • Switch once ready"
                        } else {
                            "Taking a while to buffer? Download instead for smooth playback."
                        },
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (currentDownload == null) {
                        Button(
                            onClick = { controller.downloadCurrentInstead() },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 8.dp)
                        ) { Text("Download Instead", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                    }
                    OutlinedButton(
                        onClick = onOpenSourcePicker,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, NetflixBorder),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp)
                    ) { Text("Source", color = Color.White, fontSize = 12.sp) }
                    IconButton(
                        onClick = { controller.dismissSlowBuffering() },
                        modifier = Modifier.size(28.dp).nanamiFocusHighlight(NetflixRed, cornerRadius = 14.dp)
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = NetflixTextMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun MoviesDeckIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tooltip: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        active -> NetflixRed.copy(alpha = 0.22f)
        hovered -> Color.White.copy(alpha = 0.10f)
        else -> Color.Transparent
    }
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .nanamiFocusHighlight(NetflixRed, cornerRadius = 18.dp, focusedScale = 1f)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = tooltip, tint = if (active) NetflixRed else Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun MoviesClipOverlay(
    controller: MoviesDesktopPlaybackController,
    session: MovieWatchSessionState,
    mpvState: MpvPlaybackState,
    modifier: Modifier = Modifier
) {
    val posMs = (mpvState.positionSec * 1000.0).roundToLong().coerceAtLeast(0L)
    Box(
        modifier = modifier
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent, Color(0xDC0A0A0E))))
    ) {
        Surface(
            shape = CircleShape,
            color = Color(0xCC16161C),
            border = BorderStroke(1.dp, NetflixBorder),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(14.dp)
                .clip(CircleShape)
                .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1f)
                .clickable { controller.closeClipStudio() }
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(15.dp))
                Text(if (session.clipExporting) "Cancel & Close" else "Close", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }

        Surface(
            shape = RoundedCornerShape(12.dp),
            color = Color(0xF2121218),
            border = BorderStroke(1.dp, NetflixBorder),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Filled.ContentCut, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(18.dp))
                        Text("Save Video Clip", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                        Text(
                            text = "${formatMoviesClockSec(session.clipStartMs / 1000.0)} → ${formatMoviesClockSec(session.clipEndMs / 1000.0)} (${((session.clipEndMs - session.clipStartMs) / 1000L).coerceAtLeast(1L)}s)",
                            color = NetflixMatchGreen,
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.5.sp
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { controller.mpv.togglePlayPause() },
                            border = BorderStroke(1.dp, NetflixBorder),
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp)
                        ) { Text(if (mpvState.paused) "Preview" else "Pause", color = Color.White, fontSize = 12.sp) }
                        Button(
                            enabled = !session.clipExporting,
                            onClick = { controller.startClipExport() },
                            colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                            modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 6.dp)
                        ) { Text(if (session.clipExporting) "Saving ${session.clipProgressPct}%..." else "Save MP4", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    MoviesSheetChoiceTile("Set Start Here", false, modifier = Modifier) {
                        controller.updateClipBounds(posMs, maxOf(posMs + 5_000L, session.clipEndMs), posMs)
                    }
                    MoviesSheetChoiceTile("Set End Here", false, modifier = Modifier) {
                        controller.updateClipBounds(minOf(session.clipStartMs, (posMs - 2_000L).coerceAtLeast(0L)), posMs, posMs)
                    }
                    listOf(10, 15, 30, 60).forEach { sec ->
                        MoviesSheetChoiceTile("${sec}s", false, modifier = Modifier) {
                            controller.updateClipBounds(session.clipStartMs, session.clipStartMs + sec * 1000L, session.clipStartMs)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    MoviesSheetChoiceTile(
                        label = if (session.clipBurnSubtitles) "Burn Subtitles: ON" else "Burn Subtitles: OFF",
                        selected = session.clipBurnSubtitles,
                        softSelected = true,
                        modifier = Modifier
                    ) { controller.toggleClipBurnSubtitles() }
                }

                if (session.clipExporting) {
                    LinearProgressIndicator(
                        progress = { (session.clipProgressPct / 100f).coerceIn(0f, 1f) },
                        color = NetflixRed,
                        trackColor = NetflixCardBg,
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(CircleShape)
                    )
                }

                session.clipStatusMessage?.let { msg ->
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text(msg, color = if (session.clipSavedPath != null) NetflixMatchGreen else NetflixTextMuted, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        session.clipSavedPath?.let { path ->
                            TextButton(onClick = { MoviesDesktopPlatform.revealInExplorer(File(path)) }) {
                                Text("Show in Folder", color = NetflixRed, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoviesEpisodeDrawer(
    controller: MoviesDesktopPlaybackController,
    session: MovieWatchSessionState,
    completedKeys: Set<String>,
    onOpenTitleDetail: (MovieTitle) -> Unit
) {
    val seasons = remember(session.episodes) { session.episodes.map { it.season }.distinct().sorted() }
    var selectedSeason by remember(session.currentEpisode?.season, seasons) {
        mutableStateOf(session.currentEpisode?.season ?: seasons.firstOrNull() ?: 1)
    }
    val seasonEpisodes = remember(session.episodes, selectedSeason) {
        session.episodes.filter { it.season == selectedSeason }.sortedBy { it.episode }
    }

    Column(
        modifier = Modifier
            .width(360.dp)
            .fillMaxHeight()
            .background(NetflixSurface)
            .border(BorderStroke(1.dp, NetflixBorder))
            .focusGroup()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().background(NetflixCardBg).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(session.title.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            session.currentEpisode?.let { ep ->
                Text(
                    text = "S${ep.season}:E${ep.episode} • ${ep.title}",
                    color = NetflixRed,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = { onOpenTitleDetail(session.title) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, NetflixBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp).nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1f)
                ) { Text("Title Page", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                if (!session.isOfflineFile) {
                    OutlinedButton(
                        onClick = { controller.downloadCurrentInstead() },
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, NetflixMatchGreen.copy(alpha = 0.55f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp).nanamiFocusHighlight(NetflixMatchGreen, cornerRadius = 999.dp, focusedScale = 1f)
                    ) { Text("Download", color = NetflixMatchGreen, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                }
            }
            if (seasons.size > 1) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    seasons.forEach { s ->
                        NetflixChip(
                            label = if (s == 0) "Specials" else "Season $s",
                            selected = selectedSeason == s,
                            onClick = { selectedSeason = s }
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = NetflixBorder)

        val drawerState = rememberLazyListState()
        LazyColumn(
            state = drawerState,
            modifier = Modifier.weight(1f).fillMaxWidth().nanamiDragScroll(drawerState, Orientation.Vertical),
            contentPadding = PaddingValues(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(seasonEpisodes, key = { it.id }) { ep ->
                val isCurrent = ep.id == session.currentEpisode?.id
                val isOffline = downloadKey(session.title.imdbId, ep) in completedKeys
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp, focusedScale = 1.012f)
                        .background(if (isCurrent) NetflixRed.copy(alpha = 0.16f) else Color.Transparent)
                        .border(1.dp, if (isCurrent) NetflixRed.copy(alpha = 0.65f) else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { if (!isCurrent) controller.switchEpisode(ep) }
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(modifier = Modifier.width(104.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(NetflixCardBg)) {
                        CrossfadeArtwork(
                            model = ep.thumbnail ?: session.title.backdrop ?: session.title.poster,
                            contentDescription = ep.title,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (isCurrent) {
                            Surface(shape = RoundedCornerShape(3.dp), color = NetflixRed, modifier = Modifier.align(Alignment.TopStart).padding(4.dp)) {
                                Text("NOW", color = Color.White, fontSize = 9.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                        }
                        if (isOffline) {
                            Surface(shape = RoundedCornerShape(3.dp), color = NetflixMatchGreen, modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)) {
                                Text("OFFLINE", color = Color.Black, fontSize = 8.5.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                        }
                    }
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "${ep.episode}. ${ep.title}",
                            color = if (isCurrent) NetflixRed else Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        ep.overview?.takeIf(String::isNotBlank)?.let {
                            Text(it, color = NetflixTextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Exact 1:1 Mobile MoviePlaybackSettingsSheet parity:
 * Playback Speed, Fit/Crop/Stretch, Persistent Progress Bar, Autoplay, Auto-skip Intro,
 * Audio Tracks, Black Fill Behind Subtitles, Subtitle Size (Small/Normal/Large/XL),
 * Subtitle Sync Delay, Subtitles Off + Embedded + Online Subtitles, and Clean Video Sources.
 */
@Composable
private fun MoviesDesktopPlaybackSettingsSheet(
    controller: MoviesDesktopPlaybackController,
    session: MovieWatchSessionState,
    mpvState: MpvPlaybackState,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val playerPrefs = remember(context) { MoviesPreferences.player(context) }
    var speed by remember { mutableFloatStateOf(playerPrefs.getFloat("speed", 1f).coerceIn(0.5f, 2f)) }
    var persistentBar by remember { mutableStateOf(playerPrefs.getBoolean("persistent_progress", false)) }
    var autoplay by remember { mutableStateOf(playerPrefs.getBoolean("autoplay", true)) }
    var autoSkip by remember { mutableStateOf(playerPrefs.getBoolean("auto_skip_intro", false)) }
    var subBg by remember { mutableStateOf(playerPrefs.getBoolean("subtitle_background", true)) }
    var subSize by remember { mutableFloatStateOf(playerPrefs.getFloat("subtitle_size", 1f).coerceIn(0.75f, 1.5f)) }

    DisposableEffect(playerPrefs) {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { p, _ ->
            speed = p.getFloat("speed", 1f).coerceIn(0.5f, 2f)
            persistentBar = p.getBoolean("persistent_progress", false)
            autoplay = p.getBoolean("autoplay", true)
            autoSkip = p.getBoolean("auto_skip_intro", false)
            subBg = p.getBoolean("subtitle_background", true)
            subSize = p.getFloat("subtitle_size", 1f).coerceIn(0.75f, 1.5f)
        }
        playerPrefs.registerOnSharedPreferenceChangeListener(listener)
        onDispose { playerPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    val sheetBackFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        if (DesktopNavFocusState.isNavMode.value) {
            delay(40L)
            runCatching { sheetBackFocus.requestFocus() }
        }
    }

    val seasonEpisodes = remember(session.episodes, session.currentEpisode) {
        val s = session.currentEpisode?.season ?: return@remember emptyList()
        session.episodes.filter { it.season == s }
    }

    val sourcesBlock: @Composable () -> Unit = {
        if (!session.isOfflineFile) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Video Sources", color = NetflixRed, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                if (session.streams.isEmpty()) {
                    Text(
                        if (session.resolvingStreams) "Looking for video sources..." else "No video sources available.",
                        color = NetflixTextMuted,
                        fontSize = 12.5.sp
                    )
                } else {
                    session.streams.take(24).forEachIndexed { index, src ->
                        val isCurrent = src == session.selectedStream
                        val quality = src.movieQuality() ?: "HD"
                        MoviesSheetOptionRow(
                            label = "Source ${index + 1} • $quality",
                            selected = isCurrent,
                            subtitle = src.friendlyCinemaDetail(index, session.currentEpisode, seasonEpisodes)
                        ) {
                            controller.selectSource(src)
                            onClose()
                        }
                    }
                }
            }
        }
    }

    Column(
        modifier = Modifier
            .width(420.dp)
            .fillMaxHeight()
            .background(Color(0xF50E0E12))
            .border(BorderStroke(1.dp, NetflixBorder))
            .focusGroup()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().background(NetflixSurface).padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.focusRequester(sheetBackFocus).nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp, focusedScale = 1f)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to video", tint = Color.White)
            }
            Text("Playback Settings", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
        }
        HorizontalDivider(color = NetflixBorder)

        val scroll = rememberScrollState()
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nanamiDragScroll(scroll, Orientation.Vertical)
                .verticalScroll(scroll)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (session.settingsSourcesFirst) sourcesBlock()

            // 1. Playback
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Playback", color = NetflixRed, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                        val sel = abs(speed - spd) < 0.03f
                        MoviesSheetChoiceTile("${spd.toString().removeSuffix(".0")}×", sel, modifier = Modifier.weight(1f)) {
                            speed = spd
                            playerPrefs.edit().putFloat("speed", spd).apply()
                            controller.mpv.setSpeed(spd.toDouble())
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("FIT" to "Fit Screen", "CROP" to "Crop / Zoom", "STRETCH" to "Stretch").forEach { (mode, label) ->
                        MoviesSheetChoiceTile(label, session.videoFitMode == mode, softSelected = true, modifier = Modifier.weight(1f)) {
                            controller.setVideoFitMode(mode)
                        }
                    }
                }

                NetflixFeatureRow(
                    label = "Persistent bottom progress bar",
                    subtitle = "Shows a slim progress line at the bottom when controls are hidden",
                    checked = persistentBar,
                    onCheckedChange = {
                        persistentBar = it
                        playerPrefs.edit().putBoolean("persistent_progress", it).apply()
                    }
                )

                NetflixFeatureRow(
                    label = "Autoplay next episode",
                    subtitle = "Starts the next episode automatically when an episode finishes",
                    checked = autoplay,
                    onCheckedChange = {
                        autoplay = it
                        playerPrefs.edit().putBoolean("autoplay", it).apply()
                    }
                )

                NetflixFeatureRow(
                    label = "Auto-skip verified intros",
                    subtitle = "Skips opening sequences automatically when timestamps are available",
                    checked = autoSkip,
                    onCheckedChange = {
                        autoSkip = it
                        playerPrefs.edit().putBoolean("auto_skip_intro", it).apply()
                    }
                )
            }

            HorizontalDivider(color = NetflixBorder)

            // 2. Audio Track
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Audio Track", color = NetflixRed, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                if (mpvState.audioTracks.isEmpty()) {
                    Text("Audio tracks appear once playback starts.", color = NetflixTextMuted, fontSize = 12.5.sp)
                } else {
                    mpvState.audioTracks.forEach { t ->
                        MoviesSheetOptionRow(t.displayLabel, t.selected) {
                            controller.mpv.selectAudioTrack(t.id)
                            onClose()
                        }
                    }
                }
            }

            HorizontalDivider(color = NetflixBorder)

            // 3. Subtitles
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Subtitles", color = NetflixRed, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)

                NetflixFeatureRow(
                    label = "Black fill behind subtitles",
                    subtitle = "Adds a clean dark background box behind subtitle lines",
                    checked = subBg,
                    onCheckedChange = {
                        subBg = it
                        playerPrefs.edit().putBoolean("subtitle_background", it).apply()
                    }
                )

                Text("Subtitle size", color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(0.8f to "Small", 1.0f to "Normal", 1.25f to "Large", 1.45f to "XL").forEach { (sz, label) ->
                        MoviesSheetChoiceTile(label, abs(subSize - sz) < 0.05f, modifier = Modifier.weight(1f)) {
                            subSize = sz
                            playerPrefs.edit().putFloat("subtitle_size", sz).apply()
                        }
                    }
                }

                Text(
                    text = String.format(Locale.US, "Subtitle sync delay: %+.1fs", session.subtitleDelaySec),
                    color = Color.White,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    MoviesSheetChoiceTile("-0.2s", false, modifier = Modifier.weight(1f)) { controller.setSubtitleDelay(-0.2) }
                    MoviesSheetChoiceTile("Reset", false, modifier = Modifier.weight(1f)) { controller.setSubtitleDelay(-session.subtitleDelaySec) }
                    MoviesSheetChoiceTile("+0.2s", false, modifier = Modifier.weight(1f)) { controller.setSubtitleDelay(0.2) }
                }

                MoviesSheetOptionRow("Subtitles Off", mpvState.subTracks.none { it.selected }) {
                    controller.mpv.selectSubtitleTrack(null)
                    onClose()
                }
                mpvState.subTracks.forEach { t ->
                    MoviesSheetOptionRow(t.displayLabel, t.selected) {
                        controller.mpv.selectSubtitleTrack(t.id)
                        onClose()
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Online Subtitles", color = NetflixMatchGreen, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                    TextButton(
                        onClick = { controller.fetchExternalSubtitles(autoAttach = false) },
                        enabled = !session.loadingExternalSubs,
                        modifier = Modifier.nanamiFocusHighlight(NetflixMatchGreen, cornerRadius = 6.dp, focusedScale = 1f)
                    ) {
                        Text(if (session.loadingExternalSubs) "Searching..." else "Refresh", color = NetflixMatchGreen, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                if (session.externalSubtitles.isEmpty()) {
                    Text("No online subtitles found yet.", color = NetflixTextMuted, fontSize = 11.5.sp)
                } else {
                    session.externalSubtitles.take(12).forEach { ext ->
                        MoviesSheetOptionRow(languageName(ext.language), session.selectedExternalSub?.url == ext.url) {
                            controller.attachExternalSubtitle(ext)
                            onClose()
                        }
                    }
                }
            }

            if (!session.settingsSourcesFirst && !session.isOfflineFile) {
                HorizontalDivider(color = NetflixBorder)
                sourcesBlock()
            }
        }
    }
}

@Composable
private fun MoviesSheetChoiceTile(
    label: String,
    selected: Boolean,
    softSelected: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = when {
        selected && softSelected -> NetflixRed.copy(alpha = 0.22f)
        selected -> NetflixRed
        else -> NetflixCardBg
    }
    val fg = when {
        selected && softSelected -> NetflixRed
        else -> Color.White
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = bg,
        border = BorderStroke(1.dp, if (selected) NetflixRed else NetflixBorder),
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .nanamiFocusHighlight(if (selected && !softSelected) Color.White else NetflixRed, cornerRadius = 4.dp, focusedScale = 1f)
            .clickable(onClick = onClick)
    ) {
        Box(modifier = Modifier.padding(vertical = 9.dp, horizontal = 8.dp), contentAlignment = Alignment.Center) {
            Text(text = label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun MoviesSheetOptionRow(label: String, selected: Boolean, subtitle: String? = null, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (selected) NetflixRed.copy(alpha = 0.20f) else NetflixCardBg,
        border = BorderStroke(1.dp, if (selected) NetflixRed else NetflixBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp, focusedScale = 1.012f)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = if (selected) NetflixRed else Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = NetflixTextMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Filled.Check, contentDescription = "Selected", tint = NetflixRed, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
internal fun MoviesFloatingMiniplayerCard(
    controller: MoviesDesktopPlaybackController,
    session: MovieWatchSessionState,
    modifier: Modifier = Modifier
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    val frac = if (mpvState.durationSec > 0.0) (mpvState.positionSec / mpvState.durationSec).toFloat().coerceIn(0f, 1f) else 0f

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xF5111116),
        border = BorderStroke(1.dp, NetflixBorder),
        shadowElevation = 20.dp,
        modifier = modifier.width(420.dp).height(68.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .focusGroup()
                    .padding(end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp, topEnd = 6.dp, bottomEnd = 6.dp))
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp, focusedScale = 1.01f)
                        .clickable { controller.expand() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MoviesMpvVideoSurface(
                        frame = frame,
                        videoFitMode = "CROP",
                        onViewportChanged = { _, _ -> controller.mpv.setRenderTargetSize(480, 270) },
                        modifier = Modifier.width(120.dp).fillMaxHeight()
                    )
                    Column(modifier = Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(session.title.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val sub = session.currentEpisode?.let { "S${it.season}:E${it.episode} • ${it.title}" } ?: (session.title.year ?: "Movie")
                        Text(sub, color = NetflixTextMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(
                    onClick = { controller.mpv.togglePlayPause() },
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)
                ) {
                    if (mpvState.loaded && mpvState.buffering && !mpvState.paused) {
                        CircularProgressIndicator(color = NetflixRed, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = "Play / Pause", tint = Color.White)
                    }
                }
                IconButton(
                    onClick = { controller.closeSession() },
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = NetflixTextMuted)
                }
            }
            Box(modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.5.dp).background(Color(0xFF262630))) {
                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(NetflixRed))
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun MoviesPipPlayerContent(
    controller: MoviesDesktopPlaybackController,
    session: MovieWatchSessionState,
    getWindowBounds: () -> Rectangle,
    onMoveWindow: (Int, Int) -> Unit,
    onResizeWindow: (Int, Int) -> Unit
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    var hovered by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .border(1.dp, Color.White.copy(alpha = if (hovered) 0.22f else 0.10f))
            .onPointerEvent(PointerEventType.Enter) { hovered = true }
            .onPointerEvent(PointerEventType.Exit) { hovered = false }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { controller.mpv.togglePlayPause() },
                    onDoubleTap = { controller.togglePip() }
                )
            }
            .pointerInput(Unit) {
                var startWinX = 0
                var startWinY = 0
                var startMouseX = 0
                var startMouseY = 0
                detectDragGestures(
                    onDragStart = {
                        val b = getWindowBounds()
                        startWinX = b.x
                        startWinY = b.y
                        val ptr = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull()
                        startMouseX = ptr?.x ?: 0
                        startMouseY = ptr?.y ?: 0
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val ptr = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull() ?: return@detectDragGestures
                        onMoveWindow(startWinX + (ptr.x - startMouseX), startWinY + (ptr.y - startMouseY))
                    }
                )
            }
    ) {
        MoviesMpvVideoSurface(
            frame = frame,
            videoFitMode = "FIT",
            onViewportChanged = { w, h -> controller.mpv.setRenderTargetSize(w.coerceAtMost(1280), h.coerceAtMost(720)) },
            modifier = Modifier.fillMaxSize()
        )
        AnimatedVisibility(
            visible = hovered || mpvState.paused,
            enter = fadeIn(tween(150)),
            exit = fadeOut(tween(150)),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Color(0x66000000))) {
                val epLabel = session.currentEpisode?.let { " • S${it.season}:E${it.episode}" }.orEmpty()
                Text(
                    text = "${session.title.title}$epLabel",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 10.dp, top = 10.dp, end = 76.dp)
                )
                Row(modifier = Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    IconButton(onClick = { controller.togglePip() }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.OpenInFull, contentDescription = "Return to App", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { controller.closeSession() }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = NetflixRed,
                    modifier = Modifier.align(Alignment.Center).size(46.dp).clickable { controller.mpv.togglePlayPause() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = "Play / Pause", tint = Color.White, modifier = Modifier.size(28.dp))
                    }
                }
            }
        }

        Box(
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .size(26.dp)
                .pointerHoverIcon(PointerIcon(Cursor.getPredefinedCursor(Cursor.SE_RESIZE_CURSOR)))
                .pointerInput(Unit) {
                    var startW = 480
                    var startH = 270
                    var startMouseX = 0
                    var startMouseY = 0
                    detectDragGestures(
                        onDragStart = {
                            val b = getWindowBounds()
                            startW = b.width
                            startH = b.height
                            val ptr = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull()
                            startMouseX = ptr?.x ?: 0
                            startMouseY = ptr?.y ?: 0
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            val ptr = runCatching { MouseInfo.getPointerInfo()?.location }.getOrNull() ?: return@detectDragGestures
                            val dx = ptr.x - startMouseX
                            val dy = ptr.y - startMouseY
                            val byW = (startW + dx).coerceIn(300, 1120)
                            val byH = ((startH + dy) * 16f / 9f).roundToInt().coerceIn(300, 1120)
                            val nextW = if (abs(dx) >= abs(dy)) byW else byH
                            val nextH = (nextW * 9f / 16f).roundToInt().coerceIn(169, 630)
                            onResizeWindow(nextW, nextH)
                        }
                    )
                }
        ) {
            if (hovered) {
                Canvas(modifier = Modifier.fillMaxSize().padding(5.dp)) {
                    val stroke = 1.6.dp.toPx()
                    val c = Color.White.copy(alpha = 0.72f)
                    drawLine(c, Offset(size.width * 0.25f, size.height), Offset(size.width, size.height * 0.25f), strokeWidth = stroke)
                    drawLine(c, Offset(size.width * 0.60f, size.height), Offset(size.width, size.height * 0.60f), strokeWidth = stroke)
                }
            }
        }
    }
}

internal fun formatMoviesClockSec(sec: Double): String {
    val total = sec.coerceAtLeast(0.0).toLong()
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}
