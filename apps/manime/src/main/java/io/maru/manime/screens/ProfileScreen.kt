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
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.extensions.CrunchyrollStreamEngine
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.torrent.OfflineDownloadState
import io.maru.manime.torrent.OfflineEpisodeEntry
import io.maru.manime.torrent.OfflineVault
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.torrent.selectDownloadCandidates
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.NanamiFocusMemory
import io.maru.manime.tv.isDesktopDevice
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.nanamiGridItemFocus
import io.maru.manime.tv.nanamiPagerDragScroll
import io.maru.manime.tv.nanamiRememberFocus
import io.maru.manime.tv.nanamiVerticalNav
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberIsTheaterMode
import io.maru.manime.tv.rememberNanamiFocusMemory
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
    onStartPlayback: ((ActiveAnimePlayback) -> Unit)? = null,
    onPlaybackVisibilityChange: (Boolean) -> Unit = {},
    onCastOffline: (OfflineEpisodeEntry) -> Unit = {},
    activeCastKey: String? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV
    val isDesktop = isDesktopDevice()
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val posterMinSize = when {
        formFactor == NanamiDeviceFormFactor.PHONE -> 140.dp
        screenWidthDp >= 1280 -> 176.dp
        else -> 156.dp
    }
    val allOfflineEpisodes by TorrentStreamService.offlineEpisodes.collectAsState()
    val knownDubIds by KnownDubRegistry.dubbedIds.collectAsState()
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

    LaunchedEffect(hideNsfwContent, isVaultLoading) {
        if (!isVaultLoading && selectedOfflineSeriesId != null && offlineEpisodes.none { it.mediaId == selectedOfflineSeriesId }) {
            selectedOfflineSeriesId = null
        }
    }

    LaunchedEffect(Unit) {
        TorrentStreamService.loadOfflineVault(context)
        isVaultLoading = false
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
                if (name != "Watching" && (items.isNotEmpty() || name in setOf("Planning", "Completed", "Paused", "Dropped"))) {
                    ordered += name
                }
            }
            if (ordered.isEmpty()) defaultAniListTabs else ordered.toList()
        }
    }
    val availableCategories = remember(aniListTabNames, isTv) {
        if (isTv) aniListTabNames else listOf("Downloads") + aniListTabNames
    }

    val tabScrollState = rememberScrollState()
    val isTheaterMode = rememberIsTheaterMode()
    val topBarActiveRequester = LocalTheaterTopBarActiveRequester.current
    val tabRequesters = remember(availableCategories) {
        availableCategories.associateWith { FocusRequester() }
    }
    val pageMemories = remember { mutableMapOf<String, NanamiFocusMemory>() }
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
        if (TorrentStreamService.resumeOfflineDownload(context, item)) {
            Toast.makeText(context, "Resuming Episode ${item.episodeNumber}…", Toast.LENGTH_SHORT).show()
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
        // Top Tab Strip: Downloads followed by AniList Lists (non-lazy so tab requesters stay 100% attached!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(CrunchyBgBlack)
                .nanamiDragScroll(tabScrollState, Orientation.Horizontal)
                .horizontalScroll(tabScrollState)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            availableCategories.forEachIndexed { index, category ->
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
                        .focusRequester(tabRequesters.getValue(category))
                        .nanamiVerticalNav(
                            onUp = {
                                topBarActiveRequester?.let {
                                    runCatching { it.requestFocus(); true }.getOrDefault(false)
                                } == true
                            },
                            onDown = {
                                if (category == visualSelectedCategory && category == "Downloads") {
                                    pageMemories[category]?.requestLast() == true
                                } else {
                                    false
                                }
                            }
                        )
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                        .semantics { selected = isSelected }
                        .clickable(role = Role.Tab) {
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
                    TextButton(
                        onClick = onLoginClick,
                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                    ) {
                        Text("Connect", color = CrunchyOrange, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
            HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = if (isTheaterMode) 0 else 1,
            key = { page -> availableCategories.getOrNull(page) ?: page },
            modifier = Modifier
                .fillMaxSize()
                .nanamiPagerDragScroll(pagerState)
        ) { page ->
            val activeCat = availableCategories.getOrNull(page) ?: return@HorizontalPager
            val jumpToActiveCatTab: () -> Boolean = {
                tabRequesters[activeCat]?.let { runCatching { it.requestFocus(); true }.getOrDefault(false) } == true
            }
            if (activeCat == "Downloads") {
                if (isVaultLoading && offlineEpisodes.isEmpty()) {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CrunchyOrange)
                    }
                } else if (offlineEpisodes.isEmpty()) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (!isDesktop) {
                            NanamiAnimeCastInfoNoticeCard(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp)
                            )
                        }
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                                modifier = Modifier.padding(28.dp)
                            ) {
                                Icon(Icons.Default.CloudDownload, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(44.dp))
                                Text("No Downloads Yet", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                                Text(
                                    if (isDesktop) {
                                        "Click the download button on any episode to save it privately inside Nanami Anime for instant zero-buffer offline playback."
                                    } else {
                                        "Tap the download icon next to any episode to save it privately inside Nanami Anime for offline viewing or TV casting."
                                    },
                                    color = MaruTextMuted,
                                    fontSize = 13.sp,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                } else {
                    val incompleteQueue = remember(offlineEpisodes) {
                        offlineEpisodes
                            .filter { !it.isCompleted }
                            .sortedWith(
                                compareBy<OfflineEpisodeEntry> {
                                    when (it.state) {
                                        OfflineDownloadState.DOWNLOADING -> 0
                                        OfflineDownloadState.QUEUED -> 1
                                        OfflineDownloadState.WAITING_FOR_NETWORK,
                                        OfflineDownloadState.WAITING_FOR_WIFI -> 2
                                        OfflineDownloadState.PAUSED -> 3
                                        else -> 4
                                    }
                                }.thenByDescending { it.addedAt }
                            )
                    }
                    val groupedSeries = remember(offlineEpisodes) {
                        offlineEpisodes.groupBy { it.mediaId }.values
                            .sortedByDescending { eps -> eps.maxOf { it.addedAt } }
                    }
                    val totalDownloadedBytes = remember(offlineEpisodes) {
                        offlineEpisodes.filter { it.isCompleted }.sumOf { it.sizeBytes }
                    }
                    val retryableCount = remember(incompleteQueue) {
                        incompleteQueue.count { it.state == OfflineDownloadState.FAILED || it.state.isWaitingOrPaused }
                    }
                    var bulkDeleteSeriesEps by remember { mutableStateOf<List<OfflineEpisodeEntry>?>(null) }

                    bulkDeleteSeriesEps?.let { targetEps ->
                        val firstEp = targetEps.first()
                        val seriesTitle = firstEp.animeTitle
                        val seriesBytes = targetEps.filter { it.isCompleted }.sumOf { it.sizeBytes }
                        val activeInSeries = targetEps.count { !it.isCompleted && it.state != OfflineDownloadState.FAILED }
                        val sizeSuffix = seriesBytes.takeIf { it > 0L }?.let {
                            " (${android.text.format.Formatter.formatFileSize(context, it)})"
                        }.orEmpty()
                        val bodyText = buildString {
                            val noun = if (targetEps.size == 1) "episode" else "episodes"
                            append("Remove all ${targetEps.size} $noun for $seriesTitle$sizeSuffix?")
                            if (activeInSeries > 0) {
                                append("\n\nActive, queued, or waiting downloads for this series will also be canceled.")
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
                    val downloadsGridState = rememberLazyGridState()
                    val dlMemory = remember(activeCat) { pageMemories.getOrPut(activeCat) { NanamiFocusMemory() } }
                    LazyVerticalGrid(
                        state = downloadsGridState,
                        columns = GridCells.Adaptive(posterMinSize),
                        modifier = Modifier
                            .fillMaxSize()
                            .nanamiDragScroll(downloadsGridState, Orientation.Vertical)
                            .padding(horizontal = 16.dp),
                        contentPadding = PaddingValues(top = 10.dp, bottom = 28.dp + miniBottom),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalArrangement = Arrangement.spacedBy(18.dp)
                    ) {
                        item(span = { GridItemSpan(maxLineSpan) }, key = "dl_cast_notice") {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (!isDesktop) {
                                    NanamiAnimeCastInfoNoticeCard()
                                }
                                val doneCount = offlineEpisodes.count { it.isCompleted }
                                val summaryParts = buildList {
                                    if (doneCount > 0) {
                                        val sizeTxt = android.text.format.Formatter.formatFileSize(context, totalDownloadedBytes)
                                        add("$doneCount saved · $sizeTxt")
                                    }
                                    if (incompleteQueue.isNotEmpty()) {
                                        add("${incompleteQueue.size} in queue")
                                    }
                                    add("Hold a cover to delete")
                                }
                                Text(
                                    text = summaryParts.joinToString(" · "),
                                    fontSize = 12.sp,
                                    color = MaruTextMuted
                                )
                            }
                        }

                        if (incompleteQueue.isNotEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "dl_queue_header") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "Active & Queued (${incompleteQueue.size})",
                                        fontSize = 15.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                    if (retryableCount > 0) {
                                        TextButton(
                                            onClick = {
                                                val resumed = TorrentStreamService.retryAllFailedDownloads(context)
                                                if (resumed > 0) {
                                                    Toast.makeText(
                                                        context,
                                                        "Resuming $resumed download${if (resumed == 1) "" else "s"}…",
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                } else {
                                                    incompleteQueue
                                                        .filter { it.state == OfflineDownloadState.FAILED || it.state.isWaitingOrPaused }
                                                        .firstOrNull()
                                                        ?.let(::retryFailedDownload)
                                                }
                                            },
                                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                            modifier = Modifier
                                                .nanamiVerticalNav(onUp = jumpToActiveCatTab)
                                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                                        ) {
                                            Icon(
                                                Icons.Default.Refresh,
                                                contentDescription = null,
                                                tint = CrunchyOrange,
                                                modifier = Modifier.size(16.dp)
                                            )
                                            Spacer(Modifier.width(4.dp))
                                            Text(
                                                text = "Resume All",
                                                color = CrunchyOrange,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                        }
                                    }
                                }
                            }
                            items(
                                items = incompleteQueue,
                                span = { GridItemSpan(maxLineSpan) },
                                key = { "dl_q_${it.mediaId}_${it.episodeNumber}" }
                            ) { queueItem ->
                                val isWatched = (watchedProgressByMediaId[queueItem.mediaId] ?: 0) >= queueItem.episodeNumber
                                OfflineEpisodeDownloadCard(
                                    item = queueItem,
                                    showSeriesTitle = true,
                                    canPlay = queueItem.isCompleted,
                                    isActiveCast = activeCastKey == "anime:${queueItem.mediaId}:e${queueItem.episodeNumber}",
                                    isWatched = isWatched,
                                    onPlay = {
                                        if (queueItem.isCompleted && onStartPlayback != null) {
                                            val fromLists = allLists.values.asSequence().flatten()
                                                .firstOrNull { it.mediaId == queueItem.mediaId }
                                            val cached = OfflineVault.getSeriesMetadata(context, queueItem.mediaId)?.media
                                            val targetMedia = fromLists ?: cached ?: queueItem.toAnimeSummary()
                                            onStartPlayback(
                                                ActiveAnimePlayback(
                                                    media = targetMedia,
                                                    episodeNum = queueItem.episodeNumber,
                                                    episodeTitle = queueItem.episodeTitle,
                                                    initialAudioMode = if (queueItem.audioType == "DUAL_AUDIO") "SUB" else queueItem.audioType,
                                                    hasEnglishDub = queueItem.audioType == "DUB" || queueItem.audioType == "DUAL_AUDIO" || targetMedia.hasEnglishDub,
                                                    offlineOnly = true
                                                )
                                            )
                                        }
                                    },
                                    onCast = { onCastOffline(queueItem) },
                                    onPause = {
                                        TorrentStreamService.pauseOfflineDownload(
                                            context,
                                            queueItem.mediaId,
                                            queueItem.episodeNumber
                                        )
                                    },
                                    onRetry = { retryFailedDownload(queueItem) },
                                    onDelete = { deleteCandidate = queueItem }
                                )
                            }
                        }

                        itemsIndexed(groupedSeries, key = { _, it -> "dl_series_${it.first().mediaId}" }) { idx, eps ->
                            val seriesMedia = eps.first().toAnimeSummary()
                            val completedCount = eps.count { it.isCompleted }
                            val downloadingCount = eps.count { !it.isCompleted && it.state.isActiveOrQueued }
                            val waitingCount = eps.count { !it.isCompleted && it.state.isWaitingOrPaused }
                            val failedCount = eps.count { !it.isCompleted && it.state == OfflineDownloadState.FAILED }
                            val watchedProg = watchedProgressByMediaId[seriesMedia.mediaId] ?: 0
                            val watchedCount = eps.count { it.isCompleted && watchedProg >= it.episodeNumber }
                            val allEpsWatched = completedCount > 0 &&
                                watchedCount >= completedCount &&
                                downloadingCount == 0 &&
                                waitingCount == 0 &&
                                failedCount == 0
                            val epCountLabel = when {
                                downloadingCount > 0 -> "$completedCount/${eps.size} Ready • Downloading…"
                                waitingCount > 0 && completedCount == 0 -> "$waitingCount Waiting / Paused"
                                waitingCount > 0 -> "$completedCount Saved • $waitingCount Waiting"
                                failedCount > 0 && completedCount == 0 -> "$failedCount Failed • Tap to retry"
                                failedCount > 0 -> "$completedCount Saved • $failedCount Failed"
                                !allEpsWatched && watchedCount > 0 -> "$completedCount Saved • $watchedCount/$completedCount Watched"
                                else -> "$completedCount ${if (completedCount == 1) "Episode" else "Episodes"} Saved"
                            }
                            PosterCard(
                                media = seriesMedia,
                                subtitleOverride = epCountLabel,
                                watched = allEpsWatched,
                                modifier = Modifier.nanamiGridItemFocus(
                                    cardIndex = idx,
                                    totalCards = groupedSeries.size,
                                    itemKey = "dl_series_${seriesMedia.mediaId}",
                                    keyForIndex = { i -> "dl_series_${groupedSeries[i].first().mediaId}" },
                                    gridState = downloadsGridState,
                                    memory = dlMemory,
                                    onEscapeUp = if (incompleteQueue.isEmpty()) jumpToActiveCatTab else null,
                                ),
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
                val listForTab = remember(allLists, activeCat) {
                    allLists[activeCat].orEmpty().distinctBy { it.mediaId }
                }
                if (isLoading && listForTab.isEmpty() && anilistToken.isNotBlank()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = CrunchyOrange)
                    }
                } else if (loadFailed && listForTab.isEmpty() && anilistToken.isNotBlank()) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text("Couldn't refresh your AniList lists right now.", color = MaruTextMuted)
                            TextButton(
                                onClick = onRetry,
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                            ) { Text("Try again", color = CrunchyOrange) }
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
                    val listGridMemory = rememberNanamiFocusMemory(activeCat, selectedSortOption)
                    val sortBarMemory = rememberNanamiFocusMemory(activeCat)
                    val sortPrimaryRequester = remember(activeCat) { FocusRequester() }
                    val jumpToSortBar: () -> Boolean = {
                        sortBarMemory.requestLast() || runCatching { sortPrimaryRequester.requestFocus(); true }.getOrDefault(false)
                    }
                    val sortBarVerticalNav = Modifier.nanamiVerticalNav(
                        onUp = jumpToActiveCatTab,
                        onDown = { listGridMemory.requestLast() }
                    )

                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 16.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box {
                                var showSortMenu by remember { mutableStateOf(false) }
                                Surface(
                                    onClick = { showSortMenu = true },
                                    shape = RoundedCornerShape(6.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder),
                                    modifier = Modifier
                                        .focusRequester(sortPrimaryRequester)
                                        .nanamiRememberFocus("sort_btn", sortBarMemory)
                                        .then(sortBarVerticalNav)
                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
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
                                    modifier = Modifier
                                        .nanamiRememberFocus("sort_rand", sortBarMemory)
                                        .then(sortBarVerticalNav)
                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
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
                                        val dubbed = sortedList.filter { it.hasEnglishDub || it.mediaId in knownDubIds }
                                        if (dubbed.isNotEmpty()) {
                                            onAnimeClick(dubbed.random())
                                        } else {
                                            Toast.makeText(context, "No dubbed anime found in this list!", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    shape = RoundedCornerShape(6.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder),
                                    modifier = Modifier
                                        .nanamiRememberFocus("sort_rand_dub", sortBarMemory)
                                        .then(sortBarVerticalNav)
                                        .nanamiFocusHighlight(CrunchyTeal, cornerRadius = 6.dp)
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
                        val libGridState = rememberLazyGridState()
                        LazyVerticalGrid(
                            state = libGridState,
                            columns = GridCells.Adaptive(posterMinSize),
                            modifier = Modifier
                                .fillMaxSize()
                                .nanamiDragScroll(libGridState, Orientation.Vertical)
                                .padding(horizontal = 16.dp),
                            contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp + miniBottom),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            itemsIndexed(sortedList, key = { _, it -> "lib_${activeCat}_${it.mediaId}" }) { idx, media ->
                                PosterCard(
                                    media = media,
                                    modifier = Modifier.nanamiGridItemFocus(
                                        cardIndex = idx,
                                        totalCards = sortedList.size,
                                        itemKey = "lib_${activeCat}_${media.mediaId}",
                                        keyForIndex = { i -> "lib_${activeCat}_${sortedList[i].mediaId}" },
                                        gridState = libGridState,
                                        memory = listGridMemory,
                                        onEscapeUp = jumpToSortBar,
                                    ),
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
    onPause: () -> Unit = {},
    onRetry: () -> Unit,
    onDelete: () -> Unit
) {
    val animPct by animateFloatAsState(
        targetValue = (item.progressPercent / 100f).coerceIn(0f, 1f),
        animationSpec = tween(250),
        label = "dl_progress"
    )
    val isWaitingOrPaused = !item.isCompleted && item.state.isWaitingOrPaused
    val isActiveOrQueued = !item.isCompleted && item.state.isActiveOrQueued
    val isFailed = !item.isCompleted && item.state == OfflineDownloadState.FAILED
    val statusColor = when {
        item.isCompleted -> CrunchyTeal
        isFailed -> Color(0xFFFF8A80)
        item.state == OfflineDownloadState.WAITING_FOR_NETWORK || item.state == OfflineDownloadState.WAITING_FOR_WIFI -> Color(0xFFFFD166)
        item.state == OfflineDownloadState.PAUSED -> MaruTextMuted
        else -> CrunchyOrange
    }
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
                        .width(104.dp)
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
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaruTextMuted,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "E${item.episodeNumber} • ${item.episodeTitle}",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isWatched) Color(0xFFD5D8E0) else Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        lineHeight = 17.sp
                    )
                    val sizeMb = (item.sizeBytes / (1024 * 1024)).coerceAtLeast(1)
                    val audioBadge = when (item.audioType) {
                        "DUAL_AUDIO" -> "Dual Audio"
                        "DUB" -> "Dub"
                        else -> "Sub"
                    }
                    val speedSuffix = when {
                        item.downloadSpeedKbps >= 1024 -> String.format(" • %.1f MB/s", item.downloadSpeedKbps / 1024f)
                        item.downloadSpeedKbps > 0 -> " • ${item.downloadSpeedKbps} KB/s"
                        else -> ""
                    }
                    val peersSuffix = if (item.connectedPeers > 0) " • ${item.connectedPeers}p" else ""
                    val statusLabel = when {
                        item.isCompleted -> "${item.quality} • $audioBadge • ${sizeMb} MB"
                        isFailed -> item.failure ?: "Download failed"
                        item.state == OfflineDownloadState.WAITING_FOR_NETWORK ->
                            item.statusText ?: "Waiting for internet (${item.progressPercent}%) • Auto-resumes"
                        item.state == OfflineDownloadState.WAITING_FOR_WIFI ->
                            item.statusText ?: "Waiting for Wi-Fi (${item.progressPercent}%) • Auto-resumes"
                        item.state == OfflineDownloadState.PAUSED ->
                            item.statusText ?: "Paused (${item.progressPercent}%) • Tap Resume"
                        item.state == OfflineDownloadState.QUEUED ->
                            item.statusText ?: "Queued…"
                        !item.statusText.isNullOrBlank() -> {
                            val needsSpeed = item.downloadSpeedKbps > 0 && !item.statusText.contains("KB/s") && !item.statusText.contains("MB/s")
                            val needsPeers = item.connectedPeers > 0 && !item.statusText.contains("peer", ignoreCase = true)
                            buildString {
                                append(item.statusText)
                                if (needsSpeed) append(speedSuffix)
                                if (needsPeers) append(peersSuffix)
                            }
                        }
                        item.progressPercent == 0 -> "Connecting to source…"
                        else -> "Downloading ${item.progressPercent}%$speedSuffix$peersSuffix"
                    }
                    Text(
                        text = statusLabel,
                        fontSize = 11.5.sp,
                        color = statusColor,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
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
                    } else if (isActiveOrQueued) {
                        IconButton(
                            onClick = onPause,
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                        ) {
                            Icon(Icons.Default.Pause, contentDescription = "Pause download", tint = CrunchyOrange)
                        }
                    } else if (isWaitingOrPaused || isFailed) {
                        IconButton(
                            onClick = onRetry,
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                        ) {
                            Icon(
                                imageVector = if (isFailed) Icons.Default.Refresh else Icons.Default.PlayArrow,
                                contentDescription = if (isFailed) "Retry download" else "Resume download",
                                tint = CrunchyOrange
                            )
                        }
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                    ) {
                        val label = if (item.isCompleted || isFailed) "Delete download" else "Cancel download"
                        Icon(Icons.Default.DeleteOutline, contentDescription = label, tint = MaruTextMuted)
                    }
                }
            }

            if (!item.isCompleted && !isFailed) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    progress = { animPct },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = statusColor,
                    trackColor = CrunchyBorder
                )
            }
        }
    }
}
