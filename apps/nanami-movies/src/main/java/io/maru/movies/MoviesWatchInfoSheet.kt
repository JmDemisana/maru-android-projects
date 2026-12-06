package io.maru.movies

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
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
import coil.compose.AsyncImage
import java.util.Locale

/**
 * Clean Portrait Watch Layout for Nanami Movies.
 * Pinned deck directly beneath the 16:9 video holds the interactive seekbar and playback controls
 * (so zero controls ever cover the portrait video frame), followed by a calm scrollable info & episodes sheet.
 */
@Composable
internal fun MoviesWatchInfoSheet(
    title: MovieTitle,
    episode: MovieEpisode?,
    catalog: MoviesCatalog?,
    sourceBadgeLabel: String,
    ui: MoviePlaybackUi,
    segments: List<MovieSegment>,
    skipSegment: MovieSegment?,
    nextCountdown: Int?,
    isSaved: Boolean,
    onToggleSaved: (() -> Unit)?,
    hasPrevEpisode: Boolean,
    hasNextEpisode: Boolean,
    onScrub: (Boolean) -> Unit,
    onSeek: (Long) -> Unit,
    onTogglePlayback: () -> Unit,
    onSkipSegment: (MovieSegment) -> Unit,
    onCancelNext: () -> Unit,
    onPreviousEpisode: (() -> Unit)?,
    onNextEpisode: (() -> Unit)?,
    onSelectEpisode: ((MovieEpisode) -> Unit)?,
    onOpenSettings: () -> Unit,
    onMinimize: () -> Unit,
    onEnterPip: (() -> Unit)?,
    onEnterFullscreen: () -> Unit,
    onOpenTitleDetail: ((MovieTitle) -> Unit)?,
    multiEpisodeCoverage: MultiEpisodeCoverage? = null,
    setNumber: Int? = null,
    nextEpisodeLabel: String? = null,
) {
    var hydratedTitle by remember(title.ref) { mutableStateOf(title) }
    var expandOverview by remember(title.ref) { mutableStateOf(false) }

    LaunchedEffect(title.ref, catalog) {
        if (catalog != null && (hydratedTitle.overview.isNullOrBlank() || (hydratedTitle.kind == MovieKind.SERIES && hydratedTitle.episodes.isEmpty()))) {
            val loaded = attempt { catalog.details(title.kind, title.imdbId) }.getOrNull()
            if (loaded != null) {
                hydratedTitle = loaded
            }
        }
    }

    val context = LocalContext.current
    val availableEpisodes = remember(hydratedTitle.episodes) {
        hydratedTitle.episodes.filter { it.available }
    }
    val seasons = remember(availableEpisodes) {
        availableEpisodes.map(MovieEpisode::season).distinct().sorted()
    }
    var selectedSeason by remember(hydratedTitle.ref, episode?.season) {
        mutableIntStateOf(episode?.season ?: seasons.firstOrNull { it > 0 } ?: seasons.firstOrNull() ?: 1)
    }
    val seasonEpisodes = remember(availableEpisodes, selectedSeason) {
        availableEpisodes.filter { it.season == selectedSeason }.sortedBy { it.episode }
    }
    var seasonGroups by remember(hydratedTitle.imdbId, selectedSeason, seasonEpisodes) {
        val cached = MoviesSeasonPairingResolver.cachedCoverages(hydratedTitle.imdbId, selectedSeason)
        val offline = MoviesSeasonPairingResolver.offlineCoverages(hydratedTitle, selectedSeason, seasonEpisodes)
        val merged = LinkedHashMap(offline).apply { if (cached != null) putAll(cached) }
        mutableStateOf(buildEpisodeCardGroups(seasonEpisodes, merged))
    }
    LaunchedEffect(hydratedTitle.imdbId, selectedSeason, seasonEpisodes.size) {
        if (hydratedTitle.kind != MovieKind.SERIES || seasonEpisodes.size < 2 || selectedSeason <= 0) {
            seasonGroups = seasonEpisodes.map { EpisodeCardGroup(it, listOf(it), null) }
            return@LaunchedEffect
        }
        MoviesSeasonPairingResolver.resolve(
            title = hydratedTitle,
            season = selectedSeason,
            seasonEpisodes = seasonEpisodes,
            context = context,
            onUpdate = { updated -> seasonGroups = updated },
        )
    }

    val episodeSubtitle = remember(episode, hydratedTitle, multiEpisodeCoverage, setNumber) {
        if (multiEpisodeCoverage != null && multiEpisodeCoverage.isRemapped) {
            multiEpisodeCoverage.combinedTitleLabel(setNumber)
        } else if (episode != null && setNumber != null) {
            val epName = episode.title.takeIf { it.isNotBlank() && !it.equals("Episode ${episode.episode}", true) }
            if (epName != null) "Set $setNumber · $epName" else "Set $setNumber"
        } else if (episode != null) {
            val epName = episode.title.takeIf { it.isNotBlank() && !it.equals("Episode ${episode.episode}", true) }
            if (epName != null) "S${episode.season}:E${episode.episode} · $epName"
            else "Season ${episode.season} · Episode ${episode.episode}"
        } else {
            listOfNotNull(
                hydratedTitle.year?.takeIf(String::isNotBlank),
                hydratedTitle.runtime?.takeIf(String::isNotBlank)
            ).joinToString(" · ").ifBlank { "Movie" }
        }
    }

    val metaSummary = remember(hydratedTitle, sourceBadgeLabel) {
        buildList {
            hydratedTitle.rating?.takeIf { it > 0.0 }?.let { score ->
                add("★ ${String.format(Locale.US, "%.1f", score)}")
            }
            hydratedTitle.year?.takeIf(String::isNotBlank)?.let { add(it) }
            hydratedTitle.runtime?.takeIf(String::isNotBlank)?.let { add(it) }
            hydratedTitle.certification?.takeIf(String::isNotBlank)?.let { add(it) }
            if (sourceBadgeLabel.isNotBlank()) add(sourceBadgeLabel)
        }.joinToString("  ·  ")
    }
    val overview = remember(episode, hydratedTitle, multiEpisodeCoverage) {
        if (multiEpisodeCoverage != null && multiEpisodeCoverage.isRemapped) {
            val byNum = hydratedTitle.episodes
                .filter { it.season == multiEpisodeCoverage.season }
                .associateBy { it.episode }
            val combined = multiEpisodeCoverage.episodes.mapNotNull { num ->
                val ep = byNum[num] ?: return@mapNotNull null
                val desc = ep.overview?.takeIf(String::isNotBlank) ?: return@mapNotNull null
                if (multiEpisodeCoverage.episodes.size == 1) desc else "${ep.episode}. ${ep.title}: $desc"
            }.joinToString("\n\n")
            combined.ifBlank { episode?.overview?.takeIf(String::isNotBlank) ?: hydratedTitle.overview.orEmpty() }
        } else {
            episode?.overview?.takeIf(String::isNotBlank) ?: hydratedTitle.overview.orEmpty()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NetflixBlack)
    ) {
        // 1. Pinned Portrait Playback Control Deck (directly beneath the 16:9 video, zero overlay clutter!)
        Surface(
            color = NetflixSurface,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                MoviePlayerTimeline(
                    positionMs = ui.position,
                    bufferedMs = ui.buffered,
                    durationMs = ui.duration,
                    isSeekable = ui.seekable,
                    sourceLabel = sourceBadgeLabel,
                    segments = segments,
                    onScrub = onScrub,
                    onSeek = onSeek,
                    onOpenSources = onOpenSettings,
                    compact = true,
                    isFullscreen = false,
                    onToggleFullscreen = onEnterFullscreen,
                    showSourceBadge = false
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
                        if (hasPrevEpisode && onPreviousEpisode != null) {
                            MovieTransportButton(
                                icon = Icons.Default.SkipPrevious,
                                label = "Previous episode",
                                onClick = onPreviousEpisode,
                                compact = true
                            )
                        }
                        MovieTransportButton(
                            icon = Icons.Default.Replay10,
                            label = "Back 10 seconds",
                            onClick = { onSeek(ui.position - 10_000L) },
                            enabled = ui.seekable,
                            compact = true
                        )
                        MovieTransportButton(
                            icon = if (ui.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            label = if (ui.playing) "Pause" else "Play",
                            onClick = onTogglePlayback,
                            primary = true,
                            compact = true
                        )
                        MovieTransportButton(
                            icon = Icons.Default.Forward10,
                            label = "Forward 10 seconds",
                            onClick = { onSeek(ui.position + 10_000L) },
                            enabled = ui.seekable,
                            compact = true
                        )
                        if (hasNextEpisode && onNextEpisode != null) {
                            MovieTransportButton(
                                icon = Icons.Default.SkipNext,
                                label = "Next episode",
                                onClick = onNextEpisode,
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

                // Contextual banner ONLY when Next Episode or Skip Segment is active
                if (nextCountdown != null && onNextEpisode != null) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        color = Color(0xF2121217),
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, NetflixRed)
                    ) {
                        Row(
                            modifier = Modifier.padding(start = 14.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(nextEpisodeLabel ?: "Next Episode", color = Color.White, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("Starting in ${nextCountdown}s", color = NetflixTextMuted, style = MaterialTheme.typography.labelSmall)
                            }
                            Button(
                                onClick = onNextEpisode,
                                colors = ButtonDefaults.buttonColors(containerColor = NetflixWhite, contentColor = Color.Black),
                                shape = RoundedCornerShape(4.dp),
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                Text("Play Now", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                            }
                            IconButton(onClick = onCancelNext) {
                                Icon(Icons.Default.Close, contentDescription = "Cancel autoplay", tint = Color.White)
                            }
                        }
                    }
                } else if (skipSegment != null && ui.seekable) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 4.dp),
                        contentAlignment = Alignment.CenterEnd
                    ) {
                        Surface(
                            onClick = { onSkipSegment(skipSegment) },
                            shape = RoundedCornerShape(4.dp),
                            color = Color(0xF2FFFFFF)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Icon(Icons.Default.SkipNext, contentDescription = null, tint = Color.Black, modifier = Modifier.size(18.dp))
                                Text(
                                    text = skipSegment.type.action.uppercase(Locale.ROOT),
                                    color = Color.Black,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 12.sp,
                                    letterSpacing = 0.5.sp
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = NetflixBorder, thickness = 1.dp)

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
                        text = hydratedTitle.title,
                        color = Color.White,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.ExtraBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = episodeSubtitle,
                        color = NetflixRed,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (metaSummary.isNotBlank()) {
                        Text(
                            text = metaSummary,
                            color = NetflixTextMuted,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            // Quiet secondary tools row (only non-duplicate utilities: My List, PiP, Title Page)
            if (onToggleSaved != null || onEnterPip != null || onOpenTitleDetail != null) {
                item(key = "secondary_tools") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (onToggleSaved != null) {
                            MovieWatchQuietAction(
                                icon = if (isSaved) Icons.Default.Check else Icons.Default.Add,
                                label = if (isSaved) "In My List" else "My List",
                                onClick = onToggleSaved
                            )
                        }
                        if (onEnterPip != null) {
                            MovieWatchQuietAction(
                                icon = Icons.Default.PictureInPictureAlt,
                                label = "PiP",
                                onClick = onEnterPip
                            )
                        }
                        if (onOpenTitleDetail != null) {
                            MovieWatchQuietAction(
                                icon = Icons.Default.Info,
                                label = "Details",
                                onClick = { onOpenTitleDetail(hydratedTitle) }
                            )
                        }
                    }
                }
            }

            // Overview, Genres & Cast Card
            if (overview.isNotBlank() || hydratedTitle.genres.isNotEmpty() || hydratedTitle.cast.isNotEmpty()) {
                item(key = "overview") {
                    Surface(
                        shape = RoundedCornerShape(10.dp),
                        color = NetflixSurface,
                        border = BorderStroke(1.dp, NetflixBorder),
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { expandOverview = !expandOverview }
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (hydratedTitle.genres.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    hydratedTitle.genres.take(6).forEach { genre ->
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = NetflixCardBg,
                                            border = BorderStroke(1.dp, NetflixBorder)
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
                            if (overview.isNotBlank()) {
                                Text(
                                    text = overview,
                                    color = Color(0xFFD4D7E2),
                                    fontSize = 12.5.sp,
                                    lineHeight = 18.sp,
                                    maxLines = if (expandOverview) Int.MAX_VALUE else 3,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (expandOverview && hydratedTitle.cast.isNotEmpty()) {
                                Text(
                                    text = "Starring: ${hydratedTitle.cast.take(6).joinToString(", ")}",
                                    color = NetflixTextMuted,
                                    fontSize = 11.5.sp,
                                    lineHeight = 16.sp
                                )
                            }
                            if (expandOverview && hydratedTitle.directors.isNotEmpty()) {
                                Text(
                                    text = "Directed by: ${hydratedTitle.directors.take(3).joinToString(", ")}",
                                    color = NetflixTextMuted,
                                    fontSize = 11.5.sp
                                )
                            }
                            if (overview.isNotBlank() || hydratedTitle.cast.isNotEmpty()) {
                                Text(
                                    text = if (expandOverview) "Show less" else "Show more",
                                    color = NetflixRed,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // TV Series Episodes List with Season Switcher
            val inSetSeason = seasonGroups.any { it.isCombined }
            if (hydratedTitle.kind == MovieKind.SERIES && availableEpisodes.isNotEmpty() && onSelectEpisode != null) {
                item(key = "episodes_header") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (inSetSeason) "Sets (${seasonGroups.size})" else "Episodes (${seasonGroups.size})",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (seasons.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                seasons.forEach { seasonNum ->
                                    val isSelected = seasonNum == selectedSeason
                                    Surface(
                                        onClick = { selectedSeason = seasonNum },
                                        shape = RoundedCornerShape(18.dp),
                                        color = if (isSelected) NetflixRed else NetflixCardBg,
                                        border = BorderStroke(1.dp, if (isSelected) NetflixRed else NetflixBorder)
                                    ) {
                                        Text(
                                            text = if (seasonNum == 0) "Specials" else "Season $seasonNum",
                                            color = Color.White,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                itemsIndexed(seasonGroups, key = { _, g -> "movie_watch_ep_${g.id}" }) { groupIdx, group ->
                    val setNum = groupIdx + 1
                    val cardEpisodes = group.episodes.ifEmpty { listOf(group.playEpisode) }
                    val isCombined = cardEpisodes.size >= 2
                    val isCurrent = episode != null && (
                        group.playEpisode.id == episode.id ||
                            (multiEpisodeCoverage != null &&
                                multiEpisodeCoverage.isRemapped &&
                                group.coverage?.season == multiEpisodeCoverage.season &&
                                group.coverage.fileEpisodes == multiEpisodeCoverage.fileEpisodes)
                        )
                    Surface(
                        onClick = { if (!isCurrent) onSelectEpisode(group.playEpisode) },
                        shape = RoundedCornerShape(10.dp),
                        color = if (isCurrent) NetflixRed.copy(alpha = 0.16f) else NetflixSurface,
                        border = BorderStroke(1.dp, if (isCurrent) NetflixRed else NetflixBorder),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(8.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = if (isCombined) Alignment.Top else Alignment.CenterVertically
                        ) {
                            if (isCombined) {
                                Column(
                                    modifier = Modifier.width(106.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    cardEpisodes.forEachIndexed { idx, ep ->
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(16f / 9f)
                                                .clip(RoundedCornerShape(6.dp))
                                                .background(NetflixCardBg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            AsyncImage(
                                                model = ep.thumbnail ?: hydratedTitle.backdrop ?: hydratedTitle.poster,
                                                contentDescription = ep.title,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            Box(
                                                modifier = Modifier
                                                    .align(Alignment.BottomStart)
                                                    .padding(4.dp)
                                                    .background(Color(0xCC0A0A0D), RoundedCornerShape(4.dp))
                                                    .padding(horizontal = 5.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = "E${ep.episode}",
                                                    color = if (isCurrent) NetflixRed else Color.White,
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.ExtraBold
                                                )
                                            }
                                            if (idx == 0 && isCurrent) {
                                                Surface(
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = NetflixRed,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .padding(4.dp)
                                                ) {
                                                    Text(
                                                        text = "NOW",
                                                        color = Color.White,
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.Black,
                                                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Set $setNum (${cardEpisodes.joinToString(", ") { "E${it.episode}" }})",
                                            color = NetflixRed,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier.weight(1f)
                                        )
                                        if (isCurrent) {
                                            Icon(
                                                imageVector = Icons.Default.GraphicEq,
                                                contentDescription = "Now playing",
                                                tint = NetflixRed,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    }
                                    cardEpisodes.forEachIndexed { idx, ep ->
                                        if (idx > 0) {
                                            HorizontalDivider(
                                                color = NetflixBorder,
                                                thickness = 0.75.dp,
                                                modifier = Modifier.padding(vertical = 2.dp)
                                            )
                                        }
                                        Text(
                                            text = if (ep.title.isBlank() || ep.title.equals("Episode ${ep.episode}", true)) {
                                                "Episode ${ep.episode}"
                                            } else {
                                                "${ep.episode}. ${ep.title}"
                                            },
                                            color = if (isCurrent) NetflixRed else Color.White,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        ep.overview?.takeIf(String::isNotBlank)?.let { desc ->
                                            Text(
                                                text = desc,
                                                color = NetflixTextMuted,
                                                fontSize = 11.5.sp,
                                                maxLines = 2,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    }
                                }
                            } else {
                                val ep = cardEpisodes.first()
                                Box(
                                    modifier = Modifier
                                        .width(106.dp)
                                        .aspectRatio(16f / 9f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(NetflixCardBg),
                                    contentAlignment = Alignment.Center
                                ) {
                                    AsyncImage(
                                        model = ep.thumbnail ?: hydratedTitle.backdrop ?: hydratedTitle.poster,
                                        contentDescription = ep.title,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                    Box(
                                        modifier = Modifier
                                            .align(Alignment.BottomStart)
                                            .padding(4.dp)
                                            .background(Color(0xCC0A0A0D), RoundedCornerShape(4.dp))
                                            .padding(horizontal = 5.dp, vertical = 2.dp)
                                    ) {
                                        Text(
                                            text = "E${ep.episode}",
                                            color = if (isCurrent) NetflixRed else Color.White,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                    }
                                    if (isCurrent) {
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = NetflixRed,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .padding(4.dp)
                                        ) {
                                            Text(
                                                text = "NOW",
                                                color = Color.White,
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
                                    if (inSetSeason) {
                                        Text(
                                            text = "Set $setNum (E${ep.episode})",
                                            color = NetflixRed,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                        )
                                    }
                                    Text(
                                        text = if (ep.title.isBlank() || ep.title.equals("Episode ${ep.episode}", true)) {
                                            "Episode ${ep.episode}"
                                        } else {
                                            "${ep.episode}. ${ep.title}"
                                        },
                                        color = if (isCurrent) NetflixRed else Color.White,
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    ep.overview?.takeIf(String::isNotBlank)?.let { desc ->
                                        Text(
                                            text = desc,
                                            color = NetflixTextMuted,
                                            fontSize = 11.5.sp,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                if (isCurrent) {
                                    Icon(
                                        imageVector = Icons.Default.GraphicEq,
                                        contentDescription = "Now playing",
                                        tint = NetflixRed,
                                        modifier = Modifier.size(20.dp)
                                    )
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
private fun MovieWatchQuietAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = NetflixSurface,
        border = BorderStroke(1.dp, NetflixBorder)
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
