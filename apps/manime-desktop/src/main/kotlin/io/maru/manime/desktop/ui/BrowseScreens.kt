package io.maru.manime.desktop.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.desktop.DesktopBuildInfo
import io.maru.manime.desktop.HomeShelfData
import io.maru.manime.desktop.NanamiDesktopController
import io.maru.manime.desktop.engine.*
import io.maru.manime.extensions.CrunchyEpisodeMeta
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale

// ============================================================================
// HOME SCREEN (Hero Spotlight Carousel + 5 Filters + Continue Watching + Shelves)
// ============================================================================
@Composable
fun HomeScreen(
    controller: NanamiDesktopController,
    hasMiniplayer: Boolean
) {
    val loading by controller.homeLoading.collectAsState()
    val heroItems by controller.heroItems.collectAsState()
    val shelves by controller.homeShelves.collectAsState()
    val activeFilter by controller.homeFilter.collectAsState()
    val userLists by controller.userLists.collectAsState()
    val continueWatching = remember(userLists) { userLists["CURRENT"].orEmpty() }

    val filters = listOf(
        "ALL" to "All",
        "TRENDING" to "Trending",
        "POPULAR" to "Popular",
        "ACTION" to "Action",
        "ROMANCE" to "Romance"
    )

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(CrunchyBgBlack),
        contentPadding = PaddingValues(bottom = if (hasMiniplayer) 104.dp else 36.dp)
    ) {
        // Filter chip bar
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                filters.forEach { (id, label) ->
                    val selected = id == activeFilter
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = if (selected) CrunchyOrange else CrunchyCardBg,
                        border = BorderStroke(1.dp, if (selected) CrunchyOrange else CrunchyBorder),
                        modifier = Modifier.clickable { controller.setHomeFilter(id) }
                    ) {
                        Text(
                            text = label,
                            color = if (selected) Color.Black else Color.White,
                            fontSize = 12.5.sp,
                            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                        )
                    }
                }
            }
        }

        // Hero Spotlight Carousel
        if (heroItems.isNotEmpty()) {
            item {
                HeroSpotlightCarousel(
                    items = heroItems,
                    onWatchNow = { media ->
                        val epNum = (media.progress + 1).coerceAtLeast(1)
                        controller.playEpisodeWithDubCheck(
                            media = media,
                            episodes = listOf(CrunchyEpisodeMeta(episodeNumber = epNum, title = "Episode $epNum")),
                            episode = CrunchyEpisodeMeta(episodeNumber = epNum, title = "Episode $epNum")
                        )
                    },
                    onOpenDetails = { controller.openSeriesDetail(it) }
                )
            }
        } else if (loading) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().height(340.dp),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(color = CrunchyOrange)
                }
            }
        }

        // Continue Watching shelf
        if (continueWatching.isNotEmpty()) {
            item {
                HorizontalAnimeShelf(
                    title = "Continue Watching",
                    items = continueWatching,
                    isContinueWatching = true,
                    onItemClick = { controller.openSeriesDetail(it) }
                )
            }
        }

        // Dynamic AniList category shelves
        items(shelves, key = { it.title }) { shelf ->
            HorizontalAnimeShelf(
                title = shelf.title,
                items = shelf.items,
                isContinueWatching = false,
                onItemClick = { controller.openSeriesDetail(it) }
            )
        }
    }
}

