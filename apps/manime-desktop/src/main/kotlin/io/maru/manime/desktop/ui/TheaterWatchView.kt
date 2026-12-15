package io.maru.manime.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.onPointerEvent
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
import io.maru.manime.desktop.NanamiDesktopController
import io.maru.manime.desktop.WatchSessionState
import io.maru.manime.desktop.engine.*
import io.maru.manime.extensions.CrunchyEpisodeMeta
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Live libmpv Compose Canvas: renders double-buffered Skia frames directly inside Compose with
 * exact Fit/Crop aspect scaling and zero Win32 HWND z-order/airspace bugs.
 */
@Composable
fun MpvVideoSurface(
    frame: RenderedVideoFrame?,
    aspectCrop: Boolean,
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
            // Reference frameNumber directly inside Canvas draw scope so every double-buffered swap repaints!
            val seq = frame.frameNumber
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (seq < 0L) return@Canvas
                val imgW = frame.width.toFloat().coerceAtLeast(1f)
                val imgH = frame.height.toFloat().coerceAtLeast(1f)
                val boxW = size.width
                val boxH = size.height
                if (boxW <= 1f || boxH <= 1f) return@Canvas

                val scale = if (aspectCrop) maxOf(boxW / imgW, boxH / imgH) else min(boxW / imgW, boxH / imgH)
                val dstW = (imgW * scale).roundToInt().coerceAtLeast(1)
                val dstH = (imgH * scale).roundToInt().coerceAtLeast(1)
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
 * Exact 1:1 Tauri Widescreen Theater Watch View rendered natively in Compose Multiplatform.
 * Works identically on Desktop (with optional Phone-Simulated Fullscreen Rail) and Tablets/TV!
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun TheaterWatchView(
    controller: NanamiDesktopController,
    session: WatchSessionState,
    brandIcon: ImageBitmap?,
    showDesktopPhoneDock: Boolean,
    onSystemVolumeUp: () -> Unit,
    onSystemVolumeDown: () -> Unit
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    val streamStatus by controller.streamStatus.collectAsState()
    val prefs by controller.prefs.collectAsState()
    val downloads by controller.downloads.collectAsState()

    val currentDownload = remember(downloads, session.media.mediaId, session.currentEpisode.episodeNumber) {
        downloads.firstOrNull { it.mediaId == session.media.mediaId && it.episodeNumber == session.currentEpisode.episodeNumber }
    }
    val completedByEp = remember(downloads, session.media.mediaId) {
        downloads.filter { it.mediaId == session.media.mediaId && it.isCompleted }.mapTo(mutableSetOf()) { it.episodeNumber }
    }

    var fullscreenControlsVisible by remember { mutableStateOf(true) }
    var lastFullscreenPointerAt by remember { mutableStateOf(System.currentTimeMillis()) }
    var showRemainingTime by remember { mutableStateOf(false) }

    // Auto-hide fullscreen controls after 3 seconds of mouse inactivity
    LaunchedEffect(session.isFullscreen, lastFullscreenPointerAt, mpvState.paused, session.settingsSheetOpen) {
        if (!session.isFullscreen) {
            fullscreenControlsVisible = true
            return@LaunchedEffect
        }
        fullscreenControlsVisible = true
        if (!mpvState.paused && !session.settingsSheetOpen) {
            delay(3_000L)
            fullscreenControlsVisible = false
        }
    }

    val isLoadingStage = !mpvState.loaded && (session.resolvingStreams || streamStatus.isBuffering || (mpvState.buffering && session.resolveError == null && mpvState.error == null))
    val activeError = session.resolveError ?: mpvState.error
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
        // MAIN VIDEO + CONTROL DECK COLUMN
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
                .onPointerEvent(PointerEventType.Move) {
                    if (session.isFullscreen) {
                        lastFullscreenPointerAt = System.currentTimeMillis()
                        fullscreenControlsVisible = true
                    }
                }
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                // VIDEO STAGE
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .background(Color.Black)
                        .pointerInput(session.isFullscreen) {
                            detectTapGestures(
                                onTap = {
                                    if (session.isFullscreen) {
                                        lastFullscreenPointerAt = System.currentTimeMillis()
                                        fullscreenControlsVisible = !fullscreenControlsVisible
                                    } else if (mpvState.loaded) {
                                        controller.mpv.togglePlayPause()
                                    }
                                },
                                onDoubleTap = { controller.toggleFullscreen() }
                            )
                        }
                        .onPointerEvent(PointerEventType.Scroll) { ev ->
                            val dy = ev.changes.firstOrNull()?.scrollDelta?.y ?: 0f
                            if (dy != 0f) {
                                val nextVol = (mpvState.volume + if (dy < 0f) 5 else -5).coerceIn(0, 150)
                                DesktopStore.update { it.copy(volume = nextVol, muted = false) }
                                controller.mpv.setMuted(false)
                                controller.mpv.setVolume(nextVol)
                            }
                        }
                ) {
                    MpvVideoSurface(
                        frame = frame,
                        aspectCrop = session.aspectCrop,
                        onViewportChanged = { w, h -> controller.mpv.setRenderTargetSize(w, h) },
                        modifier = Modifier.fillMaxSize()
                    )

                    // Opening Content Advisory Strip (auto-fades after 6s)
                    androidx.compose.animation.AnimatedVisibility(
                        visible = session.showAdvisory && session.advisory != null && mpvState.loaded,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.TopStart)
                            .padding(start = if (session.isFullscreen && showDesktopPhoneDock) 94.dp else 20.dp, top = 20.dp)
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

                    // Active AniSkip Skip Opening / Ending floating pill
                    androidx.compose.animation.AnimatedVisibility(
                        visible = activeSkip != null && mpvState.loaded && !session.clipStudioOpen,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 22.dp, bottom = if (session.isFullscreen && fullscreenControlsVisible) 110.dp else 22.dp)
                    ) {
                        activeSkip?.let { skip ->
                            Button(
                                onClick = { controller.mpv.seekAbsolute(skip.endTimeSeconds) },
                                shape = RoundedCornerShape(999.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                                elevation = ButtonDefaults.buttonElevation(defaultElevation = 8.dp)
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

                    // Initial Loading / Prebuffer OR Error Overlay (ZERO duplicate speed labels!)
                    if (isLoadingStage || activeError != null) {
                        Box(
                            modifier = Modifier.fillMaxSize().background(Color(0xC8050608)),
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
                                            onClick = {
                                                controller.startEpisodePlayback(
                                                    session.media, session.episodes, session.currentEpisode, session.mappings, session.dubSchedule
                                                )
                                            },
                                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                                        ) { Text("Retry", fontWeight = FontWeight.ExtraBold) }
                                        OutlinedButton(
                                            onClick = { controller.toggleSettingsSheet() },
                                            border = BorderStroke(1.dp, CrunchyBorder)
                                        ) { Text("Choose Source", color = Color.White, fontWeight = FontWeight.Bold) }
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

                    // FULLSCREEN OVERLAYS: Translucent Phone Dock + Floating Controls OR Single Thin 2.5dp Bar!
                    if (session.isFullscreen) {
                        if (showDesktopPhoneDock) {
                            FullscreenPhoneDockOverlay(
                                visible = fullscreenControlsVisible,
                                brandIcon = brandIcon,
                                onVolumeUp = onSystemVolumeUp,
                                onVolumeDown = onSystemVolumeDown,
                                onBack = { controller.navigateBack() },
                                onPip = { controller.togglePip() },
                                onExitFullscreen = { controller.toggleFullscreen() },
                                modifier = Modifier.align(Alignment.CenterStart)
                            )
                        }

                        // Single thin 2.5dp progress bar ONLY when fullscreen controls are hidden (zero double bars!)
                        if (!fullscreenControlsVisible && !session.clipStudioOpen && mpvState.durationSec > 0.0) {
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

                        // Floating Control Deck in Fullscreen
                        androidx.compose.animation.AnimatedVisibility(
                            visible = fullscreenControlsVisible && !session.clipStudioOpen,
                            enter = fadeIn(),
                            exit = fadeOut(),
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .padding(start = if (showDesktopPhoneDock) 78.dp else 0.dp)
                        ) {
                            PlayerControlDeck(
                                controller = controller,
                                session = session,
                                mpvState = mpvState,
                                currentDownload = currentDownload,
                                hasPrevEp = hasPrevEp,
                                hasNextEp = hasNextEp,
                                showRemainingTime = showRemainingTime,
                                onToggleRemainingTime = { showRemainingTime = !showRemainingTime },
                                isFullscreenOverlay = true
                            )
                        }
                    }
                }

                // WINDOWED MODE: Docked Control Deck OR Docked Clip Studio directly beneath live video!
                if (!session.isFullscreen) {
                    if (session.clipStudioOpen) {
                        DockedClipStudio(
                            controller = controller,
                            session = session,
                            mpvState = mpvState,
                            onClose = { controller.toggleClipStudio() }
                        )
                    } else {
                        PlayerControlDeck(
                            controller = controller,
                            session = session,
                            mpvState = mpvState,
                            currentDownload = currentDownload,
                            hasPrevEp = hasPrevEp,
                            hasNextEp = hasNextEp,
                            showRemainingTime = showRemainingTime,
                            onToggleRemainingTime = { showRemainingTime = !showRemainingTime },
                            isFullscreenOverlay = false
                        )
                    }
                }
            }

            // UNIFIED RIGHT-SIDE 360dp SLIDE-IN PLAYBACK SETTINGS SHEET
            androidx.compose.animation.AnimatedVisibility(
                visible = session.settingsSheetOpen,
                enter = slideInHorizontally(initialOffsetX = { it }) + fadeIn(),
                exit = slideOutHorizontally(targetOffsetX = { it }) + fadeOut(),
                modifier = Modifier.align(Alignment.CenterEnd)
            ) {
                PlaybackSettingsSheet(
                    controller = controller,
                    session = session,
                    mpvState = mpvState,
                    onClose = { controller.toggleSettingsSheet() }
                )
            }
        }

        // COLLAPSIBLE 360dp RIGHT WATCH DRAWER (Exact Tauri Widescreen Theater Layout!)
        if (!session.isFullscreen && prefs.drawerOpen) {
            WatchEpisodeDrawer(
                controller = controller,
                session = session,
                completedByEp = completedByEp,
                prefersDub = prefs.preferredAudio == "DUB"
            )
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
private fun PlayerControlDeck(
    controller: NanamiDesktopController,
    session: WatchSessionState,
    mpvState: MpvPlaybackState,
    currentDownload: DesktopOfflineEpisode?,
    hasPrevEp: Boolean,
    hasNextEp: Boolean,
    showRemainingTime: Boolean,
    onToggleRemainingTime: () -> Unit,
    isFullscreenOverlay: Boolean
) {
    val prefs by controller.prefs.collectAsState()
    val duration = mpvState.durationSec.coerceAtLeast(0.0)
    val position = mpvState.positionSec.coerceIn(0.0, duration.coerceAtLeast(0.0))
    val buffered = mpvState.bufferedSec.coerceIn(position, duration.coerceAtLeast(position))

    var hoverFraction by remember { mutableStateOf<Float?>(null) }
    var barWidthPx by remember { mutableStateOf(1f) }

    val deckBg = if (isFullscreenOverlay) {
        Brush.verticalGradient(listOf(Color.Transparent, Color(0xD80A0C12), Color(0xF50A0C12)))
    } else {
        Brush.verticalGradient(listOf(Color(0xF50F1118), Color(0xFF0F1118)))
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(deckBg)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (isFullscreenOverlay) {
            Text(
                text = "${session.media.title} • Episode ${session.currentEpisode.episodeNumber}: ${session.currentEpisode.title}",
                color = Color.White,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // INTERACTIVE SEEKBAR WITH BUFFERED FILL, ANISKIP GOLD SEGMENTS & HOVER TIME BUBBLE
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(26.dp)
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
                },
            contentAlignment = Alignment.CenterStart
        ) {
            val progFrac = if (duration > 0.0) (position / duration).toFloat().coerceIn(0f, 1f) else 0f
            val bufFrac = if (duration > 0.0) (buffered / duration).toFloat().coerceIn(progFrac, 1f) else 0f

            // Track background + buffered + AniSkip gold OP/ED segments + orange progress
            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
            ) {
                drawRect(color = Color.White.copy(alpha = 0.18f))
                if (bufFrac > 0f) {
                    drawRect(
                        color = Color.White.copy(alpha = 0.34f),
                        size = size.copy(width = size.width * bufFrac)
                    )
                }
                if (duration > 0.0) {
                    session.skipIntervals.forEach { seg ->
                        val startX = (seg.startTimeSeconds / duration).toFloat().coerceIn(0f, 1f) * size.width
                        val endX = (seg.endTimeSeconds / duration).toFloat().coerceIn(0f, 1f) * size.width
                        if (endX > startX) {
                            drawRect(
                                color = CrunchyGold.copy(alpha = 0.85f),
                                topLeft = androidx.compose.ui.geometry.Offset(startX, 0f),
                                size = size.copy(width = endX - startX)
                            )
                        }
                    }
                }
                if (progFrac > 0f) {
                    drawRect(
                        color = CrunchyOrange,
                        size = size.copy(width = size.width * progFrac)
                    )
                }
            }

            // Hover timestamp preview chip
            val hf = hoverFraction
            if (hf != null && duration > 0.0) {
                Surface(
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0xE8171A23),
                    border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .offset { IntOffset(((barWidthPx * hf) - 26f).roundToInt().coerceIn(0, (barWidthPx - 54f).roundToInt().coerceAtLeast(0)), -26) }
                ) {
                    Text(
                        text = formatClockSec(duration * hf),
                        color = Color.White,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }
        }

        // TRANSPORT ROW (Exact Tauri + Android parity!)
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            // Left transport cluster
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DeckIconButton(Icons.Filled.KeyboardArrowDown, "Minimize to Miniplayer (Esc)") {
                    controller.minimizePlayer()
                }
                if (hasPrevEp) {
                    DeckIconButton(Icons.Filled.SkipPrevious, "Previous Episode (Shift+P)") {
                        controller.playPreviousEpisode()
                    }
                }
                DeckIconButton(Icons.Filled.Replay10, "Back 10s (J / Left)") {
                    controller.mpv.seekRelative(-10.0)
                }

                // Primary Orange Play/Pause Circle (Spinner ONLY on mid-playback rebuffer when loaded!)
                val showPlaySpinner = mpvState.loaded && mpvState.buffering && !mpvState.paused
                Surface(
                    shape = CircleShape,
                    color = CrunchyOrange,
                    modifier = Modifier
                        .size(44.dp)
                        .clickable { controller.mpv.togglePlayPause() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (showPlaySpinner) {
                            CircularProgressIndicator(
                                color = Color.Black,
                                strokeWidth = 2.5.dp,
                                modifier = Modifier.size(22.dp)
                            )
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

                DeckIconButton(Icons.Filled.Forward10, "Forward 10s (L / Right)") {
                    controller.mpv.seekRelative(10.0)
                }
                if (hasNextEp) {
                    DeckIconButton(Icons.Filled.SkipNext, "Next Episode (Shift+N)") {
                        controller.playNextEpisode()
                    }
                }

                // Clickable elapsed / total <-> remaining time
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
                        .clickable(onClick = onToggleRemainingTime)
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                )

                // Mute + Volume Slider (0..150%)
                DeckIconButton(
                    icon = if (mpvState.muted || mpvState.volume == 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    tooltip = "Mute (M)"
                ) {
                    val nextMute = !mpvState.muted
                    DesktopStore.update { it.copy(muted = nextMute) }
                    controller.mpv.setMuted(nextMute)
                }
                Slider(
                    value = mpvState.volume.toFloat(),
                    onValueChange = { v ->
                        val iv = v.roundToInt()
                        DesktopStore.update { it.copy(volume = iv, muted = false) }
                        controller.mpv.setMuted(false)
                        controller.mpv.setVolume(iv)
                    },
                    valueRange = 0f..150f,
                    colors = SliderDefaults.colors(
                        thumbColor = CrunchyOrange,
                        activeTrackColor = CrunchyOrange,
                        inactiveTrackColor = Color.White.copy(alpha = 0.2f)
                    ),
                    modifier = Modifier.width(86.dp).height(24.dp)
                )
            }

            // Right utility cluster (+85s OP, Settings, Watch Drawer, Clip Studio, PiP, Fullscreen, Close)
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                // Always-available +85s OP Skip Pill (fades cleanly with media controls!)
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = Color.White.copy(alpha = 0.10f),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    modifier = Modifier.clickable { controller.mpv.seekRelative(85.0) }
                ) {
                    Text(
                        text = "+85s",
                        color = Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                    )
                }

                DeckIconButton(
                    icon = Icons.Filled.Settings,
                    tooltip = "Playback Settings",
                    active = session.settingsSheetOpen
                ) { controller.toggleSettingsSheet() }

                if (!session.isFullscreen) {
                    DeckIconButton(
                        icon = Icons.Filled.ViewSidebar,
                        tooltip = "Episodes & Info",
                        active = prefs.drawerOpen
                    ) { DesktopStore.update { it.copy(drawerOpen = !it.drawerOpen) } }

                    DeckIconButton(
                        icon = Icons.Filled.ContentCut,
                        tooltip = "Clip Studio",
                        active = session.clipStudioOpen
                    ) { controller.toggleClipStudio() }
                }

                DeckIconButton(Icons.Filled.PictureInPictureAlt, "Picture-in-Picture") {
                    controller.togglePip()
                }
                DeckIconButton(
                    icon = if (session.isFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Fullscreen,
                    tooltip = "Fullscreen (F)"
                ) { controller.toggleFullscreen() }

                DeckIconButton(Icons.Filled.Close, "Close Player") {
                    controller.closeWatchSession()
                }
            }
        }

        // BELOW-CONTROLS SLOW-BUFFERING "DOWNLOAD INSTEAD" -> "PLAY OFFLINE COPY" BAR!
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
                        text = "Offline copy finished downloading — switch for instant zero-buffer playback!",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { controller.switchToOfflineCopyNow() },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyTeal, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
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
                            "Downloading offline copy (${currentDownload.progressPercent}%) • You'll be able to switch once ready"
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
                            onClick = { controller.promoteCurrentStreamToDownload() },
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) { Text("Download Instead", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp) }
                    }
                    OutlinedButton(
                        onClick = { controller.toggleSettingsSheet() },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, CrunchyBorder),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                    ) { Text("Source", color = Color.White, fontSize = 12.sp) }
                    IconButton(onClick = { controller.dismissSlowBufferingBar() }, modifier = Modifier.size(28.dp)) {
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
            .background(bg)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = tooltip,
            tint = if (active) CrunchyOrange else Color.White,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun WatchEpisodeDrawer(
    controller: NanamiDesktopController,
    session: WatchSessionState,
    completedByEp: Set<Int>,
    prefersDub: Boolean
) {
    Column(
        modifier = Modifier
            .width(360.dp)
            .fillMaxHeight()
            .background(Color(0xFF0B0D13))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.06f)))
    ) {
        // Series header card
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CrunchyCardBg.copy(alpha = 0.7f))
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = session.media.title,
                color = Color.White,
                fontSize = 15.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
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
                    onClick = { controller.openSeriesDetail(session.media) },
                    shape = RoundedCornerShape(999.dp),
                    border = BorderStroke(1.dp, CrunchyBorder),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                    modifier = Modifier.height(30.dp)
                ) { Text("Series Page", color = Color.White, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                if (!session.isOfflineFile) {
                    OutlinedButton(
                        onClick = { controller.promoteCurrentStreamToDownload() },
                        shape = RoundedCornerShape(999.dp),
                        border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.5f)),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(30.dp)
                    ) { Text("Download Ep", color = CrunchyTeal, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth(),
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
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isCurrent) CrunchyOrange.copy(alpha = 0.14f) else Color.Transparent)
                        .border(1.dp, if (isCurrent) CrunchyOrange.copy(alpha = 0.6f) else Color.Transparent, RoundedCornerShape(10.dp))
                        .clickable {
                            if (!isCurrent) {
                                controller.playEpisodeWithDubCheck(
                                    session.media, session.episodes, ep, session.mappings, session.dubSchedule
                                )
                            }
                        }
                        .padding(8.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .width(104.dp)
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(7.dp))
                            .background(CrunchyCardBg)
                    ) {
                        CrossfadeImage(
                            model = ep.thumbnail ?: session.media.bannerUrl ?: session.media.coverUrl,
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
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                            ep.durationMinutes?.let { Text("${it}m", color = MaruTextMuted, fontSize = 11.sp) }
                            if (ep.episodeNumber <= session.media.progress) {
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

@Composable
private fun PlaybackSettingsSheet(
    controller: NanamiDesktopController,
    session: WatchSessionState,
    mpvState: MpvPlaybackState,
    onClose: () -> Unit
) {
    var sheetTab by remember { mutableStateOf("TRACKS") } // TRACKS | SOURCES | STYLE
    var rememberSeries by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .width(360.dp)
            .fillMaxHeight()
            .background(Color(0xF5101219))
            .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)))
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text("Playback Settings", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.ExtraBold)
            IconButton(onClick = onClose) { Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White) }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChipBox("Audio & Subs", sheetTab == "TRACKS") { sheetTab = "TRACKS" }
            FilterChipBox("Sources (${session.streams.size})", sheetTab == "SOURCES", teal = true) { sheetTab = "SOURCES" }
            FilterChipBox("Speed & View", sheetTab == "STYLE") { sheetTab = "STYLE" }
        }

        HorizontalDivider(color = CrunchyBorder)

        Column(
            modifier = Modifier.weight(1f).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            when (sheetTab) {
                "TRACKS" -> {
                    Text("Audio Tracks", color = CrunchyOrange, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                    if (mpvState.audioTracks.isEmpty()) {
                        Text("Default audio track active", color = MaruTextMuted, fontSize = 12.sp)
                    } else {
                        mpvState.audioTracks.forEach { t ->
                            SheetOptionRow(t.displayLabel, t.selected) { controller.mpv.selectAudioTrack(t.id) }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text("Subtitles (Embedded & Loaded)", color = CrunchyOrange, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                    val noSubSelected = mpvState.subTracks.none { it.selected }
                    SheetOptionRow("Off", noSubSelected) { controller.mpv.selectSubtitleTrack(null) }
                    mpvState.subTracks.forEach { t ->
                        SheetOptionRow(t.displayLabel, t.selected) { controller.mpv.selectSubtitleTrack(t.id) }
                    }

                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                        Text("External Subtitles", color = CrunchyTeal, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                        TextButton(
                            onClick = { controller.fetchExternalSubtitles(autoAttach = false) },
                            enabled = !session.loadingExternalSubs
                        ) {
                            Text(if (session.loadingExternalSubs) "Searching..." else "Fetch Subtitles", color = CrunchyTeal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                    if (session.externalSubtitles.isEmpty()) {
                        Text(
                            "Fetch OpenSubtitles v3+ & Hstream adult tracks for unsubbed streams.",
                            color = MaruTextMuted,
                            fontSize = 11.5.sp
                        )
                    } else {
                        session.externalSubtitles.forEach { ext ->
                            SheetOptionRow("${ext.langName} [${ext.format}]", false) {
                                controller.attachExternalSubtitle(ext)
                            }
                        }
                    }
                }

                "SOURCES" -> {
                    GlassFeatureRow(
                        label = "Remember chosen source for series",
                        checked = rememberSeries,
                        onCheckedChange = { rememberSeries = it }
                    )
                    if (session.streams.isEmpty()) {
                        Text("No alternate streams loaded.", color = MaruTextMuted, fontSize = 12.5.sp)
                    } else {
                        session.streams.forEach { st ->
                            val selected = session.selectedStream?.url == st.url && session.selectedStream?.fileIdx == st.fileIdx
                            val label = listOfNotNull(
                                st.sourceName,
                                st.seeders?.let { "$it peers" },
                                if (!st.isTorrent) "Direct" else "Torrent"
                            ).joinToString(" • ")
                            SheetOptionRow(label, selected, subtitle = st.filename) {
                                controller.selectStreamSource(st, rememberForSeries = rememberSeries)
                            }
                        }
                    }
                }

                "STYLE" -> {
                    Text("Playback Speed", color = CrunchyOrange, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(0.75, 1.0, 1.25, 1.5, 2.0).forEach { sp ->
                            FilterChipBox("${sp}x", kotlin.math.abs(mpvState.speed - sp) < 0.05) {
                                DesktopStore.update { it.copy(defaultSpeed = sp) }
                                controller.mpv.setSpeed(sp)
                            }
                        }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text("Video Aspect Ratio", color = CrunchyOrange, fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChipBox("Fit (Original)", !session.aspectCrop) { if (session.aspectCrop) controller.toggleAspectCrop() }
                        FilterChipBox("Zoom (Fill)", session.aspectCrop, teal = true) { if (!session.aspectCrop) controller.toggleAspectCrop() }
                    }

                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = String.format(Locale.US, "Subtitle Sync Delay: %+.1fs", session.subtitleDelaySec),
                        color = CrunchyOrange,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { controller.setSubtitleDelay(-0.2) }) { Text("-0.2s", color = Color.White) }
                        OutlinedButton(onClick = { controller.setSubtitleDelay(-session.subtitleDelaySec) }) { Text("Reset", color = MaruTextMuted) }
                        OutlinedButton(onClick = { controller.setSubtitleDelay(0.2) }) { Text("+0.2s", color = Color.White) }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetOptionRow(
    label: String,
    selected: Boolean,
    subtitle: String? = null,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (selected) CrunchyOrange.copy(alpha = 0.16f) else CrunchyCardBg,
        border = BorderStroke(1.dp, if (selected) CrunchyOrange else CrunchyBorder),
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(label, color = if (selected) CrunchyOrange else Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = MaruTextMuted, fontSize = 11.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * 1:1 Android & Tauri Docked Clip Studio directly beneath the live video!
 * Exports social-media-compatible yuv420p MP4 clips with optional burned-in subtitles.
 */
@Composable
private fun DockedClipStudio(
    controller: NanamiDesktopController,
    session: WatchSessionState,
    mpvState: MpvPlaybackState,
    onClose: () -> Unit
) {
    val duration = mpvState.durationSec.coerceAtLeast(30.0)
    var startSec by remember(session.currentEpisode.episodeNumber) {
        mutableStateOf((mpvState.positionSec - 5.0).coerceIn(0.0, (duration - 5.0).coerceAtLeast(0.0)))
    }
    var endSec by remember(session.currentEpisode.episodeNumber) {
        mutableStateOf((startSec + 15.0).coerceAtMost(duration))
    }
    var burnSubs by remember { mutableStateOf(true) }
    var exporting by remember { mutableStateOf(false) }
    var exportPct by remember { mutableStateOf(0) }
    var savedFile by remember { mutableStateOf<File?>(null) }
    val scope = rememberCoroutineScope()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(Color(0xFF101218))
            .border(BorderStroke(1.dp, CrunchyBorder))
            .padding(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Icon(Icons.Filled.ContentCut, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                Text("Clip Studio", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                Surface(shape = RoundedCornerShape(4.dp), color = CrunchyTeal.copy(alpha = 0.18f), border = BorderStroke(1.dp, CrunchyTeal)) {
                    Text(
                        text = "${formatClockSec(startSec)} -> ${formatClockSec(endSec)} (${(endSec - startSec).roundToInt()}s)",
                        color = CrunchyTeal,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
            }
            IconButton(onClick = onClose, modifier = Modifier.size(30.dp)) {
                Icon(Icons.Filled.Close, contentDescription = "Close Clip Studio", tint = Color.White)
            }
        }

        RangeSlider(
            value = startSec.toFloat()..endSec.toFloat(),
            onValueChange = { range ->
                val s = range.start.toDouble()
                val e = range.endInclusive.toDouble().coerceAtLeast(s + 1.0)
                startSec = s
                endSec = e.coerceAtMost(duration)
            },
            valueRange = 0f..duration.toFloat(),
            colors = SliderDefaults.colors(thumbColor = CrunchyOrange, activeTrackColor = CrunchyOrange)
        )

        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { startSec = (startSec - 1.0).coerceAtLeast(0.0) }) { Text("Start -1s", color = Color.White, fontSize = 11.5.sp) }
            OutlinedButton(onClick = { startSec = (startSec + 1.0).coerceAtMost(endSec - 1.0) }) { Text("Start +1s", color = Color.White, fontSize = 11.5.sp) }
            OutlinedButton(onClick = { endSec = (endSec - 1.0).coerceAtLeast(startSec + 1.0) }) { Text("End -1s", color = Color.White, fontSize = 11.5.sp) }
            OutlinedButton(onClick = { endSec = (endSec + 1.0).coerceAtMost(duration) }) { Text("End +1s", color = Color.White, fontSize = 11.5.sp) }
            OutlinedButton(onClick = {
                controller.mpv.seekAbsolute(startSec)
                controller.mpv.setPaused(false)
            }) { Text("Preview", color = CrunchyTeal, fontSize = 11.5.sp, fontWeight = FontWeight.Bold) }
            FilterChipBox(if (burnSubs) "Burn Subs: ON" else "Burn Subs: OFF", burnSubs, teal = true) { burnSubs = !burnSubs }
            Spacer(Modifier.weight(1f))
            Button(
                onClick = {
                    val safeName = session.media.title.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(36)
                    val out = File(DesktopStore.clipsDir(), "${safeName}_E${session.currentEpisode.episodeNumber}_${System.currentTimeMillis()}.mp4")
                    val activeSubId = if (burnSubs) mpvState.subTracks.firstOrNull { it.selected }?.id else null
                    exporting = true
                    exportPct = 5
                    savedFile = null
                    scope.launch {
                        val res = controller.mpv.exportClip(out, startSec, endSec, activeSubId) { pct -> exportPct = pct }
                        exporting = false
                        res.onSuccess { file ->
                            savedFile = file
                            controller.showToast("Clip saved: ${file.name}")
                        }.onFailure { err ->
                            controller.showToast("Clip export failed: ${err.message}")
                        }
                    }
                },
                enabled = !exporting,
                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
            ) { Text(if (exporting) "Exporting $exportPct%..." else "Export MP4 (yuv420p)", fontWeight = FontWeight.ExtraBold) }
        }

        if (exporting) {
            LinearProgressIndicator(
                progress = { exportPct / 100f },
                color = CrunchyOrange,
                trackColor = CrunchyCardBg,
                modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
            )
        }
        savedFile?.let { file ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(8.dp))
                    .background(CrunchyTeal.copy(alpha = 0.14f))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Saved ${file.name}", color = CrunchyTeal, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                TextButton(onClick = { DesktopPlatform.revealInExplorer(file) }) {
                    Text("Open in Explorer", color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                }
            }
        }
    }
}

/**
 * Floating Bottom-Right 420dp x 68dp Miniplayer with live libmpv thumbnail, Play/Pause spinner,
 * and flush bottom orange progress bar!
 */
@Composable
fun FloatingMiniplayerCard(
    controller: NanamiDesktopController,
    session: WatchSessionState,
    modifier: Modifier = Modifier
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    val frac = if (mpvState.durationSec > 0.0) (mpvState.positionSec / mpvState.durationSec).toFloat().coerceIn(0f, 1f) else 0f

    Surface(
        shape = RoundedCornerShape(14.dp),
        color = Color(0xF5131620),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        shadowElevation = 20.dp,
        modifier = modifier.width(420.dp).height(70.dp)
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .clickable { controller.expandMiniplayer() }
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                MpvVideoSurface(
                    frame = frame,
                    aspectCrop = true,
                    onViewportChanged = { _, _ -> controller.mpv.setRenderTargetSize(480, 270) },
                    modifier = Modifier.width(120.dp).fillMaxHeight()
                )
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(session.media.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "E${session.currentEpisode.episodeNumber} • ${session.currentEpisode.title}",
                        color = MaruTextMuted,
                        fontSize = 11.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(onClick = { controller.mpv.togglePlayPause() }) {
                    if (mpvState.loaded && mpvState.buffering && !mpvState.paused) {
                        CircularProgressIndicator(color = CrunchyOrange, strokeWidth = 2.dp, modifier = Modifier.size(18.dp))
                    } else {
                        Icon(
                            imageVector = if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = "Play / Pause",
                            tint = Color.White
                        )
                    }
                }
                IconButton(onClick = { controller.closeWatchSession() }) {
                    Icon(Icons.Filled.Close, contentDescription = "Close", tint = MaruTextMuted)
                }
            }

            // Flush bottom progress bar
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(2.5.dp)
                    .background(Color(0xFF262934))
            ) {
                Box(Modifier.fillMaxWidth(frac).fillMaxHeight().background(CrunchyOrange))
            }
        }
    }
}

/**
 * Native Compose Borderless Always-On-Top Picture-in-Picture content sharing the live libmpv frame.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun PipPlayerContent(
    controller: NanamiDesktopController,
    session: WatchSessionState
) {
    val mpvState by controller.mpvState.collectAsState()
    val frame by controller.videoFrame.collectAsState()
    var hovered by remember { mutableStateOf(false) }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onPointerEvent(PointerEventType.Enter) { hovered = true }
            .onPointerEvent(PointerEventType.Exit) { hovered = false }
            .clickable { controller.mpv.togglePlayPause() }
    ) {
        MpvVideoSurface(
            frame = frame,
            aspectCrop = false,
            onViewportChanged = { w, h -> controller.mpv.setRenderTargetSize(w.coerceAtMost(960), h.coerceAtMost(540)) },
            modifier = Modifier.fillMaxSize()
        )
        AnimatedVisibility(
            visible = hovered || mpvState.paused,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize().background(Color(0x66000000))) {
                Text(
                    text = "${session.media.title} • E${session.currentEpisode.episodeNumber}",
                    color = Color.White,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.align(Alignment.TopStart).padding(10.dp)
                )
                Row(
                    modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = { controller.togglePip() }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.OpenInFull, contentDescription = "Return to App", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = { controller.closeWatchSession() }, modifier = Modifier.size(30.dp)) {
                        Icon(Icons.Filled.Close, contentDescription = "Close", tint = Color.White, modifier = Modifier.size(18.dp))
                    }
                }
                Surface(
                    shape = CircleShape,
                    color = CrunchyOrange,
                    modifier = Modifier.align(Alignment.Center).size(46.dp).clickable { controller.mpv.togglePlayPause() }
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (mpvState.paused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                            contentDescription = "Play / Pause",
                            tint = Color.Black,
                            modifier = Modifier.size(28.dp)
                        )
                    }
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
