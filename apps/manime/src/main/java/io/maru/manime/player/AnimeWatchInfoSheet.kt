package io.maru.manime.player

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.extensions.AniSkipInterval
import io.maru.manime.extensions.CrunchyEpisodeMeta
import io.maru.manime.torrent.OfflineVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

/**
 * Clean Portrait Watch Layout displayed directly underneath the 16:9 video player.
 * Top pinned deck holds the interactive seekbar and playback transport controls (so zero controls
 * ever cover the portrait video frame), followed by a calm, uncrowded scrollable info & episode list.
 */
@Composable
internal fun AnimeWatchInfoSheet(
    media: AnimeMedia,
    episodeNum: Int,
    episodeTitle: String,
    episodes: List<CrunchyEpisodeMeta>,
    qualityBadge: String,
    isOffline: Boolean,
    position: LongState,
    buffered: LongState,
    duration: LongState,
    isSeekable: Boolean,
    isPlaying: Boolean,
    isBuffering: Boolean,
    skipIntervals: List<AniSkipInterval>,
    activeSkipInterval: AniSkipInterval?,
    autoPlayCountdown: Int?,
    hasPrevEpisode: Boolean,
    hasNextEpisode: Boolean,
    onScrub: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onJumpBy: (Long) -> Unit,
    onTogglePlayPause: () -> Unit,
    onCancelAutoPlay: () -> Unit,
    onSwitchEpisode: (Int) -> Unit,
    onOpenSettings: () -> Unit,
    onMinimize: () -> Unit,
    onClipClick: (() -> Unit)?,
    onEnterPip: (() -> Unit)?,
    onEnterFullscreen: () -> Unit,
    onOpenSeriesDetail: (() -> Unit)?
) {
    val context = LocalContext.current
    var detailedMedia by remember(media.mediaId) { mutableStateOf(media) }
    var resolvedEpisodes by remember(media.mediaId, episodes) { mutableStateOf(episodes) }
    var expandSynopsis by remember(media.mediaId) { mutableStateOf(false) }

    LaunchedEffect(media.mediaId, isOffline) {
        val offlineSnap = withContext(Dispatchers.IO) { OfflineVault.getSeriesMetadata(context, media.mediaId) }
        if (offlineSnap != null) {
            detailedMedia = detailedMedia.copy(
                description = detailedMedia.description?.takeIf { it.isNotBlank() } ?: offlineSnap.media.description,
                genres = detailedMedia.genres.ifEmpty { offlineSnap.media.genres },
                averageScore = detailedMedia.averageScore ?: offlineSnap.media.averageScore,
                format = detailedMedia.format ?: offlineSnap.media.format,
                season = detailedMedia.season ?: offlineSnap.media.season,
                seasonYear = detailedMedia.seasonYear ?: offlineSnap.media.seasonYear,
                status = detailedMedia.status ?: offlineSnap.media.status,
                episodes = detailedMedia.episodes ?: offlineSnap.media.episodes
            )
            if (resolvedEpisodes.isEmpty() && offlineSnap.episodes.isNotEmpty()) {
                resolvedEpisodes = offlineSnap.episodes
            }
        }
        if (!isOffline && (detailedMedia.description.isNullOrBlank() || detailedMedia.genres.isEmpty())) {
            try {
                val remote = withContext(Dispatchers.IO) { AniListClient.getMediaDetail(media.mediaId) }
                detailedMedia = remote.copy(
                    progress = maxOf(detailedMedia.progress, remote.progress),
                    listStatus = detailedMedia.listStatus ?: remote.listStatus
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    val cleanSynopsis = remember(detailedMedia.description) {
        detailedMedia.description
            ?.takeIf { it.isNotBlank() }
            ?.let { raw ->
                Jsoup.parse(raw.replace("<br>", "\n", ignoreCase = true).replace("<br/>", "\n", ignoreCase = true)).text()
                    .trim()
            }
            .orEmpty()
    }

    val displayEpisodes = remember(resolvedEpisodes, detailedMedia.episodes, detailedMedia.latestAiredEpisode, episodeNum) {
        if (resolvedEpisodes.isNotEmpty()) {
            resolvedEpisodes
        } else {
            val total = detailedMedia.latestAiredEpisode ?: detailedMedia.episodes ?: episodeNum
            if (total > 1) {
                (1..total.coerceAtMost(200)).map { n ->
                    CrunchyEpisodeMeta(
                        episodeNumber = n,
                        title = "Episode $n",
                        thumbnail = detailedMedia.bannerUrl ?: detailedMedia.coverUrl
                    )
                }
            } else {
                emptyList()
            }
        }
    }

    val epDisplayTitle = if (episodeTitle.isBlank() || episodeTitle.equals("Episode $episodeNum", true)) {
        "Episode $episodeNum"
    } else {
        "Episode $episodeNum · $episodeTitle"
    }

    val metaSummary = remember(detailedMedia, qualityBadge, isOffline) {
        buildList {
            if (detailedMedia.averageScore != null && detailedMedia.averageScore!! > 0) {
                add("★ ${String.format(java.util.Locale.US, "%.1f", detailedMedia.averageScore!! / 10.0)}")
            }
            detailedMedia.format?.takeIf { it.isNotBlank() }?.let { add(it.replace("_", " ")) }
            val seasonLabel = listOfNotNull(
                detailedMedia.season?.lowercase()?.replaceFirstChar { it.uppercase() },
                detailedMedia.seasonYear?.toString()
            ).joinToString(" ")
            if (seasonLabel.isNotBlank()) add(seasonLabel)
            add(if (isOffline) "Offline · $qualityBadge" else qualityBadge)
            add(detailedMedia.contentAdvisory.ageRating)
        }.joinToString("  ·  ")
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
    ) {
        // 1. Pinned Portrait Playback Control Deck (directly beneath the 16:9 video, zero overlay clutter!)
        Surface(
            color = CrunchySurface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                PlayerTimeline(
                    position = position,
                    buffered = buffered,
                    duration = duration,
                    isSeekable = isSeekable,
                    label = qualityBadge,
                    skipIntervals = skipIntervals,
                    onScrub = onScrub,
                    onSeek = onSeek,
                    isFullscreen = false,
                    onToggleFullscreen = onEnterFullscreen,
                    compact = true,
                    showQualityBadge = false
                )

                // Clean, Spacious Transport Row: Minimize | [Prev] -10s Play/Pause +10s [Next] | Settings
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(
                        onClick = onMinimize,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Minimize to miniplayer",
                            tint = Color(0xFFD0D3DC),
                            modifier = Modifier.size(24.dp)
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (hasPrevEpisode) {
                            PlayerTransportButton(
                                icon = Icons.Default.SkipPrevious,
                                label = "Previous episode",
                                onClick = { onSwitchEpisode(episodeNum - 1) },
                                compact = true
                            )
                        }
                        PlayerTransportButton(
                            icon = Icons.Default.Replay10,
                            label = "Rewind 10 seconds",
                            onClick = { onJumpBy(-10_000L) },
                            enabled = isSeekable,
                            compact = true
                        )
                        PlayerTransportButton(
                            icon = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            label = if (isPlaying) "Pause" else "Play",
                            onClick = onTogglePlayPause,
                            primary = true,
                            compact = true
                        )
                        PlayerTransportButton(
                            icon = Icons.Default.Forward10,
                            label = "Forward 10 seconds",
                            onClick = { onJumpBy(10_000L) },
                            enabled = isSeekable,
                            compact = true
                        )
                        if (hasNextEpisode) {
                            PlayerTransportButton(
                                icon = Icons.Default.SkipNext,
                                label = "Next episode",
                                onClick = { onSwitchEpisode(episodeNum + 1) },
                                compact = true
                            )
                        }
                    }

                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Tune,
                            contentDescription = "Playback settings",
                            tint = Color(0xFFD0D3DC),
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }

                // Contextual banner ONLY when Up Next or Skip Intro is active
                if (autoPlayCountdown != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        PlayerUpNext(
                            episodeNum = episodeNum + 1,
                            seconds = autoPlayCountdown,
                            onPlay = { onSwitchEpisode(episodeNum + 1) },
                            onDismiss = onCancelAutoPlay
                        )
                    }
                } else if (activeSkipInterval != null && isSeekable && !isBuffering) {
                    val skipLabel = if (activeSkipInterval.skipType.equals("ed", true)) "Skip ending" else "Skip intro"
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        CrunchySkipButton(
                            label = skipLabel,
                            onClick = { onSeek((activeSkipInterval.endTimeSeconds * 1000).toLong()) }
                        )
                    }
                }
            }
        }
        HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

        // 2. Calm, Uncrowded Scrollable Info & Episodes Area
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item(key = "header") {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text(
                        text = detailedMedia.title,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = epDisplayTitle,
                        color = CrunchyOrange,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (metaSummary.isNotBlank()) {
                        Text(
                            text = metaSummary,
                            color = MaruTextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Quiet secondary tools row (+85s OP skip + Clip, PiP, Series Page)
            if (isSeekable || onClipClick != null || onEnterPip != null || onOpenSeriesDetail != null) {
                item(key = "secondary_tools") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isSeekable) {
                            WatchQuietAction(
                                icon = Icons.Default.FastForward,
                                label = "+85s",
                                onClick = { onJumpBy(85_000L) }
                            )
                        }
                        if (onClipClick != null) {
                            WatchQuietAction(
                                icon = Icons.Default.ContentCut,
                                label = "Clip",
                                onClick = onClipClick
                            )
                        }
                        if (onEnterPip != null) {
                            WatchQuietAction(
                                icon = Icons.Default.PictureInPictureAlt,
                                label = "PiP",
                                onClick = onEnterPip
                            )
                        }
                        if (onOpenSeriesDetail != null) {
                            WatchQuietAction(
                                icon = Icons.Default.Info,
                                label = "Series",
                                onClick = onOpenSeriesDetail
                            )
                        }
                    }
                }
            }

            // Expandable Synopsis + Genres Card
            if (cleanSynopsis.isNotBlank() || detailedMedia.genres.isNotEmpty()) {
                item(key = "synopsis") {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = CrunchySurface,
                        border = BorderStroke(1.dp, CrunchyBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandSynopsis = !expandSynopsis }
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (detailedMedia.genres.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    detailedMedia.genres.take(6).forEach { genre ->
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = CrunchyCardBg,
                                            border = BorderStroke(1.dp, CrunchyBorder)
                                        ) {
                                            Text(
                                                text = genre,
                                                color = Color(0xFFD9DCE6),
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                            )
                                        }
                                    }
                                }
                            }
                            if (cleanSynopsis.isNotBlank()) {
                                Text(
                                    text = cleanSynopsis,
                                    color = Color(0xFFD4D7E2),
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    maxLines = if (expandSynopsis) Int.MAX_VALUE else 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (expandSynopsis) "Show less" else "Show more",
                                    color = CrunchyOrange,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // Episodes List
            if (displayEpisodes.size > 1) {
                item(key = "episodes_header") {
                    Text(
                        text = "Episodes (${displayEpisodes.size})",
                        color = Color.White,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }

                items(displayEpisodes, key = { "watch_ep_${it.episodeNumber}" }) { ep ->
                    val isCurrent = ep.episodeNumber == episodeNum
                    val isWatched = ep.episodeNumber <= detailedMedia.progress
                    Surface(
                        onClick = { if (!isCurrent) onSwitchEpisode(ep.episodeNumber) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isCurrent) CrunchyOrange.copy(alpha = 0.14f) else CrunchySurface,
                        border = BorderStroke(1.dp, if (isCurrent) CrunchyOrange else CrunchyBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(106.dp)
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(CrunchyCardBg),
                                contentAlignment = Alignment.Center
                            ) {
                                CrossfadeImage(
                                    model = ep.thumbnail ?: detailedMedia.bannerUrl ?: detailedMedia.coverUrl,
                                    contentDescription = ep.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(4.dp)
                                        .background(Color(0xCC0B0C0F), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 5.dp, vertical = 2.dp)
                                ) {
                                    Text(
                                        text = "E${ep.episodeNumber}",
                                        color = if (isCurrent) CrunchyOrange else Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold
                                    )
                                }
                                if (isCurrent) {
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = CrunchyOrange,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(4.dp)
                                    ) {
                                        Text(
                                            text = "NOW",
                                            color = Color.Black,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Black,
                                            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                Text(
                                    text = if (ep.title.isBlank() || ep.title.equals("Episode ${ep.episodeNumber}", true)) {
                                        "Episode ${ep.episodeNumber}"
                                    } else {
                                        "${ep.episodeNumber}. ${ep.title}"
                                    },
                                    color = if (isCurrent) CrunchyOrange else Color.White,
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val metaText = listOfNotNull(
                                    ep.durationMinutes?.let { "${it}m" },
                                    ep.airDate?.takeIf { it.isNotBlank() },
                                    if (isWatched) "Watched" else null
                                ).joinToString(" · ")
                                if (metaText.isNotBlank()) {
                                    Text(
                                        text = metaText,
                                        color = if (isWatched) CrunchyTeal else MaruTextMuted,
                                        fontSize = 11.5.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }

                            if (isCurrent) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = "Now playing",
                                    tint = CrunchyOrange,
                                    modifier = Modifier.size(20.dp)
                                )
                            } else if (isWatched) {
                                Icon(
                                    imageVector = Icons.Default.CheckCircle,
                                    contentDescription = "Watched",
                                    tint = CrunchyTeal,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WatchQuietAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = CrunchySurface,
        border = BorderStroke(1.dp, CrunchyBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color(0xFFD6DAE6),
                modifier = Modifier.size(15.dp)
            )
            Text(
                text = label,
                color = Color(0xFFE6E9F2),
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold
            )
        }
    }
}