@Composable
private fun HeroSpotlightCarousel(
    items: List<AnimeMedia>,
    onWatchNow: (AnimeMedia) -> Unit,
    onOpenDetails: (AnimeMedia) -> Unit
) {
    var index by remember(items) { mutableStateOf(0) }
    val current = items.getOrNull(index.coerceIn(0, items.lastIndex)) ?: return
    val knownDubs by KnownDubRegistry.dubbedIds.collectAsState()
    val isDubbed = current.hasEnglishDub || current.mediaId in knownDubs

    LaunchedEffect(items, index) {
        delay(8_000L)
        if (items.size > 1) index = (index + 1) % items.size
    }

    Column(modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp)) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(370.dp)
                .background(Color(0xFF0A0B0E))
                .clickable { onOpenDetails(current) }
        ) {
            CrossfadeImage(
                model = current.bannerUrl ?: current.coverUrl,
                contentDescription = current.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.horizontalGradient(
                            0f to Color(0xCC000000),
                            0.5f to Color(0x55000000),
                            1f to Color(0x18000000)
                        )
                    )
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            0f to Color(0x28000000),
                            0.6f to Color(0x99000000),
                            1f to CrunchyBgBlack
                        )
                    )
            )

            // Prev / Next arrows
            if (items.size > 1) {
                IconButton(
                    onClick = { index = (index - 1 + items.size) % items.size },
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 12.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(6.dp))
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous", tint = Color.White)
                }
                IconButton(
                    onClick = { index = (index + 1) % items.size },
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 12.dp)
                        .background(Color(0xAA000000), RoundedCornerShape(6.dp))
                ) {
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next", tint = Color.White)
                }
            }

            Column(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(horizontal = 32.dp, vertical = 20.dp)
                    .widthIn(max = 660.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = current.title,
                    color = Color.White,
                    fontSize = 27.sp,
                    fontWeight = FontWeight.Black,
                    lineHeight = 32.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                val metaParts = buildList {
                    add(if (isDubbed) "Dub | Sub" else "Subtitled")
                    current.averageScore?.takeIf { it > 0 }?.let { add(String.format(Locale.US, "%.1f★", it / 10.0)) }
                    current.format?.let(::add)
                    current.seasonYear?.let { add(it.toString()) }
                }
                Text(
                    text = metaParts.joinToString("  •  "),
                    color = if (isDubbed) CrunchyTeal else MaruTextMuted,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Bold
                )
                val cleanDesc = remember(current.description) {
                    current.description.orEmpty().replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                }
                if (cleanDesc.isNotBlank()) {
                    Text(
                        text = cleanDesc,
                        color = Color(0xFFD2D5E0),
                        fontSize = 13.sp,
                        lineHeight = 18.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Button(
                        onClick = { onWatchNow(current) },
                        shape = RoundedCornerShape(8.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(19.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Watch Now", fontWeight = FontWeight.ExtraBold, fontSize = 13.5.sp)
                    }
                    OutlinedButton(
                        onClick = { onOpenDetails(current) },
                        shape = RoundedCornerShape(8.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        colors = ButtonDefaults.outlinedButtonColors(
                            containerColor = Color(0x99171A23),
                            contentColor = Color.White
                        ),
                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                    ) {
                        Icon(Icons.Filled.Info, contentDescription = null, modifier = Modifier.size(17.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Series Details", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                    }
                }
            }
        }

        // Indicator dots below carousel
        if (items.size > 1) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                items.forEachIndexed { i, _ ->
                    val active = i == index
                    Box(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .width(if (active) 22.dp else 7.dp)
                            .height(7.dp)
                            .clip(CircleShape)
                            .background(if (active) CrunchyOrange else Color.White.copy(alpha = 0.25f))
                            .clickable { index = i }
                    )
                }
            }
        }
    }
}

@Composable
private fun HorizontalAnimeShelf(
    title: String,
    items: List<AnimeMedia>,
    isContinueWatching: Boolean,
    onItemClick: (AnimeMedia) -> Unit
) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 22.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = title,
                color = Color.White,
                fontSize = 19.sp,
                fontWeight = FontWeight.ExtraBold
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                SmallSquareArrowButton(Icons.AutoMirrored.Filled.KeyboardArrowLeft) {
                    scope.launch { listState.animateScrollToItem((listState.firstVisibleItemIndex - 4).coerceAtLeast(0)) }
                }
                SmallSquareArrowButton(Icons.AutoMirrored.Filled.KeyboardArrowRight) {
                    scope.launch { listState.animateScrollToItem((listState.firstVisibleItemIndex + 4).coerceAtMost(items.lastIndex)) }
                }
            }
        }

        LazyRow(
            state = listState,
            contentPadding = PaddingValues(horizontal = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(items, key = { it.mediaId }) { media ->
                if (isContinueWatching) {
                    WatchingCard(media = media, onClick = { onItemClick(media) })
                } else {
                    PosterCard(
                        media = media,
                        onClick = { onItemClick(media) },
                        modifier = Modifier.width(160.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun SmallSquareArrowButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    onClick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = CrunchyCardBg,
        border = BorderStroke(1.dp, CrunchyBorder),
        modifier = Modifier.size(30.dp).clickable(onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
        }
    }
}

// ============================================================================
// MY LISTS & DOWNLOADS SCREEN
// ============================================================================
@Composable
fun MyListsDownloadsScreen(
    controller: NanamiDesktopController,
    hasMiniplayer: Boolean
) {
    val userLists by controller.userLists.collectAsState()
    val loading by controller.listsLoading.collectAsState()
    val downloads by controller.downloads.collectAsState()

    val tabs = listOf(
        "CURRENT" to "Watching",
        "PLANNING" to "Plan to Watch",
        "COMPLETED" to "Completed",
        "PAUSED" to "Paused",
        "DROPPED" to "Dropped",
        "DOWNLOADS" to "Downloads"
    )
    var selectedTab by remember { mutableStateOf("CURRENT") }
    var sortMode by remember { mutableStateOf("UPDATED") }

    val activeDownloads = remember(downloads) { downloads.filter { !it.isCompleted } }
    val completedDownloads = remember(downloads) { downloads.filter { it.isCompleted } }

    Column(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
        // Sticky tab row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CrunchyBgBlack)
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 18.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            tabs.forEach { (key, label) ->
                val active = selectedTab == key
                val count = if (key == "DOWNLOADS") downloads.size else userLists[key].orEmpty().size
                Column(
                    modifier = Modifier
                        .clickable { selectedTab = key }
                        .padding(horizontal = 12.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        text = if (count > 0) "$label ($count)" else label,
                        color = if (active) CrunchyOrange else MaruTextMuted,
                        fontSize = 13.5.sp,
                        fontWeight = if (active) FontWeight.ExtraBold else FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(6.dp))
                    Box(
                        modifier = Modifier
                            .width(44.dp)
                            .height(2.5.dp)
                            .background(if (active) CrunchyOrange else Color.Transparent, CircleShape)
                    )
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.07f))

        if (selectedTab == "DOWNLOADS") {
            DownloadsSection(
                activeDownloads = activeDownloads,
                completedDownloads = completedDownloads,
                hasMiniplayer = hasMiniplayer,
                onPlayEpisode = { dl ->
                    val fakeMedia = AnimeMedia(
                        mediaId = dl.mediaId,
                        title = dl.animeTitle,
                        titleEnglish = dl.animeTitle,
                        titleRomaji = dl.animeTitle,
                        coverUrl = dl.coverUrl,
                        bannerUrl = null,
                        accentColor = null,
                        episodes = null,
                        format = null,
                        status = null,
                        season = null,
                        seasonYear = null,
                        averageScore = null,
                        genres = if (dl.isAdult) listOf("Hentai") else emptyList(),
                        description = null,
                        siteUrl = null,
                        isAdult = dl.isAdult,
                        nextEpisode = null,
                        nextEpisodeAt = null,
                        externalLinks = emptyList(),
                        listEntryId = null,
                        listStatus = null,
                        progress = 0,
                        score = null,
                        notes = null,
                        isPrivate = false,
                        updatedAt = null
                    )
                    val seriesEps = completedDownloads
                        .filter { it.mediaId == dl.mediaId }
                        .sortedBy { it.episodeNumber }
                        .map { CrunchyEpisodeMeta(episodeNumber = it.episodeNumber, title = it.episodeTitle.ifBlank { "Episode ${it.episodeNumber}" }, thumbnail = it.thumbnailUrl) }
                    val target = seriesEps.firstOrNull { it.episodeNumber == dl.episodeNumber }
                        ?: CrunchyEpisodeMeta(episodeNumber = dl.episodeNumber, title = dl.episodeTitle.ifBlank { "Episode ${dl.episodeNumber}" })
                    controller.startEpisodePlayback(fakeMedia, seriesEps, target)
                }
            )
            return@Column
        }

        // Toolbar: Sort + Random Pick + Refresh
        val rawItems = userLists[selectedTab].orEmpty()
        val sortedItems = remember(rawItems, sortMode) {
            when (sortMode) {
                "TITLE" -> rawItems.sortedBy { it.title.lowercase() }
                "SCORE" -> rawItems.sortedByDescending { it.score ?: 0.0 }
                else -> rawItems.sortedByDescending { it.updatedAt ?: 0L }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            listOf("UPDATED" to "Recently Updated", "TITLE" to "A-Z", "SCORE" to "Top Scored").forEach { (id, label) ->
                val sel = sortMode == id
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (sel) CrunchyOrange.copy(alpha = 0.16f) else CrunchyCardBg,
                    border = BorderStroke(1.dp, if (sel) CrunchyOrange else CrunchyBorder),
                    modifier = Modifier.clickable { sortMode = id }
                ) {
                    Text(
                        text = label,
                        color = if (sel) CrunchyOrange else Color.White,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    )
                }
            }
            if (sortedItems.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = CrunchyCardBg,
                    border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.55f)),
                    modifier = Modifier.clickable { controller.openSeriesDetail(sortedItems.random()) }
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(Icons.Filled.Shuffle, contentDescription = null, tint = CrunchyTeal, modifier = Modifier.size(15.dp))
                        Text("Pick Random", color = CrunchyTeal, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { controller.refreshUserLists() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = MaruTextMuted)
            }
        }

        if (loading && sortedItems.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CrunchyOrange)
            }
        } else if (sortedItems.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("No anime in this list yet", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text("Add series from Home or Search, or sign in to sync AniList.", color = MaruTextMuted, fontSize = 13.sp)
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Adaptive(164.dp),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 6.dp, bottom = if (hasMiniplayer) 104.dp else 32.dp),
                horizontalArrangement = Arrangement.spacedBy(16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(sortedItems, key = { it.mediaId }) { media ->
                    PosterCard(
                        media = media,
                        onClick = { controller.openSeriesDetail(media) },
                        watched = media.listStatus == "COMPLETED"
                    )
                }
            }
        }
    }
}

@Composable
private fun DownloadsSection(
    activeDownloads: List<DesktopOfflineEpisode>,
    completedDownloads: List<DesktopOfflineEpisode>,
    hasMiniplayer: Boolean,
    onPlayEpisode: (DesktopOfflineEpisode) -> Unit
) {
    val groupedCompleted = remember(completedDownloads) {
        completedDownloads.groupBy { it.mediaId }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = if (hasMiniplayer) 104.dp else 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Active / Queued Queue Header & Controls
        if (activeDownloads.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Active & Queued (${activeDownloads.size})",
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.ExtraBold
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { DesktopTorrentEngine.pauseAllDownloads() },
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(1.dp, CrunchyBorder),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Pause All", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                        OutlinedButton(
                            onClick = { DesktopTorrentEngine.resumeAllDownloads() },
                            shape = RoundedCornerShape(7.dp),
                            border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.65f)),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            Text("Resume All", color = CrunchyOrange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            items(activeDownloads, key = { "${it.mediaId}_${it.episodeNumber}" }) { dl ->
                val badgeColor = when (dl.state) {
                    DesktopDownloadState.WAITING_FOR_NETWORK -> CrunchyGold
                    DesktopDownloadState.PAUSED -> MaruTextMuted
                    DesktopDownloadState.FAILED -> MaruDanger
                    else -> CrunchyOrange
                }
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(
                                    text = "${dl.animeTitle} • Episode ${dl.episodeNumber}",
                                    color = Color.White,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Surface(
                                        shape = RoundedCornerShape(999.dp),
                                        color = badgeColor.copy(alpha = 0.16f)
                                    ) {
                                        Text(
                                            text = dl.state.name.replace('_', ' '),
                                            color = badgeColor,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                    val speedStr = if (dl.downloadSpeedKbps > 1024) {
                                        String.format(Locale.US, "%.1f MB/s", dl.downloadSpeedKbps / 1024.0)
                                    } else if (dl.downloadSpeedKbps > 0) "${dl.downloadSpeedKbps} KB/s" else ""
                                    val meta = listOfNotNull(
                                        dl.statusText.takeIf { it.isNotBlank() },
                                        speedStr.takeIf { it.isNotBlank() },
                                        dl.connectedPeers.takeIf { it > 0 }?.let { "$it peers" }
                                    ).joinToString(" • ")
                                    Text(text = meta, color = MaruTextMuted, fontSize = 12.sp)
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                if (dl.state == DesktopDownloadState.DOWNLOADING || dl.state == DesktopDownloadState.QUEUED) {
                                    OutlinedButton(
                                        onClick = { DesktopTorrentEngine.pauseDownload(dl.mediaId, dl.episodeNumber) },
                                        shape = RoundedCornerShape(7.dp),
                                        border = BorderStroke(1.dp, CrunchyBorder),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Pause", color = Color.White, fontSize = 12.sp)
                                    }
                                } else {
                                    OutlinedButton(
                                        onClick = { DesktopTorrentEngine.resumeDownload(dl) },
                                        shape = RoundedCornerShape(7.dp),
                                        border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.65f)),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Resume", color = CrunchyOrange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                    }
                                }
                                OutlinedButton(
                                    onClick = { DesktopTorrentEngine.removeDownload(dl.mediaId, dl.episodeNumber) },
                                    shape = RoundedCornerShape(7.dp),
                                    border = BorderStroke(1.dp, MaruDanger.copy(alpha = 0.5f)),
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                ) {
                                    Text("Cancel", color = Color(0xFFFF8A80), fontSize = 12.sp)
                                }
                            }
                        }
                        LinearProgressIndicator(
                            progress = { (dl.progressPercent / 100f).coerceIn(0f, 1f) },
                            color = badgeColor,
                            trackColor = CrunchySurface,
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                        )
                    }
                }
            }
        }

        // Completed Series Vault
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Downloaded Episodes (${completedDownloads.size})",
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.ExtraBold
                )
                TextButton(onClick = { DesktopPlatform.revealInExplorer(DesktopStore.defaultDownloadsDir()) }) {
                    Icon(Icons.Filled.FolderOpen, contentDescription = null, tint = CrunchyTeal, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(5.dp))
                    Text("Open Downloads Folder", color = CrunchyTeal, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                }
            }
        }

        if (groupedCompleted.isEmpty() && activeDownloads.isEmpty()) {
            item {
                Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("No offline downloads yet", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Text(
                            "Download any episode from Series Details or use 'Download Instead' when buffering is slow.",
                            color = MaruTextMuted,
                            fontSize = 13.sp
                        )
                    }
                }
            }
        }

        groupedCompleted.forEach { (mediaId, eps) ->
            val first = eps.first()
            val sortedEps = eps.sortedBy { it.episodeNumber }
            val totalMb = sortedEps.sumOf { it.totalBytes } / (1024L * 1024L)
            item(key = "series_$mediaId") {
                GlassCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CrossfadeImage(
                                model = first.coverUrl,
                                contentDescription = first.animeTitle,
                                modifier = Modifier.width(52.dp).height(76.dp).clip(RoundedCornerShape(6.dp))
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                                Text(first.animeTitle, color = Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 15.sp)
                                Text(
                                    "${sortedEps.size} episode(s) offline • ${totalMb} MB",
                                    color = CrunchyTeal,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                            OutlinedButton(
                                onClick = { DesktopTorrentEngine.removeSeriesDownloads(mediaId) },
                                shape = RoundedCornerShape(7.dp),
                                border = BorderStroke(1.dp, MaruDanger.copy(alpha = 0.45f))
                            ) {
                                Text("Delete Series", color = Color(0xFFFF8A80), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                            }
                        }

                        sortedEps.forEach { ep ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(CrunchySurface)
                                    .clickable { onPlayEpisode(ep) }
                                    .padding(horizontal = 12.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Icon(Icons.Filled.PlayCircle, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(22.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Episode ${ep.episodeNumber} • ${ep.episodeTitle.ifBlank { "Watch Offline" }}",
                                        color = Color.White,
                                        fontSize = 13.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val sizeMb = ep.totalBytes / (1024L * 1024L)
                                    Text(
                                        text = "${ep.quality} • ${ep.audioType} • ${sizeMb} MB",
                                        color = MaruTextMuted,
                                        fontSize = 11.5.sp
                                    )
                                }
                                IconButton(onClick = { DesktopPlatform.revealInExplorer(File(ep.localFilePath)) }) {
                                    Icon(Icons.Filled.FolderOpen, contentDescription = "Show file", tint = MaruTextMuted, modifier = Modifier.size(18.dp))
                                }
                                IconButton(onClick = { DesktopTorrentEngine.removeDownload(ep.mediaId, ep.episodeNumber) }) {
                                    Icon(Icons.Filled.DeleteOutline, contentDescription = "Delete", tint = Color(0xFFFF8A80), modifier = Modifier.size(18.dp))
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// SEARCH & BROWSE SCREEN
// ============================================================================
@Composable
fun SearchScreen(
    controller: NanamiDesktopController,
    searchFocusRequester: FocusRequester,
    hasMiniplayer: Boolean
) {
    val query by controller.searchQuery.collectAsState()
    val genre by controller.searchGenre.collectAsState()
    val format by controller.searchFormat.collectAsState()
    val sort by controller.searchSort.collectAsState()
    val adult by controller.searchAdult.collectAsState()
    val results by controller.searchResults.collectAsState()
    val loading by controller.searchLoading.collectAsState()
    val hasMore by controller.searchHasMore.collectAsState()
    val error by controller.searchError.collectAsState()
    val prefs by controller.prefs.collectAsState()

    var localQuery by remember(query) { mutableStateOf(query) }
    var adultConfirmTaps by remember { mutableStateOf(0) }

    val genres = listOf(null to "All Genres", "Action" to "Action", "Romance" to "Romance", "Comedy" to "Comedy", "Fantasy" to "Fantasy", "Slice of Life" to "Slice of Life", "Drama" to "Drama", "Sci-Fi" to "Sci-Fi", "Music" to "Music")
    val formats = listOf(null to "All Formats", "TV" to "TV", "MOVIE" to "Movie", "OVA" to "OVA", "ONA" to "ONA")

    Column(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
        // Sticky Search Bar + Chips
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(CrunchyBgBlack)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(
                    value = localQuery,
                    onValueChange = { localQuery = it },
                    placeholder = { Text("Search anime by title (Ctrl+K)...", color = MaruTextMuted) },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Filled.Search, contentDescription = null, tint = CrunchyOrange) },
                    trailingIcon = {
                        if (localQuery.isNotEmpty()) {
                            IconButton(onClick = {
                                localQuery = ""
                                controller.updateSearchParams(query = "")
                            }) {
                                Icon(Icons.Filled.Close, contentDescription = "Clear", tint = MaruTextMuted)
                            }
                        }
                    },
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = CrunchyOrange,
                        unfocusedBorderColor = CrunchyBorder,
                        focusedContainerColor = CrunchyCardBg,
                        unfocusedContainerColor = CrunchyCardBg,
                        focusedTextColor = Color.White,
                        unfocusedTextColor = Color.White
                    ),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.weight(1f).focusRequester(searchFocusRequester)
                )
                Button(
                    onClick = { controller.updateSearchParams(query = localQuery) },
                    shape = RoundedCornerShape(10.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                    modifier = Modifier.height(54.dp)
                ) {
                    Text("Search", fontWeight = FontWeight.ExtraBold)
                }
            }

            // Genre chips + Format + 18+ Adult toggle (with 3-tap unlock if NSFW is hidden)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                genres.forEach { (gVal, gLabel) ->
                    val sel = genre == gVal && !adult
                    FilterChipBox(gLabel, sel) {
                        controller.updateSearchParams(query = localQuery, genre = gVal, adult = false)
                    }
                }
                Box(Modifier.width(1.dp).height(20.dp).background(CrunchyBorder))
                formats.forEach { (fVal, fLabel) ->
                    val sel = format == fVal && !adult
                    FilterChipBox(fLabel, sel, teal = true) {
                        controller.updateSearchParams(query = localQuery, format = fVal, adult = false)
                    }
                }
                Box(Modifier.width(1.dp).height(20.dp).background(CrunchyBorder))
                Surface(
                    shape = RoundedCornerShape(6.dp),
                    color = if (adult) Color(0xFF4A1922) else CrunchyCardBg,
                    border = BorderStroke(1.dp, if (adult) Color(0xFFE05260) else CrunchyBorder),
                    modifier = Modifier.clickable {
                        if (adult) {
                            adultConfirmTaps = 0
                            controller.updateSearchParams(query = localQuery, adult = false)
                        } else if (!prefs.hideNsfw) {
                            controller.updateSearchParams(query = localQuery, adult = true)
                        } else {
                            adultConfirmTaps++
                            if (adultConfirmTaps >= 3) {
                                adultConfirmTaps = 0
                                controller.updateSearchParams(query = localQuery, adult = true)
                            } else {
                                controller.showToast("Tap 18+ ${3 - adultConfirmTaps} more time(s) to browse adult anime")
                            }
                        }
                    }
                ) {
                    Text(
                        text = if (adult) "18+ Active" else "18+ Adult",
                        color = if (adult) Color(0xFFFFB3BA) else MaruTextMuted,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.ExtraBold,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
                    )
                }
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

        when {
            error != null && results.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(error!!, color = Color.White, fontWeight = FontWeight.Bold)
                        Button(
                            onClick = { controller.runSearch(resetPage = true) },
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                        ) { Text("Retry", fontWeight = FontWeight.ExtraBold) }
                    }
                }
            }
            loading && results.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CrunchyOrange)
                }
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(164.dp),
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 14.dp, bottom = if (hasMiniplayer) 104.dp else 36.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(18.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    items(results, key = { it.mediaId }) { media ->
                        PosterCard(media = media, onClick = { controller.openSeriesDetail(media) })
                    }
                    if (hasMore) {
                        item {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                OutlinedButton(
                                    onClick = { controller.runSearch(resetPage = false) },
                                    border = BorderStroke(1.dp, CrunchyOrange)
                                ) {
                                    Text("Load More", color = CrunchyOrange, fontWeight = FontWeight.Bold)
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
internal fun FilterChipBox(label: String, selected: Boolean, teal: Boolean = false, onClick: () -> Unit) {
    val accent = if (teal) CrunchyTeal else CrunchyOrange
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = if (selected) accent else CrunchyCardBg,
        border = BorderStroke(1.dp, if (selected) accent else CrunchyBorder),
        modifier = Modifier.clickable(onClick = onClick)
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 7.dp)
        )
    }
}

// ============================================================================
// ANILIST SOCIAL SCREEN
// ============================================================================
@Composable
fun SocialScreen(
    controller: NanamiDesktopController,
    hasMiniplayer: Boolean
) {
    val activities by controller.activities.collectAsState()
    val loading by controller.socialLoading.collectAsState()
    val followingOnly by controller.socialFollowingOnly.collectAsState()
    val prefs by controller.prefs.collectAsState()
    val scope = rememberCoroutineScope()

    var composerOpen by remember { mutableStateOf(false) }
    var draftText by remember { mutableStateOf("") }
    var uploadingImage by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            FilterChipBox("Global Feed", !followingOnly) { controller.setSocialScope(false) }
            FilterChipBox("Following", followingOnly, teal = true) { controller.setSocialScope(true) }
            Spacer(Modifier.weight(1f))
            if (prefs.activeAccount != null) {
                Button(
                    onClick = { composerOpen = !composerOpen },
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                ) {
                    Icon(Icons.Filled.Edit, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("New Post", fontWeight = FontWeight.ExtraBold, fontSize = 13.sp)
                }
            }
            IconButton(onClick = { controller.loadSocial() }) {
                Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = MaruTextMuted)
            }
        }
        HorizontalDivider(color = Color.White.copy(alpha = 0.06f))

        if (composerOpen) {
            GlassCard(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp)) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = draftText,
                        onValueChange = { draftText = it },
                        placeholder = { Text("Share an anime update on AniList...", color = MaruTextMuted) },
                        minLines = 3,
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = CrunchyOrange,
                            unfocusedBorderColor = CrunchyBorder,
                            focusedTextColor = Color.White,
                            unfocusedTextColor = Color.White
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedButton(
                            onClick = {
                                val file = DesktopPlatform.pickImageFile() ?: return@OutlinedButton
                                uploadingImage = true
                                scope.launch {
                                    runCatching { DesktopPlatform.uploadImageToCatbox(file) }
                                        .onSuccess { url -> draftText = "$draftText\nimg420($url)".trim() }
                                        .onFailure { controller.showToast("Image upload failed: ${it.message}") }
                                    uploadingImage = false
                                }
                            },
                            enabled = !uploadingImage,
                            border = BorderStroke(1.dp, CrunchyBorder)
                        ) {
                            Icon(Icons.Filled.Image, contentDescription = null, tint = CrunchyTeal, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(5.dp))
                            Text(if (uploadingImage) "Uploading..." else "Attach Image", color = CrunchyTeal, fontSize = 12.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick = { composerOpen = false }) { Text("Cancel", color = MaruTextMuted) }
                        Button(
                            onClick = {
                                if (draftText.isNotBlank()) {
                                    controller.postSocialActivity(draftText.trim())
                                    draftText = ""
                                    composerOpen = false
                                }
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                        ) { Text("Post", fontWeight = FontWeight.ExtraBold) }
                    }
                }
            }
        }

        if (loading && activities.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = CrunchyOrange)
            }
        } else {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 12.dp, bottom = if (hasMiniplayer) 104.dp else 36.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                items(activities, key = { it.id }) { act ->
                    GlassCard(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                CrossfadeImage(
                                    model = act.userAvatar,
                                    contentDescription = act.userName,
                                    modifier = Modifier.size(34.dp).clip(CircleShape)
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(act.userName, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    val subtitle = listOfNotNull(act.status?.replaceFirstChar { it.uppercase() }, act.progress, act.mediaTitle).joinToString(" ")
                                    if (subtitle.isNotBlank()) {
                                        Text(subtitle, color = CrunchyTeal, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                                    }
                                }
                                if (act.mediaCover != null && act.rawMedia != null) {
                                    CrossfadeImage(
                                        model = act.mediaCover,
                                        contentDescription = act.mediaTitle,
                                        modifier = Modifier
                                            .width(42.dp)
                                            .height(60.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .clickable { controller.openSeriesDetail(act.rawMedia!!) }
                                    )
                                }
                            }
                            if (!act.text.isNullOrBlank()) {
                                val cleaned = remember(act.text) {
                                    act.text.orEmpty().replace(Regex("<[^>]+>"), " ").replace(Regex("\\s+"), " ").trim()
                                }
                                Text(cleaned, color = Color(0xFFDDE0EA), fontSize = 13.5.sp, lineHeight = 19.5.sp)
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(6.dp))
                                        .clickable { controller.toggleActivityLike(act.id) }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (act.isLiked) Icons.Filled.Favorite else Icons.Filled.FavoriteBorder,
                                        contentDescription = "Like",
                                        tint = if (act.isLiked) CrunchyOrange else MaruTextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(act.likeCount.toString(), color = if (act.isLiked) CrunchyOrange else MaruTextMuted, fontSize = 12.sp)
                                }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Icon(Icons.Filled.ChatBubbleOutline, contentDescription = null, tint = MaruTextMuted, modifier = Modifier.size(15.dp))
                                    Text(act.replyCount.toString(), color = MaruTextMuted, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// ACCOUNT & SETTINGS SCREEN
// ============================================================================
@Composable
fun AccountSettingsScreen(
    controller: NanamiDesktopController,
    hasMiniplayer: Boolean,
    onExitForInstaller: () -> Unit
) {
    val prefs by controller.prefs.collectAsState()
    val signInBusy by controller.signInBusy.collectAsState()
    val updateState by controller.updateState.collectAsState()

    LazyColumn(
        modifier = Modifier.fillMaxSize().background(CrunchyBgBlack),
        contentPadding = PaddingValues(start = 24.dp, end = 24.dp, top = 16.dp, bottom = if (hasMiniplayer) 104.dp else 40.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // AniList Accounts Card
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassSectionHeader("AniList Accounts", Icons.Filled.AccountCircle)
                    if (prefs.accounts.isEmpty()) {
                        Text(
                            "Sign in with AniList to sync your watchlists, episode progress, scores, and Social feed across Android and Desktop.",
                            color = MaruTextMuted,
                            fontSize = 13.sp,
                            lineHeight = 18.5.sp
                        )
                    } else {
                        prefs.accounts.forEach { acc ->
                            val isActive = acc.userId == prefs.activeAccount?.userId
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(if (isActive) CrunchyOrange.copy(alpha = 0.14f) else CrunchySurface)
                                    .border(1.dp, if (isActive) CrunchyOrange.copy(alpha = 0.6f) else CrunchyBorder, RoundedCornerShape(8.dp))
                                    .clickable {
                                        DesktopStore.update { it.copy(activeAccountUserId = acc.userId) }
                                        controller.refreshUserLists()
                                    }
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CrossfadeImage(acc.avatarUrl, acc.username, Modifier.size(34.dp).clip(CircleShape))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(acc.username, color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                                    Text(
                                        if (isActive) "Active Account" else "Click to switch",
                                        color = if (isActive) CrunchyOrange else MaruTextMuted,
                                        fontSize = 11.5.sp
                                    )
                                }
                                TextButton(onClick = {
                                    DesktopStore.removeAccount(acc.userId)
                                    controller.refreshUserLists()
                                }) {
                                    Text("Sign Out", color = Color(0xFFFF8A80), fontSize = 12.sp)
                                }
                            }
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = { controller.signInWithAniListBrowser() },
                            enabled = !signInBusy,
                            shape = RoundedCornerShape(8.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                        ) {
                            Text(
                                if (signInBusy) "Waiting for Browser..." else "Sign In with AniList (Browser)",
                                fontWeight = FontWeight.ExtraBold
                            )
                        }
                        if (signInBusy) {
                            OutlinedButton(
                                onClick = { controller.cancelAniListSignIn() },
                                border = BorderStroke(1.dp, CrunchyBorder)
                            ) { Text("Cancel", color = Color.White) }
                        }
                    }
                }
            }
        }

        // Playback Preferences Card
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    GlassSectionHeader("Playback Preferences", Icons.Filled.PlayCircle)

                    Text("Preferred Audio", color = MaruTextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("SUB" to "Subtitled (Japanese)", "DUB" to "English Dub").forEach { (id, label) ->
                            FilterChipBox(label, prefs.preferredAudio == id) {
                                DesktopStore.update { it.copy(preferredAudio = id) }
                            }
                        }
                    }

                    Text("Preferred Quality", color = MaruTextMuted, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("4K", "1080p", "720p").forEach { q ->
                            FilterChipBox(q, prefs.preferredQuality == q, teal = true) {
                                DesktopStore.update { it.copy(preferredQuality = q) }
                            }
                        }
                    }

                    GlassFeatureRow(
                        label = "Auto-Skip Opening (OP)",
                        subtitle = "Automatically jump past detected AniSkip opening themes",
                        checked = prefs.autoSkipOp,
                        onCheckedChange = { v -> DesktopStore.update { it.copy(autoSkipOp = v) } }
                    )
                    GlassFeatureRow(
                        label = "Auto-Skip Ending (ED)",
                        subtitle = "Automatically jump past ending credits",
                        checked = prefs.autoSkipEd,
                        onCheckedChange = { v -> DesktopStore.update { it.copy(autoSkipEd = v) } }
                    )
                    GlassFeatureRow(
                        label = "Auto-Play Next Episode",
                        subtitle = "Continue automatically to the next episode when playback ends",
                        checked = prefs.autoNext,
                        onCheckedChange = { v -> DesktopStore.update { it.copy(autoNext = v) } }
                    )
                    GlassFeatureRow(
                        label = "Hide 18+ Adult Content",
                        subtitle = "Filters adult anime from Home and Search unless explicitly unlocked",
                        checked = prefs.hideNsfw,
                        onCheckedChange = { v ->
                            DesktopStore.update { it.copy(hideNsfw = v) }
                            controller.loadHome()
                        }
                    )
                }
            }
        }

        // Subtitle Appearance Card
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassSectionHeader("Subtitles & libass Styling", Icons.Filled.Subtitles, color = CrunchyTeal)
                    Text("Subtitle Scale: ${(prefs.subtitleScale * 100).toInt()}%", color = Color.White, fontSize = 13.sp)
                    Slider(
                        value = prefs.subtitleScale,
                        onValueChange = { s ->
                            DesktopStore.update { it.copy(subtitleScale = s) }
                            controller.mpv.applySubtitleStyle(s, prefs.subtitleMarginY, prefs.subtitleColorHex, prefs.subtitleBgOpacity)
                        },
                        valueRange = 0.6f..1.8f,
                        colors = SliderDefaults.colors(thumbColor = CrunchyOrange, activeTrackColor = CrunchyOrange)
                    )
                    Text("Bottom Margin: ${prefs.subtitleMarginY}px", color = Color.White, fontSize = 13.sp)
                    Slider(
                        value = prefs.subtitleMarginY.toFloat(),
                        onValueChange = { m ->
                            val iv = m.toInt()
                            DesktopStore.update { it.copy(subtitleMarginY = iv) }
                            controller.mpv.applySubtitleStyle(prefs.subtitleScale, iv, prefs.subtitleColorHex, prefs.subtitleBgOpacity)
                        },
                        valueRange = 0f..90f,
                        colors = SliderDefaults.colors(thumbColor = CrunchyOrange, activeTrackColor = CrunchyOrange)
                    )
                }
            }
        }

        // Downloads Storage Card
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassSectionHeader("Downloads & Storage", Icons.Filled.Download)
                    Text(
                        text = DesktopStore.defaultDownloadsDir().absolutePath,
                        color = MaruTextMuted,
                        fontSize = 12.5.sp
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedButton(
                            onClick = {
                                val chosen = DesktopPlatform.pickFolder(DesktopStore.defaultDownloadsDir())
                                if (chosen != null) {
                                    DesktopStore.update { it.copy(downloadDir = chosen.absolutePath) }
                                    controller.showToast("Download folder updated")
                                }
                            },
                            border = BorderStroke(1.dp, CrunchyBorder)
                        ) { Text("Change Folder", color = Color.White) }
                        OutlinedButton(
                            onClick = { DesktopPlatform.revealInExplorer(DesktopStore.defaultDownloadsDir()) },
                            border = BorderStroke(1.dp, CrunchyTeal.copy(alpha = 0.55f))
                        ) { Text("Open Folder", color = CrunchyTeal) }
                    }
                }
            }
        }

        // About & Updates Card (What's New + Check Updates + Subtle Rotator Button)
        item {
            GlassCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    GlassSectionHeader("About & Updates", Icons.Filled.SystemUpdate)
                    Text(
                        text = "Nanami Anime Desktop (KMP) • v${DesktopBuildInfo.VERSION_NAME}",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = "Single-codebase Kotlin Multiplatform engine with libmpv Skia rendering & libtorrent4j.",
                        color = MaruTextMuted,
                        fontSize = 12.5.sp
                    )

                    if (!updateState.statusText.isNullOrBlank()) {
                        Text(
                            text = updateState.statusText!!,
                            color = if (updateState.availableRelease != null) CrunchyTeal else CrunchyOrange,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold
                        )
                    }
                    if (updateState.installing) {
                        LinearProgressIndicator(
                            progress = { (updateState.progressPercent / 100f).coerceIn(0f, 1f) },
                            color = CrunchyOrange,
                            trackColor = CrunchySurface,
                            modifier = Modifier.fillMaxWidth().height(5.dp).clip(CircleShape)
                        )
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (updateState.availableRelease != null) {
                            Button(
                                onClick = { controller.installAvailableUpdate(onExitForInstaller) },
                                enabled = !updateState.installing,
                                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                            ) {
                                Text("Install v${updateState.availableRelease!!.version}", fontWeight = FontWeight.ExtraBold)
                            }
                        } else {
                            Button(
                                onClick = { controller.checkForUpdates(rotatorChannel = false) },
                                enabled = !updateState.checking,
                                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                            ) {
                                Text(if (updateState.checking) "Checking..." else "Check for Updates", fontWeight = FontWeight.ExtraBold)
                            }
                        }
                        OutlinedButton(
                            onClick = { controller.openWhatsNew() },
                            border = BorderStroke(1.dp, CrunchyBorder)
                        ) {
                            Text("What's New", color = Color.White, fontWeight = FontWeight.SemiBold)
                        }
                    }

                    // Muted subtle Rotator channel button (matches Android parity!)
                    TextButton(
                        onClick = { controller.checkForUpdates(rotatorChannel = true) },
                        enabled = !updateState.checking && !updateState.installing,
                        modifier = Modifier.align(Alignment.Start)
                    ) {
                        Text(
                            text = "Install Latest Rotator (Testing)",
                            color = MaruTextMuted.copy(alpha = 0.78f),
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.Medium
                        )
                    }
                }
            }
        }
    }
}
