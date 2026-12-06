package io.maru.manime.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.extensions.CrunchyrollStreamEngine
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.player.PlayerScreen
import io.maru.manime.torrent.OfflineEpisodeEntry
import io.maru.manime.torrent.OfflineVault
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.torrent.selectDownloadCandidates
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.rememberDeviceFormFactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal fun OfflineEpisodeEntry.toAnimeSummary() = AnimeMedia(
    mediaId = mediaId,
    title = animeTitle,
    titleEnglish = animeTitle,
    titleRomaji = animeTitle,
    coverUrl = coverUrl ?: thumbnailUrl,
    bannerUrl = thumbnailUrl,
    accentColor = null,
    episodes = null,
    format = "TV",
    status = null,
    season = null,
    seasonYear = null,
    averageScore = null,
    genres = emptyList(),
    description = null,
    siteUrl = null,
    isAdult = isAdultContent == true,
    nextEpisode = null,
    nextEpisodeAt = null,
    externalLinks = emptyList(),
    listEntryId = null,
    listStatus = null,
    progress = 0,
    score = null,
    notes = null,
    isPrivate = false,
    updatedAt = null,
    hasEnglishDubCast = audioType == "DUB" || audioType == "DUAL_AUDIO" || KnownDubRegistry.isKnownDub(mediaId),
    hasKnownAdultRating = isAdultContent != null
)

private val defaultAniListTabs = listOf("Watching", "Planning", "Completed", "Paused", "Dropped")

enum class ListSortOption(val displayName: String) {
    RECENTLY_ADDED("Recently Added"),
    RECENTLY_RELEASED("Recently Released"),
    RATING_THEN_RECENTLY_RELEASED("Rating, Then Released"),
    RATING_THEN_RECENTLY_ADDED("Rating, Then Added"),
    RATING_THEN_ALPHABETICAL("Rating, Then A-Z"),
    ALPHABETICAL("Alphabetical (A-Z)");

    fun sort(items: List<AnimeMedia>): List<AnimeMedia> {
        return when (this) {
            RECENTLY_ADDED -> items.sortedByDescending { it.addedToListSortKey }
            RECENTLY_RELEASED -> items.sortedWith(
                compareByDescending<AnimeMedia> { it.releaseSortKey }
                    .thenByDescending { it.addedToListSortKey }
            )
            RATING_THEN_RECENTLY_RELEASED -> items.sortedWith(
                compareByDescending<AnimeMedia> { it.score ?: 0.0 }
                    .thenByDescending { it.releaseSortKey }
                    .thenByDescending { it.addedToListSortKey }
            )
            RATING_THEN_RECENTLY_ADDED -> items.sortedWith(
                compareByDescending<AnimeMedia> { it.score ?: 0.0 }
                    .thenByDescending { it.addedToListSortKey }
            )
            RATING_THEN_ALPHABETICAL -> items.sortedWith(
                compareByDescending<AnimeMedia> { it.score ?: 0.0 }
                    .thenBy { it.title.lowercase() }
            )
            ALPHABETICAL -> items.sortedBy { it.title.lowercase() }
        }
    }
}

