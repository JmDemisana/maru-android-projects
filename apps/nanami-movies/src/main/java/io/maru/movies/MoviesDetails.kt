package io.maru.movies

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.SmartDisplay
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.rememberDeviceFormFactor
import java.util.Locale

private enum class DetailsTab(val label: String) {
    EPISODES("Episodes"),
    RELATED("More Like This"),
    CAST("Cast & Details"),
}

@Composable
internal fun MovieDetails(
    preview: MovieTitle,
    catalog: MoviesCatalog,
    library: MovieLibrary,
    saved: Boolean,
    onSave: () -> Unit,
    onBack: () -> Unit,
    onPlay: (MovieTitle, MovieEpisode?) -> Unit,
    modifier: Modifier = Modifier,
    onDownload: ((MovieTitle, List<MovieEpisode?>) -> Unit)? = null,
    onWatched: ((MovieTitle, MovieEpisode?, Boolean) -> Unit)? = null,
    isDownloaded: (MovieTitle, MovieEpisode?) -> Boolean = { _, _ -> false },
    onOpenRelated: ((MovieTitle) -> Unit)? = null,
    hideMature: Boolean = false,
    history: List<WatchProgress>? = null,
    rating: Int = 0,
    onRate: ((MovieTitle, Int) -> Unit)? = null,
    watchStatus: MovieWatchStatus? = null,
    onWatchStatus: ((MovieTitle, MovieWatchStatus?) -> Unit)? = null,
) {
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV
    val relatedCols = if (formFactor == NanamiDeviceFormFactor.PHONE) 3 else 5
    var details by remember(preview.ref) { mutableStateOf<Result<MovieTitle?>?>(null) }
    var retry by remember(preview.ref) { mutableIntStateOf(0) }
    var chosenSeason by rememberSaveable(preview.ref.key) { mutableStateOf<Int?>(null) }
    var downloadDialog by remember { mutableStateOf(false) }
    var ratingDialog by remember(preview.ref) { mutableStateOf(false) }
    var listMenu by remember(preview.ref) { mutableStateOf(false) }
    var expandedOverview by rememberSaveable(preview.ref.key) { mutableStateOf(false) }
    var detailsTab by rememberSaveable(preview.ref.key) {
        mutableStateOf(if (preview.kind == MovieKind.SERIES) DetailsTab.EPISODES else DetailsTab.RELATED)
    }
    var related by remember(preview.ref) { mutableStateOf<List<MovieTitle>?>(null) }
    var hasEnglishAudio by remember(preview.ref) { mutableStateOf<Boolean?>(null) }
    val uriHandler = LocalUriHandler.current

    LaunchedEffect(preview.ref, retry) {
        details = null
        details = attempt { catalog.details(preview.kind, preview.imdbId) }
    }

    val verified = details?.getOrNull()
    val title = verified ?: preview
    val blocked = hideMature && title.isMature
    val advisory = remember(title) { deriveMovieAdvisory(title) }

    LaunchedEffect(verified?.ref) {
        val target = verified ?: return@LaunchedEffect
        hasEnglishAudio = attempt { catalog.hasListedEnglishAudio(target) }.getOrNull()
    }

    val seasons = title.episodes.map(MovieEpisode::season).distinct().sorted()
    val titleHistory = history?.filter { it.title == title.ref }
    fun progressFor(episode: MovieEpisode?): WatchProgress? =
        if (titleHistory == null) library.progress(title.ref, episode)
        else titleHistory.firstOrNull { it.season == episode?.season && it.episode == episode?.episode }

    val resume = if (titleHistory == null) library.recent().firstOrNull { it.title == title.ref }
    else titleHistory.filter(WatchProgress::canResume).maxByOrNull(WatchProgress::updated)

    val resumeEpisode = title.episodes.firstOrNull {
        it.season == resume?.season && it.episode == resume?.episode && it.available
    }
    val firstEpisode = resumeEpisode ?: title.episodes.firstOrNull {
        it.season > 0 && it.available && progressFor(it)?.completed != true
    } ?: title.episodes.firstOrNull { it.season > 0 && it.available } ?: title.episodes.firstOrNull { it.available }

    val activeSeason = chosenSeason ?: firstEpisode?.season ?: seasons.firstOrNull()
    val episodes = title.episodes.filter { it.season == activeSeason }
    val allVaultDownloads by MoviesDownloadVault.items.collectAsState()
    val activeDownloadKeys = remember(allVaultDownloads) {
        allVaultDownloads.filter { it.isActive }.mapTo(mutableSetOf()) { it.key }
    }
    val canPlay = verified != null && !blocked && (title.kind == MovieKind.MOVIE && title.available || firstEpisode != null)
    val downloadableEpisodes = episodes.filter {
        it.available &&
            !isDownloaded(title, it) &&
            downloadKey(title.imdbId, it) !in activeDownloadKeys &&
            progressFor(it)?.completed != true
    }
    val activeUnwatchedDownloads = episodes.count {
        it.available &&
            downloadKey(title.imdbId, it) in activeDownloadKeys &&
            progressFor(it)?.completed != true
    }

    val activeTab = when {
        title.kind == MovieKind.MOVIE && detailsTab == DetailsTab.EPISODES ->
            if (onOpenRelated != null) DetailsTab.RELATED else DetailsTab.CAST
        else -> detailsTab
    }

    LaunchedEffect(verified, activeTab, onOpenRelated != null) {
        if (verified == null || onOpenRelated == null || activeTab != DetailsTab.RELATED || related != null) return@LaunchedEffect
        related = attempt {
            catalog.popular(title.kind, genre = title.genres.firstOrNull())
                .filterNot { it.ref == title.ref }
                .take(20)
        }.getOrDefault(emptyList())
    }

    if (downloadDialog && onDownload != null) {
        DownloadEpisodesDialog(
            available = downloadableEpisodes.size,
            close = { downloadDialog = false },
            enqueue = { count ->
                onDownload(title, downloadableEpisodes.take(count))
                downloadDialog = false
            },
        )
    }

    if (ratingDialog && onRate != null) {
        var score by remember { mutableIntStateOf(rating.takeIf { it in 1..10 } ?: 8) }
        AlertDialog(
            onDismissRequest = { ratingDialog = false },
            containerColor = NetflixSurface,
            title = { Text("Rate ${title.title}", color = Color.White, fontWeight = FontWeight.ExtraBold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("★ $score / 10", color = NetflixGold, fontSize = 18.sp, fontWeight = FontWeight.ExtraBold)
                    Slider(
                        value = score.toFloat(),
                        onValueChange = { score = it.toInt() },
                        valueRange = 1f..10f,
                        steps = 8,
                        colors = SliderDefaults.colors(
                            thumbColor = NetflixRed,
                            activeTrackColor = NetflixRed,
                            inactiveTrackColor = NetflixBorder,
                        ),
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { onRate(title, score); ratingDialog = false }) {
                    Text("Save Rating", color = NetflixRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { if (rating > 0) onRate(title, 0); ratingDialog = false }) {
                    Text(if (rating > 0) "Clear" else "Cancel", color = NetflixTextMuted)
                }
            },
        )
    }

    val movieCompleted = title.kind == MovieKind.MOVIE && progressFor(null)?.completed == true
    val effectiveStatus = watchStatus
        ?: if (movieCompleted) MovieWatchStatus.COMPLETED else if (saved) MovieWatchStatus.PLAN else null
    val isListed = effectiveStatus != null || saved
    val activeListLabel = effectiveStatus?.label ?: "My List"

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(NetflixBlack),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 36.dp),
    ) {
        // 1. Crisp 1080p Edge-to-Edge Backdrop + Poster & Title Header (Matching Nanami Anime's clean polish!)
        item(key = "detail_hero") {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val heroHeight = if (maxWidth >= 600.dp) 350.dp else 290.dp
                Box(Modifier.fillMaxWidth().height(heroHeight)) {
                    if (!blocked) {
                        CrossfadeArtwork(
                            model = title.backdrop ?: title.poster,
                            contentDescription = title.title,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    0f to Color(0x55000000),
                                    0.40f to Color(0x66000000),
                                    0.78f to Color(0xE8000000),
                                    1f to NetflixBlack,
                                ),
                            ),
                    )
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(start = 12.dp, top = 6.dp)
                            .background(Color(0xB8101014), CircleShape),
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }

                    // Crisp side-by-side Poster + Single Clean Title (zero black logo box, zero duplicate titles!)
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = PagePadding, vertical = 6.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (!blocked && !title.poster.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .width(96.dp)
                                    .aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(6.dp))
                                    .background(NetflixCardBg),
                            ) {
                                CrossfadeArtwork(
                                    model = title.poster,
                                    contentDescription = title.title,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                        }

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = title.title,
                                fontSize = 23.sp,
                                fontWeight = FontWeight.Black,
                                color = Color.White,
                                lineHeight = 27.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )

                            val metaParts = remember(title, seasons, hasEnglishAudio) {
                                buildList {
                                    title.rating?.takeIf { it > 0 }?.let { score ->
                                        add("★ " + String.format(Locale.US, "%.1f", score))
                                    }
                                    title.year?.takeIf(String::isNotBlank)?.let(::add)
                                    if (title.kind == MovieKind.MOVIE) {
                                        title.runtime?.takeIf(String::isNotBlank)?.let(::add)
                                    } else if (seasons.any { it > 0 }) {
                                        val count = seasons.count { it > 0 }
                                        add("$count " + if (count == 1) "Season" else "Seasons")
                                    }
                                    if (hasEnglishAudio == true) add("English")
                                }
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                title.rating?.takeIf { it > 0 }?.let { score ->
                                    val match = (score * 10).toInt().coerceIn(75, 99)
                                    Text(
                                        text = "$match% Match",
                                        color = NetflixMatchGreen,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 12.5.sp,
                                    )
                                }
                                if (metaParts.isNotEmpty()) {
                                    Text(
                                        text = metaParts.joinToString("  •  "),
                                        color = Color(0xFFD5D7E0),
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            NetflixAdvisoryRow(advisory = advisory, compact = true)
                        }
                    }
                }
            }
        }

        // 2. Play + Download CTAs, Synopsis & Clean Unified Action Bar
        item(key = "detail_meta") {
            Column(
                modifier = Modifier.padding(horizontal = PagePadding),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (blocked) {
                    Text("Hidden by your maturity setting in Account preferences.", color = NetflixTextMuted)
                    return@Column
                }

                // Signature Netflix Stacked Full-Width Play + Download Buttons (Downloads hidden on TV)
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = { onPlay(title, firstEpisode) },
                        enabled = canPlay,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(46.dp)
                            .nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = NetflixWhite,
                            contentColor = Color.Black,
                            disabledContainerColor = NetflixCardBg,
                            disabledContentColor = NetflixTextMuted,
                        ),
                        shape = RoundedCornerShape(5.dp),
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = when {
                                details == null -> "Loading…"
                                resume != null && resumeEpisode != null -> "Resume S${resumeEpisode.season}:E${resumeEpisode.episode}"
                                resume != null -> "Resume"
                                firstEpisode != null -> "Play S${firstEpisode.season}:E${firstEpisode.episode}"
                                else -> "Play"
                            },
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 15.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }

                    if (!isTv && verified != null && onDownload != null) {
                        val movieDownloaded = title.kind == MovieKind.MOVIE && isDownloaded(title, null)
                        val dlEnabled = if (title.kind == MovieKind.MOVIE) canPlay && !movieDownloaded else downloadableEpisodes.isNotEmpty()
                        Button(
                            onClick = {
                                if (title.kind == MovieKind.MOVIE) onDownload(title, listOf(null))
                                else downloadDialog = true
                            },
                            enabled = dlEnabled,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(44.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NetflixElevated,
                                contentColor = Color.White,
                                disabledContainerColor = NetflixCardBg,
                                disabledContentColor = NetflixTextMuted,
                            ),
                            shape = RoundedCornerShape(5.dp),
                        ) {
                            Icon(
                                imageVector = if (movieDownloaded) Icons.Default.Check else Icons.Outlined.Download,
                                contentDescription = null,
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = when {
                                    movieDownloaded -> "Downloaded"
                                    title.kind == MovieKind.MOVIE -> "Download"
                                    downloadableEpisodes.isEmpty() && activeUnwatchedDownloads > 0 ->
                                        "Downloading Unwatched ($activeUnwatchedDownloads active)…"
                                    downloadableEpisodes.isNotEmpty() && activeUnwatchedDownloads > 0 ->
                                        "Download Unwatched (${downloadableEpisodes.size} left • $activeUnwatchedDownloads active)"
                                    downloadableEpisodes.isNotEmpty() -> "Download Unwatched (${downloadableEpisodes.size})"
                                    else -> "Season Downloaded"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                            )
                        }
                    }
                }

                // Resume Progress Bar if partially watched
                if (resume != null && resume.duration > 0L) {
                    val frac = (resume.position.toFloat() / resume.duration).coerceIn(0f, 1f)
                    val remMin = ((resume.duration - resume.position).coerceAtLeast(0L) / 60_000L)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        LinearProgressIndicator(
                            progress = { frac },
                            modifier = Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp)),
                            color = NetflixRed,
                            trackColor = NetflixBorder,
                        )
                        Text("${remMin}m remaining", fontSize = 11.5.sp, color = NetflixTextMuted)
                    }
                }

                // Synopsis with smooth expansion
                title.overview?.takeIf(String::isNotBlank)?.let { synopsis ->
                    Column(modifier = Modifier.animateContentSize()) {
                        Text(
                            text = synopsis,
                            fontSize = 13.5.sp,
                            color = Color(0xFFE6E8F0),
                            lineHeight = 20.sp,
                            maxLines = if (expandedOverview) Int.MAX_VALUE else 3,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.clickable { expandedOverview = !expandedOverview },
                        )
                        if (synopsis.length > 160) {
                            Text(
                                text = if (expandedOverview) "Show less" else "More",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = NetflixTextMuted,
                                modifier = Modifier
                                    .padding(top = 3.dp)
                                    .clickable { expandedOverview = !expandedOverview },
                            )
                        }
                    }
                }

                if (title.cast.isNotEmpty()) {
                    Text(
                        text = "Starring: " + title.cast.take(4).joinToString(", "),
                        fontSize = 12.sp,
                        color = NetflixTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (title.directors.isNotEmpty()) {
                    Text(
                        text = "Director: " + title.directors.take(2).joinToString(", "),
                        fontSize = 12.sp,
                        color = NetflixTextMuted,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                // Clean, Unconfusing Action Row (Unified My List + Rate + Optional Trailer — zero redundant Watched button!)
                if (verified != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box {
                            NetflixActionIcon(
                                icon = if (isListed) Icons.Default.Check else Icons.Default.Add,
                                label = activeListLabel,
                                tint = if (isListed) NetflixRed else Color.White,
                                onClick = {
                                    if (onWatchStatus != null) {
                                        listMenu = true
                                    } else {
                                        onSave()
                                    }
                                },
                            )
                            DropdownMenu(
                                expanded = listMenu,
                                onDismissRequest = { listMenu = false },
                                containerColor = NetflixSurface,
                            ) {
                                if (onWatchStatus != null) {
                                    MovieWatchStatus.entries.forEach { status ->
                                        val isCurrent = status == effectiveStatus
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    status.label,
                                                    color = if (isCurrent) NetflixRed else Color.White,
                                                    fontWeight = if (isCurrent) FontWeight.ExtraBold else FontWeight.Medium,
                                                )
                                            },
                                            trailingIcon = if (isCurrent) {
                                                { Icon(Icons.Default.Check, null, tint = NetflixRed) }
                                            } else null,
                                            onClick = {
                                                listMenu = false
                                                onWatchStatus(title, status)
                                            },
                                        )
                                    }
                                    if (isListed) {
                                        HorizontalDivider(color = NetflixBorder)
                                        DropdownMenuItem(
                                            text = { Text("Remove from My List", color = MaterialTheme.colorScheme.error) },
                                            onClick = {
                                                listMenu = false
                                                onWatchStatus(title, null)
                                            },
                                        )
                                    }
                                } else if (saved) {
                                    DropdownMenuItem(
                                        text = { Text("Remove from My List", color = MaterialTheme.colorScheme.error) },
                                        onClick = {
                                            listMenu = false
                                            onSave()
                                        },
                                    )
                                }
                            }
                        }

                        if (onRate != null) {
                            NetflixActionIcon(
                                icon = if (rating > 0) Icons.Default.Star else Icons.Outlined.StarOutline,
                                label = if (rating > 0) "Rated $rating/10" else "Rate",
                                tint = if (rating > 0) NetflixGold else Color.White,
                                onClick = { ratingDialog = true },
                            )
                        }

                        title.trailerId?.let { trailer ->
                            NetflixActionIcon(
                                icon = Icons.Outlined.SmartDisplay,
                                label = "Trailer",
                                onClick = { runCatching { uriHandler.openUri("https://www.youtube.com/watch?v=$trailer") } },
                            )
                        }
                    }
                }

                when {
                    details == null -> LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(2.5.dp),
                        color = NetflixRed,
                        trackColor = NetflixBorder,
                    )
                    details?.isFailure == true -> TextButton(onClick = { retry++ }) {
                        Text("Couldn't load full details. Tap to retry", color = NetflixRed)
                    }
                    verified == null -> Text("This title is currently unavailable.", color = NetflixTextMuted)
                    title.kind == MovieKind.SERIES && seasons.isEmpty() -> Text("No episodes are listed yet.", color = NetflixTextMuted)
                    title.kind == MovieKind.MOVIE && !title.available -> Text(
                        "Releases " + title.releasedAt?.toString()?.take(10).orEmpty(),
                        color = NetflixRed,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }

        // 3. Signature Netflix Top-Red-Bar Section Tabs
        if (verified != null && !blocked) {
            item(key = "detail_tabs") {
                val visibleTabs = DetailsTab.entries.filter {
                    when (it) {
                        DetailsTab.EPISODES -> title.kind == MovieKind.SERIES
                        DetailsTab.RELATED -> onOpenRelated != null
                        DetailsTab.CAST -> true
                    }
                }
                Column {
                    HorizontalDivider(color = NetflixBorder, thickness = 1.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = PagePadding)
                            .selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(22.dp),
                    ) {
                        visibleTabs.forEach { tab ->
                            val selected = activeTab == tab
                            val barColor by animateColorAsState(
                                targetValue = if (selected) NetflixRed else Color.Transparent,
                                animationSpec = tween(200),
                                label = "detail_tab_bar",
                            )
                            Column(
                                modifier = Modifier
                                    .width(IntrinsicSize.Max)
                                    .selectable(selected = selected, role = Role.Tab) { detailsTab = tab },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.5.dp)
                                        .background(barColor),
                                )
                                Text(
                                    text = if (tab == DetailsTab.EPISODES && episodes.isNotEmpty()) {
                                        "Episodes (${episodes.size})"
                                    } else tab.label,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    color = if (selected) Color.White else NetflixTextMuted,
                                    modifier = Modifier.padding(vertical = 11.dp),
                                )
                            }
                        }
                    }
                }
            }
        }

        // 4A. Episodes Tab with Season Selector & Smooth Item Animations
        if (!blocked && activeTab == DetailsTab.EPISODES && seasons.isNotEmpty()) {
            if (seasons.size > 1) {
                item(key = "season_selector") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .padding(horizontal = PagePadding),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        seasons.forEach { season ->
                            NetflixChip(
                                label = if (season == 0) "Specials" else "Season $season",
                                selected = season == activeSeason,
                                onClick = { chosenSeason = season },
                            )
                        }
                    }
                }
            }

            items(episodes, key = MovieEpisode::id) { episode ->
                Box(modifier = Modifier.animateItem()) {
                    MovieEpisodeCard(
                        title = title,
                        episode = episode,
                        progress = progressFor(episode),
                        downloaded = isDownloaded(title, episode),
                        onPlay = { onPlay(title, episode) },
                        onDownload = if (isTv) null else onDownload?.let { cb -> { cb(title, listOf(episode)) } },
                        onWatched = onWatched?.let { cb -> { w -> cb(title, episode, w) } },
                    )
                }
            }
        }

        // 4B. More Like This 3-Column Netflix Grid (no duplicate heading!)
        if (!blocked && activeTab == DetailsTab.RELATED && onOpenRelated != null) {
            val visibleRelated = related?.visible(hideMature)
            when {
                visibleRelated == null -> item(key = "related_loading") {
                    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = NetflixRed, modifier = Modifier.size(26.dp))
                    }
                }
                visibleRelated.isEmpty() -> item(key = "related_empty") {
                    Text(
                        "No similar titles available right now.",
                        Modifier.padding(horizontal = PagePadding),
                        color = NetflixTextMuted,
                    )
                }
                else -> {
                    val rows = visibleRelated.take(18).chunked(relatedCols)
                    items(rows.size, key = { idx -> "related_row_$idx" }) { idx ->
                        val rowItems = rows[idx]
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = PagePadding)
                                .animateItem(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            rowItems.forEach { option ->
                                NetflixPosterCard(
                                    title = option,
                                    onClick = { onOpenRelated(option) },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                            repeat(relatedCols - rowItems.size) {
                                Spacer(Modifier.weight(1f))
                            }
                        }
                    }
                }
            }
        }

        // 4C. Cast & Details Card
        if (!blocked && activeTab == DetailsTab.CAST && verified != null) {
            item(key = "cast_credits") {
                NetflixCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PagePadding),
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DetailCredits("Cast", title.cast)
                        DetailCredits(if (title.directors.size == 1) "Director" else "Directors", title.directors)
                        DetailCredits("Writers", title.writers)
                        DetailCredits("Genres", title.genres)
                        title.status?.let { DetailCredits("Status", listOf(it)) }
                        DetailCredits("Maturity Rating", listOf(listOf(advisory.ratingBadge, advisory.warningsText).filter(String::isNotBlank).joinToString(" • ")))
                    }
                }
            }
        }
    }
}

