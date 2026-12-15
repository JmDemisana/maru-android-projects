package io.maru.movies

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import kotlin.math.roundToInt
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
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.isDesktopDevice
import io.maru.manime.tv.isWidescreenWidth
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.nanamiRememberFocus
import io.maru.manime.tv.nanamiRemoteSlider
import io.maru.manime.tv.nanamiVerticalNav
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberNanamiFocusMemory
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
    slotResumes: List<WatchProgress> = emptyList(),
    onClearSlotResume: ((MovieTitle, MovieEpisode) -> Unit)? = null,
    rating: Int = 0,
    onRate: ((MovieTitle, Int) -> Unit)? = null,
    watchStatus: MovieWatchStatus? = null,
    onWatchStatus: ((MovieTitle, MovieWatchStatus?) -> Unit)? = null,
    onCastOffline: ((MovieDownload) -> Unit)? = null,
    activeCastKey: String? = null,
    onDeleteDownload: ((MovieDownload) -> Unit)? = null,
    onCancelDownload: ((MovieDownload) -> Unit)? = null,
    onRetryDownload: ((MovieDownload) -> Unit)? = null,
    onResumeDownload: ((MovieDownload) -> Unit)? = null,
) {
    val context = LocalContext.current
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV
    val isDesktop = isDesktopDevice()
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val isWidescreen = isWidescreenWidth(screenWidthDp)
    val relatedCols = when {
        formFactor == NanamiDeviceFormFactor.PHONE -> 3
        isWidescreen -> if (screenWidthDp >= 1280) 4 else 3
        else -> 5
    }
    var details by remember(preview.ref) { mutableStateOf<Result<MovieTitle?>?>(null) }
    var retry by remember(preview.ref) { mutableIntStateOf(0) }
    var chosenSeason by rememberSaveable(preview.ref.key) { mutableStateOf<Int?>(null) }
    var downloadDialog by remember { mutableStateOf(false) }
    var deleteDownloadCandidate by remember { mutableStateOf<MovieDownload?>(null) }
    var ratingDialog by remember(preview.ref) { mutableStateOf(false) }
    var listMenu by remember(preview.ref) { mutableStateOf(false) }
    var expandedOverview by rememberSaveable(preview.ref.key) { mutableStateOf(false) }
    var detailsTab by rememberSaveable(preview.ref.key) {
        mutableStateOf(if (preview.kind == MovieKind.SERIES) DetailsTab.EPISODES else DetailsTab.RELATED)
    }
    var related by remember(preview.ref) { mutableStateOf<List<MovieTitle>?>(null) }
    var hasEnglishAudio by remember(preview.ref) { mutableStateOf<Boolean?>(null) }
    val uriHandler = LocalUriHandler.current

    val allVaultDownloads by MoviesDownloadVault.items.collectAsState()
    val titleDownloads = remember(allVaultDownloads, preview.imdbId) {
        allVaultDownloads.filter { it.title.imdbId == preview.imdbId }
    }
    val offlineFallbackTitle = remember(preview, titleDownloads) {
        val cached = MoviesDownloadVault.cachedTitle(preview.imdbId)
        if (cached == null) preview
        else preview.copy(
            poster = preview.poster ?: cached.poster,
            backdrop = preview.backdrop ?: cached.backdrop,
            year = preview.year ?: cached.year,
            runtime = preview.runtime ?: cached.runtime,
            overview = preview.overview?.takeIf(String::isNotBlank) ?: cached.overview,
            genres = preview.genres.ifEmpty { cached.genres },
            episodes = preview.episodes.ifEmpty { cached.episodes },
            logo = preview.logo ?: cached.logo,
            rating = preview.rating ?: cached.rating,
            certification = preview.certification ?: cached.certification,
            cast = preview.cast.ifEmpty { cached.cast },
            directors = preview.directors.ifEmpty { cached.directors },
            writers = preview.writers.ifEmpty { cached.writers },
            status = preview.status ?: cached.status,
        )
    }

    LaunchedEffect(preview.ref, retry) {
        details = null
        details = attempt { catalog.details(preview.kind, preview.imdbId) }
    }

    val verified = details?.getOrNull()
    val title = verified ?: offlineFallbackTitle
    val blocked = hideMature && title.isMature
    val advisory = remember(title) { deriveMovieAdvisory(title) }

    LaunchedEffect(verified?.ref, titleDownloads.isNotEmpty()) {
        val full = verified ?: return@LaunchedEffect
        if (titleDownloads.isNotEmpty()) {
            MoviesDownloadVault.refreshMetadata(context, full)
        }
    }

    LaunchedEffect(verified?.ref) {
        val target = verified ?: return@LaunchedEffect
        hasEnglishAudio = attempt { catalog.hasListedEnglishAudio(target) }.getOrNull()
    }

    val seasons = title.episodes.map(MovieEpisode::season).distinct().sorted()
    val titleHistory = history?.filter { it.title == title.ref }
    val titleSlotResumes = remember(slotResumes, title.ref) {
        slotResumes.filter { it.title == title.ref && it.canResume }
    }
    fun progressFor(episode: MovieEpisode?): WatchProgress? =
        if (titleHistory == null) library.progress(title.ref, episode)
        else titleHistory.firstOrNull { it.season == episode?.season && it.episode == episode?.episode }
    fun slotResumeFor(anchor: MovieEpisode?): WatchProgress? =
        if (anchor == null) null
        else titleSlotResumes.firstOrNull { it.season == anchor.season && it.episode == anchor.episode }
            ?: library.slotResume(title.ref, anchor)?.takeIf { it.canResume }

    val resume = run {
        val fromSlots = titleSlotResumes.ifEmpty { library.slotResumes().filter { it.title == title.ref && it.canResume } }
        val fromHistory = if (titleHistory == null) library.recent().filter { it.title == title.ref }
        else titleHistory.filter(WatchProgress::canResume)
        (fromSlots + fromHistory).maxByOrNull(WatchProgress::updated)
    }

    val resumeEpisode = title.episodes.firstOrNull {
        it.season == resume?.season && it.episode == resume?.episode && (it.available || isDownloaded(title, it))
    }
    val firstEpisode = resumeEpisode ?: title.episodes.firstOrNull {
        it.season > 0 && (it.available || isDownloaded(title, it)) && progressFor(it)?.completed != true
    } ?: title.episodes.firstOrNull { it.season > 0 && (it.available || isDownloaded(title, it)) }
        ?: title.episodes.firstOrNull { it.available || isDownloaded(title, it) }

    val activeSeason = chosenSeason ?: firstEpisode?.season ?: seasons.firstOrNull()
    val episodes = remember(title.episodes, activeSeason) {
        title.episodes.filter { it.season == activeSeason }.sortedBy { it.episode }
    }
    var episodeGroups by remember(title.imdbId, activeSeason, episodes) {
        val cached = activeSeason?.let { MoviesSeasonPairingResolver.cachedCoverages(title.imdbId, it) }
        val offline = if (activeSeason != null) {
            MoviesSeasonPairingResolver.offlineCoverages(title, activeSeason, episodes)
        } else emptyMap()
        val merged = LinkedHashMap(offline).apply { if (cached != null) putAll(cached) }
        mutableStateOf(buildEpisodeCardGroups(episodes, merged))
    }
    LaunchedEffect(title.imdbId, activeSeason, episodes.size, verified != null) {
        val seasonNum = activeSeason ?: return@LaunchedEffect
        if (title.kind != MovieKind.SERIES || episodes.size < 2 || seasonNum <= 0) {
            episodeGroups = episodes.map { EpisodeCardGroup(it, listOf(it), null) }
            return@LaunchedEffect
        }
        MoviesSeasonPairingResolver.resolve(
            title = title,
            season = seasonNum,
            seasonEpisodes = episodes,
            context = context,
            onUpdate = { updated -> episodeGroups = updated },
        )
    }

    val hasCombinedSets = remember(episodeGroups) { episodeGroups.any { it.isCombined } }
    val heroPlayTarget = remember(title.kind, resume, resumeEpisode, firstEpisode, episodeGroups, hasCombinedSets) {
        if (title.kind != MovieKind.SERIES || !hasCombinedSets || episodeGroups.isEmpty()) {
            firstEpisode
        } else if (resume != null && resumeEpisode != null) {
            val idx = episodeGroups.indexOfFirst { it.playEpisode.id == resumeEpisode.id }
                .takeIf { it >= 0 }
                ?: episodeGroups.indexOfFirst { g -> g.episodes.any { it.id == resumeEpisode.id } }
            if (idx >= 0) episodeGroups[idx].playEpisode else resumeEpisode
        } else {
            val nextIdx = episodeGroups.indexOfFirst { g ->
                (g.episodes.any { it.available } || g.playEpisode.available || isDownloaded(title, g.playEpisode)) &&
                    !g.episodes.all { progressFor(it)?.completed == true }
            }
            (if (nextIdx >= 0) episodeGroups[nextIdx] else episodeGroups.first()).playEpisode
        }
    }
    val heroSetNumber = remember(heroPlayTarget, episodeGroups, hasCombinedSets) {
        if (!hasCombinedSets || heroPlayTarget == null) null
        else {
            val idx = episodeGroups.indexOfFirst { it.playEpisode.id == heroPlayTarget.id }
                .takeIf { it >= 0 }
                ?: episodeGroups.indexOfFirst { g -> g.episodes.any { it.id == heroPlayTarget.id } }
            if (idx >= 0) idx + 1 else null
        }
    }

    val activeDownloadKeys = remember(titleDownloads) {
        titleDownloads.filter { it.isInProgressOrWaiting }.mapTo(mutableSetOf()) { it.key }
    }
    val movieDownload = remember(titleDownloads, title.kind) {
        if (title.kind == MovieKind.MOVIE) titleDownloads.firstOrNull { it.episode == null } else null
    }
    val hasOfflinePlayable = if (title.kind == MovieKind.MOVIE) {
        movieDownload?.state == MovieDownloadState.COMPLETE && isDownloaded(title, null)
    } else {
        firstEpisode != null && isDownloaded(title, firstEpisode)
    }
    val canPlay = !blocked && (
        (verified != null && (title.kind == MovieKind.MOVIE && title.available || firstEpisode != null)) ||
            hasOfflinePlayable
        )
    val downloadableEpisodes = episodeGroups.mapNotNull { group ->
        val anchor = group.playEpisode
        val anchorKey = downloadKey(title.imdbId, anchor)
        val anyAvailable = group.episodes.any { it.available } || anchor.available
        val allWatched = group.episodes.all { progressFor(it)?.completed == true }
        val groupDownloaded = isDownloaded(title, anchor)
        val groupActive = anchorKey in activeDownloadKeys
        if (anyAvailable && !groupDownloaded && !groupActive && !allWatched) anchor else null
    }
    val activeUnwatchedDownloads = episodeGroups.count { group ->
        val anchor = group.playEpisode
        val anchorKey = downloadKey(title.imdbId, anchor)
        val allWatched = group.episodes.all { progressFor(it)?.completed == true }
        (anchorKey in activeDownloadKeys) && !allWatched
    }
    val availableSeasonGroupCount = episodeGroups.count { g -> g.episodes.any { it.available } || g.playEpisode.available }
    val downloadedSeasonGroupCount = episodeGroups.count { g -> isDownloaded(title, g.playEpisode) }
    val allAvailableSeasonDownloaded = availableSeasonGroupCount > 0 && downloadedSeasonGroupCount >= availableSeasonGroupCount

    val activeTab = when {
        title.kind == MovieKind.MOVIE && detailsTab == DetailsTab.EPISODES ->
            if (verified != null && onOpenRelated != null) DetailsTab.RELATED else DetailsTab.CAST
        verified == null && detailsTab == DetailsTab.RELATED -> DetailsTab.CAST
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

    deleteDownloadCandidate?.let { target ->
        AlertDialog(
            onDismissRequest = { deleteDownloadCandidate = null },
            containerColor = NetflixSurface,
            title = { Text("Delete Download?", color = Color.White, fontWeight = FontWeight.Bold) },
            text = {
                Text(
                    target.episode?.let { "${target.title.title} • ${target.label}" } ?: target.title.title,
                    color = NetflixTextMuted,
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    val removing = target
                    deleteDownloadCandidate = null
                    onDeleteDownload?.invoke(removing)
                }) { Text("Remove", color = NetflixRed, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                TextButton(onClick = { deleteDownloadCandidate = null }) { Text("Keep", color = Color.White) }
            },
        )
    }

    if (downloadDialog && onDownload != null) {
        DownloadEpisodesDialog(
            available = downloadableEpisodes.size,
            isSets = hasCombinedSets,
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
                        onValueChange = { score = it.roundToInt().coerceIn(1, 10) },
                        valueRange = 1f..10f,
                        steps = 8,
                        modifier = Modifier.nanamiRemoteSlider(
                            value = score.toFloat(),
                            valueRange = 1f..10f,
                            step = 1f,
                            accentColor = NetflixRed,
                            onStepChange = { score = it.roundToInt().coerceIn(1, 10) },
                        ),
                        colors = SliderDefaults.colors(
                            thumbColor = NetflixRed,
                            activeTrackColor = NetflixRed,
                            inactiveTrackColor = NetflixBorder,
                        ),
                    )
                    if (rating > 0) {
                        TextButton(
                            onClick = {
                                onRate(title, 0)
                                ratingDialog = false
                            },
                            contentPadding = PaddingValues(horizontal = 0.dp, vertical = 2.dp),
                        ) {
                            Text("Clear Existing Rating", color = Color(0xFFFF8A80), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onRate(title, score); ratingDialog = false }) {
                    Text("Save Rating", color = NetflixRed, fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = { ratingDialog = false }) {
                    Text("Cancel", color = NetflixTextMuted)
                }
            },
        )
    }

    val movieCompleted = title.kind == MovieKind.MOVIE && progressFor(null)?.completed == true
    val effectiveStatus = watchStatus
        ?: if (movieCompleted) MovieWatchStatus.COMPLETED else if (saved) MovieWatchStatus.PLAN else null
    val isListed = effectiveStatus != null || saved
    val activeListLabel = effectiveStatus?.label ?: "My List"

    val miniBottom = LocalNanamiMiniplayerBottomPadding.current
    val phoneListState = rememberLazyListState()

    val metaSectionContent: @Composable () -> Unit = {
        if (blocked) {
            Text("Hidden by your maturity setting in Account preferences.", color = NetflixTextMuted)
        } else {
            // Signature Netflix Stacked Full-Width Play + Download Buttons (Downloads hidden on TV)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = { onPlay(title, heroPlayTarget) },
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
                            details == null && !canPlay -> "Loading…"
                            resume != null && resumeEpisode != null && heroSetNumber != null ->
                                if (seasons.size > 1 && resumeEpisode.season != activeSeason) "Resume S${resumeEpisode.season} Set $heroSetNumber"
                                else "Resume Set $heroSetNumber"
                            resume != null && resumeEpisode != null -> "Resume S${resumeEpisode.season}:E${resumeEpisode.episode}"
                            resume != null -> "Resume"
                            heroPlayTarget != null && heroSetNumber != null -> "Play Set $heroSetNumber"
                            firstEpisode != null -> "Play S${firstEpisode.season}:E${firstEpisode.episode}"
                            else -> "Play"
                        },
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (!isTv && (verified != null || titleDownloads.isNotEmpty()) && onDownload != null) {
                    val movieDownloaded = title.kind == MovieKind.MOVIE && isDownloaded(title, null)
                    val movieActive = title.kind == MovieKind.MOVIE && movieDownload?.isActive == true
                    val movieWaitingOrPaused = title.kind == MovieKind.MOVIE && (movieDownload?.isWaiting == true || movieDownload?.isPaused == true)
                    val movieFailed = title.kind == MovieKind.MOVIE && movieDownload?.state == MovieDownloadState.FAILED
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        val dlEnabled = when {
                            title.kind == MovieKind.MOVIE && movieDownloaded -> onDeleteDownload != null && movieDownload != null
                            title.kind == MovieKind.MOVIE && movieActive -> onCancelDownload != null && movieDownload != null
                            title.kind == MovieKind.MOVIE && movieWaitingOrPaused -> (onResumeDownload != null || onRetryDownload != null) && movieDownload != null
                            title.kind == MovieKind.MOVIE && movieFailed -> onRetryDownload != null && movieDownload != null
                            title.kind == MovieKind.MOVIE -> canPlay && verified != null
                            else -> verified != null && downloadableEpisodes.isNotEmpty()
                        }
                        Button(
                            onClick = {
                                when {
                                    title.kind == MovieKind.MOVIE && movieDownloaded && movieDownload != null ->
                                        deleteDownloadCandidate = movieDownload
                                    title.kind == MovieKind.MOVIE && movieActive && movieDownload != null ->
                                        onCancelDownload?.invoke(movieDownload)
                                    title.kind == MovieKind.MOVIE && movieWaitingOrPaused && movieDownload != null ->
                                        (onResumeDownload ?: onRetryDownload)?.invoke(movieDownload)
                                    title.kind == MovieKind.MOVIE && movieFailed && movieDownload != null ->
                                        onRetryDownload?.invoke(movieDownload)
                                    title.kind == MovieKind.MOVIE -> onDownload(title, listOf(null))
                                    else -> downloadDialog = true
                                }
                            },
                            enabled = dlEnabled,
                            modifier = Modifier
                                .weight(1f)
                                .height(44.dp)
                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 5.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = NetflixElevated,
                                contentColor = Color.White,
                                disabledContainerColor = NetflixCardBg,
                                disabledContentColor = NetflixTextMuted,
                            ),
                            shape = RoundedCornerShape(5.dp),
                        ) {
                            Icon(
                                imageVector = when {
                                    movieDownloaded -> Icons.Default.DownloadDone
                                    movieActive -> Icons.Default.Close
                                    movieWaitingOrPaused -> Icons.Default.PlayArrow
                                    movieFailed -> Icons.Default.Refresh
                                    else -> Icons.Outlined.Download
                                },
                                contentDescription = null,
                                tint = when {
                                    movieDownloaded -> NetflixMatchGreen
                                    movieWaitingOrPaused -> NetflixGold
                                    else -> LocalContentColor.current
                                },
                                modifier = Modifier.size(20.dp),
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = when {
                                    movieDownloaded -> movieDownload?.progress?.total?.takeIf { it > 0L }?.let {
                                        "Remove Download (${android.text.format.Formatter.formatFileSize(context, it)})"
                                    } ?: "Remove Download"
                                    movieActive -> movieDownload?.message ?: "Downloading…"
                                    movieWaitingOrPaused -> movieDownload?.message ?: "Resume Download"
                                    movieFailed -> "Retry Download"
                                    title.kind == MovieKind.MOVIE -> "Download"
                                    downloadableEpisodes.isEmpty() && activeUnwatchedDownloads > 0 ->
                                        "Downloading Unwatched ($activeUnwatchedDownloads active)…"
                                    downloadableEpisodes.isNotEmpty() && activeUnwatchedDownloads > 0 ->
                                        "Download Unwatched (${downloadableEpisodes.size} left • $activeUnwatchedDownloads active)"
                                    downloadableEpisodes.isNotEmpty() -> "Download Unwatched (${downloadableEpisodes.size})"
                                    allAvailableSeasonDownloaded -> "Season Downloaded"
                                    else -> "All Episodes Watched"
                                },
                                fontWeight = FontWeight.Bold,
                                fontSize = 14.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        if ((movieFailed || movieWaitingOrPaused) && movieDownload != null && onDeleteDownload != null) {
                            Surface(
                                onClick = { onDeleteDownload(movieDownload) },
                                shape = RoundedCornerShape(5.dp),
                                color = NetflixElevated,
                                border = BorderStroke(1.dp, NetflixBorder),
                                modifier = Modifier
                                    .height(44.dp)
                                    .width(46.dp)
                                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 5.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.DeleteOutline, contentDescription = "Dismiss download", tint = NetflixTextMuted)
                                }
                            }
                        }

                        // Cast button strictly ONLY when downloaded and on Mobile/Tablet (not Desktop)
                        if (!isDesktop && movieDownloaded && movieDownload != null && onCastOffline != null) {
                            val isMovieCasting = activeCastKey == movieDownload.key
                            Surface(
                                onClick = { onCastOffline(movieDownload) },
                                shape = RoundedCornerShape(5.dp),
                                color = if (isMovieCasting) NetflixRed.copy(alpha = 0.22f) else NetflixElevated,
                                border = BorderStroke(1.dp, if (isMovieCasting) NetflixRed else NetflixBorder),
                                modifier = Modifier
                                    .height(44.dp)
                                    .width(50.dp)
                                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 5.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = if (isMovieCasting) Icons.Default.CastConnected else Icons.Default.Cast,
                                        contentDescription = "Cast to TV",
                                        tint = if (isMovieCasting) NetflixRed else Color.White,
                                    )
                                }
                            }
                        }
                    }
                    if (movieActive) {
                        val frac = movieDownload?.progress?.fraction ?: 0f
                        if (frac > 0f) {
                            LinearProgressIndicator(
                                progress = { frac.coerceIn(0f, 1f) },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = NetflixRed,
                                trackColor = NetflixBorder,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp)),
                                color = NetflixRed,
                                trackColor = NetflixBorder,
                            )
                        }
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(6.dp))
                        .animateContentSize()
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp)
                        .clickable { expandedOverview = !expandedOverview }
                        .padding(4.dp),
                ) {
                    Text(
                        text = synopsis,
                        fontSize = 13.5.sp,
                        color = Color(0xFFE6E8F0),
                        lineHeight = 20.sp,
                        maxLines = if (expandedOverview) Int.MAX_VALUE else if (isWidescreen) 5 else 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (synopsis.length > 160) {
                        Text(
                            text = if (expandedOverview) "Show less" else "More",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = NetflixTextMuted,
                            modifier = Modifier.padding(top = 3.dp),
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

            // Unified My List + Rate + Optional Trailer Row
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
                details?.isFailure == true -> TextButton(
                    onClick = { retry++ },
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp),
                ) {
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

    val hasOfflineMetadata = titleDownloads.isNotEmpty() || title.cast.isNotEmpty() || title.directors.isNotEmpty() || title.genres.isNotEmpty() || seasons.isNotEmpty()

    if (isWidescreen) {
        val leftColScroll = rememberScrollState()
        val rightListState = rememberLazyListState()
        val leftPaneWidth = if (screenWidthDp >= 1240) 432.dp else 376.dp

        // 2-Column Widescreen Split: Hero backdrop stays crisp inside the Left Pane;
        // Right Pane starts cleanly at the top with full height for Episodes / More Like This / Cast!
        Row(
            modifier = modifier
                .fillMaxSize()
                .background(NetflixBlack)
                .navigationBarsPadding(),
        ) {
            Column(
                modifier = Modifier
                    .width(leftPaneWidth)
                    .fillMaxHeight()
                    .nanamiDragScroll(leftColScroll, Orientation.Vertical)
                    .verticalScroll(leftColScroll)
                    .padding(bottom = 44.dp + miniBottom),
            ) {
                Box(Modifier.fillMaxWidth().height(248.dp)) {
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
                                    0f to Color(0x4D000000),
                                    0.54f to Color(0xB4000000),
                                    1f to NetflixBlack,
                                ),
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.horizontalGradient(
                                    0f to Color.Transparent,
                                    0.76f to Color.Transparent,
                                    1f to NetflixBlack,
                                ),
                            ),
                    )
                    if (!isDesktop) {
                        IconButton(
                            onClick = onBack,
                            modifier = Modifier
                                .statusBarsPadding()
                                .padding(start = 12.dp, top = 6.dp)
                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)
                                .background(Color(0xB8101014), CircleShape),
                        ) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
                        }
                    }
                    Row(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(start = 22.dp, end = 22.dp, top = 40.dp, bottom = 14.dp),
                        verticalAlignment = Alignment.Bottom,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (!blocked && !title.poster.isNullOrBlank()) {
                            Box(
                                modifier = Modifier
                                    .width(98.dp)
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
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            Text(
                                text = title.title,
                                fontSize = 20.sp,
                                fontWeight = FontWeight.Black,
                                color = Color.White,
                                lineHeight = 24.sp,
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
                            if (metaParts.isNotEmpty()) {
                                Text(
                                    text = metaParts.joinToString(" • "),
                                    color = Color(0xFFD5D7E0),
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            NetflixAdvisoryRow(advisory = advisory, compact = true)
                        }
                    }
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 22.dp, end = 22.dp, top = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    metaSectionContent()
                }
            }

            val wideTabRequesters = remember { DetailsTab.entries.associateWith { FocusRequester() } }
            val topBarActiveRequester = LocalTheaterTopBarActiveRequester.current
            val relatedMemory = rememberNanamiFocusMemory(title.ref)
            val castMemory = rememberNanamiFocusMemory(title.ref)
            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .statusBarsPadding()
                    .padding(start = 10.dp, end = 24.dp, top = 12.dp),
            ) {
                    if ((verified != null || hasOfflineMetadata) && !blocked) {
                        val visibleTabs = DetailsTab.entries.filter {
                            when (it) {
                                DetailsTab.EPISODES -> title.kind == MovieKind.SERIES && seasons.isNotEmpty()
                                DetailsTab.RELATED -> verified != null && onOpenRelated != null
                                DetailsTab.CAST -> true
                            }
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .selectableGroup(),
                            horizontalArrangement = Arrangement.spacedBy(22.dp),
                        ) {
                            visibleTabs.forEach { tab ->
                                val isSelected = activeTab == tab
                                val barColor by animateColorAsState(
                                    targetValue = if (isSelected) NetflixRed else Color.Transparent,
                                    animationSpec = tween(200),
                                    label = "wide_detail_tab_bar",
                                )
                                Column(
                                    modifier = Modifier
                                        .width(IntrinsicSize.Max)
                                        .clip(RoundedCornerShape(4.dp))
                                        .focusRequester(wideTabRequesters.getValue(tab))
                                        .nanamiVerticalNav(
                                            onUp = {
                                                topBarActiveRequester?.let {
                                                    runCatching { it.requestFocus(); true }.getOrDefault(false)
                                                } == true
                                            },
                                            onDown = {
                                                if (tab == activeTab) {
                                                    when (tab) {
                                                        DetailsTab.RELATED -> relatedMemory.requestLast()
                                                        DetailsTab.CAST -> castMemory.requestLast()
                                                        else -> false
                                                    }
                                                } else false
                                            },
                                        )
                                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp, focusedScale = 1.0f)
                                        .clickable(role = Role.Tab) { detailsTab = tab }
                                        .semantics { selected = isSelected },
                                ) {
                                    Text(
                                        text = if (tab == DetailsTab.EPISODES && episodeGroups.isNotEmpty()) {
                                            if (hasCombinedSets) "Sets (${episodeGroups.size})" else "Episodes (${episodeGroups.size})"
                                        } else tab.label,
                                        fontSize = 13.5.sp,
                                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                        color = if (isSelected) Color.White else NetflixTextMuted,
                                        modifier = Modifier.padding(top = 6.dp, bottom = 10.dp),
                                    )
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(3.dp)
                                            .background(barColor, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)),
                                    )
                                }
                            }
                        }
                        HorizontalDivider(color = NetflixBorder, thickness = 1.dp)
                    }

                    LazyColumn(
                        state = rightListState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .nanamiDragScroll(rightListState, Orientation.Vertical),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        contentPadding = PaddingValues(top = 12.dp, bottom = 44.dp + miniBottom),
                    ) {
                        if (!blocked && activeTab == DetailsTab.EPISODES && seasons.isNotEmpty()) {
                            if (seasons.size > 1) {
                                item(key = "wide_season_selector") {
                                    val seasonScroll = rememberScrollState()
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .nanamiDragScroll(seasonScroll, Orientation.Horizontal)
                                            .horizontalScroll(seasonScroll),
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

                            itemsIndexed(episodeGroups, key = { _, g -> "wide_${g.id}" }) { idx, group ->
                                val anchor = group.playEpisode
                                val anchorKey = downloadKey(title.imdbId, anchor)
                                val epDownload = titleDownloads.firstOrNull { it.key == anchorKey }
                                val epDownloaded = isDownloaded(title, anchor)
                                val groupWatched = group.episodes.all { progressFor(it)?.completed == true }
                                val groupProgress = if (group.coverage?.isRemapped == true) {
                                    slotResumeFor(anchor) ?: progressFor(anchor)?.takeIf { it.canResume && !groupWatched }
                                } else {
                                    slotResumeFor(anchor) ?: progressFor(anchor)
                                }
                                Box(
                                    modifier = Modifier
                                        .animateItem()
                                        .then(
                                            if (idx == 0 && seasons.size <= 1 && (verified != null || hasOfflineMetadata)) {
                                                Modifier.focusProperties { up = wideTabRequesters.getValue(activeTab) }
                                            } else Modifier
                                        ),
                                ) {
                                    MovieEpisodeCard(
                                        title = title,
                                        group = group,
                                        setNumber = idx + 1,
                                        inSetSeason = hasCombinedSets,
                                        progress = groupProgress,
                                        allWatched = groupWatched,
                                        downloaded = epDownloaded,
                                        downloadEntry = epDownload,
                                        isActiveCast = epDownload != null && activeCastKey == epDownload.key,
                                        onPlay = { onPlay(title, anchor) },
                                        onDownload = if (isTv || verified == null) null else onDownload?.let { cb -> { cb(title, listOf(anchor)) } },
                                        onCast = if (!isTv && !isDesktop && epDownloaded && epDownload != null && onCastOffline != null) {
                                            { onCastOffline(epDownload) }
                                        } else null,
                                        onDeleteDownload = if (!isTv && epDownload != null && onDeleteDownload != null) {
                                            {
                                                if (epDownloaded) deleteDownloadCandidate = epDownload
                                                else onDeleteDownload(epDownload)
                                            }
                                        } else null,
                                        onCancelDownload = if (!isTv && epDownload?.isActive == true && onCancelDownload != null) {
                                            { onCancelDownload(epDownload) }
                                        } else null,
                                        onRetryDownload = if (!isTv && (epDownload?.state == MovieDownloadState.FAILED || epDownload?.isPaused == true || epDownload?.isWaiting == true) && (onResumeDownload != null || onRetryDownload != null)) {
                                            {
                                                if (epDownload.isPaused || epDownload.isWaiting) (onResumeDownload ?: onRetryDownload)?.invoke(epDownload)
                                                else onRetryDownload?.invoke(epDownload)
                                            }
                                        } else null,
                                        onWatched = onWatched?.let { cb ->
                                            { w ->
                                                group.episodes.forEach { ep -> cb(title, ep, w) }
                                                onClearSlotResume?.invoke(title, anchor)
                                            }
                                        },
                                    )
                                }
                            }
                        }

                        if (!blocked && activeTab == DetailsTab.RELATED && onOpenRelated != null) {
                            val visibleRelated = related?.visible(hideMature)
                            when {
                                visibleRelated == null -> item(key = "wide_related_loading") {
                                    Box(Modifier.fillMaxWidth().padding(28.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator(color = NetflixRed, modifier = Modifier.size(26.dp))
                                    }
                                }
                                visibleRelated.isEmpty() -> item(key = "wide_related_empty") {
                                    Text("No similar titles available right now.", color = NetflixTextMuted)
                                }
                                else -> {
                                    val rows = visibleRelated.take(20).chunked(relatedCols)
                                    items(rows.size, key = { idx -> "wide_related_row_$idx" }) { idx ->
                                        val rowItems = rows[idx]
                                        Row(
                                            modifier = Modifier.fillMaxWidth().animateItem(),
                                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        ) {
                                            rowItems.forEach { option ->
                                                NetflixPosterCard(
                                                    title = option,
                                                    onClick = { onOpenRelated(option) },
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .nanamiRememberFocus("rel_${option.ref.key}", relatedMemory)
                                                        .then(
                                                            if (idx == 0) {
                                                                Modifier.focusProperties { up = wideTabRequesters.getValue(DetailsTab.RELATED) }
                                                            } else Modifier
                                                        ),
                                                )
                                            }
                                            repeat(relatedCols - rowItems.size) { Spacer(Modifier.weight(1f)) }
                                        }
                                    }
                                }
                            }
                        }

                        if (!blocked && activeTab == DetailsTab.CAST && (verified != null || title.cast.isNotEmpty() || title.directors.isNotEmpty() || title.genres.isNotEmpty() || !title.overview.isNullOrBlank())) {
                            item(key = "wide_cast_credits") {
                                NetflixCard(modifier = Modifier.fillMaxWidth()) {
                                    Column(
                                        modifier = Modifier.padding(16.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp),
                                    ) {
                                        DetailCredits(
                                            label = "Cast",
                                            names = title.cast,
                                            modifier = Modifier
                                                .nanamiRememberFocus("mcast_0", castMemory)
                                                .focusProperties { up = wideTabRequesters.getValue(DetailsTab.CAST) },
                                        )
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
        }
        return
    }

    // Phone / Compact Vertical Layout (100% preserved!)
    LazyColumn(
        state = phoneListState,
        modifier = modifier
            .fillMaxSize()
            .background(NetflixBlack)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        contentPadding = PaddingValues(bottom = 36.dp + miniBottom),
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
                metaSectionContent()
            }
        }

        // 3. Signature Netflix Top-Red-Bar Section Tabs (works offline too so Cast & Details / Episodes stay reachable!)
        if ((verified != null || hasOfflineMetadata) && !blocked) {
            item(key = "detail_tabs") {
                val visibleTabs = DetailsTab.entries.filter {
                    when (it) {
                        DetailsTab.EPISODES -> title.kind == MovieKind.SERIES && seasons.isNotEmpty()
                        DetailsTab.RELATED -> verified != null && onOpenRelated != null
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
                            val isSelected = activeTab == tab
                            val barColor by animateColorAsState(
                                targetValue = if (isSelected) NetflixRed else Color.Transparent,
                                animationSpec = tween(200),
                                label = "detail_tab_bar",
                            )
                            Column(
                                modifier = Modifier
                                    .width(IntrinsicSize.Max)
                                    .clip(RoundedCornerShape(4.dp))
                                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp, focusedScale = 1.0f)
                                    .clickable(role = Role.Tab) { detailsTab = tab }
                                    .semantics { selected = isSelected },
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.5.dp)
                                        .background(barColor),
                                )
                                Text(
                                    text = if (tab == DetailsTab.EPISODES && episodeGroups.isNotEmpty()) {
                                        if (hasCombinedSets) "Sets (${episodeGroups.size})" else "Episodes (${episodeGroups.size})"
                                    } else tab.label,
                                    fontSize = 13.5.sp,
                                    fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    color = if (isSelected) Color.White else NetflixTextMuted,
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

            itemsIndexed(episodeGroups, key = { _, g -> g.id }) { idx, group ->
                val anchor = group.playEpisode
                val anchorKey = downloadKey(title.imdbId, anchor)
                val epDownload = titleDownloads.firstOrNull { it.key == anchorKey }
                val epDownloaded = isDownloaded(title, anchor)
                val groupWatched = group.episodes.all { progressFor(it)?.completed == true }
                val groupProgress = if (group.coverage?.isRemapped == true) {
                    slotResumeFor(anchor) ?: progressFor(anchor)?.takeIf { it.canResume && !groupWatched }
                } else {
                    slotResumeFor(anchor) ?: progressFor(anchor)
                }
                Box(modifier = Modifier.animateItem()) {
                    MovieEpisodeCard(
                        title = title,
                        group = group,
                        setNumber = idx + 1,
                        inSetSeason = hasCombinedSets,
                        progress = groupProgress,
                        allWatched = groupWatched,
                        downloaded = epDownloaded,
                        downloadEntry = epDownload,
                        isActiveCast = epDownload != null && activeCastKey == epDownload.key,
                        onPlay = { onPlay(title, anchor) },
                        onDownload = if (isTv || verified == null) null else onDownload?.let { cb -> { cb(title, listOf(anchor)) } },
                        onCast = if (!isTv && epDownloaded && epDownload != null && onCastOffline != null) {
                            { onCastOffline(epDownload) }
                        } else null,
                        onDeleteDownload = if (!isTv && epDownload != null && onDeleteDownload != null) {
                            {
                                if (epDownloaded) deleteDownloadCandidate = epDownload
                                else onDeleteDownload(epDownload)
                            }
                        } else null,
                        onCancelDownload = if (!isTv && epDownload?.isActive == true && onCancelDownload != null) {
                            { onCancelDownload(epDownload) }
                        } else null,
                        onRetryDownload = if (!isTv && (epDownload?.state == MovieDownloadState.FAILED || epDownload?.isPaused == true || epDownload?.isWaiting == true) && (onResumeDownload != null || onRetryDownload != null)) {
                            {
                                if (epDownload.isPaused || epDownload.isWaiting) (onResumeDownload ?: onRetryDownload)?.invoke(epDownload)
                                else onRetryDownload?.invoke(epDownload)
                            }
                        } else null,
                        onWatched = onWatched?.let { cb ->
                            { w ->
                                group.episodes.forEach { ep -> cb(title, ep, w) }
                                onClearSlotResume?.invoke(title, anchor)
                            }
                        },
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

        // 4C. Cast & Details Card (works online and offline from cached metadata!)
        if (!blocked && activeTab == DetailsTab.CAST && (verified != null || title.cast.isNotEmpty() || title.directors.isNotEmpty() || title.genres.isNotEmpty() || !title.overview.isNullOrBlank())) {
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
private fun DetailCredits(
    label: String,
    names: List<String>,
    modifier: Modifier = Modifier,
) {
    if (names.isEmpty()) return
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(4.dp))
            .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp, focusedScale = 1.0f)
            .focusable()
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.ExtraBold, color = NetflixRed)
        Text(names.joinToString(", "), fontSize = 13.5.sp, color = Color.White, lineHeight = 19.sp)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MovieEpisodeCard(
    title: MovieTitle,
    group: EpisodeCardGroup,
    setNumber: Int,
    inSetSeason: Boolean,
    progress: WatchProgress?,
    allWatched: Boolean,
    downloaded: Boolean,
    downloadEntry: MovieDownload? = null,
    isActiveCast: Boolean = false,
    onPlay: () -> Unit,
    onDownload: (() -> Unit)?,
    onCast: (() -> Unit)? = null,
    onDeleteDownload: (() -> Unit)? = null,
    onCancelDownload: (() -> Unit)? = null,
    onRetryDownload: (() -> Unit)? = null,
    onWatched: ((Boolean) -> Unit)?,
) {
    val episode = group.playEpisode
    val cardEpisodes = group.episodes.ifEmpty { listOf(episode) }
    val isCombined = cardEpisodes.size >= 2
    val watched = allWatched
    val canPlay = cardEpisodes.any { it.available } || episode.available || downloaded
    val canDownload = onDownload != null && !downloaded && (cardEpisodes.any { it.available } || episode.available)
    val canMark = onWatched != null && canPlay

    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val isWaitingOrPaused = downloadEntry?.isWaiting == true || downloadEntry?.isPaused == true
    val hasPillAction = downloaded || (downloadEntry?.isActive == true && onCancelDownload != null) ||
        ((downloadEntry?.state == MovieDownloadState.FAILED || isWaitingOrPaused) && onRetryDownload != null) || canDownload
    val showCastPill = downloaded && onCast != null
    val showDismissPill = !downloaded && (downloadEntry?.state == MovieDownloadState.FAILED || isWaitingOrPaused) && onDeleteDownload != null

    NetflixCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PagePadding),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp, focusedScale = 1.0f)
                .combinedClickable(
                    enabled = canPlay || canMark,
                    onClick = { if (canPlay) onPlay() },
                    onLongClick = if (canMark) {
                        {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onWatched?.invoke(!watched)
                        }
                    } else null,
                )
                .padding(11.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            // Left Column: 16:9 Thumbnail(s) + ONE single Download / Cast pill row flush underneath
            Column(
                modifier = Modifier.width(132.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (isCombined) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(6.dp)),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        cardEpisodes.forEachIndexed { idx, ep ->
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .aspectRatio(16f / 9f)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(NetflixSurface),
                            ) {
                                CrossfadeArtwork(
                                    model = ep.thumbnail ?: title.backdrop,
                                    contentDescription = ep.title,
                                    modifier = Modifier.fillMaxSize(),
                                )
                                val hasBottomProgress = idx == cardEpisodes.lastIndex && !watched && progress?.canResume == true && progress.duration > 0L
                                Box(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(start = 4.dp, bottom = if (hasBottomProgress) 7.dp else 4.dp)
                                        .background(Color(0xCC0A0A0D), RoundedCornerShape(4.dp))
                                        .padding(horizontal = 5.dp, vertical = 1.5.dp),
                                ) {
                                    Text(
                                        text = "E${ep.episode}",
                                        color = Color.White,
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                    )
                                }
                                if (idx == 0 && watched) {
                                    Surface(
                                        shape = CircleShape,
                                        color = Color(0xD8000000),
                                        border = BorderStroke(1.dp, NetflixMatchGreen),
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(4.dp)
                                            .size(20.dp),
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(
                                                Icons.Default.Check,
                                                contentDescription = "Watched",
                                                tint = NetflixMatchGreen,
                                                modifier = Modifier.size(13.dp),
                                            )
                                        }
                                    }
                                }
                                if (idx == cardEpisodes.lastIndex && !watched && progress?.canResume == true && progress.duration > 0L) {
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
                        }
                    }
                } else {
                    val singleEp = cardEpisodes.first()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(16f / 9f)
                            .clip(RoundedCornerShape(4.dp))
                            .background(NetflixSurface),
                    ) {
                        CrossfadeArtwork(
                            model = singleEp.thumbnail ?: title.backdrop,
                            contentDescription = singleEp.title,
                            modifier = Modifier.fillMaxSize(),
                        )
                        if (watched) {
                            Surface(
                                shape = CircleShape,
                                color = Color(0xD8000000),
                                border = BorderStroke(1.dp, NetflixMatchGreen),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .padding(4.dp)
                                    .size(20.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        Icons.Default.Check,
                                        contentDescription = "Watched",
                                        tint = NetflixMatchGreen,
                                        modifier = Modifier.size(13.dp),
                                    )
                                }
                            }
                        } else if (progress?.canResume == true && progress.duration > 0L) {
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
                }

                if (hasPillAction) {
                    val dlBorder = when {
                        downloaded -> NetflixMatchGreen.copy(alpha = 0.7f)
                        isWaitingOrPaused -> NetflixGold.copy(alpha = 0.75f)
                        downloadEntry?.state == MovieDownloadState.FAILED -> Color(0xFFFF8A80).copy(alpha = 0.7f)
                        downloadEntry?.isActive == true -> NetflixRed.copy(alpha = 0.7f)
                        else -> NetflixBorder
                    }
                    val dlBg = when {
                        downloaded -> NetflixMatchGreen.copy(alpha = 0.14f)
                        isWaitingOrPaused -> NetflixGold.copy(alpha = 0.12f)
                        downloadEntry?.isActive == true -> NetflixRed.copy(alpha = 0.12f)
                        else -> NetflixSurface
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Surface(
                            onClick = {
                                when {
                                    downloaded -> onDeleteDownload?.invoke()
                                    downloadEntry?.isActive == true -> onCancelDownload?.invoke()
                                    downloadEntry?.state == MovieDownloadState.FAILED || isWaitingOrPaused -> onRetryDownload?.invoke()
                                    canDownload -> onDownload?.invoke()
                                }
                            },
                            enabled = when {
                                downloaded -> onDeleteDownload != null
                                downloadEntry?.isActive == true -> onCancelDownload != null
                                downloadEntry?.state == MovieDownloadState.FAILED || isWaitingOrPaused -> onRetryDownload != null
                                else -> canDownload
                            },
                            shape = RoundedCornerShape(17.dp),
                            color = dlBg,
                            border = BorderStroke(1.dp, dlBorder),
                            modifier = (if (showCastPill) Modifier.width(38.dp) else Modifier.weight(1f))
                                .height(34.dp)
                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 17.dp),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = if (showCastPill) 0.dp else 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                            ) {
                                when {
                                    downloaded -> Icon(
                                        Icons.Default.DownloadDone,
                                        contentDescription = "Remove download",
                                        tint = NetflixMatchGreen,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    downloadEntry?.isActive == true -> Icon(
                                        Icons.Default.Close,
                                        contentDescription = "Cancel download",
                                        tint = NetflixRed,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    isWaitingOrPaused -> Icon(
                                        Icons.Default.PlayArrow,
                                        contentDescription = "Resume download",
                                        tint = NetflixGold,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    downloadEntry?.state == MovieDownloadState.FAILED -> Icon(
                                        Icons.Default.Refresh,
                                        contentDescription = "Retry download",
                                        tint = NetflixRed,
                                        modifier = Modifier.size(15.dp),
                                    )
                                    else -> Icon(
                                        Icons.Outlined.Download,
                                        contentDescription = "Download",
                                        tint = Color.White,
                                        modifier = Modifier.size(15.dp),
                                    )
                                }
                                if (!showCastPill) {
                                    Text(
                                        text = when {
                                            downloaded -> "Remove"
                                            downloadEntry?.isActive == true -> "Cancel"
                                            isWaitingOrPaused -> "Resume"
                                            downloadEntry?.state == MovieDownloadState.FAILED -> "Retry"
                                            else -> "Download"
                                        },
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        color = when {
                                            downloaded -> NetflixMatchGreen
                                            isWaitingOrPaused -> NetflixGold
                                            downloadEntry?.isActive == true || downloadEntry?.state == MovieDownloadState.FAILED -> NetflixRed
                                            else -> Color.White
                                        },
                                    )
                                }
                            }
                        }

                        if (showDismissPill && onDeleteDownload != null) {
                            Surface(
                                onClick = onDeleteDownload,
                                shape = RoundedCornerShape(17.dp),
                                color = NetflixSurface,
                                border = BorderStroke(1.dp, NetflixBorder),
                                modifier = Modifier
                                    .size(34.dp)
                                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 17.dp),
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(Icons.Default.Close, contentDescription = "Dismiss download", tint = NetflixTextMuted, modifier = Modifier.size(15.dp))
                                }
                            }
                        }

                        if (showCastPill && onCast != null) {
                            Surface(
                                onClick = onCast,
                                shape = RoundedCornerShape(17.dp),
                                color = if (isActiveCast) NetflixRed.copy(alpha = 0.2f) else NetflixSurface,
                                border = BorderStroke(1.dp, if (isActiveCast) NetflixRed else NetflixBorder),
                                modifier = Modifier
                                    .weight(1f)
                                    .height(34.dp)
                                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 17.dp),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
                                ) {
                                    Icon(
                                        imageVector = if (isActiveCast) Icons.Default.CastConnected else Icons.Default.Cast,
                                        contentDescription = null,
                                        tint = if (isActiveCast) NetflixRed else Color.White,
                                        modifier = Modifier.size(13.dp),
                                    )
                                    Text(
                                        text = if (isActiveCast) "Casting" else "Cast",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        maxLines = 1,
                                        color = if (isActiveCast) NetflixRed else Color.White,
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Right Column: Title(s), Full Description(s), Storage & Live Download Bar (long-press card to mark watched!)
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isCombined) {
                    Text(
                        text = "Set $setNumber (${cardEpisodes.joinToString(", ") { "E${it.episode}" }})",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = NetflixRed,
                    )

                    cardEpisodes.forEachIndexed { idx, ep ->
                        if (idx > 0) {
                            HorizontalDivider(
                                color = NetflixBorder,
                                thickness = 0.75.dp,
                                modifier = Modifier.padding(vertical = 2.dp),
                            )
                        }
                        Text(
                            text = "${ep.episode}. ${ep.title}",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                            lineHeight = 18.sp,
                        )
                        ep.overview?.takeIf(String::isNotBlank)?.let {
                            Text(
                                text = it,
                                fontSize = 12.sp,
                                color = NetflixTextMuted,
                                lineHeight = 16.5.sp,
                                maxLines = 3,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                } else {
                    val singleEp = cardEpisodes.first()
                    if (inSetSeason) {
                        Text(
                            text = "Set $setNumber (E${singleEp.episode})",
                            fontSize = 11.5.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = NetflixRed,
                        )
                    }
                    Text(
                        text = "${singleEp.episode}. ${singleEp.title}",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                        lineHeight = 18.sp,
                    )

                    singleEp.overview?.takeIf(String::isNotBlank)?.let {
                        Text(
                            text = it,
                            fontSize = 12.sp,
                            color = NetflixTextMuted,
                            lineHeight = 16.5.sp,
                            maxLines = 4,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }

                val dlProgressText = when {
                    downloadEntry?.state == MovieDownloadState.QUEUED -> downloadEntry.message ?: "Queued for download"
                    downloadEntry?.state == MovieDownloadState.DOWNLOADING ->
                        downloadEntry.message ?: "Downloading ${((downloadEntry.progress?.fraction ?: 0f) * 100).toInt()}%"
                    downloadEntry?.state == MovieDownloadState.WAITING_FOR_NETWORK -> downloadEntry.message ?: "Waiting for internet…"
                    downloadEntry?.state == MovieDownloadState.WAITING_FOR_WIFI -> downloadEntry.message ?: "Waiting for Wi-Fi…"
                    downloadEntry?.state == MovieDownloadState.PAUSED -> downloadEntry.message ?: "Paused"
                    downloadEntry?.state == MovieDownloadState.FAILED -> downloadEntry.message ?: "Download failed"
                    else -> null
                }
                val sizeText = if (downloaded) {
                    downloadEntry?.progress?.total?.takeIf { it > 0L }?.let {
                        android.text.format.Formatter.formatFileSize(context, it)
                    }
                } else null
                val displayPrimary = cardEpisodes.first()
                val statusText = when {
                    dlProgressText != null -> dlProgressText
                    !displayPrimary.available && !downloaded -> "Airs " + displayPrimary.releasedAt?.toString()?.take(10).orEmpty()
                    else -> buildList {
                        displayPrimary.rating?.takeIf { it > 0 }?.let { add(String.format(Locale.US, "★ %.1f", it)) }
                        sizeText?.let(::add)
                    }.takeIf { it.isNotEmpty() }?.joinToString(" • ")
                }
                statusText?.let {
                    Text(
                        text = it,
                        fontSize = 11.sp,
                        color = when {
                            downloadEntry?.state == MovieDownloadState.FAILED -> Color(0xFFFF8A80)
                            dlProgressText != null -> NetflixRed
                            sizeText != null && displayPrimary.rating == null -> NetflixMatchGreen
                            else -> NetflixTextMuted
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (downloadEntry?.isActive == true) {
                    val frac = downloadEntry.progress?.fraction ?: 0f
                    if (frac > 0f) {
                        LinearProgressIndicator(
                            progress = { frac.coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = NetflixRed,
                            trackColor = NetflixBorder,
                        )
                    } else {
                        LinearProgressIndicator(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(3.dp)
                                .clip(RoundedCornerShape(2.dp)),
                            color = NetflixRed,
                            trackColor = NetflixBorder,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DownloadEpisodesDialog(
    available: Int,
    isSets: Boolean = false,
    close: () -> Unit,
    enqueue: (Int) -> Unit,
) {
    var count by remember { mutableStateOf("") }
    val custom = count.toIntOrNull()?.takeIf { it in 1..available }
    val unitPlural = if (isSets) "sets" else "episodes"
    val unitSingle = if (isSets) "set" else "episode"
    AlertDialog(
        onDismissRequest = close,
        containerColor = NetflixSurface,
        title = { Text(if (isSets) "Download Sets" else "Download Episodes", color = Color.White, fontWeight = FontWeight.ExtraBold) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text("$available unwatched $unitPlural ready to download", color = NetflixTextMuted, fontSize = 13.sp)
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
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
                    label = { Text("Or enter custom $unitSingle count") },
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
