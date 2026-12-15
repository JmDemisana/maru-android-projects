package io.maru.manime.desktop.ui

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
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.desktop.DesktopPlaybackController
import io.maru.manime.desktop.WatchSessionState
import io.maru.manime.desktop.engine.MpvPlaybackState
import io.maru.manime.desktop.engine.RenderedVideoFrame
import io.maru.manime.tv.rememberIsTheaterMode
import io.maru.manime.extensions.playbackIdentity
import io.maru.manime.extensions.sourceFamilyLabel
import io.maru.manime.player.SnippetClipOverlay
import io.maru.manime.player.normalizeSnippetRange
import io.maru.manime.torrent.OfflineEpisodeEntry
import io.maru.manime.tv.DesktopNavFocusState
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.nanamiFocusHighlight
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.awt.Cursor
import java.awt.MouseInfo
import java.awt.Rectangle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

@Composable
fun MpvVideoSurface(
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

/**
 * Widescreen Theater Watch View pairing our zero-HWND libmpv Skia surface with Android's
 * real SnippetClipOverlay, CrunchyAdvisoryRow, 1:1 Mobile Playback Settings, and 6-button
 * TV remote / gamepad / keyboard navigation.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TheaterWatchView(
    controller: DesktopPlaybackController,
    session: WatchSessionState,
    brandIcon: ImageBitmap?,
    showDesktopPhoneDock: Boolean,
    persistentDurationLine: Boolean = false,
    onFullscreenControlsVisibilityChanged: (Boolean) -> Unit = {},
    onOpenSeriesDetail: (AnimeMedia) -> Unit,
    onBackClick: () -> Unit,
    onSystemVolumeUp: () -> Unit,
    onSystemVolumeDown: () -> Unit
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    val streamStatus by controller.streamStatus.collectAsState()
    val offlineEpisodes by controller.offlineEpisodes.collectAsState()
    val drawerOpen by controller.prefs.desktopDrawerOpen.collectAsState(initial = true)
    val preferredAudio by controller.prefs.preferredAudio.collectAsState(initial = "SUB")
    val isTheaterMode = rememberIsTheaterMode()
    val showDock = showDesktopPhoneDock && !isTheaterMode
    val scope = rememberCoroutineScope()

    val media = session.playback.media
    val currentDownload = remember(offlineEpisodes, media.mediaId, session.currentEpisode.episodeNumber) {
        offlineEpisodes.firstOrNull { it.mediaId == media.mediaId && it.episodeNumber == session.currentEpisode.episodeNumber }
    }
    val completedByEp = remember(offlineEpisodes, media.mediaId) {
        offlineEpisodes.filter { it.mediaId == media.mediaId && it.isCompleted }.mapTo(mutableSetOf()) { it.episodeNumber }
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

    // Keep parent window cursor synchronized with fullscreen HUD visibility
    LaunchedEffect(session.isVideoFullscreen, fullscreenControlsVisible, session.clipStudioOpen, session.settingsSheetOpen, session.theaterEpisodesOpen) {
        val visible = !session.isVideoFullscreen || fullscreenControlsVisible || session.clipStudioOpen || session.settingsSheetOpen || session.theaterEpisodesOpen
        onFullscreenControlsVisibilityChanged(visible)
    }

    // Focus Play/Pause cleanly when waking HUD or entering player in remote/keyboard navigation mode
    LaunchedEffect(session.isVideoFullscreen, fullscreenControlsVisible, session.settingsSheetOpen, session.clipStudioOpen, session.theaterEpisodesOpen) {
        if (DesktopNavFocusState.isNavMode.value && !session.settingsSheetOpen && !session.clipStudioOpen && !session.theaterEpisodesOpen) {
            if (!session.isVideoFullscreen || fullscreenControlsVisible) {
                delay(45L)
                runCatching { playPauseFocusRequester.requestFocus() }
            }
        }
    }

    // Clean 2.2-second auto-hide timer (resets on real mouse move > 6px OR any remote/keyboard nav press!)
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

    val activeSkip = remember(session.skipIntervals, mpvState.positionSec) {
        session.skipIntervals.firstOrNull {
            mpvState.positionSec >= it.startTimeSeconds && mpvState.positionSec < (it.endTimeSeconds - 1.0)
        }
    }

    val currentEpIdx = remember(session.episodes, session.currentEpisode) {
        session.episodes.indexOfFirst { it.episodeNumber == session.currentEpisode.episodeNumber }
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
                        // Ignore Skiko synthetic zero-delta Move events dispatched during clock/frame recompositions!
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
                // VIDEO STAGE (hosts MpvVideoSurface, Advisory, Skip Pill, Loading/Error, Clip Studio Overlay, and Fullscreen HUD)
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
                                onDoubleTap = {
                                    if (!session.clipStudioOpen) controller.toggleVideoFullscreen()
                                }
                            )
                        }
                        .onPointerEvent(PointerEventType.Scroll) { ev ->
                            val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (dy != 0f) {
                                if (dy < 0f) onSystemVolumeUp() else onSystemVolumeDown()
                            }
                        }
                ) {
                    MpvVideoSurface(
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
                                color = Color(0xCC0D0F14),
                                border = BorderStroke(1.dp, Color.White.copy(alpha = 0.10f))
                            ) {
                                CrunchyAdvisoryRow(advisory = adv, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp))
                            }
                        }
                    }

                    // Active AniSkip Skip OP / ED Pill
                    androidx.compose.animation.AnimatedVisibility(
                        visible = activeSkip != null && mpvState.loaded && !session.clipStudioOpen,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 22.dp, bottom = if (session.isVideoFullscreen && fullscreenControlsVisible) 118.dp else 22.dp)
                    ) {
                        activeSkip?.let { skip ->
                            Button(
                                onClick = { controller.mpv.seekAbsolute(skip.endTimeSeconds) },
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                                modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 999.dp)
                            ) {
                                Icon(Icons.Filled.SkipNext, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(5.dp))
                                Text(
                                    text = if (skip.skipType == "op") "Skip Opening" else "Skip Ending",
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 13.sp
                                )
                            }
                        }
                    }

                    // Initial Loading / Prebuffer OR Error Overlay (Zero duplicate speed!)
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
                                    Icon(Icons.Filled.ErrorOutline, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(40.dp))
                                    Text(activeError, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(
                                            onClick = { controller.startPlayback(session.playback) },
                                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                                            modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 8.dp)
                                        ) { Text("Retry", fontWeight = FontWeight.ExtraBold) }
                                        OutlinedButton(
                                            onClick = { controller.openSettingsSheet(sourcesFirst = true) },
                                            border = BorderStroke(1.dp, CrunchyBorder),
                                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                                        ) { Text("Switch Source", color = Color.White, fontWeight = FontWeight.Bold) }
                                    }
                                } else {
                                    CircularProgressIndicator(color = CrunchyOrange, strokeWidth = 3.dp, modifier = Modifier.size(38.dp))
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
                                        Text(subLine, color = MaruTextMuted, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                    if (streamStatus.isBuffering && streamStatus.progressPercent in 1..99) {
                                        LinearProgressIndicator(
                                            progress = { streamStatus.progressPercent / 100f },
                                            color = CrunchyOrange,
                                            trackColor = CrunchyCardBg,
                                            modifier = Modifier.width(240.dp).height(5.dp).clip(CircleShape)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // REAL ANDROID SNIPPET CLIP STUDIO OVERLAID DIRECTLY OVER THE VIDEO STAGE (Theater & Fullscreen!)
                    if (session.clipStudioOpen) {
                        val durMs = (mpvState.durationSec * 1000.0).roundToLong().coerceAtLeast(10_000L)
                        val posMs = (mpvState.positionSec * 1000.0).roundToLong().coerceIn(0L, durMs)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = if (session.isVideoFullscreen && showDock) 78.dp else 0.dp)
                        ) {
                            SnippetClipOverlay(
                                durationMs = durMs,
                                currentPositionMs = posMs,
                                range = session.clipRange,
                                isPreviewPlaying = !mpvState.paused,
                                controlsCollapsed = session.clipControlsCollapsed,
                                burnSubtitles = session.clipBurnSubtitles,
                                hasExternalSubtitles = mpvState.subTracks.any { it.external },
                                hasEmbeddedSubtitles = mpvState.subTracks.any { !it.external },
                                hasCapturedEmbeddedCues = true,
                                exportState = session.clipExportState,
                                skipIntervals = session.skipIntervals,
                                onRangeChange = { r, seek -> controller.updateClipRange(r, seek) },
                                onSetStartAtCurrent = {
                                    val next = normalizeSnippetRange(posMs, session.clipRange.endMs, durMs)
                                    controller.updateClipRange(next, next.startMs)
                                },
                                onSetEndAtCurrent = {
                                    val next = normalizeSnippetRange(session.clipRange.startMs, posMs, durMs)
                                    controller.updateClipRange(next, next.endMs)
                                },
                                onToggleCollapse = { controller.toggleClipControlsCollapsed() },
                                onPanelHeightChange = {},
                                onToggleBurnSubtitles = { controller.toggleClipBurnSubtitles() },
                                onTogglePreview = { controller.mpv.togglePlayPause() },
                                onExportClick = { controller.startClipExport() },
                                onCancelExport = { controller.cancelClipExport() },
                                onResetExport = { controller.resetClipExport() },
                                onDismiss = { controller.closeClipStudio() }
                            )
                        }
                    }

                    // VIDEO FULLSCREEN OVERLAYS: Translucent Phone Dock (Desktop only) + Floating Hint Pill + Controls OR Single Thin 2.5dp Bar!
                    if (session.isVideoFullscreen) {
                        if (showDock) {
                            FullscreenPhoneDockOverlay(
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
                                color = Color(0xAA0C0E14),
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
                                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(CrunchyOrange))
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
                            PlayerControlDeck(
                                controller = controller,
                                session = session,
                                mpvState = mpvState,
                                currentDownload = currentDownload,
                                drawerOpen = drawerOpen,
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

                // THEATER MODE CONTROL DECK BENEATH VIDEO
                if (!session.isVideoFullscreen && !session.clipStudioOpen) {
                    PlayerControlDeck(
                        controller = controller,
                        session = session,
                        mpvState = mpvState,
                        currentDownload = currentDownload,
                        drawerOpen = drawerOpen,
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

            // UNIFIED RIGHT-SIDE 420dp SLIDE-IN PLAYBACK SETTINGS SHEET (1:1 MOBILE PARITY!)
            androidx.compose.animation.AnimatedVisibility(
                visible = session.settingsSheetOpen,
                enter = slideInHorizontally(tween(220)) { it } + fadeIn(tween(180)),
                exit = slideOutHorizontally(tween(180)) { it } + fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                PlaybackSettingsSheet(
                    controller = controller,
                    session = session,
                    mpvState = mpvState,
                    onClose = { controller.toggleSettingsSheet() }
                )
            }

            // SLIDE-OVER EPISODE DRAWER IN THEATER MODE FULLSCREEN
            androidx.compose.animation.AnimatedVisibility(
                visible = session.isVideoFullscreen && isTheaterMode && session.theaterEpisodesOpen,
                enter = slideInHorizontally(tween(220)) { it } + fadeIn(tween(180)),
                exit = slideOutHorizontally(tween(180)) { it } + fadeOut(tween(150)),
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                WatchEpisodeDrawer(
                    controller = controller,
                    session = session,
                    completedByEp = completedByEp,
                    prefersDub = preferredAudio.equals("DUB", ignoreCase = true),
                    onOpenSeriesDetail = onOpenSeriesDetail
                )
            }
        }

        // COLLAPSIBLE 360dp RIGHT WATCH DRAWER (Smooth Slide-In / Slide-Out)
        AnimatedVisibility(
            visible = !session.isVideoFullscreen && drawerOpen,
            enter = slideInHorizontally(tween(240)) { it } + expandHorizontally(tween(240)) + fadeIn(tween(180)),
            exit = slideOutHorizontally(tween(200)) { it } + shrinkHorizontally(tween(200)) + fadeOut(tween(150))
        ) {
            WatchEpisodeDrawer(
                controller = controller,
                session = session,
                completedByEp = completedByEp,
                prefersDub = preferredAudio.equals("DUB", ignoreCase = true),
                onOpenSeriesDetail = onOpenSeriesDetail
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PlayerControlDeck(
    controller: DesktopPlaybackController,
    session: WatchSessionState,
    mpvState: MpvPlaybackState,
    currentDownload: OfflineEpisodeEntry?,
    drawerOpen: Boolean,
    hasPrevEp: Boolean,
    hasNextEp: Boolean,
    showRemainingTime: Boolean,
    playPauseFocusRequester: FocusRequester,
    onToggleRemainingTime: () -> Unit,
    onOpenSourcePicker: () -> Unit,
    isFullscreenOverlay: Boolean
) {
    val scope = rememberCoroutineScope()
    val duration = mpvState.durationSec.coerceAtLeast(0.0)
    val position = mpvState.positionSec.coerceIn(0.0, duration.coerceAtLeast(0.0))
    val buffered = mpvState.bufferedSec.coerceIn(position, duration.coerceAtLeast(position))

    var hoverFraction by remember { mutableStateOf<Float?>(null) }
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    var seekbarFocused by remember { mutableStateOf(false) }
    var barWidthPx by remember { mutableStateOf(1f) }

    val deckBg = if (isFullscreenOverlay) {
        Brush.verticalGradient(listOf(Color.Transparent, Color(0xD80A0C12), Color(0xF50A0C12)))
    } else {
        Brush.verticalGradient(listOf(CrunchySurface, CrunchySurface))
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
            Text(
                text = "${session.playback.media.title} • Episode ${session.currentEpisode.episodeNumber}: ${session.currentEpisode.title}",
                color = Color.White,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // INTERACTIVE SEEKBAR (Mouse Drag/Click + 6-Button Remote Left/Right Scrubbing!)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp, focusedScale = 1f)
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
                            if (duration > 0.0) {
                                dragFraction = (offset.x / size.width.toFloat()).coerceIn(0f, 1f)
                            }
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
                            if (target != null && duration > 0.0) {
                                controller.mpv.seekAbsolute(duration * target)
                            }
                        },
                        onDragCancel = { dragFraction = null }
                    )
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val baseProg = if (duration > 0.0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
            val progFrac = dragFraction ?: baseProg
            val bufFrac = if (duration > 0.0) (buffered / duration).toFloat().coerceIn(progFrac, 1f) else 0f
            val isScrubbingOrHovered = dragFraction != null || hoverFraction != null || seekbarFocused

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .height(if (isScrubbingOrHovered) 7.dp else 5.dp)
                    .clip(CircleShape)
            ) {
                drawRect(color = Color.White.copy(alpha = 0.18f))
                if (bufFrac > 0f) {
                    drawRect(color = Color.White.copy(alpha = 0.34f), size = size.copy(width = size.width * bufFrac))
                }
                if (duration > 0.0) {
                    session.skipIntervals.forEach { seg ->
                        val startX = (seg.startTimeSeconds / duration).toFloat().coerceIn(0f, 1f) * size.width
                        val endX = (seg.endTimeSeconds / duration).toFloat().coerceIn(0f, 1f) * size.width
                        if (endX > startX) {
                            drawRect(
                                color = CrunchyGold.copy(alpha = 0.85f),
                                topLeft = Offset(startX, 0f),
                                size = size.copy(width = endX - startX)
                            )
                        }
                    }
                }
                if (progFrac > 0f) {
                    drawRect(color = CrunchyOrange, size = size.copy(width = size.width * progFrac))
                }
            }

            if (isScrubbingOrHovered && duration > 0.0) {
                Box(
                    modifier = Modifier
                        .offset { IntOffset(((barWidthPx * progFrac) - 7f).roundToInt().coerceIn(0, (barWidthPx - 14f).roundToInt().coerceAtLeast(0)), 0) }
                        .size(14.dp)
                        .clip(CircleShape)
                        .background(CrunchyOrange)
                        .border(1.5.dp, Color.White, CircleShape)
                )
            }
        }

        val isTheaterMode = rememberIsTheaterMode()
        // TRANSPORT ROW (Zero redundant internal volume slider; 100% 6-button remote navigable!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (!isTheaterMode) {
                    DeckIconButton(Icons.Filled.KeyboardArrowDown, "Minimize to Miniplayer (Esc)") { controller.minimize() }
                }
                if (hasPrevEp) {
                    DeckIconButton(Icons.Filled.SkipPrevious, "Previous Episode (Shift+P)") { controller.playPreviousEpisode() }
                }
                DeckIconButton(Icons.Filled.Replay10, "Back 10s (J)") { controller.mpv.seekRelative(-10.0) }

                val showPlaySpinner = mpvState.loaded && mpvState.buffering && !mpvState.paused
                Surface(
                    shape = CircleShape,
                    color = CrunchyOrange,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .focusRequester(playPauseFocusRequester)
                        .nanamiFocusHighlight(Color.White, cornerRadius = 22.dp)
                        .clickable { controller.mpv.togglePlayPause() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (showPlaySpinner) {
                            CircularProgressIndicator(color = Color.Black, strokeWidth = 2.5.dp, modifier = Modifier.size(22.dp))
                        } else {
                            Icon(
                                imageVector = if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                contentDescription = "Play / Pause (Space)",
                                tint = Color.Black,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }
                }

                DeckIconButton(Icons.Filled.Forward10, "Forward 10s (L)") { controller.mpv.seekRelative(10.0) }
                if (hasNextEp) {
                    DeckIconButton(Icons.Filled.SkipNext, "Next Episode (Shift+N)") { controller.playNextEpisode() }
                }

                val timeLabel = if (showRemainingTime && duration > 0.0) {
                    "-${formatClockSec((duration - position).coerceAtLeast(0.0))} / ${formatClockSec(duration)}"
                } else {
                    "${formatClockSec(position)} / ${formatClockSec(duration)}"
                }
                Text(
                    text = timeLabel,
                    color = Color(0xFFE0E3EC),
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1f)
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
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 999.dp, focusedScale = 1f)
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

                DeckIconButton(Icons.Filled.Settings, "Playback Settings", active = session.settingsSheetOpen) {
                    controller.toggleSettingsSheet()
                }
                if (!session.isVideoFullscreen) {
                    DeckIconButton(Icons.Filled.ViewSidebar, "Episodes & Info", active = drawerOpen) {
                        scope.launch { controller.prefs.setDesktopDrawerOpen(!drawerOpen) }
                    }
                } else if (isTheaterMode && session.episodes.size > 1) {
                    DeckIconButton(Icons.Filled.ViewSidebar, "Episodes", active = session.theaterEpisodesOpen) {
                        controller.toggleTheaterEpisodes()
                    }
                }
                DeckIconButton(Icons.Filled.ContentCut, "Save Clip", active = session.clipStudioOpen) {
                    controller.openClipStudio()
                }
                if (!isTheaterMode) {
                    DeckIconButton(Icons.Filled.PictureInPictureAlt, "Picture-in-Picture") { controller.togglePip() }
                }
                if (session.isVideoFullscreen) {
                    DeckIconButton(
                        Icons.Filled.VisibilityOff,
                        if (isTheaterMode) "Hide Controls" else "Hide Controls & Sidebar"
                    ) {
                        controller.hideFullscreenControls()
                    }
                }
                if (!isTheaterMode) {
                    DeckIconButton(
                        icon = if (session.isVideoFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                        tooltip = "Video Fullscreen (F)"
                    ) { controller.toggleVideoFullscreen() }
                }
                DeckIconButton(Icons.Filled.Close, "Close Player") { controller.closeSession() }
            }
        }

        // BELOW-CONTROLS SLOW-BUFFERING "DOWNLOAD INSTEAD" -> "PLAY OFFLINE COPY" BAR
        val showOfflineReady = !session.isOfflineFile && currentDownload?.isCompleted == true
        val showSlowBar = !session.isOfflineFile && !session.slowBufferingDismissed &&
            (session.slowBufferingDetected || currentDownload != null)

        if (showOfflineReady) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CrunchyTeal.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.55f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Filled.OfflinePin, contentDescription = null, tint = CrunchyTeal, modifier = Modifier.size(18.dp))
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
                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyTeal, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                        modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 8.dp)
                    ) { Text("Play Offline Copy", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                }
            }
        } else if (showSlowBar) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = CrunchyOrange.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Filled.DownloadForOffline, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (currentDownload != null) {
                            "Downloading offline copy (${currentDownload.progressPercent}%) • You can switch once ready"
                        } else {
                            "Taking a while to buffer? Download this episode instead for smooth playback."
                        },
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    if (currentDownload == null) {
                        Button(
                            onClick = { controller.downloadCurrentEpisodeInstead() },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                            modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 8.dp)
                        ) { Text("Download Instead", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                    }
                    OutlinedButton(
                        onClick = onOpenSourcePicker,
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, CrunchyBorder),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                    ) { Text("Source", color = Color.White, fontSize = 12.sp) }
                    IconButton(
                        onClick = { controller.dismissSlowBuffering() },
                        modifier = Modifier.size(28.dp).nanamiFocusHighlight(CrunchyOrange, cornerRadius = 14.dp)
                    ) {
                        Icon(Icons.Filled.Close, contentDescription = "Dismiss", tint = MaruTextMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun DeckIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    tooltip: String,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val bg = when {
        active -> CrunchyOrange.copy(alpha = 0.18f)
        hovered -> Color.White.copy(alpha = 0.10f)
        else -> Color.Transparent
    }
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp, focusedScale = 1f)
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(icon, contentDescription = tooltip, tint = if (active) CrunchyOrange else Color.White, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun WatchEpisodeDrawer(
    controller: DesktopPlaybackController,
    session: WatchSessionState,
    completedByEp: Set<Int>,
    prefersDub: Boolean,
    onOpenSeriesDetail: (AnimeMedia) -> Unit
) {
    val media = session.playback.media
    Column(
        modifier = Modifier
            .width(360.dp)
            .fillMaxHeight()
            .background(CrunchySurface)
            .border(BorderStroke(1.dp, CrunchyBorder))
            .focusGroup()
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().background(CrunchyCardBg).padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(media.title, color = Color.White, fontSize = 15.sp, fontWeight = FontWeight.ExtraBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(
                text = "Episode ${session.currentEpisode.episodeNumber} • ${session.currentEpisode.title}",
                color = CrunchyOrange,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 4.dp)) {
                OutlinedButton(
                    onClick = { onOpenSeriesDetail(media) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, CrunchyBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp).nanamiFocusHighlight(CrunchyOrange, cornerRadius = 999.dp, focusedScale = 1f)
                ) { Text("Series Page", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                if (!session.isOfflineFile) {
                    OutlinedButton(
                        onClick = { controller.downloadCurrentEpisodeInstead() },
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp).nanamiFocusHighlight(CrunchyTeal, cornerRadius = 999.dp, focusedScale = 1f)
                    ) { Text("Download Ep", color = CrunchyTeal, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
        HorizontalDivider(color = CrunchyBorder)

        val drawerListState = rememberLazyListState()
        LazyColumn(
            state = drawerListState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nanamiDragScroll(drawerListState, Orientation.Vertical),
            contentPadding = PaddingValues(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(session.episodes, key = { it.episodeNumber }) { ep ->
                val isCurrent = ep.episodeNumber == session.currentEpisode.episodeNumber
                val isOffline = ep.episodeNumber in completedByEp
                val isUndubbed = prefersDub && session.dubSchedule?.isEpisodeKnownUndubbed(ep.episodeNumber) == true
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp, focusedScale = 1.012f)
                        .background(if (isCurrent) CrunchyOrange.copy(alpha = 0.14f) else Color.Transparent)
                        .border(1.dp, if (isCurrent) CrunchyOrange.copy(alpha = 0.6f) else Color.Transparent, RoundedCornerShape(8.dp))
                        .clickable { if (!isCurrent) controller.switchEpisode(ep.episodeNumber) }
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier.width(104.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(6.dp)).background(CrunchyCardBg)
                    ) {
                        CrossfadeImage(
                            model = ep.thumbnail ?: media.bannerUrl ?: media.coverUrl,
                            contentDescription = ep.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize()
                        )
                        if (isCurrent) {
                            Surface(
                                shape = RoundedCornerShape(3.dp),
                                color = CrunchyOrange,
                                modifier = Modifier.align(Alignment.TopStart).padding(4.dp)
                            ) {
                                Text("NOW", color = Color.Black, fontSize = 9.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                        }
                        if (isOffline) {
                            Surface(
                                shape = RoundedCornerShape(3.dp),
                                color = CrunchyTeal,
                                modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)
                            ) {
                                Text("OFFLINE", color = Color.Black, fontSize = 8.5.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp))
                            }
                        }
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "${ep.episodeNumber}. ${ep.title}",
                            color = if (isCurrent) CrunchyOrange else Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            lineHeight = 16.sp
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            ep.durationMinutes?.let { Text("${it}m", color = MaruTextMuted, fontSize = 11.sp) }
                            if (ep.episodeNumber <= media.progress) {
                                Text("Watched", color = CrunchyTeal, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                            if (isUndubbed) {
                                Text("SUB ONLY", color = Color(0xFFD4D8E5), fontSize = 10.sp, fontWeight = FontWeight.ExtraBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Exact 1:1 Mobile Playback Settings Sheet matching Android PlayerScreen.kt:
 * Playback Speed, Fit/Crop/Stretch, Autoplay, Auto-skip Intro, Persistent Progress Bar,
 * Audio Track / Sub-Dub, Black Fill Behind Subtitles, Subtitle Size (Small/Normal/Large/XL),
 * Subtitle Sync Delay, Embedded & Online Subtitles, and Clean Zero-Backend Video Sources.
 */
@Composable
private fun PlaybackSettingsSheet(
    controller: DesktopPlaybackController,
    session: WatchSessionState,
    mpvState: MpvPlaybackState,
    onClose: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val uniqueStreams = remember(session.streams) { session.streams.distinctBy { it.playbackIdentity } }
    val playbackSpeed by controller.prefs.playbackSpeed.collectAsState(initial = 1.0f)
    val autoplayNext by controller.prefs.autoplayNextEpisode.collectAsState(initial = true)
    val autoSkipIntro by controller.prefs.autoSkipIntro.collectAsState(initial = false)
    val persistentBar by controller.prefs.persistentDurationLine.collectAsState(initial = false)
    val subtitleBlackFill by controller.prefs.subtitleBlackFill.collectAsState(initial = true)
    val subtitleSize by controller.prefs.subtitleSize.collectAsState(initial = "MEDIUM")
    val sheetBackFocus = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (DesktopNavFocusState.isNavMode.value) {
            delay(40L)
            runCatching { sheetBackFocus.requestFocus() }
        }
    }

    val sourcesBlock: @Composable () -> Unit = {
        if (!session.isOfflineFile) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Video Sources", color = CrunchyOrange, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                if (uniqueStreams.isEmpty()) {
                    Text(
                        if (session.resolvingStreams) "Looking for video sources..." else "No video sources available.",
                        color = MaruTextMuted,
                        fontSize = 12.5.sp
                    )
                } else {
                    uniqueStreams.forEachIndexed { index, stream ->
                        val isCurrent = stream.playbackIdentity == session.selectedStream?.playbackIdentity
                        val seedCount = stream.seeders?.takeIf { stream.isTorrent }
                        val sourceDetails = listOfNotNull(
                            stream.sourceName,
                            stream.sourceFamilyLabel(),
                            seedCount?.let { "$it ${if (it == 1) "seed" else "seeds"}" }
                        ).distinct().joinToString(" • ")
                        SheetOptionRow(
                            label = "Source ${index + 1} • ${stream.quality}",
                            selected = isCurrent,
                            subtitle = sourceDetails
                        ) {
                            controller.selectStream(stream, rememberSeries = true)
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
            .background(Color(0xF50E0F12))
            .border(BorderStroke(1.dp, CrunchyBorder))
            .focusGroup()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CrunchySurface)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier
                    .focusRequester(sheetBackFocus)
                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp, focusedScale = 1f)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to video", tint = Color.White)
            }
            Text("Playback Settings", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, modifier = Modifier.weight(1f))
        }
        HorizontalDivider(color = CrunchyBorder)

        val sheetScroll = rememberScrollState()
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .nanamiDragScroll(sheetScroll, Orientation.Vertical)
                .verticalScroll(sheetScroll)
                .padding(horizontal = 18.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp)
        ) {
            if (session.settingsSourcesFirst) {
                sourcesBlock()
            }

            // 1. Playback (1:1 Mobile Parity)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Playback", color = CrunchyOrange, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)

                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                        val sel = abs(playbackSpeed - spd) < 0.03f
                        val label = "${spd.toString().removeSuffix(".0")}×"
                        SheetChoiceTile(label = label, selected = sel, modifier = Modifier.weight(1f)) {
                            scope.launch { controller.prefs.setPlaybackSpeed(spd) }
                            controller.mpv.setSpeed(spd.toDouble())
                        }
                    }
                }

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("FIT" to "Fit Screen", "CROP" to "Crop / Zoom", "STRETCH" to "Stretch").forEach { (mode, label) ->
                        val sel = session.videoFitMode == mode
                        SheetChoiceTile(label = label, selected = sel, softSelected = true, modifier = Modifier.weight(1f)) {
                            controller.setVideoFitMode(mode)
                        }
                    }
                }

                GlassFeatureRow(
                    label = "Autoplay next episode",
                    subtitle = "Starts the next episode automatically after finishing",
                    checked = autoplayNext,
                    onCheckedChange = { scope.launch { controller.prefs.setAutoplayNextEpisode(it) } }
                )

                GlassFeatureRow(
                    label = "Skip intros automatically",
                    subtitle = "Jump past openings automatically using AniSkip timestamps",
                    checked = autoSkipIntro,
                    onCheckedChange = { scope.launch { controller.prefs.setAutoSkipIntro(it) } }
                )

                GlassFeatureRow(
                    label = "Persistent bottom progress bar",
                    subtitle = "Shows a slim elapsed ratio line at the bottom when controls are hidden",
                    checked = persistentBar,
                    onCheckedChange = { scope.launch { controller.prefs.setPersistentDurationLine(it) } }
                )
            }

            HorizontalDivider(color = CrunchyBorder)

            // 2. Audio Track (1:1 Mobile Parity)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Audio Track", color = CrunchyOrange, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)
                if (mpvState.audioTracks.size > 1) {
                    mpvState.audioTracks.forEach { track ->
                        SheetOptionRow(track.displayLabel, track.selected) {
                            controller.mpv.selectAudioTrack(track.id)
                            onClose()
                        }
                    }
                } else {
                    val modes = if (session.isOfflineFile) {
                        listOf(session.activeAudioMode to if (session.activeAudioMode == "DUB") "Dubbed Audio" else "Japanese (Original Audio)")
                    } else if (session.playback.media.hasEnglishDub || session.streams.any { it.audioType == "DUB" || it.audioType == "DUAL_AUDIO" }) {
                        listOf("SUB" to "Japanese (Sub)", "DUB" to "English Dub")
                    } else {
                        listOf("SUB" to "Japanese (Original Audio)")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        modes.forEach { (mode, label) ->
                            val sel = session.activeAudioMode.equals(mode, ignoreCase = true)
                            SheetChoiceTile(label = label, selected = sel, softSelected = true, modifier = Modifier.weight(1f)) {
                                if (!sel) controller.switchAudioMode(mode)
                                onClose()
                            }
                        }
                    }
                }
            }

            HorizontalDivider(color = CrunchyBorder)

            // 3. Subtitles (Exact Mobile Parity: Black fill + Size + Delay + Tracks + Online!)
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Subtitles", color = CrunchyOrange, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold)

                GlassFeatureRow(
                    label = "Black fill behind subtitles",
                    subtitle = "Adds Crunchyroll-style dark background box behind subtitle lines",
                    checked = subtitleBlackFill,
                    onCheckedChange = { scope.launch { controller.prefs.setSubtitleBlackFill(it) } }
                )

                Text("Subtitle size", color = MaruTextStrong, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    listOf("SMALL" to "Small", "MEDIUM" to "Normal", "LARGE" to "Large", "EXTRA_LARGE" to "XL").forEach { (key, label) ->
                        SheetChoiceTile(label = label, selected = subtitleSize == key, modifier = Modifier.weight(1f)) {
                            scope.launch { controller.prefs.setSubtitleSize(key) }
                        }
                    }
                }

                Text(
                    text = String.format(Locale.US, "Subtitle sync delay: %+.1fs", session.subtitleDelaySec),
                    color = MaruTextStrong,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    SheetChoiceTile(label = "-0.2s", selected = false, modifier = Modifier.weight(1f)) { controller.setSubtitleDelay(-0.2) }
                    SheetChoiceTile(label = "Reset", selected = false, modifier = Modifier.weight(1f)) { controller.setSubtitleDelay(-session.subtitleDelaySec) }
                    SheetChoiceTile(label = "+0.2s", selected = false, modifier = Modifier.weight(1f)) { controller.setSubtitleDelay(0.2) }
                }

                SheetOptionRow("Subtitles Off", mpvState.subTracks.none { it.selected }) {
                    controller.mpv.selectSubtitleTrack(null)
                    onClose()
                }
                mpvState.subTracks.forEach { t ->
                    SheetOptionRow(t.displayLabel, t.selected) {
                        controller.mpv.selectSubtitleTrack(t.id)
                        onClose()
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    Text("Online Subtitles", color = CrunchyTeal, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                    TextButton(
                        onClick = { controller.fetchExternalSubtitles(autoAttach = false) },
                        enabled = !session.loadingExternalSubs,
                        modifier = Modifier.nanamiFocusHighlight(CrunchyTeal, cornerRadius = 6.dp, focusedScale = 1f)
                    ) {
                        Text(if (session.loadingExternalSubs) "Searching..." else "Search", color = CrunchyTeal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
                if (session.externalSubtitles.isEmpty()) {
                    Text("Search online subtitles if this episode has no embedded track.", color = MaruTextMuted, fontSize = 11.5.sp)
                } else {
                    session.externalSubtitles.take(10).forEach { ext ->
                        SheetOptionRow("${ext.langName} (${ext.format})", false) {
                            controller.attachExternalSubtitle(ext)
                            onClose()
                        }
                    }
                }
            }

            if (!session.settingsSourcesFirst && !session.isOfflineFile) {
                HorizontalDivider(color = CrunchyBorder)
                sourcesBlock()
            }
        }
    }
}

@Composable
private fun SheetChoiceTile(
    label: String,
    selected: Boolean,
    softSelected: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val bg = when {
        selected && softSelected -> CrunchyOrange.copy(alpha = 0.20f)
        selected -> CrunchyOrange
        else -> CrunchyCardBg
    }
    val fg = when {
        selected && softSelected -> CrunchyOrange
        selected -> Color.Black
        else -> Color.White
    }
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = bg,
        border = BorderStroke(1.dp, if (selected) CrunchyOrange else CrunchyBorder),
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .nanamiFocusHighlight(if (selected && !softSelected) Color.White else CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1f)
            .clickable(onClick = onClick)
    ) {
        Box(modifier = Modifier.padding(vertical = 9.dp, horizontal = 6.dp), contentAlignment = Alignment.Center) {
            Text(text = label, color = fg, fontSize = 12.sp, fontWeight = FontWeight.Bold, maxLines = 1, softWrap = false)
        }
    }
}