@Composable
fun ProfileScreen(
    allLists: Map<String, List<AnimeMedia>>,
    anilistToken: String,
    prefs: MAnimePrefs? = null,
    hideNsfwContent: Boolean = true,
    pendingSyncCount: Int = 0,
    isSyncingQueue: Boolean = false,
    isLoading: Boolean = false,
    loadFailed: Boolean = false,
    onRetry: () -> Unit = {},
    onLoginClick: () -> Unit,
    onAnimeClick: (AnimeMedia) -> Unit,
    onMediaUpdated: (AnimeMedia) -> Unit = {},
    onPlaybackVisibilityChange: (Boolean) -> Unit = {},
    onCastOffline: (OfflineEpisodeEntry) -> Unit = {},
    activeCastKey: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV
    val posterMinSize = if (formFactor == NanamiDeviceFormFactor.PHONE) 140.dp else 156.dp
    val allOfflineEpisodes by TorrentStreamService.offlineEpisodes.collectAsState()
    val offlineEpisodes = remember(allOfflineEpisodes, hideNsfwContent) {
        if (hideNsfwContent) allOfflineEpisodes.filter { it.isAdultContent == false } else allOfflineEpisodes
    }
    val watchedProgressByMediaId = remember(allLists) {
        buildMap<Int, Int> {
            allLists.values.asSequence().flatten().forEach { media ->
                val effectiveProgress = if (media.listStatus == "COMPLETED" && (media.episodes ?: 0) > 0) {
                    maxOf(media.progress, media.episodes ?: 0)
                } else {
                    media.progress
                }
                val prev = this[media.mediaId] ?: 0
                if (effectiveProgress > prev) this[media.mediaId] = effectiveProgress
            }
        }
    }
    var activeOfflinePlaying by remember { mutableStateOf<OfflineEpisodeEntry?>(null) }
    var selectedOfflineSeriesId by rememberSaveable { mutableStateOf<Int?>(null) }
    var selectedCategory by rememberSaveable(isTv) { mutableStateOf(if (isTv) "Watching" else "Downloads") }
    var deleteCandidate by remember { mutableStateOf<OfflineEpisodeEntry?>(null) }
    var isVaultLoading by remember { mutableStateOf(true) }
    val retryingDownloads = remember { mutableStateMapOf<Pair<Int, Int>, Boolean>() }

    val savedSortStr by prefs?.myListsSortOption?.collectAsState(initial = ListSortOption.RECENTLY_ADDED.name)
        ?: remember { mutableStateOf(ListSortOption.RECENTLY_ADDED.name) }
    var selectedSortOption by rememberSaveable { mutableStateOf(ListSortOption.RECENTLY_ADDED) }

    LaunchedEffect(savedSortStr) {
        val found = runCatching { ListSortOption.valueOf(savedSortStr) }.getOrNull()
        if (found != null && found != selectedSortOption) {
            selectedSortOption = found
        }
    }

    val notifyPlaybackVisibility by rememberUpdatedState(onPlaybackVisibilityChange)
    val playingEntry = activeOfflinePlaying?.takeUnless { hideNsfwContent && it.isAdultContent != false }
    val isOfflinePlayerVisible = playingEntry != null && prefs != null

    LaunchedEffect(hideNsfwContent, isVaultLoading) {
        if (hideNsfwContent && activeOfflinePlaying?.isAdultContent != false) activeOfflinePlaying = null
        if (!isVaultLoading && selectedOfflineSeriesId != null && offlineEpisodes.none { it.mediaId == selectedOfflineSeriesId }) {
            selectedOfflineSeriesId = null
        }
    }

    LaunchedEffect(Unit) {
        TorrentStreamService.loadOfflineVault(context)
        isVaultLoading = false
    }

    DisposableEffect(isOfflinePlayerVisible) {
        if (isOfflinePlayerVisible) notifyPlaybackVisibility(true)
        onDispose {
            if (isOfflinePlayerVisible) notifyPlaybackVisibility(false)
        }
    }

    if (playingEntry != null && prefs != null) {
        val entry = playingEntry
        val preferredAudio by prefs.preferredAudio.collectAsState(initial = "SUB")
        val cachedMedia = allLists.values.asSequence().flatten().firstOrNull { it.mediaId == entry.mediaId }
        val playerMedia = cachedMedia?.let { media ->
            if (!media.hasKnownAdultRating && entry.isAdultContent != null) {
                media.copy(isAdult = entry.isAdultContent, hasKnownAdultRating = true)
            } else media
        } ?: entry.toAnimeSummary()
        val seriesCompletedEps = remember(offlineEpisodes, entry.mediaId) {
            offlineEpisodes
                .filter { it.mediaId == entry.mediaId && it.isCompleted }
                .sortedBy { it.episodeNumber }
        }
        val currentIdx = seriesCompletedEps.indexOfFirst { it.episodeNumber == entry.episodeNumber }
        val prevOffline = if (currentIdx > 0) seriesCompletedEps[currentIdx - 1] else null
        val nextOffline = if (currentIdx >= 0 && currentIdx < seriesCompletedEps.lastIndex) seriesCompletedEps[currentIdx + 1] else null

        PlayerScreen(
            media = playerMedia,
            episodeNum = entry.episodeNumber,
            episodeTitle = entry.episodeTitle,
            initialAudioMode = if (entry.audioType == "DUAL_AUDIO") preferredAudio else entry.audioType,
            hasEnglishDub = entry.audioType == "DUB" || entry.audioType == "DUAL_AUDIO" || playerMedia.hasEnglishDub,
            prefs = prefs,
            onEpisodeWatched = { episode ->
                onMediaUpdated(playerMedia.copy(progress = maxOf(playerMedia.progress, episode)))
            },
            onSwitchEpisode = { targetEp ->
                val match = seriesCompletedEps.firstOrNull { it.episodeNumber == targetEp }
                    ?: if (targetEp < entry.episodeNumber) prevOffline else nextOffline
                if (match != null) activeOfflinePlaying = match
            },
            hasPrevEpisode = prevOffline != null,
            hasNextEpisode = nextOffline != null,
            offlineOnly = true,
            onBack = { activeOfflinePlaying = null }
        )
        return
    }

    // Order strictly: Downloads FIRST, followed by the AniList Lists!
    val aniListTabNames = remember(allLists) {
        if (allLists.isEmpty()) {
            defaultAniListTabs
        } else {
            val ordered = LinkedHashSet<String>()
            if (allLists.containsKey("Watching")) {
                ordered += "Watching"
            }
            for ((name, items) in allLists) {
                if (name != "Watching" && (items.isNotEmpty() || name in setOf("Planning", "Paused", "Dropped"))) {
                    ordered += name
                }
            }
            if (ordered.isEmpty()) defaultAniListTabs else ordered.toList()
        }
    }
    val availableCategories = remember(aniListTabNames, isTv) {
        if (isTv) aniListTabNames else listOf("Downloads") + aniListTabNames
    }

    val tabListState = rememberLazyListState()
    val pagerState = rememberPagerState(
        initialPage = availableCategories.indexOf(selectedCategory).coerceAtLeast(0),
        pageCount = { availableCategories.size.coerceAtLeast(1) }
    )

    LaunchedEffect(availableCategories, isTv) {
        if (selectedCategory !in availableCategories) {
            selectedCategory = if (isTv) (aniListTabNames.firstOrNull() ?: "Watching") else "Downloads"
        }
        val targetIdx = availableCategories.indexOf(selectedCategory)
        if (targetIdx >= 0 && !pagerState.isScrollInProgress && pagerState.currentPage != targetIdx) {
            pagerState.scrollToPage(targetIdx)
        }
    }

    LaunchedEffect(pagerState, availableCategories) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            val cat = availableCategories.getOrNull(page) ?: return@collect
            if (selectedCategory != cat) {
                selectedCategory = cat
                if (cat != "Downloads") selectedOfflineSeriesId = null
            }
        }
    }

    val visualSelectedCategory = availableCategories.getOrNull(pagerState.targetPage) ?: selectedCategory
    LaunchedEffect(pagerState.targetPage, availableCategories.size) {
        val idx = pagerState.targetPage
        if (idx in availableCategories.indices) {
            tabListState.animateScrollToItem((idx - 1).coerceAtLeast(0))
        }
    }

    val selectedSeries = remember(offlineEpisodes, selectedOfflineSeriesId) {
        offlineEpisodes.filter { it.mediaId == selectedOfflineSeriesId }.sortedBy { it.episodeNumber }
    }
    BackHandler(enabled = selectedCategory == "Downloads" && selectedSeries.isNotEmpty()) {
        selectedOfflineSeriesId = null
    }

    val currentList = remember(allLists, selectedCategory) {
        if (selectedCategory == "Downloads") emptyList()
        else allLists[selectedCategory].orEmpty().distinctBy { it.mediaId }
    }

    LaunchedEffect(selectedCategory, currentList) {
        if (selectedCategory != "Downloads" && currentList.isNotEmpty()) {
            KnownDubRegistry.verifyCandidatesInBackground(context, currentList, maxProbes = 10)
        }
    }

    fun retryFailedDownload(item: OfflineEpisodeEntry) {
        val key = item.mediaId to item.episodeNumber
        if (retryingDownloads[key] == true) return
        if (item.isAdultContent == false && TorrentStreamService.retryOfflineDownload(context, item)) {
            Toast.makeText(context, "Retrying Episode ${item.episodeNumber} download…", Toast.LENGTH_SHORT).show()
            return
        }
        scope.launch {
            retryingDownloads[key] = true
            try {
                val currentMedia = try {
                    withContext(Dispatchers.IO) {
                        AniListClient.getMediaDetail(item.mediaId, anilistToken.ifBlank { null })
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
                if (item.isAdultContent == null && currentMedia?.hasKnownAdultRating != true) {
                    Toast.makeText(context, "Could not verify this title. Try again when online.", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                val isExplicitAdult = item.isAdultContent == true || currentMedia?.let {
                    isExplicitAdultAnime(it.isAdult, it.genres)
                } == true
                val prefQual = prefs?.preferredQuality?.first() ?: item.quality
                val streams = CrunchyrollStreamEngine.resolveRankedStreams(
                    anilistId = item.mediaId,
                    animeTitle = currentMedia?.title ?: item.animeTitle,
                    episodeNum = item.episodeNumber,
                    preferredAudio = item.audioType.takeIf { it == "DUB" || it == "SUB" } ?: "SUB",
                    preferredQuality = prefQual,
                    isMovie = currentMedia?.format == "MOVIE",
                    altTitles = currentMedia?.candidateTitlesForStream.orEmpty(),
                    isStandalone = currentMedia?.isStandaloneFeature == true,
                    isAdult = isExplicitAdult,
                    genres = currentMedia?.genres.orEmpty(),
                    isMusicOrConcert = currentMedia?.isMusicOrConcert == true,
                    trailerYoutubeId = currentMedia?.trailerYoutubeId,
                    externalLinks = currentMedia?.externalLinks.orEmpty()
                )
                val candidates = selectDownloadCandidates(streams, item.audioType, requireVerifiedAdultEpisode = isExplicitAdult)
                if (candidates.isEmpty()) {
                    Toast.makeText(context, "No active download sources found right now.", Toast.LENGTH_SHORT).show()
                } else {
                    val primary = candidates.first()
                    TorrentStreamService.startOfflineDownload(
                        context = context,
                        magnetUri = primary.url,
                        fileIdx = primary.fileIdx,
                        mediaId = item.mediaId,
                        animeTitle = item.animeTitle,
                        episodeNum = item.episodeNumber,
                        episodeTitle = item.episodeTitle,
                        coverUrl = item.coverUrl,
                        thumbnailUrl = item.thumbnailUrl,
                        audioType = primary.audioType,
                        quality = primary.quality,
                        candidates = candidates,
                        isAdultContent = isExplicitAdult
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, "Could not restart download.", Toast.LENGTH_SHORT).show()
            } finally {
                retryingDownloads.remove(key)
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
    ) {
        // Top Tab Strip: Downloads followed by AniList Lists (auto-scrolls with HorizontalPager swipes)
        LazyRow(
            state = tabListState,
            modifier = Modifier
                .fillMaxWidth()
                .background(CrunchyBgBlack)
                .selectableGroup(),
            contentPadding = PaddingValues(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            itemsIndexed(availableCategories, key = { _, cat -> cat }) { index, category ->
                val isSelected = visualSelectedCategory == category
                val count = if (category == "Downloads") {
                    offlineEpisodes.size
                } else {
                    allLists[category]?.size ?: 0
                }
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) Color.White else MaruTextMuted,
                    animationSpec = tween(160),
                    label = "tab_text_color"
                )
                val indicatorColor by animateColorAsState(
                    targetValue = if (isSelected) CrunchyOrange else Color.Transparent,
                    animationSpec = tween(180),
                    label = "tab_indicator_color"
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .width(IntrinsicSize.Max)
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                        .selectable(selected = isSelected, role = Role.Tab) {
                            selectedCategory = category
                            selectedOfflineSeriesId = null
                            scope.launch { pagerState.animateScrollToPage(index) }
                        }
                        .padding(top = 8.dp)
                ) {
                    Text(
                        text = if (count > 0) "$category ($count)" else category,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = textColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(indicatorColor, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                    )
                }
            }
        }

        HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

        // Optional Offline Sync Queue or Guest Mode Banner (never blocks list management!)
        if (pendingSyncCount > 0 && anilistToken.isNotBlank()) {
            Surface(
                color = Color(0xFF141820),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = if (isSyncingQueue) Icons.Default.Sync else Icons.Default.CloudQueue,
                        contentDescription = null,
                        tint = CrunchyTeal,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = if (isSyncingQueue) {
                            "Syncing $pendingSyncCount offline update${if (pendingSyncCount == 1) "" else "s"} to AniList…"
                        } else {
                            "$pendingSyncCount offline update${if (pendingSyncCount == 1) "" else "s"} queued • Will sync automatically when online"
                        },
                        fontSize = 11.5.sp,
                        color = CrunchyTeal,
                        fontWeight = FontWeight.Medium
                    )
                }
            }
            HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)
        } else if (anilistToken.isBlank() && selectedCategory != "Downloads") {
            Surface(
                color = CrunchySurface,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Managing lists on this device. Connect AniList anytime for cloud sync.",
                        fontSize = 11.5.sp,
                        color = MaruTextMuted,
                        modifier = Modifier.weight(1f)
                    )
                    TextButton(onClick = onLoginClick) {
                        Text("Connect", color = CrunchyOrange, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
            HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = 1,
            key = { page -> availableCategories.getOrNull(page) ?: page },
            modifier = Modifier.fillMaxSize()
        ) { page ->
            val activeCat = availableCategories.getOrNull(page) ?: return@HorizontalPager
            if (activeCat == "Downloads") {
                if (isVaultLoading && offlineEpisodes.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CrunchyOrange)
                    }
                } else if (offlineEpisodes.isEmpty()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        NanamiAnimeCastInfoNoticeCard(
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                        )
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(28.dp)
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(44.dp))
                                Text("No Downloads Yet", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    "Tap the download icon next to any episode to save it privately inside Nanami Anime for offline viewing or TV casting.",
                                    color = MaruTextMuted,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    val groupedSeries = remember(offlineEpisodes) {
                        offlineEpisodes.groupBy { it.mediaId }.values
                            .sortedByDescending { eps -> eps.maxOf { it.addedAt } }
                    }
                    val totalDownloadedBytes = remember(offlineEpisodes) {
                        offlineEpisodes.filter { it.isCompleted }.sumOf { it.sizeBytes }
                    }
                    var bulkDeleteSeriesEps by remember { mutableStateOf<List<OfflineEpisodeEntry>?>(null) }

                    bulkDeleteSeriesEps?.let { targetEps ->
                        val firstEp = targetEps.first()
                        val seriesTitle = firstEp.animeTitle
                        val seriesBytes = targetEps.filter { it.isCompleted }.sumOf { it.sizeBytes }
                        val activeInSeries = targetEps.count { !it.isCompleted && it.failure == null }
                        val sizeSuffix = seriesBytes.takeIf { it > 0L }?.let {
                            " (${android.text.format.Formatter.formatFileSize(context, it)})"
                        }.orEmpty()
                        val bodyText = buildString {
                            val noun = if (targetEps.size == 1) "episode" else "episodes"
                            append("Remove all ${targetEps.size} saved $noun for $seriesTitle$sizeSuffix?")
                            if (activeInSeries > 0) {
                                append("\n\nActive or queued downloads for this series will also be canceled.")
                            }
                        }
                        AlertDialog(
                            onDismissRequest = { bulkDeleteSeriesEps = null },
                            containerColor = CrunchySurface,
                            title = {
                                Text(
                                    text = "Delete Series Downloads?",
                                    color = Color.White,
                                    fontWeight = FontWeight.Bold
                                )
                            },
                            text = {
                                Text(text = bodyText, color = MaruTextMuted)
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        val mediaId = firstEp.mediaId
                                        bulkDeleteSeriesEps = null
                                        scope.launch {
                                            val removed = TorrentStreamService.deleteOfflineSeries(context, mediaId)
                                            if (removed > 0) {
                                                Toast.makeText(
                                                    context,
                                                    if (removed == 1) "Removed download for $seriesTitle"
                                                    else "Removed $removed downloads for $seriesTitle",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        }
                                    }
                                ) {
                                    Text(
                                        text = if (targetEps.size > 1) "Delete All (${targetEps.size})" else "Delete",
                                        color = Color(0xFFFF5252),
                                        fontWeight = FontWeight.Bold
                                    )
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { bulkDeleteSeriesEps = null }) {
                                    Text("Cancel", color = Color.White)
                                }
                            }
                        )
                    }

                    val miniBottom = LocalNanamiMiniplayerBottomPadding.current
                    LazyVerticalGrid(
                        columns = GridCells.Adaptive(posterMinSize),
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = 16.dp),
                        contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp + miniBottom),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "dl_cast_notice") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                NanamiAnimeCastInfoNoticeCard()
                                val doneCount = offlineEpisodes.count { it.isCompleted }
                                val summaryPrefix = if (totalDownloadedBytes > 0L) {
                                    "$doneCount downloaded · ${android.text.format.Formatter.formatFileSize(context, totalDownloadedBytes)} · "
                                } else ""
                                Text(
                                    text = "${summaryPrefix}Hold a cover to delete",
                                    fontSize = 12.sp,
                                    color = MaruTextMuted
                                )
                            }
                        }
                        items(groupedSeries, key = { "dl_series_${it.first().mediaId}" }) { eps ->
                            val seriesMedia = eps.first().toAnimeSummary()
                            val completedCount = eps.count { it.isCompleted }
                            val activeCount = eps.count { !it.isCompleted && it.failure == null }
                            val watchedProg = watchedProgressByMediaId[seriesMedia.mediaId] ?: 0
                            val watchedCount = eps.count { watchedProg >= it.episodeNumber }
                            val allEpsWatched = completedCount > 0 && watchedCount >= eps.size && activeCount == 0
                            val epCountLabel = when {
                                activeCount > 0 -> "$completedCount/${eps.size} Ready • Downloading…"
                                !allEpsWatched && watchedCount > 0 -> "${eps.size} Saved • $watchedCount/${eps.size} Watched"
                                else -> "${eps.size} ${if (eps.size == 1) "Episode" else "Episodes"} Saved"
                            }
                            PosterCard(
                                media = seriesMedia,
                                subtitleOverride = epCountLabel,
                                watched = allEpsWatched,
                                onLongClick = { bulkDeleteSeriesEps = eps },
                                onClick = {
                                    val cached = OfflineVault.getSeriesMetadata(context, seriesMedia.mediaId)?.media
                                    val fromLists = allLists.values.asSequence().flatten().firstOrNull { it.mediaId == seriesMedia.mediaId }
                                    val target = (fromLists ?: cached ?: seriesMedia).let { base ->
                                        base.copy(
                                            description = base.description?.takeIf { it.isNotBlank() } ?: cached?.description,
                                            genres = base.genres.ifEmpty { cached?.genres.orEmpty() },
                                            bannerUrl = base.bannerUrl ?: cached?.bannerUrl,
                                            coverUrl = base.coverUrl ?: cached?.coverUrl ?: seriesMedia.coverUrl,
                                            episodes = base.episodes ?: cached?.episodes,
                                            format = base.format ?: cached?.format,
                                            status = base.status ?: cached?.status,
                                            averageScore = base.averageScore ?: cached?.averageScore,
                                            hasEnglishDubCast = base.hasEnglishDubCast || (cached?.hasEnglishDubCast == true),
                                            progress = maxOf(base.progress, watchedProg)
                                        )
                                    }
                                    onAnimeClick(target)
                                }
                            )
                        }
                    }
                }
            } else {
                val listForTab = allLists[activeCat].orEmpty().distinctBy { it.mediaId }
                if (isLoading && listForTab.isEmpty() && anilistToken.isNotBlank()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CrunchyOrange)
                    }
                } else if (loadFailed && listForTab.isEmpty() && anilistToken.isNotBlank()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Couldn't refresh your AniList lists right now.", color = MaruTextMuted)
                            TextButton(onClick = onRetry) { Text("Try again", color = CrunchyOrange) }
                        }
                    }
                } else if (listForTab.isEmpty()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Text(
                                text = "No anime in $activeCat yet",
                                color = Color.White,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Open any anime and tap + My List to add it to $activeCat.",
                                color = MaruTextMuted,
                                fontSize = 12.5.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                } else {
                    val sortedList = remember(listForTab, selectedSortOption) {
                        selectedSortOption.sort(listForTab)
                    }

                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Box {
                                var showSortMenu by remember { mutableStateOf(false) }
                                Surface(
                                    onClick = { showSortMenu = true },
                                    shape = RoundedCornerShape(6.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder),
                                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Icon(
                                            Icons.AutoMirrored.Filled.Sort,
                                            contentDescription = "Sort Options",
                                            tint = CrunchyOrange,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = selectedSortOption.displayName,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White
                                        )
                                        Icon(
                                            Icons.Default.ArrowDropDown,
                                            contentDescription = null,
                                            tint = MaruTextMuted,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }

                                DropdownMenu(
                                    expanded = showSortMenu,
                                    onDismissRequest = { showSortMenu = false },
                                    modifier = Modifier.background(CrunchySurface)
                                ) {
                                    ListSortOption.values().forEach { opt ->
                                        val isChosen = selectedSortOption == opt
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = opt.displayName,
                                                    fontWeight = if (isChosen) FontWeight.ExtraBold else FontWeight.Medium,
                                                    color = if (isChosen) CrunchyOrange else Color.White,
                                                    fontSize = 12.5.sp
                                                )
                                            },
                                            leadingIcon = {
                                                if (isChosen) {
                                                    Icon(Icons.Default.Check, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(16.dp))
                                                } else {
                                                    Spacer(Modifier.size(16.dp))
                                                }
                                            },
                                            onClick = {
                                                selectedSortOption = opt
                                                showSortMenu = false
                                                prefs?.let { p ->
                                                    scope.launch { p.setMyListsSortOption(opt.name) }
                                                }
                                            }
                                        )
                                    }
                                }
                            }

                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(
                                    onClick = {
                                        if (sortedList.isNotEmpty()) {
                                            onAnimeClick(sortedList.random())
                                        } else {
                                            Toast.makeText(context, "No anime in this list!", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder),
                                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.Shuffle, contentDescription = "Random Anime", tint = CrunchyOrange, modifier = Modifier.size(14.dp))
                                        Text("Random", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                    }
                                }

                                Surface(
                                    onClick = {
                                        val dubbed = sortedList.filter { it.hasEnglishDub }
                                        if (dubbed.isNotEmpty()) {
                                            onAnimeClick(dubbed.random())
                                        } else {
                                            Toast.makeText(context, "No dubbed anime found in this list!", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder),
                                    modifier = Modifier.nanamiFocusHighlight(CrunchyTeal, cornerRadius = 6.dp)
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Icon(Icons.Default.RecordVoiceOver, contentDescription = "Random Dub", tint = CrunchyTeal, modifier = Modifier.size(14.dp))
                                        Text("Random Dub", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = CrunchyTeal)
                                    }
                                }
                            }
                        }

                        val miniBottom = LocalNanamiMiniplayerBottomPadding.current
                        LazyVerticalGrid(
                            columns = GridCells.Adaptive(posterMinSize),
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp),
                            contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp + miniBottom),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            items(sortedList, key = { "lib_${activeCat}_${it.mediaId}" }) { media ->
                                PosterCard(
                                    media = media,
                                    onClick = { onAnimeClick(media) }
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    deleteCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            containerColor = CrunchySurface,
            title = {
                Text(
                    text = if (target.isCompleted || target.failure != null) "Delete Download?" else "Cancel Download?",
                    color = Color.White,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Text(
                    text = "${target.animeTitle} · E${target.episodeNumber} · ${target.episodeTitle}",
                    color = MaruTextMuted
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val removing = target
                        deleteCandidate = null
                        scope.launch {
                            val removed = TorrentStreamService.deleteOfflineEpisode(
                                context,
                                removing.mediaId,
                                removing.episodeNumber
                            )
                            if (!removed) {
                                Toast.makeText(context, "Could not remove this download.", Toast.LENGTH_SHORT).show()
                            } else if (
                                selectedOfflineSeriesId == removing.mediaId &&
                                offlineEpisodes.none { it.mediaId == removing.mediaId && it.episodeNumber != removing.episodeNumber }
                            ) {
                                selectedOfflineSeriesId = null
                            }
                        }
                    }
                ) {
                    Text(
                        text = if (target.isCompleted || target.failure != null) "Delete" else "Cancel Download",
                        color = Color(0xFFFF8A80),
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text("Keep", color = Color.White)
                }
            }
        )
    }
}

