package io.maru.movies

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import io.maru.manime.player.SNIPPET_MIN_DURATION_MS
import io.maru.manime.player.SnippetExportState
import io.maru.manime.player.SnippetRange
import io.maru.manime.player.applyDurationPreset
import io.maru.manime.player.formatFilenameTimestamp
import io.maru.manime.player.formatSnippetDuration
import io.maru.manime.player.normalizeSnippetRange
import io.maru.manime.player.shiftSnippetWindow
import kotlin.math.abs
import kotlin.math.roundToInt

/** Registered in AndroidManifest.xml so Google Cast SDK powers Downloads-only casting. */
class MoviesCastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID).build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

internal fun buildMovieClipDisplayName(
    title: MovieTitle,
    episode: MovieEpisode?,
    setNumber: Int?,
    startMs: Long,
    endMs: Long,
): String {
    val cleanTitle = title.title
        .replace(Regex("[^A-Za-z0-9]+"), "_")
        .trim('_')
        .take(36)
        .ifBlank { "Movie" }
    val epPart = when {
        episode == null -> null
        setNumber != null -> "S${episode.season.toString().padStart(2, '0')}_Set${setNumber.toString().padStart(2, '0')}"
        else -> "S${episode.season.toString().padStart(2, '0')}E${episode.episode.toString().padStart(2, '0')}"
    }
    val startTag = formatFilenameTimestamp(startMs)
    val endTag = formatFilenameTimestamp(endMs)
    return if (epPart != null) {
        "NanamiMovies_${cleanTitle}_${epPart}_${startTag}-${endTag}.mp4"
    } else {
        "NanamiMovies_${cleanTitle}_${startTag}-${endTag}.mp4"
    }
}

private enum class MovieClipDragHandle { NONE, START, END, WINDOW }

private val MOVIE_CLIP_PRESETS_SEC = listOf(5, 10, 15, 30, 60)

/**
 * Docked bottom Clip Studio overlay operating directly over the live ExoPlayer
 * (exact parity with Nanami Anime's SnippetClipOverlay, themed in Netflix OLED Crimson).
 */