@Composable
private fun SheetOptionRow(label: String, selected: Boolean, subtitle: String? = null, onClick: () -> Unit) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (selected) CrunchyOrange.copy(alpha = 0.20f) else CrunchyCardBg,
        border = BorderStroke(1.dp, if (selected) CrunchyOrange else CrunchyBorder),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp, focusedScale = 1.012f)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(label, color = if (selected) CrunchyOrange else Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                if (!subtitle.isNullOrBlank()) {
                    Text(subtitle, color = MaruTextMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (selected) {
                Spacer(Modifier.width(8.dp))
                Icon(Icons.Filled.Check, contentDescription = "Selected", tint = CrunchyOrange, modifier = Modifier.size(18.dp))
            }
        }
    }
}

@Composable
fun FloatingMiniplayerCard(
    controller: DesktopPlaybackController,
    session: WatchSessionState,
    modifier: Modifier = Modifier
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    val frac = if (mpvState.durationSec > 0.0) (mpvState.positionSec / mpvState.durationSec).toFloat().coerceIn(0f, 1f) else 0f

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = Color(0xF5111319),
        border = BorderStroke(1.dp, CrunchyBorder),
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
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp, focusedScale = 1.01f)
                        .clickable { controller.expand() },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    MpvVideoSurface(
                        frame = frame,
                        videoFitMode = "CROP",
                        onViewportChanged = { _, _ -> controller.mpv.setRenderTargetSize(480, 270) },
                        modifier = Modifier.width(120.dp).fillMaxHeight()
                    )
                    Column(modifier = Modifier.weight(1f).padding(end = 4.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(session.playback.media.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("E${session.currentEpisode.episodeNumber} • ${session.currentEpisode.title}", color = MaruTextMuted, fontSize = 11.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(
                    onClick = { controller.mpv.togglePlayPause() },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                ) {
                    if (mpvState.loaded && mpvState.buffering && !mpvState.paused) {
                        CircularProgressIndicator(color = CrunchyOrange, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = "Play / Pause", tint = Color.White)
                    }
                }
                IconButton(
                    onClick = { controller.closeSession() },
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                ) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = MaruTextMuted)
                }
            }
            Box(
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.5.dp).background(Color(0xFF262934))
            ) {
                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(CrunchyOrange))
            }
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PipPlayerContent(
    controller: DesktopPlaybackController,
    session: WatchSessionState,
    getWindowBounds: () -> Rectangle = { Rectangle(0, 0, 480, 270) },
    onMoveWindow: (Int, Int) -> Unit = { _, _ -> },
    onResizeWindow: (Int, Int) -> Unit = { _, _ -> }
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
        MpvVideoSurface(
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
                Text(
                    text = "${session.playback.media.title} • E${session.currentEpisode.episodeNumber}",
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
                    color = CrunchyOrange,
                    modifier = Modifier.align(Alignment.Center).size(46.dp).clickable { controller.mpv.togglePlayPause() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause, contentDescription = "Play / Pause", tint = Color.Black, modifier = Modifier.size(28.dp))
                    }
                }
            }
        }

        // Bottom-Right Diagonal Resize Grip (16:9 locked smooth resize, always grabs cleanly!)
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

internal fun formatClockSec(sec: Double): String {
    val total = sec.coerceAtLeast(0.0).toLong()
    val h = total / 3600L
    val m = (total % 3600L) / 60L
    val s = total % 60L
    return if (h > 0L) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}