@Composable
private fun NanamiAnimeCastInfoNoticeCard(modifier: Modifier = Modifier) {
    GlassCard(
        modifier = modifier.fillMaxWidth(),
        border = CrunchyBorder,
        background = CrunchySurface
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Tv,
                contentDescription = null,
                tint = CrunchyOrange,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = "Casting only works on Downloaded Content. To directly access content from the catalog, install this app on your Android TV.",
                color = Color(0xFFD8DBE6),
                fontSize = 12.sp,
                lineHeight = 16.sp
            )
        }
    }
}

@Composable
private fun OfflineEpisodeDownloadCard(
    item: OfflineEpisodeEntry,
    showSeriesTitle: Boolean,
    canPlay: Boolean,
    isActiveCast: Boolean,
    isWatched: Boolean = false,
    onPlay: () -> Unit,
    onCast: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit
) {
    val animPct by animateFloatAsState(
        targetValue = (item.progressPercent / 100f).coerceIn(0f, 1f),
        animationSpec = tween(250),
        label = "dl_progress"
    )
    GlassCard(
        modifier = Modifier.fillMaxWidth(),
        border = MaruGlassBorderSoft
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                    .clickable(enabled = item.isCompleted && canPlay, onClick = onPlay),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .width(120.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(4.dp))
                        .background(CrunchyCardBg),
                    contentAlignment = Alignment.Center
                ) {
                    CrossfadeImage(
                        model = item.thumbnailUrl ?: item.coverUrl,
                        contentDescription = item.episodeTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                    if (item.isCompleted) {
                        Surface(
                            color = Color(0xCC000000),
                            shape = CircleShape,
                            modifier = Modifier.size(34.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.PlayArrow,
                                    contentDescription = "Play",
                                    tint = CrunchyOrange,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }
                    }
                    if (isWatched) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xD8000000),
                            border = BorderStroke(1.dp, CrunchyTeal),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(4.dp)
                                .size(20.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = "Watched",
                                    tint = CrunchyTeal,
                                    modifier = Modifier.size(13.dp)
                                )
                            }
                        }
                    }
                }

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    if (showSeriesTitle) {
                        Text(
                            text = item.animeTitle,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaruTextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "E${item.episodeNumber} • ${item.episodeTitle}",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isWatched) Color(0xFFD5D8E0) else Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 18.sp
                    )
                    val sizeMb = (item.sizeBytes / (1024 * 1024)).coerceAtLeast(1)
                    val audioBadge = when (item.audioType) {
                        "DUAL_AUDIO" -> "Dual Audio"
                        "DUB" -> "Dub"
                        else -> "Sub"
                    }
                    Text(
                        text = when {
                            item.isCompleted -> "${item.quality} • $audioBadge • ${sizeMb} MB"
                            item.failure != null -> item.failure
                            !item.statusText.isNullOrBlank() -> item.statusText
                            item.progressPercent == 0 -> "Connecting to source…"
                            else -> "Downloading ${item.progressPercent}%"
                        },
                        fontSize = 11.5.sp,
                        color = when {
                            item.isCompleted -> CrunchyTeal
                            item.failure != null -> Color(0xFFFF8A80)
                            else -> CrunchyOrange
                        },
                        lineHeight = 15.sp
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.isCompleted) {
                        IconButton(
                            onClick = onCast,
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                        ) {
                            Icon(
                                imageVector = if (isActiveCast) Icons.Default.CastConnected else Icons.Default.Cast,
                                contentDescription = "Cast to TV",
                                tint = if (isActiveCast) CrunchyOrange else CrunchyTeal
                            )
                        }
                    }
                    if (item.failure != null) {
                        IconButton(
                            onClick = onRetry,
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                        ) {
                            Icon(Icons.Default.Refresh, contentDescription = "Retry download", tint = CrunchyOrange)
                        }
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                    ) {
                        val label = if (item.isCompleted || item.failure != null) "Delete download" else "Cancel download"
                        Icon(Icons.Default.DeleteOutline, contentDescription = label, tint = MaruTextMuted)
                    }
                }
            }

            if (!item.isCompleted && item.failure == null) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { animPct },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = CrunchyOrange,
                    trackColor = CrunchyBorder
                )
            }
        }
    }
}