@Composable
internal fun MoviesDockedClipOverlay(
    durationMs: Long,
    currentPositionMs: Long,
    range: SnippetRange,
    isPreviewPlaying: Boolean,
    controlsCollapsed: Boolean,
    burnSubtitles: Boolean,
    hasExternalSubtitles: Boolean,
    hasEmbeddedSubtitles: Boolean,
    hasCapturedEmbeddedCues: Boolean,
    exportState: SnippetExportState,
    segments: List<MovieSegment>,
    onRangeChange: (SnippetRange, Long) -> Unit,
    onSetStartAtCurrent: () -> Unit,
    onSetEndAtCurrent: () -> Unit,
    onToggleCollapse: () -> Unit,
    onToggleBurnSubtitles: () -> Unit,
    onTogglePreview: () -> Unit,
    onExportClick: () -> Unit,
    onCancelExport: () -> Unit,
    onResetExport: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isExporting = exportState is SnippetExportState.Exporting
    val controlsEnabled = !isExporting && durationMs > 0L

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (controlsCollapsed) {
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.72f to Color.Transparent,
                            1.0f to Color(0xC8050507),
                        ),
                    )
                } else {
                    Brush.verticalGradient(
                        colorStops = arrayOf(
                            0.0f to Color.Transparent,
                            0.52f to Color.Transparent,
                            1.0f to Color(0xDC050507),
                        ),
                    )
                },
            )
            .windowInsetsPadding(WindowInsets.safeDrawing),
    ) {
        // Subtle top-right close badge so video stays unobstructed
        Surface(
            onClick = {
                if (isExporting) onCancelExport()
                onDismiss()
            },
            shape = RoundedCornerShape(20.dp),
            color = Color(0xCC121218),
            border = BorderStroke(1.dp, NetflixBorder),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(10.dp),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close clip editor",
                    tint = Color.White,
                    modifier = Modifier.size(15.dp),
                )
                Text(
                    text = if (isExporting) "Cancel & Close" else "Close",
                    color = Color.White,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }

        // Bottom docked Clip Studio panel
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            shape = RoundedCornerShape(12.dp),
            color = if (controlsCollapsed) Color(0xCC0E0E13) else Color(0xF50E0E13),
            border = BorderStroke(1.dp, NetflixBorder),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = if (controlsCollapsed) 6.dp else 10.dp),
                verticalArrangement = Arrangement.spacedBy(if (controlsCollapsed) 4.dp else 8.dp),
            ) {
                // Header row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Row(
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCut,
                            contentDescription = null,
                            tint = NetflixRed,
                            modifier = Modifier.size(16.dp),
                        )
                        if (!controlsCollapsed) {
                            Text(
                                text = "Clip Studio",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = "${movieTime(range.startMs)} → ${movieTime(range.endMs)}",
                            color = Color(0xFFE4E6EF),
                            fontWeight = FontWeight.Bold,
                            fontSize = 12.sp,
                            maxLines = 1,
                        )
                        Surface(
                            shape = RoundedCornerShape(4.dp),
                            color = NetflixMatchGreen.copy(alpha = 0.16f),
                            border = BorderStroke(1.dp, NetflixMatchGreen.copy(alpha = 0.65f)),
                        ) {
                            Text(
                                text = formatSnippetDuration(range.durationMs),
                                color = NetflixMatchGreen,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                            )
                        }
                    }

                    Spacer(Modifier.width(6.dp))

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (controlsCollapsed && exportState is SnippetExportState.Idle) {
                            Surface(
                                onClick = { if (controlsEnabled) onTogglePreview() },
                                shape = CircleShape,
                                color = NetflixCardBg,
                                border = BorderStroke(1.dp, NetflixBorder),
                            ) {
                                Icon(
                                    imageVector = if (isPreviewPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (isPreviewPlaying) "Pause preview" else "Preview clip",
                                    tint = Color.White,
                                    modifier = Modifier
                                        .padding(6.dp)
                                        .size(16.dp),
                                )
                            }
                            Surface(
                                onClick = { if (controlsEnabled) onExportClick() },
                                shape = CircleShape,
                                color = NetflixRed,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.SaveAlt,
                                    contentDescription = "Save MP4 to Gallery",
                                    tint = Color.White,
                                    modifier = Modifier
                                        .padding(6.dp)
                                        .size(16.dp),
                                )
                            }
                        }

                        Surface(
                            onClick = onToggleCollapse,
                            shape = RoundedCornerShape(6.dp),
                            color = NetflixCardBg,
                            border = BorderStroke(1.dp, NetflixBorder),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp),
                            ) {
                                Icon(
                                    imageVector = if (controlsCollapsed) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                    contentDescription = if (controlsCollapsed) "Expand controls" else "Hide controls",
                                    tint = Color.White,
                                    modifier = Modifier.size(15.dp),
                                )
                                Text(
                                    text = if (controlsCollapsed) "Expand" else "Hide",
                                    color = Color(0xFFD5D8E2),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.sp,
                                )
                            }
                        }
                    }
                }

                // Dual-handle range seekbar
                MovieClipRangeSeekbar(
                    durationMs = durationMs,
                    currentPositionMs = currentPositionMs,
                    range = range,
                    segments = segments,
                    enabled = controlsEnabled,
                    onRangeChange = onRangeChange,
                )

                if (!controlsCollapsed) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Surface(
                            onClick = { if (controlsEnabled) onSetStartAtCurrent() },
                            shape = RoundedCornerShape(6.dp),
                            color = NetflixRed.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.75f)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            ) {
                                Icon(Icons.Default.FirstPage, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(14.dp))
                                Text("Set Start", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                            }
                        }

                        Surface(
                            onClick = { if (controlsEnabled) onSetEndAtCurrent() },
                            shape = RoundedCornerShape(6.dp),
                            color = NetflixRed.copy(alpha = 0.18f),
                            border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.75f)),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                            ) {
                                Text("Set End", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                                Icon(Icons.Default.LastPage, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(14.dp))
                            }
                        }

                        MovieClipNudgePair(
                            label = "Start",
                            enabled = controlsEnabled,
                            onMinus = {
                                val next = normalizeSnippetRange(range.startMs - 1_000L, range.endMs, durationMs)
                                onRangeChange(next, next.startMs)
                            },
                            onPlus = {
                                val next = normalizeSnippetRange(range.startMs + 1_000L, range.endMs, durationMs)
                                onRangeChange(next, next.startMs)
                            },
                        )

                        MovieClipNudgePair(
                            label = "End",
                            enabled = controlsEnabled,
                            onMinus = {
                                val next = normalizeSnippetRange(range.startMs, range.endMs - 1_000L, durationMs)
                                onRangeChange(next, next.endMs)
                            },
                            onPlus = {
                                val next = normalizeSnippetRange(range.startMs, range.endMs + 1_000L, durationMs)
                                onRangeChange(next, next.endMs)
                            },
                        )

                        val activeSec = (range.durationMs / 1000L).toInt()
                        for (presetSec in MOVIE_CLIP_PRESETS_SEC) {
                            val presetMs = presetSec * 1000L
                            if (presetMs > durationMs && presetSec > 5) continue
                            val isSelected = abs(activeSec - presetSec) == 0
                            Surface(
                                onClick = {
                                    if (controlsEnabled) {
                                        val next = applyDurationPreset(range, presetMs, durationMs)
                                        onRangeChange(next, next.endMs)
                                    }
                                },
                                shape = RoundedCornerShape(6.dp),
                                color = if (isSelected) NetflixRed.copy(alpha = 0.24f) else NetflixCardBg,
                                border = BorderStroke(1.dp, if (isSelected) NetflixRed else NetflixBorder),
                            ) {
                                Text(
                                    text = "${presetSec}s",
                                    color = if (isSelected) Color.White else Color(0xFFD0D4DE),
                                    fontWeight = FontWeight.Bold,
                                    fontSize = 11.5.sp,
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                )
                            }
                        }

                        if (hasExternalSubtitles || hasEmbeddedSubtitles) {
                            Surface(
                                onClick = { if (controlsEnabled) onToggleBurnSubtitles() },
                                shape = RoundedCornerShape(6.dp),
                                color = if (burnSubtitles) NetflixMatchGreen.copy(alpha = 0.18f) else NetflixCardBg,
                                border = BorderStroke(1.dp, if (burnSubtitles) NetflixMatchGreen else NetflixBorder),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Subtitles,
                                        contentDescription = null,
                                        tint = if (burnSubtitles) NetflixMatchGreen else NetflixTextMuted,
                                        modifier = Modifier.size(14.dp),
                                    )
                                    Text(
                                        text = if (burnSubtitles) "Subs: On" else "Subs: Off",
                                        color = if (burnSubtitles) NetflixMatchGreen else NetflixTextMuted,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 11.5.sp,
                                    )
                                }
                            }
                        }
                    }

                    if (burnSubtitles && !hasExternalSubtitles && hasEmbeddedSubtitles && !hasCapturedEmbeddedCues && exportState is SnippetExportState.Idle) {
                        Text(
                            text = "Tip: Tap Preview Clip once to capture embedded subtitles before exporting.",
                            color = NetflixGold,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                if (!controlsCollapsed || exportState !is SnippetExportState.Idle) {
                    when (exportState) {
                        is SnippetExportState.Idle -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                OutlinedButton(
                                    onClick = onTogglePreview,
                                    enabled = controlsEnabled,
                                    border = BorderStroke(1.dp, NetflixBorder),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                ) {
                                    Icon(
                                        imageVector = if (isPreviewPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp),
                                    )
                                    Spacer(Modifier.width(5.dp))
                                    Text(
                                        text = if (isPreviewPlaying) "Pause Loop" else "Preview Clip",
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.5.sp,
                                    )
                                }

                                Button(
                                    onClick = onExportClick,
                                    enabled = controlsEnabled && range.durationMs >= SNIPPET_MIN_DURATION_MS,
                                    colors = ButtonDefaults.buttonColors(
                                        containerColor = NetflixRed,
                                        contentColor = Color.White,
                                    ),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                                    modifier = Modifier.weight(1f),
                                ) {
                                    Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text("Save MP4 to Gallery", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                                }
                            }
                        }

                        is SnippetExportState.Exporting -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(5.dp),
                                ) {
                                    Text(
                                        text = exportState.statusLabel,
                                        color = Color.White,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 12.5.sp,
                                    )
                                    val pct = exportState.progressPercent
                                    if (pct != null) {
                                        LinearProgressIndicator(
                                            progress = { (pct / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(3.dp)),
                                            color = NetflixRed,
                                            trackColor = NetflixBorder,
                                        )
                                    } else {
                                        LinearProgressIndicator(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(5.dp)
                                                .clip(RoundedCornerShape(3.dp)),
                                            color = NetflixRed,
                                            trackColor = NetflixBorder,
                                        )
                                    }
                                }
                                OutlinedButton(
                                    onClick = onCancelExport,
                                    border = BorderStroke(1.dp, NetflixBorder),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("Cancel", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }

                        is SnippetExportState.Saved -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.Default.CheckCircle, contentDescription = null, tint = NetflixMatchGreen, modifier = Modifier.size(22.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text("Saved MP4 to Gallery!", color = NetflixMatchGreen, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                                    Text(
                                        text = exportState.galleryPath,
                                        color = Color(0xFFBFC4D0),
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                OutlinedButton(
                                    onClick = onResetExport,
                                    border = BorderStroke(1.dp, NetflixBorder),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                                ) {
                                    Text("Clip Another", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 11.5.sp)
                                }
                                Button(
                                    onClick = onDismiss,
                                    colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("Done", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                }
                            }
                        }

                        is SnippetExportState.Error -> {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(Icons.Default.ErrorOutline, contentDescription = null, tint = Color(0xFFFF6B6B), modifier = Modifier.size(20.dp))
                                Text(
                                    text = exportState.message,
                                    color = Color(0xFFFFB4B4),
                                    fontSize = 11.5.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Button(
                                    onClick = onExportClick,
                                    colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                                    shape = RoundedCornerShape(8.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                ) {
                                    Text("Retry", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MovieClipNudgePair(
    label: String,
    enabled: Boolean,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = NetflixCardBg,
        border = BorderStroke(1.dp, NetflixBorder),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        ) {
            Text(
                text = label,
                color = NetflixTextMuted,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.padding(start = 5.dp, end = 4.dp),
            )
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, onClick = onMinus),
            ) {
                Text("-1s", color = Color.White, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
            }
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .clickable(enabled = enabled, onClick = onPlus),
            ) {
                Text("+1s", color = NetflixRed, fontSize = 10.5.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun MovieClipRangeSeekbar(
    durationMs: Long,
    currentPositionMs: Long,
    range: SnippetRange,
    segments: List<MovieSegment>,
    enabled: Boolean,
    onRangeChange: (SnippetRange, Long) -> Unit,
) {
    val density = LocalDensity.current
    val horizontalInsetPx = with(density) { 14.dp.toPx() }
    val handleHitRadiusPx = with(density) { 26.dp.toPx() }

    var barWidthPx by remember { mutableIntStateOf(0) }
    var bubbleWidthPx by remember { mutableIntStateOf(0) }
    var activeHandle by remember { mutableStateOf(MovieClipDragHandle.NONE) }
    var dragBubbleTimeMs by remember { mutableLongStateOf(0L) }
    var dragBubbleFraction by remember { mutableFloatStateOf(0f) }

    val latestDuration by rememberUpdatedState(durationMs)
    val latestRange by rememberUpdatedState(range)
    val latestOnRangeChange by rememberUpdatedState(onRangeChange)

    val startFraction = if (durationMs > 0L) (range.startMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
    val endFraction = if (durationMs > 0L) (range.endMs.toFloat() / durationMs).coerceIn(startFraction, 1f) else 0f
    val playheadFraction = if (durationMs > 0L) (currentPositionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f

    Box(modifier = Modifier.fillMaxWidth()) {
        AnimatedVisibility(
            visible = activeHandle != MovieClipDragHandle.NONE && barWidthPx > 0 && durationMs > 0L,
            enter = fadeIn(tween(100)) + scaleIn(tween(100), initialScale = 0.88f),
            exit = fadeOut(tween(100)) + scaleOut(tween(100), targetScale = 0.88f),
            modifier = Modifier
                .align(Alignment.TopStart)
                .onSizeChanged { bubbleWidthPx = it.width }
                .offset {
                    val usable = (barWidthPx - horizontalInsetPx * 2f).coerceAtLeast(1f)
                    val x = horizontalInsetPx + usable * dragBubbleFraction
                    val halfBubble = if (bubbleWidthPx > 0) bubbleWidthPx / 2f else with(density) { 38.dp.toPx() }
                    val clampedX = x.coerceIn(halfBubble, (barWidthPx - halfBubble).coerceAtLeast(halfBubble))
                    IntOffset((clampedX - halfBubble).roundToInt(), with(density) { (-28).dp.roundToPx() })
                },
        ) {
            Surface(
                color = Color(0xF2121218),
                shape = RoundedCornerShape(6.dp),
                border = BorderStroke(1.dp, NetflixRed),
            ) {
                Text(
                    text = movieTime(dragBubbleTimeMs),
                    color = Color.White,
                    fontWeight = FontWeight.ExtraBold,
                    fontSize = 11.5.sp,
                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp),
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .onSizeChanged { barWidthPx = it.width }
                .pointerInput(enabled) {
                    if (!enabled) return@pointerInput
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        val dur = latestDuration
                        if (dur <= 0L) return@awaitEachGesture

                        val usable = (size.width - horizontalInsetPx * 2f).coerceAtLeast(1f)
                        fun xToMs(x: Float): Long {
                            val frac = ((x - horizontalInsetPx) / usable).coerceIn(0f, 1f)
                            return (frac * dur).toLong()
                        }

                        val cur = latestRange
                        val startX = horizontalInsetPx + usable * (cur.startMs.toFloat() / dur)
                        val endX = horizontalInsetPx + usable * (cur.endMs.toFloat() / dur)
                        val downX = down.position.x

                        val distStart = abs(downX - startX)
                        val distEnd = abs(downX - endX)

                        val chosen = when {
                            distStart <= handleHitRadiusPx && distStart <= distEnd -> MovieClipDragHandle.START
                            distEnd <= handleHitRadiusPx -> MovieClipDragHandle.END
                            downX in startX..endX -> MovieClipDragHandle.WINDOW
                            distStart < distEnd -> MovieClipDragHandle.START
                            else -> MovieClipDragHandle.END
                        }

                        down.consume()
                        activeHandle = chosen
                        val anchorRange = cur
                        val anchorX = downX

                        fun applyPosition(x: Float) {
                            val currentDur = latestDuration
                            if (currentDur <= 0L) return
                            when (chosen) {
                                MovieClipDragHandle.START -> {
                                    val targetStart = xToMs(x)
                                    val maxStart = (anchorRange.endMs - SNIPPET_MIN_DURATION_MS).coerceAtLeast(0L)
                                    val clampedStart = targetStart.coerceIn(0L, maxStart)
                                    val next = normalizeSnippetRange(clampedStart, anchorRange.endMs, currentDur)
                                    dragBubbleTimeMs = next.startMs
                                    dragBubbleFraction = (next.startMs.toFloat() / currentDur).coerceIn(0f, 1f)
                                    latestOnRangeChange(next, next.startMs)
                                }
                                MovieClipDragHandle.END -> {
                                    val targetEnd = xToMs(x)
                                    val minEnd = (anchorRange.startMs + SNIPPET_MIN_DURATION_MS).coerceAtMost(currentDur)
                                    val clampedEnd = targetEnd.coerceIn(minEnd, currentDur)
                                    val next = normalizeSnippetRange(anchorRange.startMs, clampedEnd, currentDur)
                                    dragBubbleTimeMs = next.endMs
                                    dragBubbleFraction = (next.endMs.toFloat() / currentDur).coerceIn(0f, 1f)
                                    latestOnRangeChange(next, next.endMs)
                                }
                                MovieClipDragHandle.WINDOW -> {
                                    val deltaFrac = (x - anchorX) / usable
                                    val deltaMs = (deltaFrac * currentDur).toLong()
                                    val next = shiftSnippetWindow(anchorRange, deltaMs, currentDur)
                                    dragBubbleTimeMs = next.startMs
                                    dragBubbleFraction = (next.startMs.toFloat() / currentDur).coerceIn(0f, 1f)
                                    latestOnRangeChange(next, next.startMs)
                                }
                                MovieClipDragHandle.NONE -> Unit
                            }
                        }

                        if (chosen != MovieClipDragHandle.WINDOW) {
                            applyPosition(downX)
                        } else {
                            dragBubbleTimeMs = anchorRange.startMs
                            dragBubbleFraction = (anchorRange.startMs.toFloat() / dur).coerceIn(0f, 1f)
                        }

                        var pointerId = down.id
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == pointerId }
                                ?: event.changes.firstOrNull()
                                ?: break
                            pointerId = change.id
                            if (!change.pressed) {
                                if (!change.isConsumed && event.type == PointerEventType.Release) {
                                    change.consume()
                                }
                                break
                            }
                            applyPosition(change.position.x)
                            change.consume()
                        }
                        activeHandle = MovieClipDragHandle.NONE
                    }
                },
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val trackH = 12.dp.toPx()
                val left = horizontalInsetPx
                val right = (size.width - horizontalInsetPx).coerceAtLeast(left + 1f)
                val usableWidth = right - left
                val top = (size.height - trackH) / 2f
                val corner = CornerRadius(trackH / 2f, trackH / 2f)

                drawRoundRect(
                    color = Color(0x36FFFFFF),
                    topLeft = Offset(left, top),
                    size = Size(usableWidth, trackH),
                    cornerRadius = corner,
                )

                if (durationMs > 0L && segments.isNotEmpty()) {
                    for (seg in segments) {
                        val sFrac = (seg.start.toFloat() / durationMs).coerceIn(0f, 1f)
                        val eFrac = (seg.end.toFloat() / durationMs).coerceIn(sFrac, 1f)
                        if (eFrac > sFrac) {
                            drawRoundRect(
                                color = NetflixGold.copy(alpha = 0.55f),
                                topLeft = Offset(left + usableWidth * sFrac, top),
                                size = Size((usableWidth * (eFrac - sFrac)).coerceAtLeast(3f), trackH),
                                cornerRadius = corner,
                            )
                        }
                    }
                }

                val selLeft = left + usableWidth * startFraction
                val selRight = left + usableWidth * endFraction
                val selWidth = (selRight - selLeft).coerceAtLeast(4f)
                val selTop = top - 2.dp.toPx()
                val selHeight = trackH + 4.dp.toPx()

                drawRoundRect(
                    color = NetflixRed.copy(alpha = 0.30f),
                    topLeft = Offset(selLeft, selTop),
                    size = Size(selWidth, selHeight),
                    cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx()),
                )
                val railH = 2.5.dp.toPx()
                drawRect(color = NetflixRed, topLeft = Offset(selLeft, selTop), size = Size(selWidth, railH))
                drawRect(color = NetflixRed, topLeft = Offset(selLeft, selTop + selHeight - railH), size = Size(selWidth, railH))

                val playX = left + usableWidth * playheadFraction
                drawLine(
                    color = Color.White,
                    start = Offset(playX, selTop - 3.dp.toPx()),
                    end = Offset(playX, selTop + selHeight + 3.dp.toPx()),
                    strokeWidth = 2.dp.toPx(),
                )

                val handleW = 10.dp.toPx()
                val handleH = 28.dp.toPx()
                val handleTop = (size.height - handleH) / 2f
                val handleCorner = CornerRadius(5.dp.toPx(), 5.dp.toPx())

                fun drawHandle(cx: Float, isFocused: Boolean) {
                    if (isFocused) {
                        drawRoundRect(
                            color = NetflixRed.copy(alpha = 0.35f),
                            topLeft = Offset(cx - handleW * 0.9f, handleTop - 3.dp.toPx()),
                            size = Size(handleW * 1.8f, handleH + 6.dp.toPx()),
                            cornerRadius = CornerRadius(8.dp.toPx(), 8.dp.toPx()),
                        )
                    }
                    drawRoundRect(
                        color = if (isFocused) Color.White else NetflixRed,
                        topLeft = Offset(cx - handleW / 2f, handleTop),
                        size = Size(handleW, handleH),
                        cornerRadius = handleCorner,
                    )
                    drawLine(
                        color = Color(0xFF0A0A0D),
                        start = Offset(cx, handleTop + 7.dp.toPx()),
                        end = Offset(cx, handleTop + handleH - 7.dp.toPx()),
                        strokeWidth = 1.6.dp.toPx(),
                    )
                }

                drawHandle(selLeft, activeHandle == MovieClipDragHandle.START)
                drawHandle(selRight, activeHandle == MovieClipDragHandle.END)
            }
        }
    }
}
