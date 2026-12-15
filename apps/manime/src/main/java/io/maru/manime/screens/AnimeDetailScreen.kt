package io.maru.manime.screens

import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.extensions.AniScheduleRepository
import io.maru.manime.extensions.AnimeIdMappings
import io.maru.manime.extensions.CrunchyEpisodeMeta
import io.maru.manime.extensions.CrunchyrollStreamEngine
import io.maru.manime.extensions.DubScheduleInfo
import io.maru.manime.extensions.StreamDubStatus
import io.maru.manime.extensions.formatReleaseCountdown
import io.maru.manime.torrent.DownloadNetworkPolicyResult
import io.maru.manime.torrent.OfflineBatchRequest
import io.maru.manime.torrent.OfflineDownloadState
import io.maru.manime.torrent.OfflineEpisodeEntry
import io.maru.manime.torrent.OfflineVault
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.torrent.selectDownloadCandidates
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.isDesktopDevice
import io.maru.manime.tv.isWidescreenWidth
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.nanamiGridItemFocus
import io.maru.manime.tv.nanamiRememberFocus
import io.maru.manime.tv.nanamiRemoteSlider
import io.maru.manime.tv.nanamiVerticalNav
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberNanamiFocusMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AnimeDetailScreen(
    media: AnimeMedia,
    anilistToken: String,
    anilistUsername: String = "",
    prefs: MAnimePrefs,
    isActive: Boolean = true,
    hideNsfwContent: Boolean = true,
    onBack: () -> Unit,
    onMediaUpdated: (AnimeMedia) -> Unit = {},
    onAnimeClick: (AnimeMedia) -> Unit = {},
    onUserClick: (String) -> Unit = {},
    onLoginClick: () -> Unit = {},
    onCastOffline: ((OfflineEpisodeEntry) -> Unit)? = null,
    activeCastKey: String? = null,
    onStartPlayback: ((ActiveAnimePlayback) -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV

    val localEntries by LocalLibraryStore.localEntries.collectAsState()
    val pendingQueue by LocalLibraryStore.pendingQueue.collectAsState()
    val knownDubIds by KnownDubRegistry.dubbedIds.collectAsState()
    val trackingAccounts by prefs.trackingAccounts.collectAsState(initial = null)
    var isNsfwForTracking by remember(media.mediaId) {
        mutableStateOf(isExplicitAdultAnime(media.isAdult, media.genres))
    }
    val trackingAccount = trackingAccounts?.forTitle(isNsfwForTracking)
    val trackingToken = trackingAccount?.token.orEmpty()
    val isActiveTrackingAccount = trackingAccount?.token == trackingAccounts?.active?.token

    fun queuedUpdate() = trackingAccount?.let { account ->
        pendingQueue.firstOrNull {
            it.mediaId == media.mediaId && it.belongsTo(account, includeUnassigned = isActiveTrackingAccount)
        }
    }

    val offlineSnapshot = remember(media.mediaId) { OfflineVault.getSeriesMetadata(context, media.mediaId) }

    var currentMedia by remember(media.mediaId, trackingToken, trackingAccounts != null) {
        val savedLocal = localEntries[media.mediaId]
        val queued = queuedUpdate()
        val cachedMedia = offlineSnapshot?.media
        val hydratedInput = if (cachedMedia != null) {
            media.copy(
                titleEnglish = media.titleEnglish ?: cachedMedia.titleEnglish,
                titleRomaji = media.titleRomaji ?: cachedMedia.titleRomaji,
                titleNative = media.titleNative ?: cachedMedia.titleNative,
                coverUrl = media.coverUrl ?: cachedMedia.coverUrl,
                bannerUrl = media.bannerUrl ?: cachedMedia.bannerUrl,
                accentColor = media.accentColor ?: cachedMedia.accentColor,
                episodes = media.episodes ?: cachedMedia.episodes,
                format = media.format ?: cachedMedia.format,
                status = media.status ?: cachedMedia.status,
                season = media.season ?: cachedMedia.season,
                seasonYear = media.seasonYear ?: cachedMedia.seasonYear,
                averageScore = media.averageScore ?: cachedMedia.averageScore,
                genres = media.genres.ifEmpty { cachedMedia.genres },
                description = media.description?.takeIf { it.isNotBlank() } ?: cachedMedia.description,
                hasEnglishDubCast = media.hasEnglishDubCast || cachedMedia.hasEnglishDubCast,
                startDateYear = media.startDateYear ?: cachedMedia.startDateYear
            )
        } else media
        val base = if (isActiveTrackingAccount && trackingToken.isNotBlank()) hydratedInput else hydratedInput.withoutTrackingEntry()
        val initial = if (trackingToken.isBlank()) {
            if (savedLocal != null) {
                base.copy(
                    listStatus = savedLocal.listStatus,
                    progress = savedLocal.progress,
                    score = savedLocal.score,
                    updatedAt = savedLocal.updatedAt,
                    hasEnglishDubCast = media.hasEnglishDubCast || savedLocal.hasEnglishDubCast
                )
            } else {
                base
            }
        } else if (queued?.isRemoval == true) {
            base.withoutTrackingEntry()
        } else if (queued != null) {
            val baseProg = base.progress
            base.copy(
                listStatus = queued.status ?: base.listStatus,
                progress = if (queued.isWatchedAutoBump) maxOf(baseProg, queued.progress ?: baseProg)
                else (queued.progress ?: baseProg),
                score = queued.score ?: base.score
            )
        } else {
            base
        }
        mutableStateOf(initial)
    }

    LaunchedEffect(localEntries[media.mediaId], trackingToken) {
        if (trackingToken.isBlank()) {
            val savedLocal = localEntries[media.mediaId]
            if (savedLocal != null) {
                currentMedia = currentMedia.copy(
                    listStatus = savedLocal.listStatus,
                    progress = savedLocal.progress,
                    score = savedLocal.score,
                    updatedAt = savedLocal.updatedAt
                )
            }
        }
    }

    var isEntryLoading by remember(media.mediaId, trackingToken) { mutableStateOf(true) }
    var entryRetry by remember { mutableIntStateOf(0) }
    LaunchedEffect(media.mediaId, trackingToken, trackingAccounts != null, entryRetry, hideNsfwContent) {
        isEntryLoading = true
        try {
            if (trackingAccounts == null) return@LaunchedEffect
            val detail = withContext(Dispatchers.IO) {
                AniListClient.getMediaDetail(media.mediaId, trackingToken.ifBlank { null })
            }
            if (hideNsfwContent && !detail.isVisibleWithNsfwHidden) {
                onBack()
                return@LaunchedEffect
            }
            val isNsfw = isExplicitAdultAnime(detail.isAdult, detail.genres)
            if (isNsfw != isNsfwForTracking) {
                isNsfwForTracking = isNsfw
                if (trackingAccounts?.forTitle(isNsfw)?.token.orEmpty() != trackingToken) return@LaunchedEffect
            }
            val queued = queuedUpdate()
            val guestLocal = if (trackingToken.isBlank()) localEntries[media.mediaId] else null

            currentMedia = detail.copy(
                hasEnglishDubCast = detail.hasEnglishDubCast || media.hasEnglishDubCast,
                listStatus = when {
                    queued != null && !queued.isWatchedAutoBump -> queued.status ?: detail.listStatus
                    guestLocal != null -> guestLocal.listStatus
                    else -> detail.listStatus
                },
                progress = when {
                    queued != null && queued.isWatchedAutoBump -> maxOf(detail.progress, queued.progress ?: 0)
                    queued != null -> queued.progress ?: detail.progress
                    guestLocal != null -> guestLocal.progress
                    else -> detail.progress
                },
                score = when {
                    queued != null && queued.score != null -> queued.score
                    guestLocal != null -> guestLocal.score
                    else -> detail.score
                }
            ).let { if (queued?.isRemoval == true) it.withoutTrackingEntry() else it }
            if (currentMedia.hasEnglishDubCast) {
                KnownDubRegistry.recordKnownDub(currentMedia.mediaId, context)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
        } finally {
            isEntryLoading = false
        }
    }

    var isSynopsisExpanded by rememberSaveable { mutableStateOf(false) }
    var isUpdatingList by remember { mutableStateOf(false) }
    var showEditPage by remember { mutableStateOf(false) }
    val canEditList = trackingAccounts != null && !isEntryLoading && !isUpdatingList

    val preferredAudioFlow by prefs.preferredAudio.collectAsState(initial = "SUB")
    val reportProgress by prefs.reportProgress.collectAsState(initial = true)
    val allowCellularDownload by prefs.allowCellularDownload.collectAsState(initial = false)
    val seedDownloadOnWifi by prefs.seedDownloadOnWifi.collectAsState(initial = false)
    val confirmDeleteDownloads by prefs.confirmDeleteDownloads.collectAsState(initial = true)
    val userScoreFormat = trackingAccount?.scoreFormat ?: "POINT_100"
    var selectedAudioMode by remember(preferredAudioFlow) { mutableStateOf(preferredAudioFlow) }

    var animeMappings by remember { mutableStateOf<AnimeIdMappings?>(null) }
    var streamDubStatus by remember { mutableStateOf(StreamDubStatus()) }
    var dubSchedule by remember(currentMedia.mediaId) { mutableStateOf<DubScheduleInfo?>(null) }
    var countdownNowSec by remember { mutableLongStateOf(System.currentTimeMillis() / 1000L) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(60_000L)
            countdownNowSec = System.currentTimeMillis() / 1000L
        }
    }
    var showSeriesDownloadDialog by rememberSaveable(currentMedia.mediaId) { mutableStateOf(false) }
    var pendingDeleteDownload by remember { mutableStateOf<Pair<OfflineEpisodeEntry, String>?>(null) }

    val offlineVaultList by TorrentStreamService.offlineEpisodes.collectAsState()
    val pendingOfflineActions = remember { mutableStateMapOf<Pair<Int, Int>, Unit>() }
    var isBatchQueueingUnwatched by remember(currentMedia.mediaId) { mutableStateOf(false) }
    var promptedNotifications by rememberSaveable { mutableStateOf(false) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    fun ensureDownloadNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !promptedNotifications &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            promptedNotifications = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    suspend fun resolveAndEnqueueEpisodeDownload(
        anime: AnimeMedia,
        episode: CrunchyEpisodeMeta,
        episodeTitle: String,
        audioMode: String,
        preferredQuality: String,
        silentToast: Boolean = false
    ): Boolean {
        val episodeNum = episode.episodeNumber
        val streams = CrunchyrollStreamEngine.resolveRankedStreams(
            anilistId = anime.mediaId,
            animeTitle = anime.title,
            episodeNum = episodeNum,
            preferredAudio = audioMode,
            preferredQuality = preferredQuality,
            isMovie = anime.format == "MOVIE",
            altTitles = anime.candidateTitlesForStream,
            isStandalone = anime.isStandaloneFeature,
            isAdult = anime.isAdult,
            genres = anime.genres,
            isMusicOrConcert = anime.isMusicOrConcert,
            trailerYoutubeId = anime.trailerYoutubeId,
            externalLinks = anime.externalLinks
        )
        val isExplicitAdult = isExplicitAdultAnime(anime.isAdult, anime.genres)
        val candidates = selectDownloadCandidates(streams, audioMode, requireVerifiedAdultEpisode = isExplicitAdult)
        if (candidates.isEmpty()) {
            if (!silentToast) {
                val audioLabel = if (audioMode == "DUB") "English dub" else "playable"
                Toast.makeText(context, "No $audioLabel download source found right now.", Toast.LENGTH_SHORT).show()
            }
            return false
        }
        val primary = candidates.first()
        TorrentStreamService.startOfflineDownload(
            context = context,
            magnetUri = primary.url,
            fileIdx = primary.fileIdx,
            mediaId = anime.mediaId,
            animeTitle = anime.title,
            episodeNum = episodeNum,
            episodeTitle = episodeTitle,
            coverUrl = anime.coverUrl,
            thumbnailUrl = episode.thumbnail ?: anime.bannerUrl ?: anime.coverUrl,
            audioType = primary.audioType,
            quality = primary.quality,
            candidates = candidates,
            isAdultContent = isExplicitAdult.takeIf { anime.hasKnownAdultRating }
        )
        if (!silentToast) {
            val label = if (anime.isStandaloneFeature) anime.title else "Episode $episodeNum"
            Toast.makeText(context, "Downloading $label privately inside the app…", Toast.LENGTH_SHORT).show()
        }
        return true
    }

    fun performOfflineDelete(animeId: Int, episodeNum: Int, isCompleted: Boolean) {
        val key = animeId to episodeNum
        if (pendingOfflineActions.put(key, Unit) != null) return
        scope.launch {
            try {
                val removed = TorrentStreamService.deleteOfflineEpisode(context, animeId, episodeNum)
                val message = when {
                    !removed -> "Could not remove Episode $episodeNum."
                    isCompleted -> "Removed Episode $episodeNum from Downloads."
                    else -> "Canceled download for Episode $episodeNum."
                }
                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, "Could not remove Episode $episodeNum.", Toast.LENGTH_SHORT).show()
            } finally {
                pendingOfflineActions.remove(key)
            }
        }
    }

    fun onOfflineAction(episode: CrunchyEpisodeMeta, episodeTitle: String, entry: OfflineEpisodeEntry?, audioMode: String) {
        val anime = currentMedia
        val episodeNum = episode.episodeNumber
        if (entry != null && !entry.isCompleted && entry.state.isWaitingOrPaused) {
            if (TorrentStreamService.resumeOfflineDownload(context, entry)) {
                Toast.makeText(context, "Resuming Episode $episodeNum…", Toast.LENGTH_SHORT).show()
                return
            }
        }
        if (entry != null && entry.state != OfflineDownloadState.FAILED && !entry.state.isWaitingOrPaused) {
            if (confirmDeleteDownloads) {
                pendingDeleteDownload = entry to episodeTitle
            } else {
                performOfflineDelete(anime.mediaId, episodeNum, entry.isCompleted)
            }
            return
        }
        val key = anime.mediaId to episodeNum
        if (pendingOfflineActions.put(key, Unit) != null) return
        scope.launch {
            try {
                val allowCell = prefs.allowCellularDownload.first()
                when (TorrentStreamService.checkNetworkPolicy(context, allowCell)) {
                    DownloadNetworkPolicyResult.NO_NETWORK -> {
                        Toast.makeText(
                            context,
                            "You're offline. Reconnect to internet to start this download.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    DownloadNetworkPolicyResult.CELLULAR_BLOCKED -> {
                        Toast.makeText(
                            context,
                            "Cellular downloads are off. Connect to Wi-Fi or enable 'Allow Download with Cellular'.",
                            Toast.LENGTH_LONG
                        ).show()
                        return@launch
                    }
                    DownloadNetworkPolicyResult.ALLOWED -> Unit
                }

                ensureDownloadNotificationPermission()

                resolveAndEnqueueEpisodeDownload(
                    anime = anime,
                    episode = episode,
                    episodeTitle = episodeTitle,
                    audioMode = audioMode,
                    preferredQuality = prefs.preferredQuality.first(),
                    silentToast = false
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(context, "Could not start the download. Try again.", Toast.LENGTH_SHORT).show()
            } finally {
                pendingOfflineActions.remove(key)
            }
        }
    }

    fun onDownloadUnwatchedBatch(episodesToDownload: List<CrunchyEpisodeMeta>, audioMode: String) {
        val anime = currentMedia
        if (episodesToDownload.isEmpty() || isBatchQueueingUnwatched) return
        ensureDownloadNotificationPermission()
        isBatchQueueingUnwatched = true
        scope.launch {
            try {
                val allowCell = prefs.allowCellularDownload.first()
                val netPolicy = TorrentStreamService.checkNetworkPolicy(context, allowCell)
                val prefQual = prefs.preferredQuality.first()
                val requests = episodesToDownload.map { ep ->
                    OfflineBatchRequest(
                        anime = anime,
                        episodeNum = ep.episodeNumber,
                        episodeTitle = ep.title.ifBlank { "Episode ${ep.episodeNumber}" },
                        thumbnailUrl = ep.thumbnail ?: anime.bannerUrl ?: anime.coverUrl,
                        preferredAudio = audioMode,
                        preferredQuality = prefQual
                    )
                }
                val queuedCount = withContext(Dispatchers.IO) {
                    TorrentStreamService.enqueueOfflineBatch(context, requests)
                }
                val epWord = if (queuedCount == 1) "episode" else "episodes"
                val summary = when {
                    queuedCount == 0 -> "Selected episodes are already downloaded or queued."
                    netPolicy == DownloadNetworkPolicyResult.CELLULAR_BLOCKED ->
                        "Queued $queuedCount $epWord • Waiting for Wi-Fi (auto-resumes)."
                    netPolicy == DownloadNetworkPolicyResult.NO_NETWORK ->
                        "Queued $queuedCount $epWord • Waiting for internet (auto-resumes)."
                    else -> "Queued $queuedCount $epWord in Downloads."
                }
                Toast.makeText(context, summary, Toast.LENGTH_LONG).show()
            } finally {
                isBatchQueueingUnwatched = false
            }
        }
    }

    var streamingEpisodes by remember { mutableStateOf<List<StreamingEpisode>>(emptyList()) }
    var castList by remember(currentMedia.mediaId) { mutableStateOf<List<CastMember>>(emptyList()) }
    var isCastLoading by remember(currentMedia.mediaId) { mutableStateOf(true) }
    var castLoadFailed by remember(currentMedia.mediaId) { mutableStateOf(false) }
    var castLoadError by remember(currentMedia.mediaId) { mutableStateOf<Throwable?>(null) }
    var retryCast by remember(currentMedia.mediaId) { mutableIntStateOf(0) }
    var fetchedSimilarAnime by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    val similarAnime = remember(fetchedSimilarAnime, hideNsfwContent) {
        fetchedSimilarAnime.filterNsfw(hideNsfwContent)
    }
    var isSimilarLoading by remember { mutableStateOf(true) }
    var similarLoadError by remember(currentMedia.mediaId) { mutableStateOf<Throwable?>(null) }
    var retrySimilar by remember(currentMedia.mediaId) { mutableIntStateOf(0) }
    var friendsStatus by remember { mutableStateOf<List<FriendAnimeStatus>>(emptyList()) }
    var isFriendsLoading by remember { mutableStateOf(true) }
    var isEpisodeInfoLoading by remember { mutableStateOf(true) }

    LaunchedEffect(currentMedia.mediaId) {
        isSimilarLoading = true
        isEpisodeInfoLoading = true
        launch { TorrentStreamService.loadOfflineVault(context) }

        val mappingsJob = launch {
            try {
                animeMappings = withContext(Dispatchers.IO) {
                    CrunchyrollStreamEngine.getAnimeMappings(
                        anilistId = currentMedia.mediaId,
                        fallbackTitle = currentMedia.title,
                        candidateTitles = currentMedia.candidateTitlesForStream,
                        isAdult = isExplicitAdultAnime(currentMedia.isAdult, currentMedia.genres)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }

        val airingJob = launch {
            try {
                streamingEpisodes = withContext(Dispatchers.IO) {
                    AniListClient.getStreamingEpisodes(currentMedia.mediaId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                streamingEpisodes = emptyList()
            }
        }
        launch {
            mappingsJob.join()
            airingJob.join()
            isEpisodeInfoLoading = false
        }
        launch {
            similarLoadError = null
            try {
                fetchedSimilarAnime = withContext(Dispatchers.IO) {
                    AniListClient.getSimilarAnime(currentMedia.mediaId)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fetchedSimilarAnime = emptyList()
                similarLoadError = e
            } finally {
                isSimilarLoading = false
            }
        }
    }

    LaunchedEffect(currentMedia.mediaId, retrySimilar) {
        if (retrySimilar == 0) return@LaunchedEffect
        isSimilarLoading = true
        similarLoadError = null
        try {
            fetchedSimilarAnime = withContext(Dispatchers.IO) {
                AniListClient.getSimilarAnime(currentMedia.mediaId)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fetchedSimilarAnime = emptyList()
            similarLoadError = e
        } finally {
            isSimilarLoading = false
        }
    }

    LaunchedEffect(currentMedia.mediaId, retryCast, anilistToken) {
        isCastLoading = true
        castLoadFailed = false
        castLoadError = null
        try {
            castList = withContext(Dispatchers.IO) {
                AniListClient.getCast(currentMedia.mediaId, anilistToken.ifBlank { null })
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            castLoadFailed = true
            castLoadError = e
        }
        isCastLoading = false
    }

    LaunchedEffect(similarAnime) {
        if (similarAnime.isNotEmpty()) {
            KnownDubRegistry.verifyCandidatesInBackground(context, similarAnime, maxProbes = 8)
        }
    }

    val hasListedDub = currentMedia.hasEnglishDub ||
        castList.any { it.englishVa != null } ||
        currentMedia.mediaId in knownDubIds

    LaunchedEffect(currentMedia.mediaId, animeMappings?.malId, isNsfwForTracking) {
        if (isNsfwForTracking) {
            dubSchedule = null
            return@LaunchedEffect
        }
        dubSchedule = runCatching {
            AniScheduleRepository.getDubSchedule(currentMedia.mediaId, animeMappings?.malId)
        }.getOrNull()
    }

    LaunchedEffect(media.mediaId, isActive, hasListedDub) {
        if (hasListedDub) {
            KnownDubRegistry.recordKnownDub(media.mediaId, context)
            return@LaunchedEffect
        }
        if (!isActive || streamDubStatus.hasStreamDubOrDual || isNsfwForTracking) return@LaunchedEffect
        try {
            val detected = CrunchyrollStreamEngine.checkStreamDubAvailability(
                anilistId = media.mediaId,
                animeTitle = media.title,
                episodeNum = 1,
                isMovie = media.format == "MOVIE",
                altTitles = currentMedia.candidateTitlesForStream,
                isAdult = currentMedia.isAdult,
                genres = currentMedia.genres
            )
            streamDubStatus = detected
            if (detected.hasStreamDubOrDual) {
                KnownDubRegistry.recordKnownDub(media.mediaId, context)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {}
    }

    LaunchedEffect(media.mediaId, anilistToken, anilistUsername) {
        friendsStatus = emptyList()
        isFriendsLoading = anilistToken.isNotBlank()
        if (anilistToken.isNotBlank()) {
            try {
                friendsStatus = withContext(Dispatchers.IO) {
                    AniListClient.getFriendsMediaStatus(media.mediaId, anilistToken)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                friendsStatus = emptyList()
            }
        }
        isFriendsLoading = false
    }

    val isReleasing = currentMedia.status?.equals("RELEASING", ignoreCase = true) == true
    val latestAiredEp = currentMedia.latestAiredEpisode
    val hasUncertainReleaseCount = currentMedia.hasUncertainReleaseCount

    val completeEpisodes = remember(
        animeMappings,
        streamingEpisodes,
        currentMedia.episodes,
        latestAiredEp,
        hasUncertainReleaseCount,
        offlineSnapshot,
        offlineVaultList,
        currentMedia.mediaId
    ) {
        val onlineEps = CrunchyrollStreamEngine.buildCompleteEpisodeList(
            mappings = animeMappings,
            anilistStreamingEps = streamingEpisodes,
            totalEpisodes = currentMedia.episodes,
            latestAired = latestAiredEp,
            isReleasing = hasUncertainReleaseCount
        )
        val cachedEps = offlineSnapshot?.episodes.orEmpty()
        val baseEps = when {
            onlineEps.isNotEmpty() -> {
                if (cachedEps.isEmpty()) onlineEps
                else {
                    val cachedByNum = cachedEps.associateBy { it.episodeNumber }
                    onlineEps.map { ep ->
                        val fallback = cachedByNum[ep.episodeNumber]
                        if (fallback != null && ep.overview.isNullOrBlank() && ep.thumbnail.isNullOrBlank()) {
                            ep.copy(
                                title = ep.title.ifBlank { fallback.title },
                                overview = ep.overview ?: fallback.overview,
                                thumbnail = ep.thumbnail ?: fallback.thumbnail,
                                durationMinutes = ep.durationMinutes ?: fallback.durationMinutes
                            )
                        } else ep
                    }
                }
            }
            cachedEps.isNotEmpty() -> cachedEps
            else -> emptyList()
        }
        val byNum = baseEps.associateBy { it.episodeNumber }.toMutableMap()
        val vaultForSeries = offlineVaultList.filter { it.mediaId == currentMedia.mediaId }
        for (entry in vaultForSeries) {
            if (entry.episodeNumber !in byNum) {
                byNum[entry.episodeNumber] = CrunchyEpisodeMeta(
                    episodeNumber = entry.episodeNumber,
                    title = entry.episodeTitle.ifBlank { "Episode ${entry.episodeNumber}" },
                    thumbnail = entry.thumbnailUrl ?: entry.coverUrl
                )
            }
        }
        byNum.values.sortedBy { it.episodeNumber }
    }

    LaunchedEffect(currentMedia, completeEpisodes, offlineVaultList) {
        val hasDownloads = offlineVaultList.any { it.mediaId == currentMedia.mediaId }
        if (hasDownloads && (!currentMedia.description.isNullOrBlank() || currentMedia.genres.isNotEmpty() || completeEpisodes.isNotEmpty())) {
            withContext(Dispatchers.IO) {
                OfflineVault.saveSeriesMetadata(context, currentMedia, completeEpisodes)
            }
        }
    }

    val isSingleStandalone = currentMedia.isStandaloneFeature && completeEpisodes.size <= 1
    val availableTabs = if (isSingleStandalone) listOf("Overview", "Cast") else listOf("Episodes", "Overview", "Cast")
    var selectedTabIndex by rememberSaveable(currentMedia.mediaId, isSingleStandalone) { mutableIntStateOf(0) }
    val lastEnabledTabIndex = if (castList.isEmpty()) availableTabs.lastIndex - 1 else availableTabs.lastIndex
    val safeTabIndex = selectedTabIndex.coerceIn(0, lastEnabledTabIndex)
    val detailScroll = rememberLazyListState()

    var selectedEpRangeIndex by rememberSaveable { mutableIntStateOf(0) }
    val episodeChunkSize = 50
    val episodeChunks = remember(completeEpisodes) {
        if (completeEpisodes.isEmpty()) listOf(emptyList())
        else completeEpisodes.chunked(episodeChunkSize)
    }
    val selectedRange = selectedEpRangeIndex.coerceIn(episodeChunks.indices)
    val visibleEpisodes = episodeChunks[selectedRange]

    val hasAnyDub = hasListedDub || streamDubStatus.hasStreamDubOrDual || currentMedia.mediaId in knownDubIds || dubSchedule != null
    val advisory = remember(currentMedia.isAdult, currentMedia.genres, currentMedia.tags) {
        currentMedia.contentAdvisory
    }

    val cleanDescription by produceState(initialValue = "No synopsis available.", key1 = currentMedia.description) {
        val raw = currentMedia.description
        value = if (raw.isNullOrBlank()) "No synopsis available."
        else withContext(Dispatchers.Default) {
            runCatching { Jsoup.parse(raw).text() }.getOrDefault(raw)
        }
    }

    fun saveEntry(newStatus: String?, newProgress: Int?, newScore: Double?) {
        val accounts = trackingAccounts ?: return
        if (isUpdatingList || isEntryLoading) return
        if (accounts.doNotTrackNsfw && (isNsfwForTracking || !currentMedia.hasKnownAdultRating)) {
            Toast.makeText(
                context,
                "Turn off 'Do not track NSFW anime' in Account settings to track this title.",
                Toast.LENGTH_SHORT
            ).show()
            return
        }
        val safeProgress = (newProgress ?: currentMedia.progress).coerceIn(0, currentMedia.episodes ?: 9999)
        val resolvedStatus = (newStatus ?: currentMedia.listStatus ?: "CURRENT").uppercase()
        val previous = currentMedia
        val account = trackingAccount.takeIf { previous.hasKnownAdultRating || accounts.nsfw == null || isNsfwForTracking }
        isUpdatingList = true

        scope.launch {
            try {
                val localSaved = LocalLibraryStore.saveLocalEntry(
                    context = context,
                    media = previous,
                    status = resolvedStatus,
                    progress = safeProgress,
                    score = newScore
                )
                currentMedia = localSaved

                if (account == null) {
                    onMediaUpdated(localSaved)
                    Toast.makeText(
                        context,
                        "Saved to My Lists (${resolvedStatus.lowercase().replaceFirstChar { it.uppercase() }})",
                        Toast.LENGTH_SHORT
                    ).show()
                } else {
                    LocalLibraryStore.enqueueAniListUpdate(
                        context = context,
                        update = PendingAniListUpdate(
                            mediaId = previous.mediaId,
                            title = previous.title,
                            status = resolvedStatus,
                            progress = safeProgress,
                            score = newScore,
                            totalEpisodes = previous.episodes,
                            accountUsername = account.username,
                            accountId = account.id.takeIf { it > 0 }
                        )
                    )
                    LocalLibraryStore.flushPendingQueue(context, accounts)
                    val awaitingSync = LocalLibraryStore.pendingQueue.value.any {
                        it.mediaId == previous.mediaId && it.belongsTo(account)
                    }
                    if (!awaitingSync) entryRetry++
                    onMediaUpdated(localSaved)
                    Toast.makeText(
                        context,
                        if (awaitingSync) "Saved offline • Will sync to AniList when online"
                        else "Updated AniList: ${resolvedStatus.lowercase().replaceFirstChar { it.uppercase() }} (Ep $safeProgress)",
                        if (awaitingSync) Toast.LENGTH_LONG else Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                isUpdatingList = false
            }
        }
    }

    fun removeFromList() {
        val accounts = trackingAccounts ?: return
        if (isUpdatingList || isEntryLoading) return
        val previous = currentMedia
        val account = trackingAccount.takeIf { previous.hasKnownAdultRating || accounts.nsfw == null || isNsfwForTracking }
        isUpdatingList = true
        scope.launch {
            try {
                LocalLibraryStore.removeLocalEntry(context, previous.mediaId, account, isActiveTrackingAccount)
                if (account != null) {
                    LocalLibraryStore.enqueueAniListUpdate(
                        context,
                        PendingAniListUpdate(
                            mediaId = previous.mediaId,
                            title = previous.title,
                            status = null,
                            progress = null,
                            score = null,
                            totalEpisodes = previous.episodes,
                            accountUsername = account.username,
                            accountId = account.id.takeIf { it > 0 },
                            isRemoval = true
                        )
                    )
                    LocalLibraryStore.flushPendingQueue(context, accounts)
                }
                val cleared = previous.withoutTrackingEntry()
                currentMedia = cleared
                onMediaUpdated(cleared)
                Toast.makeText(context, "Removed from My Lists.", Toast.LENGTH_SHORT).show()
            } finally {
                isUpdatingList = false
            }
        }
    }

    fun launchEpisode(ep: CrunchyEpisodeMeta) {
        val lastPlayable = completeEpisodes.lastOrNull()?.episodeNumber ?: latestAiredEp ?: ep.episodeNumber
        onStartPlayback?.invoke(
            ActiveAnimePlayback(
                media = currentMedia,
                episodeNum = ep.episodeNumber,
                episodeTitle = ep.title,
                initialAudioMode = if (hasAnyDub) selectedAudioMode else "SUB",
                hasEnglishDub = hasAnyDub,
                episodes = completeEpisodes,
                isSingleStandalone = isSingleStandalone,
                offlineOnly = false,
                lastPlayableEpisode = lastPlayable
            )
        )
    }

    BackHandler(enabled = isActive) {
        when {
            showSeriesDownloadDialog -> showSeriesDownloadDialog = false
            showEditPage -> showEditPage = false
            else -> onBack()
        }
    }

    val compact = LocalConfiguration.current.screenHeightDp < 430
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val isWidescreen = isWidescreenWidth(screenWidthDp)
    val isDesktop = isDesktopDevice()

    val seasonRelations = remember(similarAnime) {
        similarAnime.filter {
            it.relationType == "PREQUEL" || it.relationType == "SEQUEL" || it.relationType == "SIDE_STORY"
        }
    }
    val standaloneEp = remember(currentMedia, completeEpisodes, isSingleStandalone) {
        if (!isSingleStandalone) null
        else completeEpisodes.firstOrNull() ?: if (!currentMedia.status.equals("NOT_YET_RELEASED", true)) {
            CrunchyEpisodeMeta(
                episodeNumber = 1,
                title = currentMedia.title,
                overview = cleanDescription,
                thumbnail = currentMedia.bannerUrl ?: currentMedia.coverUrl
            )
        } else null
    }
    val nextEpNum = (currentMedia.progress + 1).coerceAtMost(completeEpisodes.size.coerceAtLeast(1))
    val targetEpMeta = if (isSingleStandalone) {
        standaloneEp
    } else {
        completeEpisodes.firstOrNull { it.episodeNumber == nextEpNum } ?: completeEpisodes.firstOrNull()
    }
    val standaloneOfflineEntry = if (isSingleStandalone) {
        offlineVaultList.firstOrNull { it.mediaId == currentMedia.mediaId && it.episodeNumber == 1 }
    } else null
    val standalonePending = pendingOfflineActions.containsKey(currentMedia.mediaId to 1)

    val subCountdownLabel = remember(currentMedia.nextEpisode, currentMedia.nextEpisodeAt, countdownNowSec) {
        val nextAt = currentMedia.nextEpisodeAt ?: return@remember null
        val formatted = formatReleaseCountdown(nextAt, countdownNowSec) ?: return@remember null
        val ep = currentMedia.nextEpisode
        if (ep != null) "Sub Ep $ep • $formatted" else "Next Ep • $formatted"
    }
    val dubCountdownLabel = remember(dubSchedule, countdownNowSec) {
        dubSchedule?.upcomingDubCountdownLabel(countdownNowSec)
    }
    val isDubDelayed = remember(dubSchedule, countdownNowSec) {
        dubSchedule?.activeDelayUntilSec(countdownNowSec) != null
    }

    val wideTabs = if (isSingleStandalone) listOf("More Like This", "Cast") else listOf("Episodes", "Cast", "More Like This")
    var selectedWideTab by rememberSaveable(currentMedia.mediaId, isSingleStandalone) { mutableIntStateOf(0) }
    val safeWideTab = selectedWideTab.coerceIn(0, wideTabs.lastIndex)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom))
    ) {
        val miniBottom = LocalNanamiMiniplayerBottomPadding.current

        if (isWidescreen) {
            val leftColScroll = rememberScrollState()
            val rightEpListState = rememberLazyListState()
            val rightSimilarGridState = rememberLazyGridState()
            val leftPaneWidth = if (screenWidthDp >= 1240) 432.dp else 376.dp

            // 2-Column Widescreen Split: Hero backdrop stays crisp inside the Left Pane;
            // Right Pane starts cleanly at the top with full height for Episodes / Cast / Related!
            Row(modifier = Modifier.fillMaxSize()) {
                // LEFT PINNED PANE (Independently scrollable, hero backdrop confined to pane width!)
                Column(
                    modifier = Modifier
                        .width(leftPaneWidth)
                        .fillMaxHeight()
                        .nanamiDragScroll(leftColScroll, Orientation.Vertical)
                        .verticalScroll(leftColScroll)
                        .padding(bottom = 44.dp + miniBottom)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(248.dp)
                    ) {
                        CrossfadeImage(
                            model = currentMedia.bannerUrl ?: currentMedia.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.0f to Color(0x4D000000),
                                        0.56f to Color(0xB8000000),
                                        1.0f to CrunchyBgBlack
                                    )
                                )
                        )
                        Box(
                            modifier = Modifier
                                .matchParentSize()
                                .background(
                                    Brush.horizontalGradient(
                                        0.0f to Color.Transparent,
                                        0.76f to Color.Transparent,
                                        1.0f to CrunchyBgBlack
                                    )
                                )
                        )

                        if (!isDesktop) {
                            IconButton(
                                onClick = onBack,
                                modifier = Modifier
                                    .statusBarsPadding()
                                    .padding(10.dp)
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                                    .background(Color(0x99000000), CircleShape)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                            }
                        }

                        Row(
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .fillMaxWidth()
                                .padding(start = 22.dp, end = 22.dp, top = 40.dp, bottom = 14.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            CrossfadeImage(
                                model = currentMedia.coverUrl,
                                contentDescription = currentMedia.title,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .width(98.dp)
                                    .aspectRatio(2f / 3f)
                                    .clip(RoundedCornerShape(5.dp))
                            )

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                Text(
                                    text = currentMedia.title,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 20.sp,
                                    color = Color.White,
                                    lineHeight = 24.sp,
                                    maxLines = 3,
                                    overflow = TextOverflow.Ellipsis
                                )

                                val metaPieces = buildList {
                                    if (currentMedia.averageScore != null && currentMedia.averageScore!! > 0) add("★ ${currentMedia.averageScore}%")
                                    if (!isSingleStandalone) {
                                        if (isReleasing && latestAiredEp != null) add("$latestAiredEp Released")
                                        else if (currentMedia.episodes != null) add("${currentMedia.episodes} Eps")
                                    }
                                    if (!currentMedia.format.isNullOrBlank()) add(currentMedia.format!!)
                                    val yr = currentMedia.seasonYear ?: currentMedia.startDateYear
                                    if (yr != null && yr > 0) add(yr.toString())
                                }
                                if (metaPieces.isNotEmpty()) {
                                    Text(
                                        text = metaPieces.joinToString(" • "),
                                        fontSize = 12.sp,
                                        color = Color(0xFFD0D3DC),
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }

                                if (currentMedia.listStatus != null) {
                                    val scoreStr = currentMedia.score?.let { formatScoreDisplay(it, userScoreFormat) }
                                    Text(
                                        text = buildString {
                                            append(formatListStatusName(currentMedia.listStatus!!))
                                            if (!isSingleStandalone || currentMedia.progress > 0) {
                                                append(" • Ep ${currentMedia.progress}")
                                            }
                                            if (scoreStr != null) append(" • $scoreStr")
                                        },
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = CrunchyTeal,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 22.dp, end = 22.dp, top = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        // Primary Play + Standalone Download/Cast + My List Row
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Button(
                                onClick = { targetEpMeta?.let(::launchEpisode) },
                                enabled = targetEpMeta != null,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(48.dp)
                                    .nanamiFocusHighlight(Color.White, cornerRadius = 4.dp),
                                shape = RoundedCornerShape(4.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = CrunchyOrange,
                                    contentColor = Color.Black
                                )
                            ) {
                                Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                val btnText = when {
                                    isSingleStandalone && targetEpMeta == null -> "Not Released Yet"
                                    isSingleStandalone && (currentMedia.isMusicOrConcert || currentMedia.format.equals("MUSIC", true)) ->
                                        if (currentMedia.progress > 0) "Watch Again" else "Play Music Video"
                                    isSingleStandalone && currentMedia.format.equals("MOVIE", true) ->
                                        if (currentMedia.progress > 0) "Watch Movie Again" else "Play Movie"
                                    isSingleStandalone -> "Play Special"
                                    targetEpMeta == null && isEpisodeInfoLoading -> "Loading episodes…"
                                    targetEpMeta == null -> "No episodes released yet"
                                    currentMedia.progress > 0 -> "Continue · E${targetEpMeta.episodeNumber}"
                                    else -> "Start Watching E${targetEpMeta.episodeNumber}"
                                }
                                Text(text = btnText, fontSize = 13.5.sp, fontWeight = FontWeight.ExtraBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }

                            if (!isTv && isSingleStandalone && standaloneEp != null) {
                                if (!isDesktop && standaloneOfflineEntry?.isCompleted == true && onCastOffline != null) {
                                    val isStandaloneCasting = activeCastKey == "anime:${standaloneOfflineEntry.mediaId}:e${standaloneOfflineEntry.episodeNumber}"
                                    Surface(
                                        onClick = { onCastOffline(standaloneOfflineEntry) },
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (isStandaloneCasting) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                        border = BorderStroke(1.dp, if (isStandaloneCasting) CrunchyOrange else CrunchyBorder),
                                        modifier = Modifier.size(48.dp).nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                imageVector = if (isStandaloneCasting) Icons.Default.CastConnected else Icons.Default.Cast,
                                                contentDescription = "Cast to TV",
                                                tint = if (isStandaloneCasting) CrunchyOrange else Color.White
                                            )
                                        }
                                    }
                                }
                                Surface(
                                    onClick = {
                                        if (!standalonePending) {
                                            onOfflineAction(standaloneEp, currentMedia.title, standaloneOfflineEntry, if (hasAnyDub) selectedAudioMode else "SUB")
                                        }
                                    },
                                    shape = RoundedCornerShape(4.dp),
                                    color = if (standaloneOfflineEntry?.isCompleted == true) CrunchyTeal.copy(alpha = 0.16f) else CrunchyCardBg,
                                    border = BorderStroke(1.dp, if (standaloneOfflineEntry?.isCompleted == true) CrunchyTeal else CrunchyBorder),
                                    modifier = Modifier.size(48.dp).nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        when {
                                            standalonePending -> CircularProgressIndicator(color = CrunchyOrange, strokeWidth = 2.dp, modifier = Modifier.size(20.dp))
                                            standaloneOfflineEntry?.isCompleted == true -> Icon(Icons.Default.DownloadDone, contentDescription = "Downloaded", tint = CrunchyTeal)
                                            standaloneOfflineEntry?.state == OfflineDownloadState.FAILED -> Icon(Icons.Default.Refresh, contentDescription = "Retry download", tint = CrunchyOrange)
                                            standaloneOfflineEntry?.state?.isWaitingOrPaused == true -> Icon(Icons.Default.PlayArrow, contentDescription = "Resume download", tint = Color(0xFFFFD166))
                                            standaloneOfflineEntry != null -> Icon(Icons.Default.Close, contentDescription = "Cancel download", tint = CrunchyOrange)
                                            else -> Icon(Icons.Default.Download, contentDescription = "Download offline", tint = Color.White)
                                        }
                                    }
                                }
                            }

                            Surface(
                                onClick = { showEditPage = true },
                                enabled = canEditList,
                                shape = RoundedCornerShape(4.dp),
                                color = if (currentMedia.listStatus != null) CrunchyOrange.copy(alpha = 0.16f) else CrunchyCardBg,
                                border = BorderStroke(1.dp, if (currentMedia.listStatus != null) CrunchyOrange else CrunchyBorder),
                                modifier = Modifier
                                    .height(48.dp)
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = if (currentMedia.listStatus != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                        contentDescription = "My List",
                                        tint = CrunchyOrange,
                                        modifier = Modifier.size(20.dp)
                                    )
                                    Text(
                                        text = currentMedia.listStatus?.let { formatListStatusName(it) } ?: "My List",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                }
                            }
                        }

                        // Series Batch Download Bar
                        if (!isTv && !isSingleStandalone && completeEpisodes.isNotEmpty()) {
                            val allUnwatched = completeEpisodes.filter { it.episodeNumber > currentMedia.progress }
                            val targetPool = if (allUnwatched.isNotEmpty()) allUnwatched else completeEpisodes
                            val isSeasonFallback = allUnwatched.isEmpty()
                            val downloadableTargets = targetPool.filter { ep ->
                                val existing = offlineVaultList.firstOrNull { it.mediaId == currentMedia.mediaId && it.episodeNumber == ep.episodeNumber }
                                val pending = pendingOfflineActions.containsKey(currentMedia.mediaId to ep.episodeNumber)
                                !pending && (existing == null || existing.state == OfflineDownloadState.FAILED)
                            }
                            val activeTargetDownloads = targetPool.count { ep ->
                                val existing = offlineVaultList.firstOrNull { it.mediaId == currentMedia.mediaId && it.episodeNumber == ep.episodeNumber }
                                pendingOfflineActions.containsKey(currentMedia.mediaId to ep.episodeNumber) ||
                                    (existing != null && !existing.isCompleted && existing.state != OfflineDownloadState.FAILED)
                            }
                            val allDone = downloadableTargets.isEmpty() && activeTargetDownloads == 0
                            Surface(
                                onClick = { if (!isBatchQueueingUnwatched) showSeriesDownloadDialog = true },
                                enabled = !isBatchQueueingUnwatched,
                                shape = RoundedCornerShape(4.dp),
                                color = if (allDone) CrunchyTeal.copy(alpha = 0.14f) else CrunchyCardBg,
                                border = BorderStroke(
                                    1.dp,
                                    when {
                                        allDone -> CrunchyTeal
                                        activeTargetDownloads > 0 -> CrunchyOrange.copy(alpha = 0.7f)
                                        else -> CrunchyBorder
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(42.dp)
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.Center
                                ) {
                                    if (isBatchQueueingUnwatched || (downloadableTargets.isEmpty() && activeTargetDownloads > 0)) {
                                        CircularProgressIndicator(color = CrunchyOrange, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                                    } else {
                                        Icon(
                                            imageVector = if (allDone) Icons.Default.DownloadDone else Icons.Default.Download,
                                            contentDescription = null,
                                            tint = if (allDone) CrunchyTeal else CrunchyOrange,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        text = when {
                                            allDone && isSeasonFallback -> "All Episodes Downloaded (${targetPool.size})"
                                            allDone -> "All Unwatched Downloaded (${targetPool.size})"
                                            downloadableTargets.isEmpty() && activeTargetDownloads > 0 -> "Downloading ($activeTargetDownloads active)…"
                                            isSeasonFallback && activeTargetDownloads > 0 -> "Download Season (${downloadableTargets.size} left • $activeTargetDownloads active)"
                                            isSeasonFallback -> "Download Season (${downloadableTargets.size})"
                                            activeTargetDownloads > 0 -> "Download Unwatched (${downloadableTargets.size} left • $activeTargetDownloads active)"
                                            else -> "Download Unwatched (${downloadableTargets.size})"
                                        },
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (allDone) CrunchyTeal else Color.White,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = MaruTextMuted, modifier = Modifier.size(18.dp))
                                }
                            }
                        }

                        // Audio Split
                        if (hasAnyDub) {
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                val dubLabel = if (streamDubStatus.hasStreamDubOrDual && !currentMedia.hasEnglishDubCast) "Dub / Dual Audio" else "English Dub"
                                listOf("SUB" to "Japanese (Sub)", "DUB" to dubLabel).forEach { (mode, label) ->
                                    val isSelected = selectedAudioMode == mode
                                    Surface(
                                        onClick = {
                                            selectedAudioMode = mode
                                            scope.launch { prefs.setPreferredAudio(mode) }
                                        },
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (isSelected) Color(0xFF1F2128) else Color.Transparent,
                                        border = BorderStroke(1.dp, if (isSelected) CrunchyOrange else CrunchyBorder),
                                        modifier = Modifier.weight(1f).nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                    ) {
                                        Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                            Text(
                                                text = label,
                                                fontSize = 12.sp,
                                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                                color = if (isSelected) CrunchyOrange else MaruTextMuted
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        // Dual Sub + Dub Countdown Strip
                        if (subCountdownLabel != null || dubCountdownLabel != null) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (subCountdownLabel != null) {
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = CrunchyOrange.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.55f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(Icons.Default.Schedule, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(14.dp))
                                            Text(subCountdownLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                                        }
                                    }
                                }
                                if (dubCountdownLabel != null) {
                                    val dubAccent = if (isDubDelayed) Color(0xFFFFD166) else CrunchyTeal
                                    Surface(
                                        shape = RoundedCornerShape(18.dp),
                                        color = dubAccent.copy(alpha = 0.14f),
                                        border = BorderStroke(1.dp, dubAccent.copy(alpha = 0.55f))
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(Icons.Default.RecordVoiceOver, contentDescription = null, tint = dubAccent, modifier = Modifier.size(14.dp))
                                            Text(dubCountdownLabel, fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1)
                                        }
                                    }
                                }
                            }
                        }

                        // Related Seasons
                        if (seasonRelations.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                seasonRelations.forEach { rel ->
                                    val tag = when (rel.relationType) {
                                        "PREQUEL" -> "PREV"
                                        "SEQUEL" -> "NEXT"
                                        else -> "SPECIAL"
                                    }
                                    Surface(
                                        onClick = { onAnimeClick(rel) },
                                        shape = RoundedCornerShape(4.dp),
                                        color = CrunchyCardBg,
                                        border = BorderStroke(1.dp, CrunchyBorder),
                                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(tag, fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, color = CrunchyTeal)
                                            Text(rel.title, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                }
                            }
                        }

                        // Genres
                        if (currentMedia.genres.isNotEmpty()) {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                currentMedia.genres.forEach { genre ->
                                    Surface(
                                        shape = RoundedCornerShape(4.dp),
                                        color = CrunchyCardBg,
                                        border = BorderStroke(1.dp, CrunchyBorder)
                                    ) {
                                        Text(
                                            text = genre,
                                            fontSize = 11.sp,
                                            color = Color.White,
                                            fontWeight = FontWeight.Medium,
                                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }

                        // Content Advisory Card
                        GlassCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Text("Content Advisory", fontSize = 12.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                CrunchyAdvisoryRow(advisory = advisory)
                                if (advisory.warnings.isEmpty()) {
                                    Text("Suitable for general audiences.", fontSize = 11.5.sp, color = MaruTextMuted)
                                }
                            }
                        }

                        // Synopsis
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(6.dp))
                                .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp)
                                .clickable { isSynopsisExpanded = !isSynopsisExpanded }
                                .padding(4.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text("Synopsis", fontSize = 15.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                            Text(
                                text = cleanDescription,
                                fontSize = 13.sp,
                                color = Color(0xFFD0D3DC),
                                lineHeight = 19.5.sp,
                                maxLines = if (isSynopsisExpanded) Int.MAX_VALUE else 6,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (isSynopsisExpanded) "Show less" else "Read more",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = CrunchyOrange
                            )
                        }

                        // Friends Watching
                        if (anilistToken.isNotBlank()) {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Friends Watching", fontSize = 15.5.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                if (isFriendsLoading) {
                                    Text("Loading friends activity…", fontSize = 12.sp, color = MaruTextMuted)
                                } else if (friendsStatus.isEmpty()) {
                                    Text("No recent friends activity for this anime.", fontSize = 12.sp, color = MaruTextMuted)
                                } else {
                                    friendsStatus.take(6).forEach { friend ->
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clip(RoundedCornerShape(4.dp))
                                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                                .clickable { onUserClick(friend.userName) }
                                                .padding(vertical = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                                        ) {
                                            if (friend.userAvatar != null) {
                                                CrossfadeImage(
                                                    model = friend.userAvatar,
                                                    contentDescription = friend.userName,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.size(32.dp).clip(CircleShape)
                                                )
                                            }
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(friend.userName, fontSize = 13.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                                val prog = friend.progress?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                                                Text(
                                                    text = if (prog != null) "${friend.status} $prog" else friend.status,
                                                    fontSize = 11.5.sp,
                                                    color = CrunchyOrange
                                                )
                                            }
                                            Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaruTextMuted)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // RIGHT COLUMN (Starts right at the top! Full viewport height for Episodes / Cast / Related)
                val wideTabRequesters = remember(wideTabs.size) { List(wideTabs.size) { FocusRequester() } }
                val topBarActiveRequester = LocalTheaterTopBarActiveRequester.current
                val epMemory = rememberNanamiFocusMemory(currentMedia.mediaId, selectedRange)
                val castMemory = rememberNanamiFocusMemory(currentMedia.mediaId)
                val similarMemory = rememberNanamiFocusMemory(currentMedia.mediaId)
                val jumpToActiveWideTab: () -> Boolean = {
                    runCatching { wideTabRequesters[safeWideTab].requestFocus(); true }.getOrDefault(false)
                }
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .statusBarsPadding()
                        .padding(start = 10.dp, end = 24.dp, top = 12.dp)
                ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            wideTabs.forEachIndexed { idx, title ->
                                val isSelected = safeWideTab == idx
                                val isTabEnabled = when (title) {
                                    "Cast" -> castList.isNotEmpty() || castLoadFailed
                                    else -> true
                                }
                                val label = when (title) {
                                    "Episodes" -> "Episodes (${completeEpisodes.size})"
                                    "More Like This" -> if (similarAnime.isNotEmpty()) "More Like This (${similarAnime.size})" else "More Like This"
                                    else -> title
                                }
                                val tabColor by animateColorAsState(
                                    targetValue = when {
                                        isSelected -> Color.White
                                        isTabEnabled -> MaruTextMuted
                                        else -> MaruTextMuted.copy(alpha = 0.45f)
                                    },
                                    animationSpec = tween(160),
                                    label = "wide_tab_text"
                                )
                                val indColor by animateColorAsState(
                                    targetValue = if (isSelected) CrunchyOrange else Color.Transparent,
                                    animationSpec = tween(180),
                                    label = "wide_tab_bar"
                                )
                                Column(
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.Bottom,
                                    modifier = Modifier
                                        .heightIn(min = 46.dp)
                                        .clip(RoundedCornerShape(4.dp))
                                        .focusRequester(wideTabRequesters[idx])
                                        .nanamiVerticalNav(
                                            onUp = {
                                                topBarActiveRequester?.let {
                                                    runCatching { it.requestFocus(); true }.getOrDefault(false)
                                                } == true
                                            },
                                            onDown = {
                                                if (idx == safeWideTab) {
                                                    when (wideTabs[safeWideTab]) {
                                                        "Episodes" -> epMemory.requestLast()
                                                        "Cast" -> castMemory.requestLast()
                                                        else -> similarMemory.requestLast()
                                                    }
                                                } else false
                                            }
                                        )
                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1.0f)
                                        .clickable(
                                            enabled = isTabEnabled,
                                            role = Role.Tab,
                                            onClick = { selectedWideTab = idx }
                                        )
                                        .semantics { selected = isSelected }
                                        .padding(horizontal = 14.dp)
                                ) {
                                    Text(
                                        text = label,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                        color = tabColor,
                                        maxLines = 1,
                                        modifier = Modifier.padding(top = 6.dp, bottom = 10.dp)
                                    )
                                    Box(
                                        modifier = Modifier
                                            .width(96.dp)
                                            .height(3.dp)
                                            .background(indColor, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

                        when (wideTabs[safeWideTab]) {
                            "Episodes" -> {
                                LazyColumn(
                                    state = rightEpListState,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .nanamiDragScroll(rightEpListState, Orientation.Vertical),
                                    contentPadding = PaddingValues(top = 8.dp, bottom = 48.dp + miniBottom)
                                ) {
                                    if (episodeChunks.size > 1) {
                                        item(key = "wide_ep_range_chunks") {
                                            val chunkScroll = rememberScrollState()
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .nanamiDragScroll(chunkScroll, Orientation.Horizontal)
                                                    .horizontalScroll(chunkScroll)
                                                    .padding(vertical = 8.dp),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                episodeChunks.forEachIndexed { idx, chunk ->
                                                    val firstEp = chunk.firstOrNull()?.episodeNumber ?: 1
                                                    val lastEp = chunk.lastOrNull()?.episodeNumber ?: firstEp
                                                    val isRangeSelected = selectedRange == idx
                                                    Surface(
                                                        onClick = { selectedEpRangeIndex = idx },
                                                        shape = RoundedCornerShape(4.dp),
                                                        color = if (isRangeSelected) CrunchyOrange else CrunchyCardBg,
                                                        border = BorderStroke(1.dp, if (isRangeSelected) CrunchyOrange else CrunchyBorder),
                                                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                                    ) {
                                                        Text(
                                                            text = "EP $firstEp–$lastEp",
                                                            fontSize = 11.5.sp,
                                                            fontWeight = FontWeight.ExtraBold,
                                                            color = if (isRangeSelected) Color.Black else Color.White,
                                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (visibleEpisodes.isEmpty()) {
                                        item(key = "wide_no_eps") {
                                            Box(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 64.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                if (isEpisodeInfoLoading) {
                                                    CircularProgressIndicator(color = CrunchyOrange, modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                                                } else {
                                                    Text("No released episodes available yet.", color = MaruTextMuted, fontSize = 13.5.sp)
                                                }
                                            }
                                        }
                                    } else {
                                        itemsIndexed(visibleEpisodes, key = { _, it -> "wide_ep_${it.episodeNumber}" }) { epIndex, streamEp ->
                                            val episodeNum = streamEp.episodeNumber
                                            val isWatched = episodeNum <= currentMedia.progress
                                            val displayTitle = streamEp.title.ifBlank { "Episode $episodeNum" }
                                            val offlineEntry = offlineVaultList.firstOrNull {
                                                it.mediaId == currentMedia.mediaId && it.episodeNumber == episodeNum
                                            }
                                            val offlineActionPending = pendingOfflineActions.containsKey(currentMedia.mediaId to episodeNum)
                                            val isWaitingOrPaused = offlineEntry != null && !offlineEntry.isCompleted && offlineEntry.state.isWaitingOrPaused
                                            val isFailed = offlineEntry != null && !offlineEntry.isCompleted && offlineEntry.state == OfflineDownloadState.FAILED
                                            val isActivelyDownloading = offlineActionPending || (offlineEntry != null && !offlineEntry.isCompleted && !isFailed)
                                            val isKnownUndubbed = hasAnyDub && dubSchedule?.isEpisodeKnownUndubbed(episodeNum) == true
                                            val nextDubHintForEp = if (dubSchedule?.nextDubEpisode == episodeNum) {
                                                dubSchedule?.upcomingDubCountdownLabel(countdownNowSec)
                                            } else null
                                            val downloadStatus = when {
                                                offlineActionPending -> "Finding download source…"
                                                offlineEntry == null -> null
                                                offlineEntry.isCompleted -> {
                                                    if (offlineEntry.sizeBytes > 0L) {
                                                        "${offlineEntry.quality} • ${android.text.format.Formatter.formatFileSize(context, offlineEntry.sizeBytes)}"
                                                    } else null
                                                }
                                                isFailed -> offlineEntry.failure ?: "Download failed"
                                                !offlineEntry.statusText.isNullOrBlank() -> offlineEntry.statusText
                                                offlineEntry.progressPercent == 0 -> "Preparing download…"
                                                else -> buildString {
                                                    append("Downloading ${offlineEntry.progressPercent}%")
                                                    if (offlineEntry.downloadSpeedKbps > 0) {
                                                        val speed = if (offlineEntry.downloadSpeedKbps >= 1024) {
                                                            String.format(java.util.Locale.US, "%.1f MB/s", offlineEntry.downloadSpeedKbps / 1024f)
                                                        } else "${offlineEntry.downloadSpeedKbps} KB/s"
                                                        append(" • $speed")
                                                    }
                                                }
                                            }
                                            val downloadStatusColor = when {
                                                offlineEntry?.isCompleted == true -> CrunchyTeal
                                                isFailed -> Color(0xFFFF8A80)
                                                isWaitingOrPaused -> Color(0xFFFFD166)
                                                else -> CrunchyOrange
                                            }

                                            Column(modifier = Modifier.fillMaxWidth()) {
                                                Row(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .padding(vertical = 6.dp),
                                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    // Primary Playable Episode Tile (Sibling to Download button so Up/Down glides Ep-to-Ep!)
                                                    Row(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .nanamiRememberFocus("wide_ep_$episodeNum", epMemory)
                                                            .then(
                                                                if (epIndex == 0 && episodeChunks.size <= 1) {
                                                                    Modifier.focusProperties { up = wideTabRequesters[safeWideTab] }
                                                                } else Modifier
                                                            )
                                                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp, focusedScale = 1.0f)
                                                            .clickable { launchEpisode(streamEp) }
                                                            .padding(horizontal = 8.dp, vertical = 8.dp),
                                                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                                                        verticalAlignment = Alignment.Top
                                                    ) {
                                                        Box(
                                                            modifier = Modifier
                                                                .width(156.dp)
                                                                .aspectRatio(16f / 9f)
                                                                .clip(RoundedCornerShape(4.dp))
                                                                .background(CrunchyCardBg),
                                                            contentAlignment = Alignment.Center
                                                        ) {
                                                            CrossfadeImage(
                                                                model = streamEp.thumbnail ?: currentMedia.bannerUrl ?: currentMedia.coverUrl,
                                                                contentDescription = displayTitle,
                                                                contentScale = ContentScale.Crop,
                                                                modifier = Modifier.fillMaxSize()
                                                            )
                                                            if (isWatched) {
                                                                Box(Modifier.fillMaxSize().background(Color(0x77000000)))
                                                                Icon(
                                                                    Icons.Default.CheckCircle,
                                                                    contentDescription = "Watched",
                                                                    tint = CrunchyTeal,
                                                                    modifier = Modifier.align(Alignment.TopStart).padding(6.dp).size(18.dp)
                                                                )
                                                            }
                                                            Surface(
                                                                color = Color(0xCC000000),
                                                                shape = RoundedCornerShape(2.dp),
                                                                modifier = Modifier.align(Alignment.BottomEnd).padding(5.dp)
                                                            ) {
                                                                Text(
                                                                    text = "${streamEp.durationMinutes ?: 24}m",
                                                                    fontSize = 10.sp,
                                                                    fontWeight = FontWeight.Bold,
                                                                    color = Color.White,
                                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                                )
                                                            }
                                                        }

                                                        Column(
                                                            modifier = Modifier.weight(1f),
                                                            verticalArrangement = Arrangement.spacedBy(5.dp)
                                                        ) {
                                                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                                Text("S${streamEp.seasonNumber} E$episodeNum", fontSize = 11.5.sp, fontWeight = FontWeight.Bold, color = CrunchyOrange)
                                                                if (isKnownUndubbed) {
                                                                    Surface(
                                                                        shape = RoundedCornerShape(3.dp),
                                                                        color = Color(0xFF232530),
                                                                        border = BorderStroke(1.dp, CrunchyBorder)
                                                                    ) {
                                                                        Text(
                                                                            text = "SUB ONLY",
                                                                            fontSize = 9.sp,
                                                                            fontWeight = FontWeight.ExtraBold,
                                                                            color = Color(0xFFD5D8E4),
                                                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                            Text(
                                                                text = displayTitle,
                                                                fontSize = 15.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                color = Color.White,
                                                                maxLines = 2,
                                                                overflow = TextOverflow.Ellipsis,
                                                                lineHeight = 19.sp
                                                            )
                                                            if (nextDubHintForEp != null) {
                                                                Text(nextDubHintForEp, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = CrunchyTeal)
                                                            }
                                                            if (!streamEp.overview.isNullOrBlank()) {
                                                                Text(
                                                                    text = streamEp.overview,
                                                                    fontSize = 12.5.sp,
                                                                    color = MaruTextMuted,
                                                                    maxLines = 3,
                                                                    overflow = TextOverflow.Ellipsis,
                                                                    lineHeight = 17.5.sp
                                                                )
                                                            }
                                                            if (!isTv && downloadStatus != null) {
                                                                Text(downloadStatus, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = downloadStatusColor)
                                                            }
                                                            if (!isTv && isActivelyDownloading) {
                                                                val pct = offlineEntry?.progressPercent ?: 0
                                                                if (pct > 0 || isWaitingOrPaused) {
                                                                    LinearProgressIndicator(
                                                                        progress = { (pct / 100f).coerceIn(0f, 1f) },
                                                                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                                                                        color = downloadStatusColor,
                                                                        trackColor = CrunchyBorder
                                                                    )
                                                                } else {
                                                                    LinearProgressIndicator(
                                                                        modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
                                                                        color = downloadStatusColor,
                                                                        trackColor = CrunchyBorder
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }

                                                    // Right-Aligned Sibling Download / Cast Action (Right-arrow hops here cleanly!)
                                                    if (!isTv) {
                                                        val showCastPill = !isDesktop && offlineEntry?.isCompleted == true && onCastOffline != null
                                                        val dlBorder = when {
                                                            offlineEntry?.isCompleted == true -> CrunchyTeal.copy(alpha = 0.7f)
                                                            isFailed -> Color(0xFFFF8A80).copy(alpha = 0.7f)
                                                            isWaitingOrPaused -> Color(0xFFFFD166).copy(alpha = 0.7f)
                                                            isActivelyDownloading -> CrunchyOrange.copy(alpha = 0.7f)
                                                            else -> CrunchyBorder
                                                        }
                                                        val dlBg = when {
                                                            offlineEntry?.isCompleted == true -> CrunchyTeal.copy(alpha = 0.14f)
                                                            isWaitingOrPaused -> Color(0xFFFFD166).copy(alpha = 0.12f)
                                                            isActivelyDownloading -> CrunchyOrange.copy(alpha = 0.12f)
                                                            else -> CrunchyCardBg
                                                        }
                                                        Row(
                                                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            modifier = Modifier.padding(end = 6.dp)
                                                        ) {
                                                            Surface(
                                                                onClick = {
                                                                    if (!offlineActionPending) {
                                                                        onOfflineAction(streamEp, displayTitle, offlineEntry, if (hasAnyDub) selectedAudioMode else "SUB")
                                                                    }
                                                                },
                                                                enabled = !offlineActionPending,
                                                                shape = RoundedCornerShape(16.dp),
                                                                color = dlBg,
                                                                border = BorderStroke(1.dp, dlBorder),
                                                                modifier = Modifier
                                                                    .height(34.dp)
                                                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 16.dp)
                                                            ) {
                                                                Row(
                                                                    modifier = Modifier.padding(horizontal = 12.dp),
                                                                    verticalAlignment = Alignment.CenterVertically,
                                                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                                                ) {
                                                                    when {
                                                                        offlineActionPending -> CircularProgressIndicator(color = CrunchyOrange, strokeWidth = 1.8.dp, modifier = Modifier.size(14.dp))
                                                                        offlineEntry?.isCompleted == true -> Icon(Icons.Default.DownloadDone, contentDescription = "Remove download", tint = CrunchyTeal, modifier = Modifier.size(15.dp))
                                                                        isFailed -> Icon(Icons.Default.Refresh, contentDescription = "Retry download", tint = CrunchyOrange, modifier = Modifier.size(15.dp))
                                                                        isWaitingOrPaused -> Icon(Icons.Default.PlayArrow, contentDescription = "Resume download", tint = Color(0xFFFFD166), modifier = Modifier.size(15.dp))
                                                                        offlineEntry != null -> Icon(Icons.Default.Close, contentDescription = "Cancel download", tint = CrunchyOrange, modifier = Modifier.size(15.dp))
                                                                        else -> Icon(Icons.Default.Download, contentDescription = "Download", tint = Color.White, modifier = Modifier.size(15.dp))
                                                                    }
                                                                    Text(
                                                                        text = when {
                                                                            offlineActionPending -> "Finding…"
                                                                            offlineEntry?.isCompleted == true -> "Saved"
                                                                            isFailed -> "Retry"
                                                                            isWaitingOrPaused -> "Resume"
                                                                            offlineEntry != null -> "Cancel"
                                                                            else -> "Download"
                                                                        },
                                                                        fontSize = 11.5.sp,
                                                                        fontWeight = FontWeight.Bold,
                                                                        maxLines = 1,
                                                                        color = when {
                                                                            offlineEntry?.isCompleted == true -> CrunchyTeal
                                                                            isWaitingOrPaused -> Color(0xFFFFD166)
                                                                            offlineEntry != null || offlineActionPending -> CrunchyOrange
                                                                            else -> Color.White
                                                                        }
                                                                    )
                                                                }
                                                            }
                                                            if (showCastPill && offlineEntry != null && onCastOffline != null) {
                                                                val isEpCasting = activeCastKey == "anime:${offlineEntry.mediaId}:e${offlineEntry.episodeNumber}"
                                                                Surface(
                                                                    onClick = { onCastOffline(offlineEntry) },
                                                                    shape = RoundedCornerShape(16.dp),
                                                                    color = if (isEpCasting) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                                                    border = BorderStroke(1.dp, if (isEpCasting) CrunchyOrange else CrunchyBorder),
                                                                    modifier = Modifier
                                                                        .height(34.dp)
                                                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 16.dp)
                                                                ) {
                                                                    Row(
                                                                        modifier = Modifier.padding(horizontal = 10.dp),
                                                                        verticalAlignment = Alignment.CenterVertically,
                                                                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                                                                    ) {
                                                                        Icon(
                                                                            imageVector = if (isEpCasting) Icons.Default.CastConnected else Icons.Default.Cast,
                                                                            contentDescription = null,
                                                                            tint = if (isEpCasting) CrunchyOrange else Color.White,
                                                                            modifier = Modifier.size(14.dp)
                                                                        )
                                                                        Text(
                                                                            text = if (isEpCasting) "Casting" else "Cast",
                                                                            fontSize = 11.5.sp,
                                                                            fontWeight = FontWeight.Bold,
                                                                            maxLines = 1,
                                                                            color = if (isEpCasting) CrunchyOrange else Color.White
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                                HorizontalDivider(color = Color(0xFF15161B), thickness = 1.dp)
                                            }
                                        }
                                    }
                                }
                            }

                            "Cast" -> {
                                val castListState = rememberLazyListState()
                                LazyColumn(
                                    state = castListState,
                                    modifier = Modifier
                                        .weight(1f)
                                        .fillMaxWidth()
                                        .nanamiDragScroll(castListState, Orientation.Vertical),
                                    contentPadding = PaddingValues(top = 12.dp, bottom = 48.dp + miniBottom),
                                    verticalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    if (isCastLoading) {
                                        item(key = "wide_cast_loading") {
                                            Box(Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                                CircularProgressIndicator(color = CrunchyOrange)
                                            }
                                        }
                                    } else if (castList.isEmpty()) {
                                        item(key = "wide_cast_empty") {
                                            Box(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 48.dp), contentAlignment = Alignment.Center) {
                                                Column(
                                                    modifier = Modifier.widthIn(max = 520.dp),
                                                    horizontalAlignment = Alignment.CenterHorizontally,
                                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                                ) {
                                                    Text(
                                                        text = if (castLoadFailed) {
                                                            describeAniListFailure(castLoadError, "Couldn't load voice cast right now.")
                                                        } else {
                                                            "No voice cast listed yet."
                                                        },
                                                        color = MaruTextMuted,
                                                        fontSize = 13.sp,
                                                        textAlign = TextAlign.Center
                                                    )
                                                    if (castLoadFailed) {
                                                        TextButton(
                                                            onClick = { retryCast++ },
                                                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                                                        ) {
                                                            Text("Try again", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        val pairs = castList.chunked(2)
                                        itemsIndexed(pairs, key = { _, row -> "wide_cast_${row.first().characterId}" }) { pairIdx, rowPair ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(14.dp)
                                            ) {
                                                rowPair.forEach { cast ->
                                                    GlassCard(
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .nanamiRememberFocus("wide_cast_${cast.characterId}", castMemory)
                                                            .then(
                                                                if (pairIdx == 0) {
                                                                    Modifier.focusProperties { up = wideTabRequesters[safeWideTab] }
                                                                } else Modifier
                                                            )
                                                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp, focusedScale = 1.0f)
                                                            .focusable()
                                                    ) {
                                                        Column(
                                                            modifier = Modifier.padding(12.dp),
                                                            verticalArrangement = Arrangement.spacedBy(10.dp)
                                                        ) {
                                                            Row(
                                                                verticalAlignment = Alignment.CenterVertically,
                                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                            ) {
                                                                if (cast.characterImage != null) {
                                                                    CrossfadeImage(
                                                                        model = cast.characterImage,
                                                                        contentDescription = cast.characterName,
                                                                        contentScale = ContentScale.Crop,
                                                                        modifier = Modifier.size(44.dp).clip(CircleShape)
                                                                    )
                                                                }
                                                                Column(modifier = Modifier.weight(1f)) {
                                                                    Text(cast.characterName, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                    if (!cast.role.isNullOrBlank()) {
                                                                        Text(cast.role, fontSize = 11.sp, color = CrunchyOrange, fontWeight = FontWeight.SemiBold)
                                                                    }
                                                                }
                                                            }
                                                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                                cast.japaneseVa?.let { va ->
                                                                    Surface(
                                                                        shape = RoundedCornerShape(4.dp),
                                                                        color = CrunchySurface,
                                                                        border = BorderStroke(1.dp, CrunchyBorder),
                                                                        modifier = Modifier.weight(1f)
                                                                    ) {
                                                                        Row(
                                                                            modifier = Modifier.padding(8.dp),
                                                                            verticalAlignment = Alignment.CenterVertically,
                                                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                                        ) {
                                                                            if (va.image != null) {
                                                                                CrossfadeImage(
                                                                                    model = va.image,
                                                                                    contentDescription = va.name,
                                                                                    contentScale = ContentScale.Crop,
                                                                                    modifier = Modifier.size(28.dp).clip(CircleShape)
                                                                                )
                                                                            }
                                                                            Column(modifier = Modifier.weight(1f)) {
                                                                                Text("JAPANESE", fontSize = 9.sp, color = MaruTextMuted, fontWeight = FontWeight.Bold)
                                                                                Text(va.name, fontSize = 11.5.sp, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                                cast.englishVa?.let { va ->
                                                                    Surface(
                                                                        shape = RoundedCornerShape(4.dp),
                                                                        color = CrunchySurface,
                                                                        border = BorderStroke(1.dp, CrunchyBorder),
                                                                        modifier = Modifier.weight(1f)
                                                                    ) {
                                                                        Row(
                                                                            modifier = Modifier.padding(8.dp),
                                                                            verticalAlignment = Alignment.CenterVertically,
                                                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                                                        ) {
                                                                            if (va.image != null) {
                                                                                CrossfadeImage(
                                                                                    model = va.image,
                                                                                    contentDescription = va.name,
                                                                                    contentScale = ContentScale.Crop,
                                                                                    modifier = Modifier.size(28.dp).clip(CircleShape)
                                                                                )
                                                                            }
                                                                            Column(modifier = Modifier.weight(1f)) {
                                                                                Text("ENGLISH", fontSize = 9.sp, color = CrunchyTeal, fontWeight = FontWeight.Bold)
                                                                                Text(va.name, fontSize = 11.5.sp, color = Color.White, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                                                            }
                                                                        }
                                                                    }
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                                if (rowPair.size == 1) Spacer(Modifier.weight(1f))
                                            }
                                        }
                                    }
                                }
                            }

                            else -> {
                                if (isSimilarLoading && similarAnime.isEmpty()) {
                                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(color = CrunchyOrange)
                                    }
                                } else if (similarAnime.isEmpty()) {
                                    Box(Modifier.weight(1f).fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                                        Column(
                                            modifier = Modifier.widthIn(max = 520.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                            verticalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = if (similarLoadError != null) {
                                                    describeAniListFailure(similarLoadError, "Couldn't load similar anime right now.")
                                                } else {
                                                    "No similar anime listed yet."
                                                },
                                                color = MaruTextMuted,
                                                fontSize = 13.sp,
                                                textAlign = TextAlign.Center
                                            )
                                            if (similarLoadError != null) {
                                                TextButton(
                                                    onClick = { retrySimilar++ },
                                                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                                                ) {
                                                    Text("Try again", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    LazyVerticalGrid(
                                        state = rightSimilarGridState,
                                        columns = GridCells.Adaptive(160.dp),
                                        modifier = Modifier
                                            .weight(1f)
                                            .fillMaxWidth()
                                            .nanamiDragScroll(rightSimilarGridState, Orientation.Vertical),
                                        contentPadding = PaddingValues(top = 14.dp, bottom = 48.dp + miniBottom),
                                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(18.dp)
                                    ) {
                                        itemsIndexed(similarAnime, key = { _, it -> "wide_sim_${it.mediaId}" }) { idx, sim ->
                                            PosterCard(
                                                media = sim,
                                                modifier = Modifier.nanamiGridItemFocus(
                                                    cardIndex = idx,
                                                    totalCards = similarAnime.size,
                                                    itemKey = "wide_sim_${sim.mediaId}",
                                                    keyForIndex = { i -> "wide_sim_${similarAnime[i].mediaId}" },
                                                    gridState = rightSimilarGridState,
                                                    memory = similarMemory,
                                                    onEscapeUp = jumpToActiveWideTab,
                                                ),
                                                onClick = { onAnimeClick(sim) }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
            }
        } else {
        // Phone / Compact Vertical Layout (100% preserved!)
        LazyColumn(
            state = detailScroll,
            modifier = Modifier
                .fillMaxSize()
                .nanamiDragScroll(detailScroll, Orientation.Vertical),
            contentPadding = PaddingValues(bottom = 44.dp + miniBottom)
        ) {
            // 1. Hero Banner + Wrapped Title + Crunchyroll Content Advisory
            item(key = "header") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = if (compact) 232.dp else 274.dp)
                ) {
                    CrossfadeImage(
                        model = currentMedia.bannerUrl ?: currentMedia.coverUrl,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .matchParentSize()
                    )
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0x66000000), Color(0xBB000000), CrunchyBgBlack)
                                )
                            )
                    )

                    IconButton(
                        onClick = onBack,
                        modifier = Modifier
                            .statusBarsPadding()
                            .padding(8.dp)
                            .background(Color(0x99000000), CircleShape)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                    }

                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(start = 16.dp, end = 16.dp, top = 56.dp, bottom = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.Bottom
                    ) {
                        CrossfadeImage(
                            model = currentMedia.coverUrl,
                            contentDescription = currentMedia.title,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .width(if (compact) 88.dp else 102.dp)
                                .aspectRatio(2f / 3f)
                                .clip(RoundedCornerShape(4.dp))
                        )

                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = currentMedia.title,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 18.sp,
                                color = Color.White,
                                lineHeight = 22.sp
                            )

                            val metaPieces = buildList {
                                if (currentMedia.averageScore != null && currentMedia.averageScore!! > 0) add("★ ${currentMedia.averageScore}%")
                                if (!isSingleStandalone) {
                                    if (isReleasing && latestAiredEp != null) add("$latestAiredEp Released")
                                    else if (currentMedia.episodes != null) add("${currentMedia.episodes} Eps")
                                }
                                if (!currentMedia.format.isNullOrBlank()) add(currentMedia.format!!)
                            }
                            if (metaPieces.isNotEmpty()) {
                                Text(
                                    text = metaPieces.joinToString("  •  "),
                                    fontSize = 12.sp,
                                    color = MaruTextMuted,
                                    fontWeight = FontWeight.Medium,
                                    lineHeight = 16.sp
                                )
                            }

                            if (currentMedia.listStatus != null) {
                                val scoreStr = currentMedia.score?.let { formatScoreDisplay(it, userScoreFormat) }
                                Text(
                                    text = buildString {
                                        append(formatListStatusName(currentMedia.listStatus!!))
                                        if (!isSingleStandalone || currentMedia.progress > 0) {
                                            append(" • Ep ${currentMedia.progress}")
                                        }
                                        if (scoreStr != null) append(" • $scoreStr")
                                    },
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CrunchyTeal
                                )
                            }
                        }
                    }
                }
            }

            // 2. Primary CTA Row: [Play] + [My List] + [1-Tap Offline Download for Standalone Features]
            item(key = "crunchy_cta_bar") {
                val seasonRelations = remember(similarAnime) {
                    similarAnime.filter {
                        it.relationType == "PREQUEL" || it.relationType == "SEQUEL" || it.relationType == "SIDE_STORY"
                    }
                }

                val standaloneEp = remember(currentMedia, completeEpisodes, isSingleStandalone) {
                    if (!isSingleStandalone) null
                    else completeEpisodes.firstOrNull() ?: if (!currentMedia.status.equals("NOT_YET_RELEASED", true)) {
                        CrunchyEpisodeMeta(
                            episodeNumber = 1,
                            title = currentMedia.title,
                            overview = cleanDescription,
                            thumbnail = currentMedia.bannerUrl ?: currentMedia.coverUrl
                        )
                    } else null
                }

                val nextEpNum = (currentMedia.progress + 1).coerceAtMost(completeEpisodes.size.coerceAtLeast(1))
                val targetEpMeta = if (isSingleStandalone) {
                    standaloneEp
                } else {
                    completeEpisodes.firstOrNull { it.episodeNumber == nextEpNum } ?: completeEpisodes.firstOrNull()
                }

                val standaloneOfflineEntry = if (isSingleStandalone) {
                    offlineVaultList.firstOrNull { it.mediaId == currentMedia.mediaId && it.episodeNumber == 1 }
                } else null
                val standalonePending = pendingOfflineActions.containsKey(currentMedia.mediaId to 1)

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = { targetEpMeta?.let(::launchEpisode) },
                            enabled = targetEpMeta != null,
                            modifier = Modifier
                                .weight(1f)
                                .height(48.dp)
                                .nanamiFocusHighlight(Color.White, cornerRadius = 4.dp),
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CrunchyOrange,
                                contentColor = Color.Black
                            )
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(22.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            val btnText = when {
                                isSingleStandalone && targetEpMeta == null -> "Not Released Yet"
                                isSingleStandalone && (currentMedia.isMusicOrConcert || currentMedia.format.equals("MUSIC", true)) ->
                                    if (currentMedia.progress > 0) "Watch Again" else "Play Music Video"
                                isSingleStandalone && currentMedia.format.equals("MOVIE", true) ->
                                    if (currentMedia.progress > 0) "Watch Movie Again" else "Play Movie"
                                isSingleStandalone -> "Play Special"
                                targetEpMeta == null && isEpisodeInfoLoading -> "Loading episodes…"
                                targetEpMeta == null -> "No episodes released yet"
                                currentMedia.progress > 0 -> "Continue · E${targetEpMeta.episodeNumber}"
                                else -> "Start Watching E${targetEpMeta.episodeNumber}"
                            }
                            Text(
                                text = btnText,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.ExtraBold
                            )
                        }

                        // Standalone 1-Tap Offline Download & Cast buttons (disabled on Android TV; Cast ONLY when downloaded!)
                        if (!isTv && isSingleStandalone && standaloneEp != null) {
                            if (standaloneOfflineEntry?.isCompleted == true && onCastOffline != null) {
                                val isStandaloneCasting = activeCastKey == "anime:${standaloneOfflineEntry.mediaId}:e${standaloneOfflineEntry.episodeNumber}"
                                Surface(
                                    onClick = { onCastOffline(standaloneOfflineEntry) },
                                    shape = RoundedCornerShape(4.dp),
                                    color = if (isStandaloneCasting) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                    border = BorderStroke(1.dp, if (isStandaloneCasting) CrunchyOrange else CrunchyBorder),
                                    modifier = Modifier
                                        .size(48.dp)
                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = if (isStandaloneCasting) Icons.Default.CastConnected else Icons.Default.Cast,
                                            contentDescription = "Cast to TV",
                                            tint = if (isStandaloneCasting) CrunchyOrange else Color.White
                                        )
                                    }
                                }
                            }
                            Surface(
                                onClick = {
                                    if (!standalonePending) {
                                        onOfflineAction(
                                            standaloneEp,
                                            currentMedia.title,
                                            standaloneOfflineEntry,
                                            if (hasAnyDub) selectedAudioMode else "SUB"
                                        )
                                    }
                                },
                                shape = RoundedCornerShape(4.dp),
                                color = if (standaloneOfflineEntry?.isCompleted == true) CrunchyTeal.copy(alpha = 0.16f) else CrunchyCardBg,
                                border = BorderStroke(
                                    1.dp,
                                    if (standaloneOfflineEntry?.isCompleted == true) CrunchyTeal else CrunchyBorder
                                ),
                                modifier = Modifier.size(48.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    when {
                                        standalonePending -> CircularProgressIndicator(
                                            color = CrunchyOrange,
                                            strokeWidth = 2.dp,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        standaloneOfflineEntry?.isCompleted == true ->
                                            Icon(Icons.Default.DownloadDone, contentDescription = "Downloaded", tint = CrunchyTeal)
                                        standaloneOfflineEntry?.state == OfflineDownloadState.FAILED ->
                                            Icon(Icons.Default.Refresh, contentDescription = "Retry download", tint = CrunchyOrange)
                                        standaloneOfflineEntry?.state?.isWaitingOrPaused == true ->
                                            Icon(Icons.Default.PlayArrow, contentDescription = "Resume download", tint = Color(0xFFFFD166))
                                        standaloneOfflineEntry != null ->
                                            Icon(Icons.Default.Close, contentDescription = "Cancel download", tint = CrunchyOrange)
                                        else ->
                                            Icon(Icons.Default.Download, contentDescription = "Download offline", tint = Color.White)
                                    }
                                }
                            }
                        }

                        // My List / AniList Status & Score Button (Works both Logged In AND Guest!)
                        Surface(
                            onClick = { showEditPage = true },
                            enabled = canEditList,
                            shape = RoundedCornerShape(4.dp),
                            color = if (currentMedia.listStatus != null) CrunchyOrange.copy(alpha = 0.16f) else CrunchyCardBg,
                            border = BorderStroke(1.dp, if (currentMedia.listStatus != null) CrunchyOrange else CrunchyBorder),
                            modifier = Modifier
                                .height(48.dp)
                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = if (currentMedia.listStatus != null) Icons.Default.Bookmark else Icons.Default.BookmarkBorder,
                                    contentDescription = "My List",
                                    tint = CrunchyOrange,
                                    modifier = Modifier.size(20.dp)
                                )
                                Text(
                                    text = currentMedia.listStatus?.let { formatListStatusName(it) } ?: "My List",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    color = Color.White
                                )
                            }
                        }
                    }

                    // Standalone download storage / live progress bar
                    if (!isTv && isSingleStandalone && (standaloneOfflineEntry != null || standalonePending)) {
                        val standaloneActive = standalonePending || (standaloneOfflineEntry != null && !standaloneOfflineEntry.isCompleted && standaloneOfflineEntry.state != OfflineDownloadState.FAILED)
                        val standaloneWaiting = standaloneOfflineEntry != null && !standaloneOfflineEntry.isCompleted && standaloneOfflineEntry.state.isWaitingOrPaused
                        val standaloneLabel = when {
                            standalonePending -> "Finding download source…"
                            standaloneOfflineEntry == null -> null
                            standaloneOfflineEntry.isCompleted && standaloneOfflineEntry.sizeBytes > 0L ->
                                "${standaloneOfflineEntry.quality} • ${android.text.format.Formatter.formatFileSize(context, standaloneOfflineEntry.sizeBytes)}"
                            standaloneOfflineEntry.state == OfflineDownloadState.FAILED ->
                                standaloneOfflineEntry.failure ?: "Download failed"
                            !standaloneOfflineEntry.statusText.isNullOrBlank() -> standaloneOfflineEntry.statusText
                            standaloneOfflineEntry.progressPercent > 0 -> buildString {
                                append("Downloading ${standaloneOfflineEntry.progressPercent}%")
                                if (standaloneOfflineEntry.downloadSpeedKbps > 0) {
                                    val speed = if (standaloneOfflineEntry.downloadSpeedKbps >= 1024) {
                                        String.format(java.util.Locale.US, "%.1f MB/s", standaloneOfflineEntry.downloadSpeedKbps / 1024f)
                                    } else "${standaloneOfflineEntry.downloadSpeedKbps} KB/s"
                                    append(" • $speed")
                                }
                            }
                            else -> "Preparing download…"
                        }
                        val standaloneColor = when {
                            standaloneOfflineEntry?.isCompleted == true -> CrunchyTeal
                            standaloneOfflineEntry?.state == OfflineDownloadState.FAILED -> Color(0xFFFF8A80)
                            standaloneWaiting -> Color(0xFFFFD166)
                            else -> CrunchyOrange
                        }
                        if (standaloneLabel != null) {
                            Text(
                                text = standaloneLabel,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = standaloneColor
                            )
                        }
                        if (standaloneActive) {
                            val pct = standaloneOfflineEntry?.progressPercent ?: 0
                            if (pct > 0 || standaloneWaiting) {
                                LinearProgressIndicator(
                                    progress = { (pct / 100f).coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                    color = standaloneColor,
                                    trackColor = CrunchyBorder
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                    color = standaloneColor,
                                    trackColor = CrunchyBorder
                                )
                            }
                        }
                    }

                    // Flexible Download Series option visible across Episodes, Overview, and Cast tabs (disabled on TV)
                    if (!isTv && !isSingleStandalone && completeEpisodes.isNotEmpty()) {
                        val allUnwatched = completeEpisodes.filter { it.episodeNumber > currentMedia.progress }
                        val targetPool = if (allUnwatched.isNotEmpty()) allUnwatched else completeEpisodes
                        val isSeasonFallback = allUnwatched.isEmpty()
                        val downloadableTargets = targetPool.filter { ep ->
                            val existing = offlineVaultList.firstOrNull {
                                it.mediaId == currentMedia.mediaId && it.episodeNumber == ep.episodeNumber
                            }
                            val pending = pendingOfflineActions.containsKey(currentMedia.mediaId to ep.episodeNumber)
                            !pending && (existing == null || existing.state == OfflineDownloadState.FAILED)
                        }
                        val activeTargetDownloads = targetPool.count { ep ->
                            val existing = offlineVaultList.firstOrNull {
                                it.mediaId == currentMedia.mediaId && it.episodeNumber == ep.episodeNumber
                            }
                            pendingOfflineActions.containsKey(currentMedia.mediaId to ep.episodeNumber) ||
                                (existing != null && !existing.isCompleted && existing.state != OfflineDownloadState.FAILED)
                        }

                        val allDone = downloadableTargets.isEmpty() && activeTargetDownloads == 0
                        Surface(
                            onClick = {
                                if (!isBatchQueueingUnwatched) {
                                    showSeriesDownloadDialog = true
                                }
                            },
                            enabled = !isBatchQueueingUnwatched,
                            shape = RoundedCornerShape(4.dp),
                            color = if (allDone) CrunchyTeal.copy(alpha = 0.14f) else CrunchyCardBg,
                            border = BorderStroke(
                                1.dp,
                                when {
                                    allDone -> CrunchyTeal
                                    activeTargetDownloads > 0 -> CrunchyOrange.copy(alpha = 0.7f)
                                    else -> CrunchyBorder
                                }
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(42.dp)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center
                            ) {
                                if (isBatchQueueingUnwatched || (downloadableTargets.isEmpty() && activeTargetDownloads > 0)) {
                                    CircularProgressIndicator(
                                        color = CrunchyOrange,
                                        strokeWidth = 2.dp,
                                        modifier = Modifier.size(16.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = if (allDone) Icons.Default.DownloadDone else Icons.Default.Download,
                                        contentDescription = null,
                                        tint = if (allDone) CrunchyTeal else CrunchyOrange,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = when {
                                        allDone && isSeasonFallback -> "All Episodes Downloaded (${targetPool.size})"
                                        allDone -> "All Unwatched Downloaded (${targetPool.size})"
                                        downloadableTargets.isEmpty() && activeTargetDownloads > 0 ->
                                            "Downloading ($activeTargetDownloads active)…"
                                        isSeasonFallback && activeTargetDownloads > 0 ->
                                            "Download Season (${downloadableTargets.size} left • $activeTargetDownloads active)"
                                        isSeasonFallback ->
                                            "Download Season (${downloadableTargets.size})"
                                        activeTargetDownloads > 0 ->
                                            "Download Unwatched (${downloadableTargets.size} left • $activeTargetDownloads active)"
                                        else ->
                                            "Download Unwatched (${downloadableTargets.size})"
                                    },
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (allDone) CrunchyTeal else Color.White
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    tint = MaruTextMuted,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }

                    // Audio Language Selector (Japanese Sub vs English Dub / Dual Audio)
                    if (hasAnyDub) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            val dubLabel = if (streamDubStatus.hasStreamDubOrDual && !currentMedia.hasEnglishDubCast) {
                                "Dub / Dual Audio"
                            } else {
                                "English Dub"
                            }
                            listOf("SUB" to "Japanese (Sub)", "DUB" to dubLabel).forEach { (mode, label) ->
                                val isSelected = selectedAudioMode == mode
                                val bgColor by animateColorAsState(
                                    targetValue = if (isSelected) Color(0xFF1F2128) else Color.Transparent,
                                    animationSpec = tween(150),
                                    label = "audio_chip_bg"
                                )
                                Surface(
                                    onClick = {
                                        selectedAudioMode = mode
                                        scope.launch { prefs.setPreferredAudio(mode) }
                                    },
                                    shape = RoundedCornerShape(4.dp),
                                    color = bgColor,
                                    border = BorderStroke(1.dp, if (isSelected) CrunchyOrange else CrunchyBorder),
                                    modifier = Modifier.weight(1f)
                                ) {
                                    Box(modifier = Modifier.padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                                        Text(
                                            text = label,
                                            fontSize = 12.sp,
                                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (isSelected) CrunchyOrange else MaruTextMuted
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Dual Sub + English Dub Release Countdown Strip
                    val subCountdownLabel = remember(currentMedia.nextEpisode, currentMedia.nextEpisodeAt, countdownNowSec) {
                        val nextAt = currentMedia.nextEpisodeAt ?: return@remember null
                        val formatted = formatReleaseCountdown(nextAt, countdownNowSec) ?: return@remember null
                        val ep = currentMedia.nextEpisode
                        if (ep != null) "Sub Ep $ep • $formatted" else "Next Ep • $formatted"
                    }
                    val dubCountdownLabel = remember(dubSchedule, countdownNowSec) {
                        dubSchedule?.upcomingDubCountdownLabel(countdownNowSec)
                    }
                    val isDubDelayed = remember(dubSchedule, countdownNowSec) {
                        dubSchedule?.activeDelayUntilSec(countdownNowSec) != null
                    }
                    if (subCountdownLabel != null || dubCountdownLabel != null) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (subCountdownLabel != null) {
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = CrunchyOrange.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.55f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.Schedule,
                                            contentDescription = null,
                                            tint = CrunchyOrange,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = subCountdownLabel,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                            if (dubCountdownLabel != null) {
                                val dubAccent = if (isDubDelayed) Color(0xFFFFD166) else CrunchyTeal
                                Surface(
                                    shape = RoundedCornerShape(18.dp),
                                    color = dubAccent.copy(alpha = 0.14f),
                                    border = BorderStroke(1.dp, dubAccent.copy(alpha = 0.55f))
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            Icons.Default.RecordVoiceOver,
                                            contentDescription = null,
                                            tint = dubAccent,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Text(
                                            text = dubCountdownLabel,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Related Seasons Bar
                    if (seasonRelations.isNotEmpty()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            seasonRelations.forEach { rel ->
                                val tag = when (rel.relationType) {
                                    "PREQUEL" -> "PREV"
                                    "SEQUEL" -> "NEXT"
                                    else -> "SPECIAL"
                                }
                                Surface(
                                    onClick = { onAnimeClick(rel) },
                                    shape = RoundedCornerShape(4.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(tag, fontSize = 9.5.sp, fontWeight = FontWeight.ExtraBold, color = CrunchyTeal)
                                        Text(rel.title, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3. Crunchyroll Underline Navigation Tabs
            item(key = "underline_tabs") {
                Column(modifier = Modifier.padding(top = 6.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                            .selectableGroup()
                    ) {
                        availableTabs.forEachIndexed { idx, title ->
                            val isSelected = safeTabIndex == idx
                            val isTabEnabled = title != "Cast" || castList.isNotEmpty()
                            val disabledDescription = when {
                                isTabEnabled -> null
                                isCastLoading -> "Loading cast"
                                castLoadFailed -> "Cast couldn't load"
                                else -> "No cast listed"
                            }
                            val label = if (!isSingleStandalone && idx == 0) "$title (${completeEpisodes.size})" else title
                            val tabColor by animateColorAsState(
                                targetValue = when {
                                    isSelected -> Color.White
                                    isTabEnabled -> MaruTextMuted
                                    else -> MaruTextMuted.copy(alpha = 0.45f)
                                },
                                animationSpec = tween(160),
                                label = "detail_tab_text"
                            )
                            val indColor by animateColorAsState(
                                targetValue = if (isSelected) CrunchyOrange else Color.Transparent,
                                animationSpec = tween(180),
                                label = "detail_tab_bar"
                            )

                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Bottom,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(4.dp))
                                    .then(if (disabledDescription != null) {
                                        Modifier.semantics { stateDescription = disabledDescription }
                                    } else Modifier)
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1.0f)
                                    .clickable(
                                        enabled = isTabEnabled,
                                        role = Role.Tab,
                                        onClick = { selectedTabIndex = idx }
                                    )
                                    .semantics { selected = isSelected }
                                    .padding(top = 6.dp)
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    color = tabColor,
                                    maxLines = 1,
                                    softWrap = false,
                                    modifier = Modifier.padding(bottom = 10.dp)
                                )
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                        .background(indColor, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp))
                                )
                            }
                        }
                    }
                    HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)
                    if (castLoadFailed || (isCastLoading && retryCast > 0)) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp),
                            horizontalAlignment = Alignment.End
                        ) {
                            if (castLoadFailed && (isAniListRateLimitError(castLoadError) || AniListClient.isRateLimited)) {
                                Text(
                                    text = ANILIST_RATE_LIMIT_MESSAGE,
                                    color = MaruTextMuted,
                                    fontSize = 12.sp,
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.fillMaxWidth().padding(top = 6.dp)
                                )
                            }
                            TextButton(
                                onClick = { retryCast++ },
                                enabled = !isCastLoading,
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                            ) {
                                Text(
                                    text = if (isCastLoading) "Retrying cast…" else "Retry cast lookup",
                                    color = CrunchyOrange
                                )
                            }
                        }
                    }
                }
            }

            val activeTabName = availableTabs[safeTabIndex]
            when (activeTabName) {
                "Episodes" -> {
                    if (episodeChunks.size > 1) {
                        item(key = "ep_range_chunks") {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                episodeChunks.forEachIndexed { idx, chunk ->
                                    val firstEp = chunk.firstOrNull()?.episodeNumber ?: 1
                                    val lastEp = chunk.lastOrNull()?.episodeNumber ?: firstEp
                                    val isRangeSelected = selectedRange == idx
                                    Surface(
                                        onClick = { selectedEpRangeIndex = idx },
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (isRangeSelected) CrunchyOrange else CrunchyCardBg,
                                        border = BorderStroke(1.dp, if (isRangeSelected) CrunchyOrange else CrunchyBorder)
                                    ) {
                                        Text(
                                            text = "EP $firstEp–$lastEp",
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = if (isRangeSelected) Color.Black else Color.White,
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (visibleEpisodes.isEmpty()) {
                        item(key = "no_released_eps") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 48.dp, horizontal = 24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (isEpisodeInfoLoading) {
                                    CircularProgressIndicator(color = CrunchyOrange, modifier = Modifier.size(28.dp), strokeWidth = 2.dp)
                                } else {
                                    Text("No released episodes available yet.", color = MaruTextMuted, fontSize = 13.5.sp)
                                }
                            }
                        }
                    } else {
                        items(visibleEpisodes, key = { "ep_row_${it.episodeNumber}" }) { streamEp ->
                            val episodeNum = streamEp.episodeNumber
                            val isWatched = episodeNum <= currentMedia.progress
                            val displayTitle = streamEp.title.ifBlank { "Episode $episodeNum" }
                            val offlineEntry = offlineVaultList.firstOrNull {
                                it.mediaId == currentMedia.mediaId && it.episodeNumber == episodeNum
                            }
                            val offlineActionPending = pendingOfflineActions.containsKey(currentMedia.mediaId to episodeNum)
                            val isWaitingOrPaused = offlineEntry != null && !offlineEntry.isCompleted && offlineEntry.state.isWaitingOrPaused
                            val isFailed = offlineEntry != null && !offlineEntry.isCompleted && offlineEntry.state == OfflineDownloadState.FAILED
                            val isActivelyDownloading = offlineActionPending || (offlineEntry != null && !offlineEntry.isCompleted && !isFailed)
                            val isKnownUndubbed = hasAnyDub && dubSchedule?.isEpisodeKnownUndubbed(episodeNum) == true
                            val nextDubHintForEp = if (dubSchedule?.nextDubEpisode == episodeNum) {
                                dubSchedule?.upcomingDubCountdownLabel(countdownNowSec)
                            } else null
                            val downloadStatus = when {
                                offlineActionPending -> "Finding download source…"
                                offlineEntry == null -> null
                                offlineEntry.isCompleted -> {
                                    if (offlineEntry.sizeBytes > 0L) {
                                        "${offlineEntry.quality} • ${android.text.format.Formatter.formatFileSize(context, offlineEntry.sizeBytes)}"
                                    } else null
                                }
                                isFailed -> offlineEntry.failure ?: "Download failed"
                                !offlineEntry.statusText.isNullOrBlank() -> offlineEntry.statusText
                                offlineEntry.progressPercent == 0 -> "Preparing download…"
                                else -> buildString {
                                    append("Downloading ${offlineEntry.progressPercent}%")
                                    if (offlineEntry.downloadSpeedKbps > 0) {
                                        val speed = if (offlineEntry.downloadSpeedKbps >= 1024) {
                                            String.format(java.util.Locale.US, "%.1f MB/s", offlineEntry.downloadSpeedKbps / 1024f)
                                        } else "${offlineEntry.downloadSpeedKbps} KB/s"
                                        append(" • $speed")
                                    }
                                }
                            }
                            val downloadStatusColor = when {
                                offlineEntry?.isCompleted == true -> CrunchyTeal
                                isFailed -> Color(0xFFFF8A80)
                                isWaitingOrPaused -> Color(0xFFFFD166)
                                else -> CrunchyOrange
                            }

                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                    .clickable { launchEpisode(streamEp) }
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                    verticalAlignment = Alignment.Top
                                ) {
                                    // Left Column: Thumbnail + compact Download / Cast pills flush below
                                    Column(
                                        modifier = Modifier.width(132.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .aspectRatio(16f / 9f)
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(CrunchyCardBg),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            CrossfadeImage(
                                                model = streamEp.thumbnail ?: currentMedia.bannerUrl ?: currentMedia.coverUrl,
                                                contentDescription = displayTitle,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier.fillMaxSize()
                                            )
                                            if (isWatched) {
                                                Box(
                                                    modifier = Modifier
                                                        .fillMaxSize()
                                                        .background(Color(0x77000000))
                                                )
                                                Icon(
                                                    Icons.Default.CheckCircle,
                                                    contentDescription = "Watched",
                                                    tint = CrunchyTeal,
                                                    modifier = Modifier
                                                        .align(Alignment.TopStart)
                                                        .padding(6.dp)
                                                        .size(18.dp)
                                                )
                                            }

                                            Surface(
                                                color = Color(0xCC000000),
                                                shape = RoundedCornerShape(2.dp),
                                                modifier = Modifier
                                                    .align(Alignment.BottomEnd)
                                                    .padding(5.dp)
                                            ) {
                                                Text(
                                                    text = "${streamEp.durationMinutes ?: 24}m",
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                )
                                            }
                                        }

                                        if (!isTv) {
                                            val showCastPill = offlineEntry?.isCompleted == true && onCastOffline != null
                                            val dlBorder = when {
                                                offlineEntry?.isCompleted == true -> CrunchyTeal.copy(alpha = 0.7f)
                                                isFailed -> Color(0xFFFF8A80).copy(alpha = 0.7f)
                                                isWaitingOrPaused -> Color(0xFFFFD166).copy(alpha = 0.7f)
                                                isActivelyDownloading -> CrunchyOrange.copy(alpha = 0.7f)
                                                else -> CrunchyBorder
                                            }
                                            val dlBg = when {
                                                offlineEntry?.isCompleted == true -> CrunchyTeal.copy(alpha = 0.14f)
                                                isWaitingOrPaused -> Color(0xFFFFD166).copy(alpha = 0.12f)
                                                isActivelyDownloading -> CrunchyOrange.copy(alpha = 0.12f)
                                                else -> CrunchyCardBg
                                            }
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Surface(
                                                    onClick = {
                                                        if (!offlineActionPending) {
                                                            onOfflineAction(streamEp, displayTitle, offlineEntry, if (hasAnyDub) selectedAudioMode else "SUB")
                                                        }
                                                    },
                                                    enabled = !offlineActionPending,
                                                    shape = RoundedCornerShape(14.dp),
                                                    color = dlBg,
                                                    border = BorderStroke(1.dp, dlBorder),
                                                    modifier = (if (showCastPill) Modifier.width(36.dp) else Modifier.fillMaxWidth())
                                                        .height(28.dp)
                                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 14.dp)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = if (showCastPill) 0.dp else 8.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                                                    ) {
                                                        when {
                                                            offlineActionPending -> CircularProgressIndicator(
                                                                color = CrunchyOrange,
                                                                strokeWidth = 1.8.dp,
                                                                modifier = Modifier.size(13.dp)
                                                            )
                                                            offlineEntry?.isCompleted == true -> Icon(
                                                                Icons.Default.DownloadDone,
                                                                contentDescription = "Remove download",
                                                                tint = CrunchyTeal,
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                            isFailed -> Icon(
                                                                Icons.Default.Refresh,
                                                                contentDescription = "Retry download",
                                                                tint = CrunchyOrange,
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                            isWaitingOrPaused -> Icon(
                                                                Icons.Default.PlayArrow,
                                                                contentDescription = "Resume download",
                                                                tint = Color(0xFFFFD166),
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                            offlineEntry != null -> Icon(
                                                                Icons.Default.Close,
                                                                contentDescription = "Cancel download",
                                                                tint = CrunchyOrange,
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                            else -> Icon(
                                                                Icons.Default.Download,
                                                                contentDescription = "Download",
                                                                tint = Color.White,
                                                                modifier = Modifier.size(14.dp)
                                                            )
                                                        }
                                                        if (!showCastPill) {
                                                            Text(
                                                                text = when {
                                                                    offlineActionPending -> "Finding…"
                                                                    offlineEntry?.isCompleted == true -> "Remove"
                                                                    isFailed -> "Retry"
                                                                    isWaitingOrPaused -> "Resume"
                                                                    offlineEntry != null -> "Cancel"
                                                                    else -> "Download"
                                                                },
                                                                fontSize = 11.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                maxLines = 1,
                                                                color = when {
                                                                    offlineEntry?.isCompleted == true -> CrunchyTeal
                                                                    isWaitingOrPaused -> Color(0xFFFFD166)
                                                                    offlineEntry != null || offlineActionPending -> CrunchyOrange
                                                                    else -> Color.White
                                                                }
                                                            )
                                                        }
                                                    }
                                                }

                                                if (showCastPill && offlineEntry != null && onCastOffline != null) {
                                                    val isEpCasting = activeCastKey == "anime:${offlineEntry.mediaId}:e${offlineEntry.episodeNumber}"
                                                    Surface(
                                                        onClick = { onCastOffline(offlineEntry) },
                                                        shape = RoundedCornerShape(14.dp),
                                                        color = if (isEpCasting) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                                        border = BorderStroke(1.dp, if (isEpCasting) CrunchyOrange else CrunchyBorder),
                                                        modifier = Modifier
                                                            .weight(1f)
                                                            .height(28.dp)
                                                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 14.dp)
                                                    ) {
                                                        Row(
                                                            modifier = Modifier.padding(horizontal = 8.dp),
                                                            verticalAlignment = Alignment.CenterVertically,
                                                            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)
                                                        ) {
                                                            Icon(
                                                                imageVector = if (isEpCasting) Icons.Default.CastConnected else Icons.Default.Cast,
                                                                contentDescription = null,
                                                                tint = if (isEpCasting) CrunchyOrange else Color.White,
                                                                modifier = Modifier.size(13.dp)
                                                            )
                                                            Text(
                                                                text = if (isEpCasting) "Casting" else "Cast",
                                                                fontSize = 11.sp,
                                                                fontWeight = FontWeight.Bold,
                                                                maxLines = 1,
                                                                color = if (isEpCasting) CrunchyOrange else Color.White
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    // Right Column: Meta, Title, Clamped Description, Dub Status, Storage & Live Download Bar
                                    Column(
                                        modifier = Modifier.weight(1f),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            Text(
                                                text = "S${streamEp.seasonNumber} E$episodeNum",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = CrunchyOrange
                                            )
                                            if (isKnownUndubbed) {
                                                Surface(
                                                    shape = RoundedCornerShape(3.dp),
                                                    color = Color(0xFF232530),
                                                    border = BorderStroke(1.dp, CrunchyBorder)
                                                ) {
                                                    Text(
                                                        text = "SUB ONLY",
                                                        fontSize = 9.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = Color(0xFFD5D8E4),
                                                        modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                                    )
                                                }
                                            }
                                        }

                                        Text(
                                            text = displayTitle,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            lineHeight = 18.sp
                                        )

                                        if (nextDubHintForEp != null) {
                                            Text(
                                                text = nextDubHintForEp,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = CrunchyTeal
                                            )
                                        }

                                        if (!streamEp.overview.isNullOrBlank()) {
                                            Text(
                                                text = streamEp.overview,
                                                fontSize = 12.sp,
                                                color = MaruTextMuted,
                                                maxLines = 3,
                                                overflow = TextOverflow.Ellipsis,
                                                lineHeight = 16.5.sp
                                            )
                                        }

                                        if (!isTv && downloadStatus != null) {
                                            Text(
                                                text = downloadStatus,
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = downloadStatusColor
                                            )
                                        }

                                        if (!isTv && isActivelyDownloading) {
                                            val pct = offlineEntry?.progressPercent ?: 0
                                            if (pct > 0 || isWaitingOrPaused) {
                                                LinearProgressIndicator(
                                                    progress = { (pct / 100f).coerceIn(0f, 1f) },
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(3.dp)
                                                        .clip(RoundedCornerShape(2.dp)),
                                                    color = downloadStatusColor,
                                                    trackColor = CrunchyBorder
                                                )
                                            } else {
                                                LinearProgressIndicator(
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .height(3.dp)
                                                        .clip(RoundedCornerShape(2.dp)),
                                                    color = downloadStatusColor,
                                                    trackColor = CrunchyBorder
                                                )
                                            }
                                        }
                                    }
                                }
                                HorizontalDivider(color = Color(0xFF15161B), thickness = 1.dp, modifier = Modifier.padding(horizontal = 16.dp))
                            }
                        }
                    }
                }

                "Overview" -> {
                    item(key = "overview_body") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            if (currentMedia.genres.isNotEmpty()) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    currentMedia.genres.forEach { genre ->
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = CrunchyCardBg,
                                            border = BorderStroke(1.dp, CrunchyBorder)
                                        ) {
                                            Text(
                                                text = genre,
                                                fontSize = 11.5.sp,
                                                color = Color.White,
                                                fontWeight = FontWeight.Medium,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            // Explicit Crunchyroll Content Advisory & Age Rating card
                            GlassCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = "Content Advisory",
                                        fontSize = 12.5.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )
                                    CrunchyAdvisoryRow(advisory = advisory)
                                    if (advisory.warnings.isEmpty()) {
                                        Text(
                                            text = "Suitable for general audiences.",
                                            fontSize = 11.5.sp,
                                            color = MaruTextMuted
                                        )
                                    }
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .animateContentSize(spring(stiffness = Spring.StiffnessMediumLow))
                                    .clickable { isSynopsisExpanded = !isSynopsisExpanded },
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text("Synopsis", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                Text(
                                    text = cleanDescription,
                                    fontSize = 13.5.sp,
                                    color = Color(0xFFD0D3DC),
                                    lineHeight = 20.sp,
                                    maxLines = if (isSynopsisExpanded) Int.MAX_VALUE else 4,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = if (isSynopsisExpanded) "Show less" else "Read more",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = CrunchyOrange
                                )
                            }

                            if (anilistToken.isNotBlank()) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Friends Watching", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                    if (isFriendsLoading) {
                                        Text("Loading friends activity…", fontSize = 12.5.sp, color = MaruTextMuted)
                                    } else if (friendsStatus.isEmpty()) {
                                        Text("No recent friends activity for this anime.", fontSize = 12.5.sp, color = MaruTextMuted)
                                    } else {
                                        friendsStatus.take(6).forEach { friend ->
                                            Row(
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .clickable { onUserClick(friend.userName) }
                                                    .padding(vertical = 4.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                                            ) {
                                                if (friend.userAvatar != null) {
                                                    CrossfadeImage(
                                                        model = friend.userAvatar,
                                                        contentDescription = friend.userName,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier
                                                            .size(34.dp)
                                                            .clip(CircleShape)
                                                    )
                                                }
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(friend.userName, fontSize = 13.5.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                                    val prog = friend.progress?.takeIf { it.isNotBlank() && !it.equals("null", true) }
                                                    Text(
                                                        text = if (prog != null) "${friend.status} $prog" else friend.status,
                                                        fontSize = 11.5.sp,
                                                        color = CrunchyOrange
                                                    )
                                                }
                                                Icon(Icons.Default.ChevronRight, contentDescription = null, tint = MaruTextMuted)
                                            }
                                        }
                                    }
                                }
                            }

                            if (similarAnime.isNotEmpty()) {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("More Like This", fontSize = 16.sp, fontWeight = FontWeight.ExtraBold, color = Color.White)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .horizontalScroll(rememberScrollState()),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        similarAnime.forEach { sim ->
                                            PosterCard(
                                                media = sim,
                                                onClick = { onAnimeClick(sim) },
                                                modifier = Modifier.width(136.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                else -> {
                    if (isCastLoading) {
                        item(key = "cast_loading") {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(color = CrunchyOrange)
                            }
                        }
                    } else if (castList.isEmpty()) {
                        item(key = "cast_empty") {
                            Box(modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp), contentAlignment = Alignment.Center) {
                                Text("No voice cast listed yet.", color = MaruTextMuted, fontSize = 13.sp)
                            }
                        }
                    } else {
                        items(castList, key = { "char_${it.characterId}" }) { cast ->
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 4.dp)
                                    .clip(RoundedCornerShape(6.dp))
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp, focusedScale = 1.0f)
                                    .focusable()
                                    .padding(horizontal = 6.dp, vertical = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    if (cast.characterImage != null) {
                                        CrossfadeImage(
                                            model = cast.characterImage,
                                            contentDescription = cast.characterName,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(44.dp).clip(CircleShape)
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(cast.characterName, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        if (!cast.role.isNullOrBlank()) {
                                            Text(cast.role, fontSize = 11.sp, color = CrunchyOrange, fontWeight = FontWeight.SemiBold)
                                        }
                                    }
                                }

                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    cast.japaneseVa?.let { va ->
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = CrunchyCardBg,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (va.image != null) {
                                                    CrossfadeImage(
                                                        model = va.image,
                                                        contentDescription = va.name,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.size(30.dp).clip(CircleShape)
                                                    )
                                                }
                                                Column {
                                                    Text("JAPANESE", fontSize = 9.sp, color = MaruTextMuted, fontWeight = FontWeight.Bold)
                                                    Text(va.name, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }
                                    }
                                    cast.englishVa?.let { va ->
                                        Surface(
                                            shape = RoundedCornerShape(4.dp),
                                            color = CrunchyCardBg,
                                            modifier = Modifier.weight(1f)
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                                            ) {
                                                if (va.image != null) {
                                                    CrossfadeImage(
                                                        model = va.image,
                                                        contentDescription = va.name,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier.size(30.dp).clip(CircleShape)
                                                    )
                                                }
                                                Column {
                                                    Text("ENGLISH", fontSize = 9.sp, color = CrunchyTeal, fontWeight = FontWeight.Bold)
                                                    Text(va.name, fontSize = 12.sp, color = Color.White, fontWeight = FontWeight.SemiBold)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            HorizontalDivider(color = Color(0xFF15161B), thickness = 1.dp, modifier = Modifier.padding(horizontal = 16.dp))
                        }
                    }
                }
            }
        }
        }

        // Animated Watchlist & Scoring Editor Overlay (Works in Guest Mode & Offline Queue!)
        AnimatedVisibility(
            visible = showEditPage,
            enter = fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 10 },
            exit = fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 10 }
        ) {
            var selectedStatus by remember(currentMedia.mediaId, showEditPage) { mutableStateOf(currentMedia.listStatus ?: "CURRENT") }
            var selectedProgress by remember(currentMedia.mediaId, showEditPage) { mutableIntStateOf(currentMedia.progress) }
            var selectedScore by remember(currentMedia.mediaId, showEditPage) { mutableStateOf(currentMedia.score ?: 0.0) }

            Surface(
                modifier = Modifier.fillMaxSize(),
                color = CrunchyBgBlack
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CrunchySurface)
                            .statusBarsPadding()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            IconButton(onClick = { showEditPage = false }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                            }
                            Column {
                                Text(
                                    text = if (trackingToken.isNotBlank()) "AniList Status & Rating" else "My List & Rating",
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 16.5.sp
                                )
                                Text(
                                    text = currentMedia.title,
                                    color = MaruTextMuted,
                                    fontSize = 11.5.sp
                                )
                            }
                        }
                        TextButton(
                            onClick = {
                                showEditPage = false
                                saveEntry(
                                    newStatus = selectedStatus,
                                    newProgress = selectedProgress,
                                    newScore = selectedScore
                                )
                            },
                            enabled = canEditList
                        ) {
                            Text("SAVE", color = CrunchyOrange, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                        }
                    }

                    HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

                    val editListState = rememberLazyListState()
                    Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        LazyColumn(
                            state = editListState,
                            modifier = Modifier
                                .widthIn(max = 720.dp)
                                .fillMaxSize()
                                .nanamiDragScroll(editListState, Orientation.Vertical)
                                .padding(horizontal = 20.dp),
                            contentPadding = PaddingValues(top = 20.dp, bottom = 24.dp + miniBottom),
                            verticalArrangement = Arrangement.spacedBy(22.dp)
                        ) {
                        if (trackingToken.isBlank()) {
                            item {
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Text(
                                            text = "Saved locally on this device. Connect AniList anytime to sync across devices.",
                                            color = MaruTextMuted,
                                            fontSize = 12.sp,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(onClick = onLoginClick) {
                                            Text("Connect", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("WATCHLIST STATUS", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, color = CrunchyOrange, letterSpacing = 1.sp)
                                val statuses = listOf(
                                    "CURRENT" to "Watching",
                                    "PLANNING" to "Plan to Watch",
                                    "COMPLETED" to "Completed",
                                    "PAUSED" to "Paused",
                                    "DROPPED" to "Dropped",
                                    "REPEATING" to "Rewatching"
                                )
                                statuses.chunked(2).forEach { rowItems ->
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        rowItems.forEach { (key, label) ->
                                            val isSel = selectedStatus == key
                                            Surface(
                                                onClick = { selectedStatus = key },
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (isSel) CrunchyOrange else CrunchyCardBg,
                                                border = BorderStroke(1.dp, if (isSel) CrunchyOrange else CrunchyBorder),
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Box(modifier = Modifier.padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = label,
                                                        fontSize = 13.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = if (isSel) Color.Black else Color.White
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Text("EPISODE PROGRESS", fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, color = CrunchyOrange, letterSpacing = 1.sp)
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Surface(
                                        onClick = { selectedProgress = (selectedProgress - 1).coerceAtLeast(0) },
                                        shape = CircleShape,
                                        color = CrunchyCardBg,
                                        border = BorderStroke(1.dp, CrunchyBorder),
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.Remove, contentDescription = "Decrease episode", tint = Color.White)
                                        }
                                    }

                                    Text(
                                        text = "Episode $selectedProgress / ${currentMedia.episodes ?: "?"}",
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White
                                    )

                                    Surface(
                                        onClick = { selectedProgress = (selectedProgress + 1).coerceAtMost(currentMedia.episodes ?: 9999) },
                                        shape = CircleShape,
                                        color = CrunchyOrange,
                                        modifier = Modifier.size(44.dp)
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.Add, contentDescription = "Increase episode", tint = Color.Black)
                                        }
                                    }
                                }
                            }
                        }

                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    val fmtTitle = when (userScoreFormat) {
                                        "POINT_5" -> "YOUR SCORE (5-STAR SYSTEM)"
                                        "POINT_3" -> "YOUR SCORE (3-SMILEY SYSTEM)"
                                        "POINT_10" -> "YOUR SCORE (10-POINT SYSTEM)"
                                        "POINT_10_DECIMAL" -> "YOUR SCORE (10-POINT DECIMAL)"
                                        else -> "YOUR SCORE (100-POINT SYSTEM)"
                                    }
                                    Text(fmtTitle, fontSize = 11.5.sp, fontWeight = FontWeight.ExtraBold, color = CrunchyOrange, letterSpacing = 1.sp)
                                    if (selectedScore > 0.0) {
                                        TextButton(onClick = { selectedScore = 0.0 }) {
                                            Text("Clear Rating", color = MaruTextMuted, fontSize = 12.sp)
                                        }
                                    }
                                }

                                when (userScoreFormat) {
                                    "POINT_5" -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceEvenly
                                        ) {
                                            (1..5).forEach { star ->
                                                val filled = selectedScore >= star
                                                IconButton(
                                                    onClick = { selectedScore = if (selectedScore == star.toDouble()) 0.0 else star.toDouble() },
                                                    modifier = Modifier.size(52.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = if (filled) Icons.Default.Star else Icons.Default.StarBorder,
                                                        contentDescription = "$star Stars",
                                                        tint = if (filled) CrunchyGold else MaruTextMuted,
                                                        modifier = Modifier.size(38.dp)
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    "POINT_3" -> {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                                        ) {
                                            listOf(1.0 to "Bad", 2.0 to "Okay", 3.0 to "Great").forEach { (valScore, label) ->
                                                val sel = selectedScore == valScore
                                                Surface(
                                                    onClick = { selectedScore = if (sel) 0.0 else valScore },
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = if (sel) CrunchyOrange else CrunchyCardBg,
                                                    border = BorderStroke(1.dp, if (sel) CrunchyOrange else CrunchyBorder),
                                                    modifier = Modifier.weight(1f)
                                                ) {
                                                    Box(modifier = Modifier.padding(vertical = 14.dp), contentAlignment = Alignment.Center) {
                                                        Text(label, color = if (sel) Color.Black else Color.White, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    "POINT_10", "POINT_10_DECIMAL" -> {
                                        val step = if (userScoreFormat == "POINT_10_DECIMAL") 0.5 else 1.0
                                        Text(
                                            text = if (selectedScore > 0) String.format("%.1f / 10", selectedScore) else "Not Rated",
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = CrunchyGold
                                        )
                                        Slider(
                                            value = selectedScore.toFloat().coerceIn(0f, 10f),
                                            onValueChange = { raw ->
                                                selectedScore = (Math.round(raw / step) * step)
                                            },
                                            valueRange = 0f..10f,
                                            modifier = Modifier.nanamiRemoteSlider(
                                                value = selectedScore.toFloat().coerceIn(0f, 10f),
                                                valueRange = 0f..10f,
                                                step = step.toFloat(),
                                                accentColor = CrunchyOrange,
                                                onStepChange = { raw -> selectedScore = (Math.round(raw / step) * step) }
                                            ),
                                            colors = SliderDefaults.colors(
                                                thumbColor = CrunchyOrange,
                                                activeTrackColor = CrunchyOrange,
                                                inactiveTrackColor = CrunchyBorder
                                            )
                                        )
                                    }
                                    else -> {
                                        Text(
                                            text = if (selectedScore > 0) "${selectedScore.toInt()} / 100" else "Not Rated",
                                            fontSize = 20.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = CrunchyGold
                                        )
                                        Slider(
                                            value = selectedScore.toFloat().coerceIn(0f, 100f),
                                            onValueChange = { selectedScore = it.toInt().toDouble() },
                                            valueRange = 0f..100f,
                                            modifier = Modifier.nanamiRemoteSlider(
                                                value = selectedScore.toFloat().coerceIn(0f, 100f),
                                                valueRange = 0f..100f,
                                                step = 5f,
                                                accentColor = CrunchyOrange,
                                                onStepChange = { selectedScore = it.toInt().toDouble() }
                                            ),
                                            colors = SliderDefaults.colors(
                                                thumbColor = CrunchyOrange,
                                                activeTrackColor = CrunchyOrange,
                                                inactiveTrackColor = CrunchyBorder
                                            )
                                        )
                                    }
                                }
                            }
                        }

                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                Button(
                                    onClick = {
                                        showEditPage = false
                                        saveEntry(
                                            newStatus = selectedStatus,
                                            newProgress = selectedProgress,
                                            newScore = selectedScore
                                        )
                                    },
                                    enabled = canEditList,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(50.dp),
                                    shape = RoundedCornerShape(4.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                                ) {
                                    Text(
                                        text = if (trackingToken.isNotBlank()) "SAVE TO ANILIST" else "SAVE TO MY LIST",
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 14.sp
                                    )
                                }

                                if (currentMedia.listStatus != null) {
                                    OutlinedButton(
                                        onClick = {
                                            showEditPage = false
                                            removeFromList()
                                        },
                                        enabled = canEditList,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(48.dp),
                                        shape = RoundedCornerShape(4.dp),
                                        border = BorderStroke(1.dp, MaruDanger)
                                    ) {
                                        Text("Remove From My List", color = MaruDanger, fontWeight = FontWeight.Bold, fontSize = 13.sp)
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
        }

        if (!isTv && showSeriesDownloadDialog) {
            val allUnwatched = completeEpisodes.filter { it.episodeNumber > currentMedia.progress }
            val isSeasonFallback = allUnwatched.isEmpty()
            val pool = if (isSeasonFallback) completeEpisodes else allUnwatched
            val baseDownloadable = pool.filter { ep ->
                val existing = offlineVaultList.firstOrNull {
                    it.mediaId == currentMedia.mediaId && it.episodeNumber == ep.episodeNumber
                }
                val pending = pendingOfflineActions.containsKey(currentMedia.mediaId to ep.episodeNumber)
                !pending && (existing == null || existing.state == OfflineDownloadState.FAILED)
            }
            val audioForDownload = if (hasAnyDub) selectedAudioMode else "SUB"
            val undubbedInBatchCount = if (audioForDownload == "DUB" && dubSchedule != null) {
                baseDownloadable.count { dubSchedule!!.isEpisodeKnownUndubbed(it.episodeNumber) }
            } else 0
            var skipUndubbedEpisodes by remember(currentMedia.mediaId, audioForDownload, undubbedInBatchCount) {
                mutableStateOf(true)
            }
            val downloadableList = if (audioForDownload == "DUB" && skipUndubbedEpisodes && undubbedInBatchCount > 0) {
                baseDownloadable.filterNot { dubSchedule!!.isEpisodeKnownUndubbed(it.episodeNumber) }
            } else baseDownloadable
            val maxSelectable = downloadableList.size.coerceAtLeast(1)
            var customEpisodeCount by remember(downloadableList.size) {
                mutableIntStateOf(minOf(3, maxSelectable))
            }

            AlertDialog(
                onDismissRequest = { showSeriesDownloadDialog = false },
                containerColor = CrunchySurface,
                titleContentColor = Color.White,
                textContentColor = MaruTextStrong,
                title = {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = "Download Series Episodes",
                            fontWeight = FontWeight.ExtraBold,
                            fontSize = 17.sp,
                            color = Color.White
                        )
                        val scopeNoun = if (isSeasonFallback) "episode" else "unwatched episode"
                        Text(
                            text = if (downloadableList.isEmpty()) {
                                if (undubbedInBatchCount > 0 && skipUndubbedEpisodes) {
                                    "All ready dubbed episodes are downloaded or queued."
                                } else {
                                    "All ${if (isSeasonFallback) "" else "unwatched "}episodes are already downloaded or queued."
                                }
                            } else {
                                "${downloadableList.size} $scopeNoun${if (downloadableList.size == 1) "" else "s"} ready • ${if (audioForDownload == "DUB") "English Dub" else "Japanese (Sub)"}"
                            },
                            fontSize = 12.sp,
                            color = MaruTextMuted
                        )
                    }
                },
                text = {
                    Column(
                        modifier = Modifier.verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Button(
                            onClick = {
                                showSeriesDownloadDialog = false
                                onDownloadUnwatchedBatch(downloadableList, audioForDownload)
                            },
                            enabled = downloadableList.isNotEmpty() && !isBatchQueueingUnwatched,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            shape = RoundedCornerShape(4.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CrunchyOrange,
                                contentColor = Color.Black
                            )
                        ) {
                            Icon(Icons.Default.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = when {
                                    downloadableList.isNotEmpty() && isSeasonFallback -> "Download All Episodes (${downloadableList.size})"
                                    downloadableList.isNotEmpty() -> "Download All Unwatched (${downloadableList.size})"
                                    isSeasonFallback -> "Download All Episodes"
                                    else -> "Download All Unwatched"
                                },
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            )
                        }

                        OutlinedButton(
                            onClick = {
                                showSeriesDownloadDialog = false
                                onDownloadUnwatchedBatch(downloadableList.take(5), audioForDownload)
                            },
                            enabled = downloadableList.isNotEmpty() && !isBatchQueueingUnwatched,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(46.dp),
                            shape = RoundedCornerShape(4.dp),
                            border = BorderStroke(1.dp, CrunchyOrange)
                        ) {
                            Text(
                                text = "Download Next 5 Episodes",
                                color = CrunchyOrange,
                                fontWeight = FontWeight.ExtraBold,
                                fontSize = 13.sp
                            )
                        }

                        if (downloadableList.size > 1) {
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = CrunchyCardBg,
                                border = BorderStroke(1.dp, CrunchyBorder),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        IconButton(
                                            onClick = { customEpisodeCount = (customEpisodeCount - 1).coerceAtLeast(1) },
                                            enabled = customEpisodeCount > 1,
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.Remove, contentDescription = "Fewer episodes", tint = Color.White, modifier = Modifier.size(18.dp))
                                        }
                                        Text(
                                            text = "Next $customEpisodeCount",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 13.sp,
                                            color = Color.White
                                        )
                                        IconButton(
                                            onClick = { customEpisodeCount = (customEpisodeCount + 1).coerceAtMost(maxSelectable) },
                                            enabled = customEpisodeCount < maxSelectable,
                                            modifier = Modifier.size(32.dp)
                                        ) {
                                            Icon(Icons.Default.Add, contentDescription = "More episodes", tint = Color.White, modifier = Modifier.size(18.dp))
                                        }
                                    }
                                    TextButton(
                                        onClick = {
                                            showSeriesDownloadDialog = false
                                            onDownloadUnwatchedBatch(downloadableList.take(customEpisodeCount), audioForDownload)
                                        },
                                        enabled = downloadableList.isNotEmpty() && !isBatchQueueingUnwatched
                                    ) {
                                        Text("Download", color = CrunchyTeal, fontWeight = FontWeight.ExtraBold)
                                    }
                                }
                            }
                        }

                        if (audioForDownload == "DUB" && undubbedInBatchCount > 0) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable { skipUndubbedEpisodes = !skipUndubbedEpisodes }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Checkbox(
                                    checked = skipUndubbedEpisodes,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = CrunchyTeal,
                                        checkmarkColor = Color.Black,
                                        uncheckedColor = MaruTextMuted
                                    )
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Skip undubbed episodes ($undubbedInBatchCount)",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Only queue episodes whose English dub has released so far.",
                                        fontSize = 11.5.sp,
                                        color = MaruTextMuted,
                                        lineHeight = 15.sp
                                    )
                                }
                            }
                        }

                        HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

                        if (!isDesktop) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        scope.launch {
                                            prefs.setAllowCellularDownload(!allowCellularDownload)
                                            TorrentStreamService.onNetworkPolicyChanged(context)
                                        }
                                    }
                                    .padding(vertical = 4.dp),
                                verticalAlignment = Alignment.Top,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Checkbox(
                                    checked = allowCellularDownload,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(
                                        checkedColor = CrunchyOrange,
                                        checkmarkColor = Color.Black,
                                        uncheckedColor = MaruTextMuted
                                    )
                                )
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "Allow Download with Cellular",
                                        fontSize = 13.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = Color.White
                                    )
                                    Text(
                                        text = "Allow episode downloads over mobile data when Wi-Fi is unavailable.",
                                        fontSize = 11.5.sp,
                                        color = MaruTextMuted,
                                        lineHeight = 15.sp
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    scope.launch { prefs.setSeedDownloadOnWifi(!seedDownloadOnWifi) }
                                }
                                .padding(vertical = 4.dp),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Checkbox(
                                checked = seedDownloadOnWifi,
                                onCheckedChange = null,
                                colors = CheckboxDefaults.colors(
                                    checkedColor = CrunchyTeal,
                                    checkmarkColor = Color.Black,
                                    uncheckedColor = MaruTextMuted
                                )
                            )
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = "Seed My Download on WiFi",
                                    fontSize = 13.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                                Text(
                                    text = "Shares finished torrent pieces only while on Wi-Fi (using zero extra storage or mobile data) so fellow viewers can stream and download rare or older anime faster without dead sources.",
                                    fontSize = 11.5.sp,
                                    color = MaruTextMuted,
                                    lineHeight = 15.sp
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { showSeriesDownloadDialog = false }) {
                        Text("Close", color = MaruTextMuted, fontWeight = FontWeight.Bold)
                    }
                }
            )
        }

        pendingDeleteDownload?.let { (entry, epTitle) ->
            AlertDialog(
                onDismissRequest = { pendingDeleteDownload = null },
                containerColor = CrunchySurface,
                title = {
                    Text(
                        text = if (entry.isCompleted) "Delete Download?" else "Cancel Download?",
                        color = Color.White,
                        fontWeight = FontWeight.Bold
                    )
                },
                text = {
                    val epLabel = if (currentMedia.isStandaloneFeature) {
                        currentMedia.title
                    } else {
                        "${currentMedia.title} · E${entry.episodeNumber} · $epTitle"
                    }
                    Text(
                        text = epLabel,
                        color = MaruTextMuted
                    )
                },
                confirmButton = {
                    TextButton(
                        onClick = {
                            val target = entry
                            pendingDeleteDownload = null
                            performOfflineDelete(target.mediaId, target.episodeNumber, target.isCompleted)
                        }
                    ) {
                        Text(
                            text = if (entry.isCompleted) "Delete" else "Cancel Download",
                            color = Color(0xFFFF8A80),
                            fontWeight = FontWeight.Bold
                        )
                    }
                },
                dismissButton = {
                    TextButton(onClick = { pendingDeleteDownload = null }) {
                        Text("Keep", color = Color.White)
                    }
                }
            )
        }
    }
}

private fun AnimeMedia.withoutTrackingEntry() = copy(
    listEntryId = null,
    listStatus = null,
    progress = 0,
    score = null,
    notes = null,
    isPrivate = false,
    updatedAt = null,
    createdAt = null
)

private fun formatListStatusName(status: String): String = when (status.uppercase()) {
    "CURRENT" -> "Watching"
    "PLANNING" -> "Planning"
    "COMPLETED" -> "Completed"
    "PAUSED" -> "Paused"
    "DROPPED" -> "Dropped"
    "REPEATING" -> "Rewatching"
    else -> status.lowercase().replaceFirstChar { it.uppercase() }
}

private fun formatScoreDisplay(score: Double, format: String): String {
    return when (format) {
        "POINT_5" -> "★ ${score.toInt()}/5"
        "POINT_3" -> when (score.toInt()) {
            3 -> "Great"
            2 -> "Okay"
            else -> "Bad"
        }
        "POINT_10" -> "★ ${score.toInt()}/10"
        "POINT_10_DECIMAL" -> "★ ${String.format("%.1f", score)}/10"
        else -> "★ ${score.toInt()}%"
    }
}