@Composable
private fun NetflixActionIcon(
    icon: ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit,
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(5.dp),
        modifier = Modifier
            .widthIn(min = 64.dp)
            .pressableClick(onClick = onClick)
            .padding(vertical = 4.dp),
    ) {
        Icon(icon, contentDescription = label, tint = tint, modifier = Modifier.size(23.dp))
        Text(label, fontSize = 11.sp, color = NetflixTextMuted, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}

@Composable
private fun DetailCredits(label: String, names: List<String>) {
    if (names.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = NetflixRed)
        Text(names.joinToString(", "), fontSize = 13.5.sp, color = Color.White, lineHeight = 19.sp)
    }
}

@Composable
private fun MovieEpisodeCard(
    title: MovieTitle,
    episode: MovieEpisode,
    progress: WatchProgress?,
    downloaded: Boolean,
    onPlay: () -> Unit,
    onDownload: (() -> Unit)?,
    onWatched: ((Boolean) -> Unit)?,
) {
    var menu by remember { mutableStateOf(false) }
    val watched = progress?.completed == true
    val canPlay = episode.available || downloaded
    val canDownload = onDownload != null && !downloaded && episode.available
    val canMark = onWatched != null && canPlay

    NetflixCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PagePadding),
    ) {
        Column(
            modifier = Modifier.padding(11.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .pressableClick(enabled = canPlay, onClick = onPlay),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .width(124.dp)
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(NetflixSurface),
                    ) {
                        CrossfadeArtwork(
                            model = episode.thumbnail ?: title.backdrop,
                            contentDescription = episode.title,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (canPlay) {
                            Surface(
                                shape = CircleShape,
                                color = Color(0xB8000000),
                                border = BorderStroke(1.dp, Color.White),
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(32.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.PlayArrow, null, tint = Color.White, modifier = Modifier.size(19.dp))
                                }
                            }
                        }
                        if (progress?.canResume == true && progress.duration > 0L) {
                            LinearProgressIndicator(
                                progress = { (progress.position.toFloat() / progress.duration).coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .height(3.dp),
                                color = NetflixRed,
                                trackColor = Color(0x66FFFFFF),
                            )
                        }
                    }

                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Text(
                            text = "${episode.episode}. ${episode.title}",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val statusText = when {
                            !episode.available && !downloaded -> "Airs " + episode.releasedAt?.toString()?.take(10).orEmpty()
                            downloaded && watched -> "Downloaded • Watched"
                            downloaded -> "Downloaded"
                            watched -> "Watched"
                            progress?.canResume == true -> "In Progress"
                            episode.rating != null && episode.rating > 0 -> String.format(Locale.US, "★ %.1f", episode.rating)
                            else -> null
                        }
                        statusText?.let {
                            Text(
                                text = it,
                                fontSize = 11.5.sp,
                                color = when {
                                    downloaded || watched -> NetflixMatchGreen
                                    progress?.canResume == true -> NetflixRed
                                    else -> NetflixTextMuted
                                },
                                fontWeight = FontWeight.Medium,
                            )
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (downloaded) {
                        Icon(
                            Icons.Default.DownloadDone,
                            contentDescription = "Downloaded",
                            tint = NetflixMatchGreen,
                            modifier = Modifier.padding(8.dp).size(20.dp),
                        )
                    } else if (canDownload) {
                        IconButton(onClick = { onDownload?.invoke() }) {
                            Icon(Icons.Outlined.Download, contentDescription = "Download episode", tint = Color.White)
                        }
                    }
                    if (canMark) {
                        Box {
                            IconButton(onClick = { menu = true }) {
                                Icon(Icons.Default.MoreVert, contentDescription = "Episode options", tint = NetflixTextMuted)
                            }
                            DropdownMenu(
                                expanded = menu,
                                onDismissRequest = { menu = false },
                                containerColor = NetflixSurface,
                            ) {
                                DropdownMenuItem(
                                    text = { Text(if (watched) "Mark Unwatched" else "Mark Watched", color = Color.White) },
                                    onClick = { menu = false; onWatched?.invoke(!watched) },
                                )
                            }
                        }
                    }
                }
            }

            episode.overview?.takeIf(String::isNotBlank)?.let {
                Text(
                    text = it,
                    fontSize = 12.sp,
                    color = NetflixTextMuted,
                    lineHeight = 17.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun DownloadEpisodesDialog(available: Int, close: () -> Unit, enqueue: (Int) -> Unit) {
    var count by remember { mutableStateOf("") }
    val custom = count.toIntOrNull()?.takeIf { it in 1..available }
    AlertDialog(
        onDismissRequest = close,
        containerColor = NetflixSurface,
        title = { Text("Download Episodes", color = Color.White, fontWeight = FontWeight.ExtraBold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("$available unwatched episodes ready to download", color = NetflixTextMuted, fontSize = 13.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (available > 5) {
                        NetflixChip("Next 5", selected = false, onClick = { enqueue(5) })
                    }
                    if (available > 0) {
                        NetflixChip("All Unwatched ($available)", selected = true, onClick = { enqueue(available) })
                    }
                }
                OutlinedTextField(
                    value = count,
                    onValueChange = { count = it.filter(Char::isDigit).take(4) },
                    label = { Text("Or enter custom episode count") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    enabled = available > 0,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = NetflixRed,
                        unfocusedBorderColor = NetflixBorder,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White,
                    ),
                )
            }
        },
        confirmButton = {
            TextButton(enabled = custom != null, onClick = { custom?.let(enqueue) }) {
                Text("Download", color = if (custom != null) NetflixRed else NetflixTextMuted, fontWeight = FontWeight.Bold)
            }
        },
        dismissButton = {
            TextButton(onClick = close) { Text("Cancel", color = Color.White) }
        },
    )
}
