package io.maru.movies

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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import java.util.Locale

/**
 * YouTube-style Portrait Watch Info Sheet for Nanami Movies.
 * Displays movie/series info, quick controls, expandable synopsis & cast,
 * and a season/episode switcher directly underneath the 16:9 video player.
 */
@Composable
internal fun MoviesWatchInfoSheet(
    title: MovieTitle,
    episode: MovieEpisode?,
    catalog: MoviesCatalog?,
    sourceBadgeLabel: String,
    isSaved: Boolean,
    onToggleSaved: (() -> Unit)?,
    hasNextEpisode: Boolean,
    onNextEpisode: (() -> Unit)?,
    onSelectEpisode: ((MovieEpisode) -> Unit)?,
    onOpenSettings: () -> Unit,
    onMinimize: () -> Unit,
    onEnterPip: (() -> Unit)?,
    onEnterFullscreen: () -> Unit,
    onOpenTitleDetail: ((MovieTitle) -> Unit)?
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

    val episodeSubtitle = remember(episode, hydratedTitle) {
        if (episode != null) {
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

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(NetflixBlack)
            .navigationBarsPadding(),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // 1. Title, Episode & Metadata Badges
        item(key = "header") {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    hydratedTitle.rating?.takeIf { it > 0.0 }?.let { score ->
                        MovieWatchMetaChip(
                            text = "★ ${String.format(Locale.US, "%.1f", score)}",
                            accent = NetflixGold
                        )
                    }
                    hydratedTitle.year?.takeIf(String::isNotBlank)?.let { yr ->
                        MovieWatchMetaChip(text = yr)
                    }
                    hydratedTitle.runtime?.takeIf(String::isNotBlank)?.let { rt ->
                        MovieWatchMetaChip(text = rt)
                    }
                    hydratedTitle.certification?.takeIf(String::isNotBlank)?.let { cert ->
                        MovieWatchMetaChip(text = cert)
                    }
                    MovieWatchMetaChip(text = sourceBadgeLabel, accent = Color.White)
                }
            }
        }

        // 2. Quick Action Pills
        item(key = "actions") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MovieWatchActionPill(
                    icon = Icons.Default.Fullscreen,
                    label = "Fullscreen",
                    highlighted = true,
                    onClick = onEnterFullscreen
                )
                if (onToggleSaved != null) {
                    MovieWatchActionPill(
                        icon = if (isSaved) Icons.Default.Check else Icons.Default.Add,
                        label = if (isSaved) "In My List" else "My List",
                        onClick = onToggleSaved
                    )
                }
                if (hasNextEpisode && onNextEpisode != null) {
                    MovieWatchActionPill(
                        icon = Icons.Default.SkipNext,
                        label = "Next Ep",
                        onClick = onNextEpisode
                    )
                }
                MovieWatchActionPill(
                    icon = Icons.Default.Tune,
                    label = "Sources",
                    onClick = onOpenSettings
                )
                MovieWatchActionPill(
                    icon = Icons.Default.KeyboardArrowDown,
                    label = "Miniplayer",
                    onClick = onMinimize
                )
                if (onEnterPip != null) {
                    MovieWatchActionPill(
                        icon = Icons.Default.PictureInPictureAlt,
                        label = "PiP",
                        onClick = onEnterPip
                    )
                }
                if (onOpenTitleDetail != null) {
                    MovieWatchActionPill(
                        icon = Icons.Default.Info,
                        label = "Title Page",
                        onClick = { onOpenTitleDetail(hydratedTitle) }
                    )
                }
            }
        }

        // 3. Overview, Genres & Cast Card
        val overview = episode?.overview?.takeIf(String::isNotBlank) ?: hydratedTitle.overview.orEmpty()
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

        // 4. TV Series Episodes List with Season Switcher
        if (hydratedTitle.kind == MovieKind.SERIES && availableEpisodes.isNotEmpty() && onSelectEpisode != null) {
            item(key = "episodes_header") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Episodes (${seasonEpisodes.size})",
                            color = Color.White,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        Text(
                            text = "Drag video down to browse",
                            color = NetflixTextMuted,
                            fontSize = 11.5.sp
                        )
                    }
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

            items(seasonEpisodes, key = { "movie_watch_ep_${it.id}" }) { ep ->
                val isCurrent = episode?.id == ep.id
                Surface(
                    onClick = { if (!isCurrent) onSelectEpisode(ep) },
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
                        verticalAlignment = Alignment.CenterVertically
                    ) {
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
        } else {
            item(key = "browse_hint") {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = NetflixSurface,
                    border = BorderStroke(1.dp, NetflixBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = null,
                            tint = NetflixRed,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "Drag the video down to switch to a floating miniplayer while browsing Nanami Movies.",
                            color = NetflixTextMuted,
                            fontSize = 12.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MovieWatchMetaChip(text: String, accent: Color = Color(0xFFD0D3DC)) {
    Surface(
        shape = RoundedCornerShape(4.dp),
        color = NetflixCardBg,
        border = BorderStroke(1.dp, NetflixBorder)
    ) {
        Text(
            text = text,
            color = accent,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
        )
    }
}

@Composable
private fun MovieWatchActionPill(
    icon: ImageVector,
    label: String,
    highlighted: Boolean = false,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(20.dp),
        color = if (highlighted) NetflixRed else NetflixCardBg,
        border = BorderStroke(1.dp, if (highlighted) NetflixRed else NetflixBorder)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = label,
                color = Color.White,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold
            )
        }
    }
}
