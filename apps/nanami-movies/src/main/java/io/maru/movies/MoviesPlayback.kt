package io.maru.movies

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import android.util.Rational
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.extensions.StremioStreamResult
import io.maru.manime.extensions.SubtitleTrack
import io.maru.manime.player.LiveCueRecorder
import io.maru.manime.player.LocalNanamiPipController
import io.maru.manime.player.NanamiWatchLayout
import io.maru.manime.player.NanamiWatchWindowEffect
import io.maru.manime.player.SnippetExportState
import io.maru.manime.player.SnippetExporter
import io.maru.manime.player.SnippetRange
import io.maru.manime.player.WatchOrientationMode
import io.maru.manime.player.defaultSnippetRange
import io.maru.manime.player.setSnippetEndTo
import io.maru.manime.player.setSnippetStartTo
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberIsTheaterMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt

private const val AutoSourceLimit = 4

internal data class MoviePlaybackUi(
    val position: Long = 0,
    val duration: Long = 0,
    val buffered: Long = 0,
    val playing: Boolean = false,
    val ready: Boolean = false,
    val seekable: Boolean = false,
    val tracks: Tracks = Tracks.EMPTY,
)

internal data class MoviePlayerOptions(
    val speed: Float,
    val autoplay: Boolean,
    val persistentProgress: Boolean,
    val subtitleSize: Float,
    val subtitleBackground: Boolean,
    val fit: MovieVideoFit,
    val swipeGestures: Boolean,
    val autoSkipIntro: Boolean,
)

@OptIn(UnstableApi::class)
internal enum class MovieVideoFit(val label: String, val resizeMode: Int) {
    FIT("Fit", AspectRatioFrameLayout.RESIZE_MODE_FIT),
    CROP("Crop", AspectRatioFrameLayout.RESIZE_MODE_ZOOM),
    STRETCH("Stretch", AspectRatioFrameLayout.RESIZE_MODE_FILL),
}

private data class PlayerMedia(val uri: Uri, val factory: DataSource.Factory, val torrent: Boolean = false)

@Composable
internal fun MoviesPlayback(
    title: MovieTitle,
    episode: MovieEpisode?,
    startPosition: Long,
    onProgress: (position: Long, duration: Long, extraCoveredEpisodes: List<MovieEpisode>) -> Unit,
    onBack: () -> Unit,
    offlineFile: File? = null,
    preferredQuality: String = "1080p",
    catalog: MoviesCatalog? = null,
    saved: Boolean = false,
    onToggleSaved: (() -> Unit)? = null,
    isMinimized: Boolean = false,
    onMinimizedChange: (Boolean) -> Unit = {},
    bottomNavClearance: Dp = 12.dp,
    onOpenTitleDetail: ((MovieTitle) -> Unit)? = null,
    onTitleHydrated: ((MovieTitle) -> Unit)? = null,
    onDownloadInstead: ((MovieTitle, MovieEpisode?) -> Unit)? = null,
    watchedEpisodeKeys: Set<String> = emptySet(),
    downloadedKeys: Set<String> = emptySet(),
    onSelectEpisode: ((MovieEpisode) -> Unit)? = null,
    onNextEpisode: (() -> Unit)? = null,
    onPreviousEpisode: (() -> Unit)? = null,
) {
    val activity = LocalContext.current.findMoviesActivity()
    val pipController = LocalNanamiPipController.current
    val isTv = rememberDeviceFormFactor() == NanamiDeviceFormFactor.TV
    val isLandscapeConfig = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var orientationMode by remember { mutableStateOf(WatchOrientationMode.AUTO) }
    var inPip by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    var isActivelyPlaying by remember { mutableStateOf(true) }

    val isFullscreen = isTv ||
        orientationMode == WatchOrientationMode.LOCKED_LANDSCAPE ||
        (orientationMode == WatchOrientationMode.AUTO && isLandscapeConfig)

    LaunchedEffect(isMinimized) {
        if (isMinimized) {
            orientationMode = WatchOrientationMode.AUTO
        }
    }

    DisposableEffect(activity) {
        val component = activity as? ComponentActivity
        val pipEvents = Consumer<PictureInPictureModeChangedInfo> { info ->
            inPip = info.isInPictureInPictureMode
        }
        component?.addOnPictureInPictureModeChangedListener(pipEvents)
        onDispose {
            component?.removeOnPictureInPictureModeChangedListener(pipEvents)
            pipController?.clear(activity)
        }
    }

    NanamiWatchWindowEffect(
        activity = activity,
        isTv = isTv,
        isInPip = inPip,
        isMinimized = isMinimized,
        isFullscreen = isFullscreen,
        orientationMode = orientationMode,
        keepScreenOn = !isMinimized || isActivelyPlaying,
    )

    val requestFullscreen: (Boolean) -> Unit = { enter ->
        if (!isTv) {
            if (enter) {
                onMinimizedChange(false)
                orientationMode = WatchOrientationMode.LOCKED_LANDSCAPE
            } else {
                orientationMode = WatchOrientationMode.LOCKED_PORTRAIT
            }
        }
    }

    val streamKey = movieStreamId(title, episode)
    key(streamKey) {
        MoviePlaybackSession(
            title = title,
            episode = episode,
            startPosition = startPosition,
            onProgress = onProgress,
            onBack = onBack,
            offlineFile = offlineFile,
            preferredQuality = preferredQuality,
            isTv = isTv,
            catalog = catalog,
            saved = saved,
            onToggleSaved = onToggleSaved,
            isMinimized = isMinimized,
            onMinimizedChange = onMinimizedChange,
            isFullscreen = isFullscreen,
            onRequestFullscreen = requestFullscreen,
            inPip = inPip,
            bottomNavClearance = bottomNavClearance,
            onPlayingStateChanged = { isActivelyPlaying = it },
            onOpenTitleDetail = onOpenTitleDetail,
            onTitleHydrated = onTitleHydrated,
            onDownloadInstead = onDownloadInstead,
            watchedEpisodeKeys = watchedEpisodeKeys,
            downloadedKeys = downloadedKeys,
            onSelectEpisode = onSelectEpisode,
            onNextEpisode = onNextEpisode,
            onPreviousEpisode = onPreviousEpisode,
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun MoviePlaybackSession(
    title: MovieTitle,
    episode: MovieEpisode?,
    startPosition: Long,
    onProgress: (Long, Long, List<MovieEpisode>) -> Unit,
    onBack: () -> Unit,
    offlineFile: File?,
    preferredQuality: String,
    isTv: Boolean,
    catalog: MoviesCatalog?,
    saved: Boolean,
    onToggleSaved: (() -> Unit)?,
    isMinimized: Boolean,
    onMinimizedChange: (Boolean) -> Unit,
    isFullscreen: Boolean,
    onRequestFullscreen: (Boolean) -> Unit,
    inPip: Boolean,
    bottomNavClearance: Dp,
    onPlayingStateChanged: (Boolean) -> Unit,
    onOpenTitleDetail: ((MovieTitle) -> Unit)?,
    onTitleHydrated: ((MovieTitle) -> Unit)?,
    onDownloadInstead: ((MovieTitle, MovieEpisode?) -> Unit)?,
    watchedEpisodeKeys: Set<String>,
    downloadedKeys: Set<String>,
    onSelectEpisode: ((MovieEpisode) -> Unit)?,
    onNextEpisode: (() -> Unit)?,
    onPreviousEpisode: (() -> Unit)?,
) {
    val context = LocalContext.current
    val activity = context.findMoviesActivity()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val streamId = movieStreamId(title, episode)
    val itemDownloadKey = remember(title.imdbId, episode?.id) { downloadKey(title.imdbId, episode) }
    val advisory = remember(title) { deriveMovieAdvisory(title) }

    val progressState = remember(streamId) { mutableStateOf(onProgress) }
    val progressCallback by progressState
    SideEffect { progressState.value = onProgress }
    val preferences = remember(context) { context.getSharedPreferences("movies_player", Context.MODE_PRIVATE) }
    val sourceMemory = remember(context) { MovieSourceMemory(context) }
    val deviceAudio = remember(context) { context.getSystemService(AudioManager::class.java) }

    var options by remember {
        mutableStateOf(
            MoviePlayerOptions(
                speed = preferences.getFloat("speed", 1f).coerceIn(0.5f, 2f),
                autoplay = preferences.getBoolean("autoplay", true),
                persistentProgress = preferences.getBoolean("persistent_progress", false),
                subtitleSize = preferences.getFloat("subtitle_size", 1f).coerceIn(0.75f, 1.5f),
                subtitleBackground = preferences.getBoolean("subtitle_background", true),
                fit = MovieVideoFit.entries.firstOrNull { it.name == preferences.getString("video_fit", null) }
                    ?: if (preferences.getBoolean("fill_screen", false)) MovieVideoFit.CROP else MovieVideoFit.FIT,
                swipeGestures = preferences.getBoolean("swipe_gestures", true),
                autoSkipIntro = preferences.getBoolean("auto_skip_intro", false),
            )
        )
    }

    val initialSubsEnabled = remember(preferences) { preferences.getBoolean("subtitles_enabled", false) }

    val player = remember(streamId) {
        val renderers = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context, renderers).build().apply {
            setAudioAttributes(audioAttrs, true)
            setHandleAudioBecomingNoisy(true)
            setPlaybackSpeed(options.speed)
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !initialSubsEnabled)
                .build()
        }
    }

    var activeOfflineFile by remember(streamId, offlineFile) { mutableStateOf(offlineFile?.takeIf { it.isFile }) }
    var useOffline by remember(streamId, offlineFile) { mutableStateOf(offlineFile?.isFile == true) }
    var sources by remember(streamId) { mutableStateOf<List<StremioStreamResult>?>(null) }
    var selected by remember(streamId) { mutableStateOf<StremioStreamResult?>(null) }
    val attempted = remember(streamId) { mutableSetOf<StremioStreamResult>() }
    var lookupError by remember(streamId) { mutableStateOf(false) }
    var lookupAttempt by remember(streamId) { mutableIntStateOf(0) }
    var completedLookup by remember(streamId) { mutableIntStateOf(-1) }
    var sourceAttempt by remember(streamId) { mutableIntStateOf(0) }
    var activeMedia by remember(streamId) { mutableStateOf<PlayerMedia?>(null) }
    var resumePosition by remember(streamId) { mutableLongStateOf(startPosition.coerceAtLeast(0)) }
    var status by remember(streamId) { mutableStateOf("Finding fastest video source…") }
    var prebufferPercent by remember(streamId) { mutableIntStateOf(0) }
    var failure by remember(streamId) { mutableStateOf<String?>(null) }
    var ui by remember(streamId) { mutableStateOf(MoviePlaybackUi(position = startPosition.coerceAtLeast(0))) }
    var ended by remember(streamId) { mutableStateOf(false) }
    var nextCountdown by remember(streamId) { mutableStateOf<Int?>(null) }
    var playIntent by remember(streamId) { mutableStateOf(true) }
    var isFastHold by remember(streamId) { mutableStateOf(false) }
    var showSettingsSheet by remember(streamId) { mutableStateOf(false) }
    var showVideoSourcesFirst by remember(streamId) { mutableStateOf(false) }
    var controls by remember(streamId) { mutableStateOf(true) }
    var isScrubbing by remember(streamId) { mutableStateOf(false) }
    var controlPulse by remember(streamId) { mutableIntStateOf(0) }
    var locked by remember(streamId) { mutableStateOf(false) }
    var videoBoundsRect by remember { mutableStateOf<Rect?>(null) }
    var videoAspectRatio by remember(streamId) { mutableStateOf(Rational(16, 9)) }
    var wasInPip by remember { mutableStateOf(false) }
    val pipController = LocalNanamiPipController.current
    val supportsPip = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
    var subtitleOptions by remember(streamId) { mutableStateOf<List<SubtitleTrack>?>(null) }
    var offlineSubtitleTracks by remember(streamId, activeOfflineFile) { mutableStateOf<List<SubtitleTrack>>(emptyList()) }
    var segmentOptions by remember(streamId) { mutableStateOf(emptyList<MovieSegment>()) }
    var autoSkipped by remember(streamId) { mutableStateOf(false) }
    var externalSubtitle by remember(streamId) { mutableStateOf<SubtitleTrack?>(null) }
    var ensureTextOverride by remember(streamId) { mutableStateOf<String?>(null) }
    val liveCueRecorder = remember(streamId) { LiveCueRecorder() }
    var showOpeningAdvisory by remember(streamId) { mutableStateOf(false) }
    var advisoryShownForStream by remember(streamId) { mutableStateOf(false) }
    var hasRenderedFrame by remember(streamId) { mutableStateOf(false) }
    var isBufferingMidPlay by remember(streamId) { mutableStateOf(false) }
    var showRebuffering by remember(streamId) { mutableStateOf(false) }

    // Docked Clip Studio State (works over live ExoPlayer in BOTH Portrait & Fullscreen!)
    var showClipStudio by remember(streamId) { mutableStateOf(false) }
    var clipRange by remember(streamId) { mutableStateOf(SnippetRange(0L, 15_000L)) }
    var clipPreviewPlaying by remember(streamId) { mutableStateOf(false) }
    var clipControlsCollapsed by remember(streamId) { mutableStateOf(false) }
    var clipBurnSubtitles by remember(streamId) { mutableStateOf(true) }
    var clipExportState by remember(streamId) { mutableStateOf<SnippetExportState>(SnippetExportState.Idle) }
    var clipExportJob by remember(streamId) { mutableStateOf<Job?>(null) }
    var pendingClipSeekMs by remember(streamId) { mutableStateOf<Long?>(null) }
    var wasPlayingBeforeClip by remember(streamId) { mutableStateOf(false) }
    val snippetExporter = remember(context) { SnippetExporter(context.applicationContext) }

    // Wave 3 Slow-Buffering Telemetry & "Download Instead" State
    var liveSpeedKbps by remember(streamId) { mutableIntStateOf(0) }
    var livePeers by remember(streamId) { mutableIntStateOf(0) }
    var prebufferStartElapsed by remember(streamId, selected, sourceAttempt) { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var midBufferStartElapsed by remember(streamId) { mutableLongStateOf(0L) }
    val stallTimestamps = remember(streamId) { mutableStateListOf<Long>() }
    var slowBufferReason by remember(streamId) { mutableStateOf<String?>(null) }
    var slowBufferDismissed by remember(streamId) { mutableStateOf(false) }

    val vaultItems by MoviesDownloadVault.items.collectAsState()
    val currentDownloadEntry = remember(vaultItems, itemDownloadKey) {
        vaultItems.firstOrNull { it.key == itemDownloadKey }
    }
    val completedOfflineNow = remember(currentDownloadEntry, context) {
        currentDownloadEntry?.takeIf { it.state == MovieDownloadState.COMPLETE }
            ?.let { MoviesDownloadVault.completedFile(context, it) }
    }
    LaunchedEffect(completedOfflineNow) {
        if (completedOfflineNow != null) {
            activeOfflineFile = completedOfflineNow
        }
    }

    val seasonEpisodes = remember(title.episodes, episode?.season) {
        if (episode == null) emptyList() else title.episodes.filter { it.season == episode.season }
    }
    val seasonEpisodeByNum = remember(seasonEpisodes) {
        seasonEpisodes.associateBy { it.episode }
    }
    val pairingVersion by MoviesSeasonPairingResolver.version.collectAsState()
    LaunchedEffect(title.imdbId, episode?.season, seasonEpisodes.size) {
        val seasonNum = episode?.season ?: return@LaunchedEffect
        if (title.kind != MovieKind.SERIES || seasonNum <= 0 || seasonEpisodes.size < 2) return@LaunchedEffect
        if (MoviesSeasonPairingResolver.cachedCoverages(title.imdbId, seasonNum) == null) {
            MoviesSeasonPairingResolver.resolve(
                title = title,
                season = seasonNum,
                seasonEpisodes = seasonEpisodes,
                context = context,
                onUpdate = {},
            )
        }
    }
    val cachedSeasonGroups = remember(title.imdbId, episode?.season, seasonEpisodes, pairingVersion) {
        if (episode == null) emptyList()
        else MoviesSeasonPairingResolver.cachedGroups(title.imdbId, episode.season, seasonEpisodes)
    }
    val activeCoverage = remember(useOffline, selected, sources, title.imdbId, episode, seasonEpisodes, pairingVersion) {
        if (episode == null) null
        else if (useOffline) {
            MoviesDownloadVault.downloadCoverage(title, episode)
                ?: MoviesSeasonPairingResolver.cachedCoverageForAnchor(title.imdbId, episode.season, episode.episode)
        } else {
            val raw = detectMultiEpisodeCoverage(selected, episode, seasonEpisodes)
            when {
                raw == null -> {
                    val singleRemap = sources?.let { detectSingleSlotRemap(it, episode, seasonEpisodes) }
                        ?: MoviesSeasonPairingResolver.cachedCoverageForAnchor(title.imdbId, episode.season, episode.episode)
                    singleRemap?.takeIf { it.isRemapped }
                }
                !raw.segmentLabel.isNullOrBlank() -> raw
                else -> {
                    val fromCached = MoviesSeasonPairingResolver.cachedCoverageForFile(
                        title.imdbId,
                        episode.season,
                        raw.fileEpisodes,
                    )
                    if (fromCached != null && !fromCached.segmentLabel.isNullOrBlank()) {
                        fromCached
                    } else {
                        sources?.let { list ->
                            list.take(12).firstNotNullOfOrNull { alt ->
                                detectMultiEpisodeCoverage(alt, episode, seasonEpisodes)?.takeIf {
                                    !it.segmentLabel.isNullOrBlank() && it.fileEpisodes == raw.fileEpisodes
                                }
                            }
                        } ?: raw
                    }
                }
            }
        }
    }
    val latestCoverage by rememberUpdatedState(activeCoverage)
    val latestSeasonByNum by rememberUpdatedState(seasonEpisodeByNum)

    val smartNextEpisode = remember(title.episodes, episode, activeCoverage, cachedSeasonGroups) {
        resolveNextEpisodeSkippingCoverage(title.episodes, episode, activeCoverage, cachedSeasonGroups)
    }
    val smartPreviousEpisode = remember(title.episodes, episode, activeCoverage, cachedSeasonGroups) {
        resolvePreviousEpisodeSkippingCoverage(title.episodes, episode, activeCoverage, cachedSeasonGroups)
    }
    val effectiveNextEpisodeAction: (() -> Unit)? = when {
        smartNextEpisode != null && onSelectEpisode != null -> { { onSelectEpisode(smartNextEpisode) } }
        activeCoverage != null && activeCoverage.isMultiEpisode && title.episodes.isNotEmpty() -> null
        else -> onNextEpisode
    }
    val effectivePrevEpisodeAction: (() -> Unit)? = when {
        smartPreviousEpisode != null && onSelectEpisode != null -> { { onSelectEpisode(smartPreviousEpisode) } }
        activeCoverage != null && activeCoverage.isMultiEpisode && title.episodes.isNotEmpty() -> null
        else -> onPreviousEpisode
    }
    val activeSetNumber = remember(title.imdbId, episode, seasonEpisodes, activeCoverage, pairingVersion) {
        if (episode == null) null
        else MoviesSeasonPairingResolver.setNumberForAnchor(title.imdbId, episode.season, episode.episode, seasonEpisodes)
    }
    val nextEpisodeLabel = remember(smartNextEpisode, title.imdbId, seasonEpisodes, pairingVersion) {
        smartNextEpisode?.let { ep ->
            val cachedCov = MoviesSeasonPairingResolver.cachedCoverageForAnchor(title.imdbId, ep.season, ep.episode)
            val nextSetNum = MoviesSeasonPairingResolver.setNumberForAnchor(title.imdbId, ep.season, ep.episode, seasonEpisodes)
            if (cachedCov != null && cachedCov.isRemapped) {
                "Next: ${cachedCov.combinedTitleLabel(nextSetNum)}"
            } else if (nextSetNum != null) {
                "Next: Set $nextSetNum · ${ep.title}"
            } else {
                val name = ep.title.takeIf { it.isNotBlank() && !it.equals("Episode ${ep.episode}", true) }
                if (name != null) "Next: S${ep.season}:E${ep.episode} · $name" else "Next: S${ep.season}:E${ep.episode}"
            }
        }
    }
    val nextCallback by rememberUpdatedState(effectiveNextEpisodeAction)
    val prevCallback by rememberUpdatedState(effectivePrevEpisodeAction)

    fun resetControls() {
        controls = true
        controlPulse++
    }

    fun setOptions(value: MoviePlayerOptions) {
        options = value
        preferences.edit()
            .putFloat("speed", value.speed)
            .putBoolean("autoplay", value.autoplay)
            .putBoolean("persistent_progress", value.persistentProgress)
            .putFloat("subtitle_size", value.subtitleSize)
            .putBoolean("subtitle_background", value.subtitleBackground)
            .putString("video_fit", value.fit.name)
            .putBoolean("swipe_gestures", value.swipeGestures)
            .putBoolean("auto_skip_intro", value.autoSkipIntro)
            .apply()
        if (!isFastHold) player.setPlaybackSpeed(value.speed)
    }

    LaunchedEffect(options.speed, isFastHold) {
        player.setPlaybackSpeed(if (isFastHold) 2.0f else options.speed)
    }

    fun captureProgress() {
        val stateReady = hasRenderedFrame || player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED
        val duration = player.duration
        if (stateReady && duration > 0 && (player.currentPosition > 0 || resumePosition == 0L)) {
            resumePosition = player.currentPosition.coerceIn(0, duration)
            val cov = latestCoverage
            val coveredEpisodes = if (cov != null && cov.isRemapped) {
                cov.episodes.map { num ->
                    latestSeasonByNum[num] ?: MovieEpisode(
                        id = "${title.imdbId}:${cov.season}:$num",
                        title = cov.parts.firstOrNull { it.episodeNumber == num }?.title ?: "Episode $num",
                        season = cov.season,
                        episode = num,
                    )
                }
            } else {
                emptyList()
            }
            progressCallback(resumePosition, duration, coveredEpisodes)
        }
    }

    fun chooseSource(source: StremioStreamResult) {
        captureProgress()
        sourceMemory.save(title, episode, source)
        attempted.clear()
        attempted.add(source)
        useOffline = false
        failure = null
        slowBufferReason = null
        slowBufferDismissed = false
        sourceAttempt++
        selected = source
        showSettingsSheet = false
        resetControls()
    }

    fun chooseInitial(available: List<StremioStreamResult>) {
        val source = sourceMemory.preferred(title, episode, available) ?: available.firstOrNull()
        if (source != null) attempted.add(source)
        selected = source
    }

    fun seekTo(position: Long, revealControls: Boolean = false) {
        val dur = ui.duration.takeIf { it > 0L } ?: player.duration.coerceAtLeast(0L)
        if (!ui.seekable && dur <= 0L) return
        val value = if (dur > 0L) position.coerceIn(0, dur) else position.coerceAtLeast(0L)
        player.seekTo(value)
        resumePosition = value
        ui = ui.copy(position = value)
        ended = false
        nextCountdown = null
        if (value < 15_000L) autoSkipped = false
        if (revealControls) resetControls()
    }

    fun selectTrack(type: Int, track: MovieTrack?) {
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
        builder.setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT && track == null)
        if (track != null) builder.setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.index))
        player.trackSelectionParameters = builder.build()
        if (type == C.TRACK_TYPE_TEXT) {
            preferences.edit().putBoolean("subtitles_enabled", track != null).apply()
            if (track == null || externalSubtitle != null) {
                externalSubtitle = null
                ensureTextOverride = null
            }
        }
    }

    fun selectExternal(track: SubtitleTrack) {
        captureProgress()
        preferences.edit().putBoolean("subtitles_enabled", true).apply()
        ensureTextOverride = track.url
        externalSubtitle = track
        if (player.currentTracks.groups.any { group ->
                group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any { group.getTrackFormat(it).id == track.url }
            }) {
            val candidate = movieTrackChoices(player.currentTracks, C.TRACK_TYPE_TEXT)
                .firstOrNull { it.group.getTrackFormat(it.index).id == track.url }
            if (candidate != null) {
                val builder = player.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(candidate.group.mediaTrackGroup, candidate.index))
                player.trackSelectionParameters = builder.build()
            }
            ensureTextOverride = null
        }
    }

    fun togglePlayPause(revealControls: Boolean = true) {
        playIntent = !player.playWhenReady || ended
        if (ended) {
            autoSkipped = false
            seekTo(0L, revealControls = false)
        }
        player.playWhenReady = playIntent
        if (revealControls) resetControls()
    }

    fun openClipStudio() {
        val dur = ui.duration.takeIf { it > 0L } ?: player.duration.coerceAtLeast(0L)
        if (isTv || dur <= 0L || activeMedia == null) return
        if (!isFullscreen) onRequestFullscreen(true)
        wasPlayingBeforeClip = player.playWhenReady
        player.pause()
        clipRange = defaultSnippetRange(ui.position, dur)
        clipPreviewPlaying = false
        clipControlsCollapsed = false
        clipExportState = SnippetExportState.Idle
        showSettingsSheet = false
        controls = false
        showClipStudio = true
    }

    fun closeClipStudio() {
        clipExportJob?.cancel()
        clipExportJob = null
        snippetExporter.cancel()
        clipPreviewPlaying = false
        showClipStudio = false
        if (wasPlayingBeforeClip && playIntent && !ended && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            player.play()
        }
        wasPlayingBeforeClip = false
        resetControls()
    }

    fun startClipExport() {
        val media = activeMedia ?: return
        if (clipExportJob?.isActive == true) return
        clipPreviewPlaying = false
        player.pause()
        val chosenRange = clipRange
        val includeSubs = clipBurnSubtitles
        val recordedCues = run {
            liveCueRecorder.flush(player.currentPosition.coerceAtLeast(0L))
            liveCueRecorder.snapshot()
        }
        val activeSub = externalSubtitle ?: offlineSubtitleTracks.firstOrNull() ?: selected?.subtitles?.firstOrNull {
            val scheme = Uri.parse(it.url).scheme
            scheme == "https" || scheme == "file"
        }
        val clipSubSizeKey = when {
            options.subtitleSize <= 0.85f -> "SMALL"
            options.subtitleSize >= 1.40f -> "EXTRA_LARGE"
            options.subtitleSize >= 1.20f -> "LARGE"
            else -> "MEDIUM"
        }
        val customName = buildMovieClipDisplayName(title, episode, activeSetNumber, chosenRange.startMs, chosenRange.endMs)
        clipExportJob = scope.launch {
            var relay: MoviesMediaRelay? = null
            try {
                clipExportState = SnippetExportState.Exporting(null, "Preparing MP4 clip…")
                val exportUri = if (media.uri.scheme == "nanami-torrent") {
                    MoviesMediaRelay.start(context, media.factory, media.uri, lan = false).also { relay = it }.let { Uri.parse(it.url) }
                } else media.uri
                clipExportState = snippetExporter.exportToGallery(
                    videoUri = exportUri,
                    mimeType = null,
                    headers = selected.takeUnless { useOffline }?.headers.orEmpty(),
                    animeTitle = title.title,
                    episodeNum = episode?.episode ?: 0,
                    range = chosenRange,
                    burnSubtitles = includeSubs,
                    externalSubtitleUrl = activeSub?.url,
                    fallbackSubtitleCues = recordedCues,
                    subtitleBlackFill = options.subtitleBackground,
                    subtitleSize = clipSubSizeKey,
                    albumSubdir = "Nanami Movies",
                    customDisplayName = customName,
                    onProgress = { clipExportState = it },
                )
            } catch (error: CancellationException) {
                clipExportState = SnippetExportState.Idle
                throw error
            } catch (error: Exception) {
                clipExportState = SnippetExportState.Error(error.message ?: "Couldn't export the clip.")
            } finally {
                relay?.close()
            }
        }
    }

    val clipStoragePerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startClipExport() else clipExportState = SnippetExportState.Error("Allow storage access to save clips to Gallery.")
    }

    // Throttled live frame seek while dragging clip trimmer handles
    LaunchedEffect(pendingClipSeekMs) {
        val target = pendingClipSeekMs ?: return@LaunchedEffect
        delay(55L)
        if (showClipStudio) {
            player.seekTo(target.coerceIn(0L, ui.duration.coerceAtLeast(1L)))
        }
    }

    // Clip Studio looping preview on the main ExoPlayer
    LaunchedEffect(showClipStudio, clipPreviewPlaying, clipRange) {
        if (!showClipStudio || !clipPreviewPlaying) {
            if (showClipStudio) player.pause()
            return@LaunchedEffect
        }
        player.seekTo(clipRange.startMs)
        player.play()
        while (showClipStudio && clipPreviewPlaying) {
            if (player.currentPosition >= clipRange.endMs) {
                player.seekTo(clipRange.startMs)
            }
            delay(80L)
        }
    }

    // 4-Second Opening Content Advisory when first frame renders
    LaunchedEffect(hasRenderedFrame) {
        if (hasRenderedFrame && !advisoryShownForStream) {
            advisoryShownForStream = true
            showOpeningAdvisory = true
            delay(4_200L)
            showOpeningAdvisory = false
        }
    }

    // Mid-playback rebuffering debounce + Wave 3 stall tracking
    LaunchedEffect(isBufferingMidPlay, hasRenderedFrame, useOffline) {
        showRebuffering = false
        if (isBufferingMidPlay && hasRenderedFrame) {
            val start = SystemClock.elapsedRealtime()
            midBufferStartElapsed = start
            delay(250L)
            showRebuffering = true
            if (!useOffline && !isTv) {
                // Watch for prolonged single stall (>= 8s)
                delay(7_750L)
                if (isBufferingMidPlay && midBufferStartElapsed == start && !slowBufferDismissed) {
                    slowBufferReason = "Playback stalled while buffering"
                }
            }
        } else {
            val startedAt = midBufferStartElapsed
            midBufferStartElapsed = 0L
            if (!useOffline && !isTv && startedAt > 0L) {
                val dur = SystemClock.elapsedRealtime() - startedAt
                if (dur >= 1_500L) {
                    val now = SystemClock.elapsedRealtime()
                    stallTimestamps.add(now)
                    stallTimestamps.removeAll { now - it > 75_000L }
                    if (stallTimestamps.size >= 3 && !slowBufferDismissed) {
                        slowBufferReason = "Repeated buffering detected"
                    }
                }
            }
        }
    }

    // Wave 3 Initial Prebuffer Slowness & Direct HTTP Startup Watchdog
    LaunchedEffect(streamId, hasRenderedFrame, useOffline, selected, sourceAttempt, failure, activeMedia) {
        if (hasRenderedFrame || useOffline || isTv || failure != null) return@LaunchedEffect
        if (selected == null && activeMedia == null) return@LaunchedEffect
        delay(11_000L)
        if (!hasRenderedFrame && failure == null && !slowBufferDismissed) {
            if (liveSpeedKbps < 300) {
                slowBufferReason = if (liveSpeedKbps > 0) "Buffering slowly" else "Source responding slowly"
            }
        }
        if (liveSpeedKbps >= 1024) {
            // Actively downloading fast (> 1 MB/s): give large MKV/4K prebuffers extra time before warning
            delay(17_000L)
            if (!hasRenderedFrame && failure == null && !slowBufferDismissed) {
                slowBufferReason = "Taking a while to start"
            }
        } else {
            delay(5_000L)
            if (!hasRenderedFrame && failure == null && !slowBufferDismissed) {
                slowBufferReason = if (liveSpeedKbps >= 1024) "Taking a while to start" else "Taking a while to buffer"
            }
        }
        // Direct HTTP startup timeout (30s total) so direct links never spin forever
        val mediaNow = activeMedia
        if (mediaNow != null && !mediaNow.torrent && !hasRenderedFrame && failure == null) {
            delay(14_000L)
            if (!hasRenderedFrame && failure == null) {
                failure = "Direct video stream timed out."
            }
        }
    }

    val isTheaterMode = rememberIsTheaterMode()
    val noMiniplayer = isTv || isTheaterMode

    BackHandler(!isMinimized && !inPip) {
        when {
            showClipStudio -> closeClipStudio()
            showSettingsSheet -> showSettingsSheet = false
            noMiniplayer && controls -> controls = false
            locked -> {
                locked = false
                resetControls()
            }
            !noMiniplayer && isFullscreen -> onRequestFullscreen(false)
            !noMiniplayer -> onMinimizedChange(true)
            else -> {
                captureProgress()
                player.pause()
                onBack()
            }
        }
    }

    LaunchedEffect(inPip) {
        if (inPip) {
            wasInPip = true
            showSettingsSheet = false
            if (showClipStudio) {
                clipPreviewPlaying = false
                showClipStudio = false
            }
            controls = false
        } else {
            resetControls()
        }
    }

    // Bind Activity-level media key bridge for earbuds/headset Play/Pause/Next/Prev even while minimized!
    val latestTogglePlayPause by rememberUpdatedState { togglePlayPause(revealControls = false) }
    val latestSeekTo by rememberUpdatedState { pos: Long -> seekTo(pos, revealControls = false) }
    val latestUiPosition by rememberUpdatedState(ui.position)
    DisposableEffect(streamId, player) {
        ActiveMoviesMediaKeyBridge.handler = { keyEvent ->
            when (keyEvent.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                    latestTogglePlayPause()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    if (!player.playWhenReady || ended) latestTogglePlayPause()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (player.playWhenReady) {
                        playIntent = false
                        player.pause()
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_STOP -> {
                    playIntent = false
                    player.pause()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    val cb = nextCallback
                    if (cb != null) {
                        captureProgress()
                        cb()
                        true
                    } else false
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    val cb = prevCallback
                    if (cb != null) {
                        captureProgress()
                        cb()
                        true
                    } else false
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    latestSeekTo(latestUiPosition + 10_000L)
                    true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    latestSeekTo(latestUiPosition - 10_000L)
                    true
                }
                else -> false
            }
        }
        onDispose {
            ActiveMoviesMediaKeyBridge.handler = null
        }
    }

    val latestExternalSub by rememberUpdatedState(externalSubtitle)
    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasRenderedFrame = true
                isBufferingMidPlay = false
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) {
                    val ratio = videoSize.width.toFloat() / videoSize.height.toFloat()
                    // Clamp to Android PiP supported aspect range (~0.42 to 2.39)
                    videoAspectRatio = when {
                        ratio < 0.45f -> Rational(9, 20)
                        ratio > 2.35f -> Rational(235, 100)
                        else -> Rational(videoSize.width, videoSize.height)
                    }
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!showClipStudio) {
                    playIntent = playWhenReady
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBufferingMidPlay = playbackState == Player.STATE_BUFFERING && hasRenderedFrame
                if (playbackState == Player.STATE_ENDED && !showClipStudio) {
                    captureProgress()
                    ended = true
                    resetControls()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w("MoviesPlayback", "Media3 playback failed: ${error.errorCodeName}")
                if (latestExternalSub != null) {
                    // External subtitle failure must NEVER crash the underlying video source!
                    externalSubtitle = null
                    ensureTextOverride = null
                    Toast.makeText(context, "Couldn't load external subtitle; continuing playback.", Toast.LENGTH_SHORT).show()
                } else {
                    failure = "This video source stopped playing."
                }
            }

            override fun onCues(cueGroup: CueGroup) {
                val text = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                liveCueRecorder.onCues(player.currentPosition.coerceAtLeast(0L), text)
            }
        }

        // ForwardingPlayer handles Bluetooth AVRCP Play-from-Ended and Next/Previous Episode cleanly!
        val sessionPlayer = object : ForwardingPlayer(player) {
            override fun getAvailableCommands(): Player.Commands {
                val base = super.getAvailableCommands().buildUpon()
                if (nextCallback != null) {
                    base.add(COMMAND_SEEK_TO_NEXT)
                    base.add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                }
                if (prevCallback != null) {
                    base.add(COMMAND_SEEK_TO_PREVIOUS)
                    base.add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
                return base.build()
            }

            override fun play() {
                if (playbackState == STATE_ENDED) {
                    ended = false
                    autoSkipped = false
                    nextCountdown = null
                    seekTo(0L)
                }
                playIntent = true
                super.play()
            }

            override fun setPlayWhenReady(playWhenReady: Boolean) {
                if (playWhenReady && playbackState == STATE_ENDED) {
                    ended = false
                    autoSkipped = false
                    nextCountdown = null
                    seekTo(0L)
                }
                playIntent = playWhenReady
                super.setPlayWhenReady(playWhenReady)
            }

            override fun seekToNext() {
                nextCallback?.let { captureProgress(); it() } ?: super.seekToNext()
            }

            override fun seekToNextMediaItem() {
                nextCallback?.let { captureProgress(); it() } ?: super.seekToNextMediaItem()
            }

            override fun seekToPrevious() {
                prevCallback?.let { captureProgress(); it() } ?: super.seekToPrevious()
            }

            override fun seekToPreviousMediaItem() {
                prevCallback?.let { captureProgress(); it() } ?: super.seekToPreviousMediaItem()
            }
        }

        val session = runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            MediaSession.Builder(context, sessionPlayer).setId(streamId).apply {
                if (intent != null) setSessionActivity(PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            }.build()
        }.getOrNull()
        val backgroundAvailable = session != null && MoviesPlaybackService.attach(context, session)
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && activity?.isInPictureInPictureMode != true) {
                captureProgress()
                if (wasInPip) {
                    wasInPip = false
                    player.pause()
                } else if (!backgroundAvailable || !player.isPlaying) {
                    player.pause()
                }
            } else if (event == Lifecycle.Event.ON_RESUME && activity?.isInPictureInPictureMode != true) {
                wasInPip = false
            }
        }
        player.addListener(listener)
        lifecycle.addObserver(lifecycleObserver)
        onDispose {
            clipExportJob?.cancel()
            snippetExporter.cancel()
            captureProgress()
            lifecycle.removeObserver(lifecycleObserver)
            player.removeListener(listener)
            if (session != null) {
                MoviesPlaybackService.detach(context, session)
                session.release()
            }
            player.release()
        }
    }

    LaunchedEffect(streamId, lookupAttempt, useOffline, preferredQuality) {
        if ((useOffline && lookupAttempt == 0) || completedLookup == lookupAttempt) return@LaunchedEffect
        lookupError = false
        sources = null
        try {
            val results = findMovieSources(title, episode, context, preferredQuality)
            sources = results
            completedLookup = lookupAttempt
            if (selected == null && !useOffline) chooseInitial(results)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            lookupError = true
        }
    }

    LaunchedEffect(showSettingsSheet, streamId, useOffline) {
        if (showSettingsSheet && subtitleOptions == null) {
            subtitleOptions = if (useOffline) emptyList() else findMovieSubtitles(title, episode)
        }
    }

    // Fetch IntroDB segments even for downloaded episodes (fails open silently offline!)
    LaunchedEffect(streamId) {
        if (segmentOptions.isEmpty()) segmentOptions = findMovieSegments(title, episode)
    }

    val activeSegment = if (ui.seekable) segmentOptions.firstOrNull { it.at(ui.position, ui.duration) } else null
    LaunchedEffect(activeSegment, options.autoSkipIntro, ui.playing) {
        if (activeSegment?.type == MovieSegmentType.INTRO && options.autoSkipIntro && ui.playing && !autoSkipped) {
            autoSkipped = true
            seekTo(activeSegment.end, revealControls = false)
        }
    }

    LaunchedEffect(streamId, selected, sourceAttempt, useOffline, activeOfflineFile) {
        activeMedia = null
        failure = null
        ended = false
        hasRenderedFrame = false
        isBufferingMidPlay = false
        prebufferPercent = 0
        liveSpeedKbps = 0
        livePeers = 0
        prebufferStartElapsed = SystemClock.elapsedRealtime()
        ui = MoviePlaybackUi(position = resumePosition)
        val source = selected
        val unitLabel = when {
            activeSetNumber != null -> "Set $activeSetNumber"
            episode != null -> "Episode ${episode.episode}"
            else -> "Movie"
        }
        val savedOffline = activeOfflineFile
        if (useOffline && savedOffline != null && savedOffline.isFile) {
            status = "Opening saved download…"
            offlineSubtitleTracks = withContext(Dispatchers.IO) {
                NanamiCastSubtitleHelper.loadOfflineVttFiles(savedOffline, context.cacheDir)
            }.map { SubtitleTrack(url = Uri.fromFile(it.file).toString(), language = it.language) }
            activeMedia = PlayerMedia(Uri.fromFile(savedOffline), DefaultDataSource.Factory(context))
            return@LaunchedEffect
        }
        if (source == null) return@LaunchedEffect
        val direct = source.httpUri()
        if (direct != null) {
            status = "Connecting to $unitLabel stream…"
            val factory = DefaultHttpDataSource.Factory().setDefaultRequestProperties(source.headers)
            activeMedia = PlayerMedia(direct, factory)
            return@LaunchedEffect
        }
        status = "Connecting to $unitLabel stream…"
        prebufferPercent = 5
        try {
            withMoviesTorrent(
                cacheDir = context.cacheDir,
                source = source,
                episode = episode,
                enforceTvBudget = isTv,
                onBufferProgress = { buf ->
                    val speedLabel = if (buf.speedKbps >= 1024) {
                        String.format(Locale.US, "%.1f MB/s", buf.speedKbps / 1024.0)
                    } else {
                        "${buf.speedKbps} KB/s"
                    }
                    withContext(Dispatchers.Main) {
                        prebufferPercent = buf.percent
                        liveSpeedKbps = buf.speedKbps
                        livePeers = buf.peers
                        status = if (buf.peers > 0 || buf.speedKbps > 0) {
                            "Buffering $unitLabel (${buf.percent}% • $speedLabel)"
                        } else {
                            "Connecting $unitLabel (${buf.percent}%)"
                        }
                    }
                },
                onLiveStats = { stats ->
                    withContext(Dispatchers.Main) {
                        liveSpeedKbps = stats.speedKbps
                        livePeers = stats.peers
                    }
                },
            ) { uri, factory ->
                withContext(Dispatchers.Main) {
                    prebufferPercent = 100
                    activeMedia = PlayerMedia(uri, factory, torrent = true)
                    awaitCancellation()
                }
            }
        } catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            failure = "This source took too long to respond."
        } catch (error: CancellationException) {
            throw error
        } catch (_: LinkageError) {
            failure = "Playback engine could not start on this device."
        } catch (_: Exception) {
            failure = "This source could not be opened."
        }
    }

    val nowPlayingTitle = remember(title, episode, activeCoverage, activeSetNumber) {
        when {
            activeCoverage != null && activeCoverage.isRemapped -> activeCoverage.combinedTitleLabel(activeSetNumber)
            episode != null && activeSetNumber != null -> "Set $activeSetNumber · ${episode.title}"
            episode != null -> "S${episode.season}:E${episode.episode} · ${episode.title}"
            else -> title.title
        }
    }

    LaunchedEffect(activeMedia, externalSubtitle) {
        player.stop()
        player.clearMediaItems()
        val media = activeMedia ?: return@LaunchedEffect
        val subText = if (episode != null) title.title else title.year
        val metaBuilder = MediaMetadata.Builder()
            .setTitle(nowPlayingTitle)
            .setDisplayTitle(nowPlayingTitle)
            .setArtist(subText)
            .setSubtitle(subText)
        (title.backdrop ?: title.poster)?.let { art ->
            runCatching { metaBuilder.setArtworkUri(Uri.parse(art)) }
        }
        val item = MediaItem.Builder()
            .setUri(media.uri)
            .setMediaId(streamId)
            .setMediaMetadata(metaBuilder.build())
            .build()
        val video = if (media.torrent) ProgressiveMediaSource.Factory(media.factory).createMediaSource(item)
        else DefaultMediaSourceFactory(context).setDataSourceFactory(media.factory).createMediaSource(item)
        val subtitle = externalSubtitle?.let { track ->
            val mime = when (track.url.substringBefore('?').substringBefore('#').substringAfterLast('.').lowercase(Locale.ROOT)) {
                "vtt" -> MimeTypes.TEXT_VTT
                "ssa", "ass" -> MimeTypes.TEXT_SSA
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            val spec = MediaItem.SubtitleConfiguration.Builder(Uri.parse(track.url))
                .setId(track.url)
                .setLabel(languageName(track.language))
                .setLanguage(track.language)
                .setMimeType(mime)
                .build()
            SingleSampleMediaSource.Factory(DefaultDataSource.Factory(context)).createMediaSource(spec, C.TIME_UNSET)
        }
        player.setMediaSource(if (subtitle == null) video else MergingMediaSource(video, subtitle), resumePosition)
        if (subtitle != null) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .build()
        }
        player.playWhenReady = playIntent && (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) || inPip)
        player.prepare()
    }

    LaunchedEffect(failure, sourceAttempt, useOffline) {
        val error = failure ?: return@LaunchedEffect
        if (useOffline || attempted.size >= AutoSourceLimit) return@LaunchedEffect
        val next = sources?.firstOrNull { it !in attempted } ?: return@LaunchedEffect
        captureProgress()
        status = "$error Trying next source…"
        delay(650)
        attempted.add(next)
        selected = next
        sourceAttempt++
    }

    // Efficient playback poller: avoids unnecessary recompositions when paused/minimized & throttles disk progress writes!
    LaunchedEffect(player) {
        var lastSavedAtMs = 0L
        while (true) {
            val duration = player.duration.coerceAtLeast(0)
            val tracks = player.currentTracks
            val pending = ensureTextOverride
            if (pending != null && player.playbackState == Player.STATE_READY) {
                val match = movieTrackChoices(tracks, C.TRACK_TYPE_TEXT)
                    .firstOrNull { it.group.getTrackFormat(it.index).id == pending }
                if (match != null) {
                    val builder = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                        .setOverrideForType(TrackSelectionOverride(match.group.mediaTrackGroup, match.index))
                    player.trackSelectionParameters = builder.build()
                    ensureTextOverride = null
                }
            }
            val nextUi = MoviePlaybackUi(
                position = if (duration > 0) player.currentPosition.coerceIn(0, duration) else resumePosition,
                duration = duration,
                buffered = player.bufferedPosition.coerceAtLeast(0),
                playing = player.isPlaying,
                ready = hasRenderedFrame || player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED,
                seekable = player.isCurrentMediaItemSeekable && duration > 0,
                tracks = tracks,
            )
            if (nextUi != ui) {
                ui = nextUi
            }
            val now = SystemClock.elapsedRealtime()
            if (player.isPlaying && now - lastSavedAtMs >= 5_000L) {
                lastSavedAtMs = now
                captureProgress()
            }
            val pollDelayMs = when {
                showClipStudio -> 100L
                player.isPlaying && !isMinimized -> 250L
                player.isPlaying -> 600L
                else -> 500L
            }
            delay(pollDelayMs)
        }
    }

    LaunchedEffect(ui.playing, controlPulse, controls, showSettingsSheet, showClipStudio, locked, isScrubbing) {
        if ((ui.playing || locked) && controls && !showSettingsSheet && !showClipStudio && !isScrubbing) {
            delay(4_000)
            controls = false
        }
    }

    LaunchedEffect(ended, options.autoplay, effectiveNextEpisodeAction != null) {
        if (!ended || !options.autoplay || nextCallback == null) return@LaunchedEffect
        for (seconds in 8 downTo 1) {
            nextCountdown = seconds
            delay(1_000)
            if (nextCountdown == null) return@LaunchedEffect
        }
        captureProgress()
        nextCallback?.invoke()
    }

    val canAutoFallback = !useOffline && attempted.size < AutoSourceLimit && sources.orEmpty().any { it !in attempted }
    val problem = when {
        lookupError && selected == null && !useOffline -> "Video sources could not be reached."
        !useOffline && selected == null && sources?.isEmpty() == true -> "No playable sources found for this title."
        !canAutoFallback -> failure
        else -> null
    }
    val loading = when {
        problem != null -> null
        failure != null && canAutoFallback -> "Trying another source…"
        !useOffline && sources == null && selected == null -> "Finding fastest video source…"
        !hasRenderedFrame -> status
        else -> null
    }

    // Compose Wave 3 Slow-Buffering UI State
    val slowBufferUi = remember(
        useOffline,
        isTv,
        slowBufferReason,
        slowBufferDismissed,
        liveSpeedKbps,
        currentDownloadEntry,
        completedOfflineNow,
    ) {
        val isDownloadingNow = currentDownloadEntry != null && currentDownloadEntry.isInProgressOrWaiting
        val isOfflineReady = !useOffline && completedOfflineNow != null
        val speedText = if (liveSpeedKbps in 1..1023) "$liveSpeedKbps KB/s" else null
        val showBanner = !useOffline && !slowBufferDismissed && (slowBufferReason != null || isDownloadingNow || isOfflineReady)
        MovieSlowBufferUi(
            visible = showBanner,
            reasonLabel = slowBufferReason.orEmpty(),
            speedLabel = speedText,
            isDownloading = isDownloadingNow,
            downloadPercent = currentDownloadEntry?.progress?.fraction?.times(100f)?.roundToInt()?.coerceIn(0, 99),
            downloadStatusText = currentDownloadEntry?.message,
            isOfflineReady = isOfflineReady,
        )
    }

    val triggerDownloadInstead: (() -> Unit)? = if (!isTv && onDownloadInstead != null) {
        {
            captureProgress()
            // Pause live torrent stream so the offline download doesn't fight for bandwidth
            if (activeMedia?.torrent == true && player.playWhenReady) {
                playIntent = false
                player.pause()
            }
            onDownloadInstead(title, episode)
        }
    } else null

    val switchToOfflineCopy: (() -> Unit)? = completedOfflineNow?.let { readyFile ->
        {
            captureProgress()
            activeOfflineFile = readyFile
            useOffline = true
            failure = null
            slowBufferReason = null
            slowBufferDismissed = true
            playIntent = true
        }
    }

    val sourceBadgeLabel = remember(useOffline, selected, sources, options.speed) {
        val base = if (useOffline) {
            "Downloaded"
        } else if (selected == null) {
            "Sources"
        } else {
            val idx = sources?.indexOf(selected)?.takeIf { it >= 0 }?.plus(1)
            val qual = selected?.movieQuality()
            when {
                idx != null && qual != null -> "Source $idx • $qual"
                idx != null -> "Source $idx"
                qual != null -> qual
                else -> "Sources"
            }
        }
        if (kotlin.math.abs(options.speed - 1f) >= 0.03f) {
            "$base • ${options.speed.toString().removeSuffix(".0")}×"
        } else {
            base
        }
    }

    val playerRootFocus = remember { FocusRequester() }
    LaunchedEffect(controls, showSettingsSheet, showClipStudio, problem, isMinimized) {
        if (!isMinimized && !controls && !showSettingsSheet && !showClipStudio && problem == null) {
            runCatching { playerRootFocus.requestFocus() }
        }
    }

    val isCurrentlyPlaying = playIntent && !ended && (ui.playing || player.playWhenReady)
    LaunchedEffect(isCurrentlyPlaying) {
        onPlayingStateChanged(isCurrentlyPlaying)
    }

    LaunchedEffect(
        pipController,
        isTv,
        supportsPip,
        isCurrentlyPlaying,
        hasRenderedFrame,
        isMinimized,
        showClipStudio,
        problem,
        videoBoundsRect,
        videoAspectRatio,
    ) {
        pipController?.onTogglePlayPause = { latestTogglePlayPause() }
        pipController?.onSeekDelta = { delta -> latestSeekTo(latestUiPosition + delta) }
        pipController?.updateState(
            activity = activity,
            eligible = !isTv && supportsPip && hasRenderedFrame && !isMinimized && !showClipStudio && isCurrentlyPlaying && problem == null,
            playing = isCurrentlyPlaying,
            sourceRect = videoBoundsRect,
            aspectRatio = videoAspectRatio,
        )
    }

    val enterPipNow: (() -> Unit)? = if (!isTv && supportsPip && activity != null) {
        {
            if (pipController != null) {
                pipController.enterPipNow(activity)
            } else {
                runCatching {
                    activity.enterPictureInPictureMode(
                        PictureInPictureParams.Builder().setAspectRatio(videoAspectRatio).build(),
                    )
                }
            }
        }
    } else null

    val miniSubtitle = remember(episode, title, activeCoverage, activeSetNumber) {
        if (activeCoverage != null && activeCoverage.isRemapped) {
            activeCoverage.combinedTitleLabel(activeSetNumber)
        } else if (episode != null && activeSetNumber != null) {
            val epName = episode.title.takeIf { it.isNotBlank() && !it.equals("Episode ${episode.episode}", true) }
            if (epName != null) "Set $activeSetNumber · $epName" else "Set $activeSetNumber"
        } else if (episode != null) {
            val epName = episode.title.takeIf { it.isNotBlank() && !it.equals("Episode ${episode.episode}", true) }
            if (epName != null) "S${episode.season}:E${episode.episode} · $epName"
            else "S${episode.season}:E${episode.episode}"
        } else {
            title.year?.takeIf(String::isNotBlank) ?: "Movie"
        }
    }
    val latestUiDuration by rememberUpdatedState(ui.duration)

    NanamiWatchLayout(
        isTv = isTv,
        isInPip = inPip,
        isMinimized = if (noMiniplayer) false else isMinimized,
        onMinimizedChange = { mini ->
            if (mini) controls = false
            if (noMiniplayer && mini) {
                captureProgress()
                player.pause()
                onBack()
            } else {
                onMinimizedChange(mini)
            }
        },
        isFullscreen = isFullscreen,
        onRequestFullscreen = onRequestFullscreen,
        canDragMinimize = !noMiniplayer && !locked && !showSettingsSheet && !showClipStudio && !isScrubbing,
        bottomNavClearance = bottomNavClearance,
        accentColor = NetflixRed,
        backgroundColor = NetflixBlack,
        surfaceColor = NetflixSurface,
        borderColor = NetflixBorder,
        mutedTextColor = NetflixTextMuted,
        title = title.title,
        subtitle = miniSubtitle,
        isPlaying = ui.playing,
        isBuffering = problem == null && (loading != null || showRebuffering),
        progressFractionProvider = {
            val dur = latestUiDuration
            if (dur > 0L) (latestUiPosition.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
        },
        onTogglePlayPause = { togglePlayPause(revealControls = false) },
        onClose = {
            captureProgress()
            player.pause()
            onBack()
        },
        onVideoBoundsChanged = { videoBoundsRect = it },
        videoContent = { isMini, isCompactPortrait ->
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .then(
                        if (!isMini) {
                            Modifier
                                .focusRequester(playerRootFocus)
                                .focusable()
                                .onPreviewKeyEvent { keyEvent ->
                                    val native = keyEvent.nativeKeyEvent
                                    if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                                    when (native.keyCode) {
                                        KeyEvent.KEYCODE_SPACE -> {
                                            togglePlayPause(revealControls = true)
                                            true
                                        }
                                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                                            if (isTv && !controls && !showSettingsSheet && ui.seekable) {
                                                seekTo(ui.position - 10_000L, revealControls = false)
                                                true
                                            } else {
                                                if (controls) resetControls()
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                            if (isTv && !controls && !showSettingsSheet && ui.seekable) {
                                                seekTo(ui.position + 10_000L, revealControls = false)
                                                true
                                            } else {
                                                if (controls) resetControls()
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                                            if (isTv && !controls && !showSettingsSheet) {
                                                resetControls()
                                                true
                                            } else {
                                                if (controls) resetControls()
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                            if (isTv && !controls && !showSettingsSheet) {
                                                togglePlayPause(revealControls = true)
                                                true
                                            } else {
                                                if (controls) resetControls()
                                                false
                                            }
                                        }
                                        else -> false
                                    }
                                }
                        } else Modifier
                    ),
            ) {
                val appliedSubStyle = remember(streamId) { mutableStateOf<Triple<Boolean, Float, Float>?>(null) }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(R.layout.nanami_player_view, null) as PlayerView).apply {
                            useController = false
                            this.player = player
                        }
                    },
                    update = { view ->
                        if (view.player !== player) view.player = player
                        val targetResize = if (isMini) AspectRatioFrameLayout.RESIZE_MODE_FIT else options.fit.resizeMode
                        if (view.resizeMode != targetResize) view.resizeMode = targetResize
                        view.subtitleView?.let { subView ->
                            val targetVis = if (isMini) View.GONE else View.VISIBLE
                            if (subView.visibility != targetVis) subView.visibility = targetVis
                            val padFrac = if (controls && isFullscreen && !isCompactPortrait && !showClipStudio) 0.14f else 0.06f
                            val desiredStyle = Triple(options.subtitleBackground, options.subtitleSize, padFrac)
                            if (appliedSubStyle.value != desiredStyle) {
                                appliedSubStyle.value = desiredStyle
                                subView.setApplyEmbeddedStyles(!options.subtitleBackground)
                                subView.setApplyEmbeddedFontSizes(false)
                                subView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * options.subtitleSize)
                                subView.setBottomPaddingFraction(padFrac)
                                subView.setStyle(
                                    CaptionStyleCompat(
                                        android.graphics.Color.WHITE,
                                        if (options.subtitleBackground) 0xBE000000.toInt() else android.graphics.Color.TRANSPARENT,
                                        android.graphics.Color.TRANSPARENT,
                                        CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                                        android.graphics.Color.BLACK,
                                        null,
                                    )
                                )
                            }
                        }
                    },
                )

                val chromeBackAction: () -> Unit = when {
                    isCompactPortrait && !noMiniplayer -> { { onMinimizedChange(true) } }
                    !noMiniplayer && isFullscreen -> { { onRequestFullscreen(false) } }
                    else -> {
                        {
                            captureProgress()
                            player.pause()
                            onBack()
                        }
                    }
                }

                MoviePlayerChrome(
                    title = title,
                    episode = episode,
                    ui = ui,
                    sourceBadgeLabel = sourceBadgeLabel,
                    advisory = advisory,
                    showOpeningAdvisory = !isMini && !showClipStudio && showOpeningAdvisory && !showSettingsSheet,
                    segments = segmentOptions,
                    loading = loading,
                    loadingProgressPercent = if (loading != null && !hasRenderedFrame) prebufferPercent else 0,
                    rebuffering = showRebuffering,
                    problem = problem,
                    controls = !isMini && controls && !inPip && !showSettingsSheet && !showClipStudio,
                    locked = !isMini && locked && !inPip && !showClipStudio,
                    hideChrome = inPip || isMini || showClipStudio,
                    persistentProgress = options.persistentProgress && !showSettingsSheet && !showClipStudio,
                    swipeGestures = options.swipeGestures && !showSettingsSheet && !showClipStudio && !isCompactPortrait,
                    skipSegment = activeSegment.takeUnless { showSettingsSheet || showClipStudio || isMini },
                    nextCountdown = nextCountdown.takeUnless { showSettingsSheet || showClipStudio || isMini },
                    isTv = isTv,
                    slowBufferUi = slowBufferUi,
                    onDownloadInstead = triggerDownloadInstead,
                    onPlayOffline = switchToOfflineCopy,
                    onDismissSlowBuffer = { slowBufferDismissed = true },
                    onFastSpeedHold = { holding -> isFastHold = holding },
                    onPinchFitMode = { fit -> setOptions(options.copy(fit = fit)) },
                    onScrubChange = { active ->
                        isScrubbing = active
                        if (active) resetControls()
                    },
                    onCancelNext = { nextCountdown = null },
                    onSkipSegment = { segment -> seekTo(minOf(segment.end, ui.duration), revealControls = false) },
                    onSkip85 = { seekTo(ui.position + 85_000L, revealControls = false) },
                    onOpenClipStudio = if (!isTv && activeMedia != null) ::openClipStudio else null,
                    onToggleControls = { if (controls) controls = false else resetControls() },
                    onBack = chromeBackAction,
                    onSettings = {
                        showVideoSourcesFirst = !hasRenderedFrame || loading != null || problem != null
                        showSettingsSheet = true
                    },
                    onSources = {
                        showVideoSourcesFirst = true
                        showSettingsSheet = true
                    },
                    onLock = if (isTv || isCompactPortrait) null else ({ locked = !locked; resetControls() }),
                    onPip = if (ui.ready && hasRenderedFrame) enterPipNow else null,
                    onTogglePlayback = { togglePlayPause(revealControls = !isCompactPortrait) },
                    onSeek = { pos -> seekTo(pos, revealControls = false) },
                    onPreviousEpisode = effectivePrevEpisodeAction?.let { { captureProgress(); it() } },
                    onNextEpisode = effectiveNextEpisodeAction?.let { { captureProgress(); it() } },
                    readBrightness = { currentBrightness(activity) },
                    setBrightness = { value ->
                        activity?.window?.let { window ->
                            window.attributes = window.attributes.apply { screenBrightness = value.coerceIn(0.03f, 1f) }
                        }
                    },
                    readVolume = {
                        deviceAudio?.let {
                            it.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() /
                                it.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                        } ?: 0.5f
                    },
                    setVolume = { value ->
                        deviceAudio?.let {
                            runCatching {
                                it.setStreamVolume(
                                    AudioManager.STREAM_MUSIC,
                                    (value * it.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt(),
                                    0,
                                )
                            }
                        }
                    },
                    onRetry = {
                        failure = null
                        slowBufferReason = null
                        if (useOffline) {
                            useOffline = false
                            if (selected == null) sources?.let(::chooseInitial)
                        } else if (selected != null && !lookupError) {
                            val source = selected
                            attempted.clear()
                            if (source != null) attempted.add(source)
                            sourceAttempt++
                        } else lookupAttempt++
                    },
                    retryLabel = if (useOffline) "Try Streaming Instead" else "Try Again",
                    compact = isCompactPortrait,
                    isFullscreen = isFullscreen,
                    onToggleFullscreen = if (!isTv) { { onRequestFullscreen(!isFullscreen) } } else null,
                    multiEpisodeCoverage = activeCoverage,
                    setNumber = activeSetNumber,
                    nextEpisodeLabel = nextEpisodeLabel,
                )
            }
        },
        portraitInfoContent = {
            MoviesWatchInfoSheet(
                title = title,
                episode = episode,
                catalog = catalog,
                sourceBadgeLabel = sourceBadgeLabel,
                ui = ui,
                segments = segmentOptions,
                skipSegment = activeSegment.takeUnless { showSettingsSheet || showClipStudio || isMinimized || loading != null || problem != null },
                nextCountdown = nextCountdown.takeUnless { showSettingsSheet || showClipStudio || isMinimized },
                isSaved = saved,
                onToggleSaved = onToggleSaved,
                hasPrevEpisode = effectivePrevEpisodeAction != null,
                hasNextEpisode = effectiveNextEpisodeAction != null,
                onScrub = { active -> isScrubbing = active },
                onSeek = { pos -> seekTo(pos, revealControls = false) },
                onTogglePlayback = { togglePlayPause(revealControls = false) },
                onSkipSegment = { segment -> seekTo(minOf(segment.end, ui.duration), revealControls = false) },
                onSkip85 = { seekTo(ui.position + 85_000L, revealControls = false) },
                onCancelNext = { nextCountdown = null },
                onPreviousEpisode = effectivePrevEpisodeAction?.let { { captureProgress(); it() } },
                onNextEpisode = effectiveNextEpisodeAction?.let { { captureProgress(); it() } },
                onSelectEpisode = onSelectEpisode?.let { select -> { ep -> captureProgress(); select(ep) } },
                onOpenSettings = {
                    showVideoSourcesFirst = !hasRenderedFrame || loading != null || problem != null
                    showSettingsSheet = true
                },
                onOpenSources = {
                    showVideoSourcesFirst = true
                    showSettingsSheet = true
                },
                onMinimize = {
                    if (noMiniplayer) {
                        captureProgress()
                        player.pause()
                        onBack()
                    } else {
                        onMinimizedChange(true)
                    }
                },
                onEnterPip = if (ui.ready && hasRenderedFrame) enterPipNow else null,
                onEnterFullscreen = { onRequestFullscreen(true) },
                onOpenTitleDetail = onOpenTitleDetail?.let { openDetail ->
                    { targetTitle ->
                        openDetail(targetTitle)
                    }
                },
                onOpenClipStudio = if (!isTv && activeMedia != null) ::openClipStudio else null,
                onTitleHydrated = onTitleHydrated,
                rebuffering = showRebuffering,
                isLoadingOrError = loading != null || problem != null,
                hasError = problem != null,
                isTv = isTv,
                slowBufferUi = slowBufferUi,
                onDownloadInstead = triggerDownloadInstead,
                onPlayOffline = switchToOfflineCopy,
                onDismissSlowBuffer = { slowBufferDismissed = true },
                watchedEpisodeKeys = watchedEpisodeKeys,
                downloadedKeys = downloadedKeys,
                multiEpisodeCoverage = activeCoverage,
                setNumber = activeSetNumber,
                nextEpisodeLabel = nextEpisodeLabel,
            )
        },
        fullOverlayContent = {
            if (showClipStudio && !inPip && activeMedia != null) {
                val hasExtSub = externalSubtitle != null || offlineSubtitleTracks.isNotEmpty() ||
                    selected?.subtitles.orEmpty().any {
                        val scheme = Uri.parse(it.url).scheme
                        scheme == "https" || scheme == "file"
                    }
                val hasEmbeddedSub = movieTrackChoices(ui.tracks, C.TRACK_TYPE_TEXT).isNotEmpty()
                val hasCapturedCues = liveCueRecorder.snapshot().isNotEmpty()
                MoviesDockedClipOverlay(
                    durationMs = ui.duration,
                    currentPositionMs = ui.position,
                    range = clipRange,
                    isPreviewPlaying = clipPreviewPlaying,
                    controlsCollapsed = clipControlsCollapsed,
                    burnSubtitles = clipBurnSubtitles,
                    hasExternalSubtitles = hasExtSub,
                    hasEmbeddedSubtitles = hasEmbeddedSub,
                    hasCapturedEmbeddedCues = hasCapturedCues,
                    exportState = clipExportState,
                    segments = segmentOptions,
                    onRangeChange = { nextRange, previewPos ->
                        clipRange = nextRange
                        clipPreviewPlaying = false
                        pendingClipSeekMs = previewPos
                    },
                    onSetStartAtCurrent = {
                        val next = setSnippetStartTo(clipRange, ui.position, ui.duration)
                        clipRange = next
                        clipPreviewPlaying = false
                        pendingClipSeekMs = next.startMs
                    },
                    onSetEndAtCurrent = {
                        val next = setSnippetEndTo(clipRange, ui.position, ui.duration)
                        clipRange = next
                        clipPreviewPlaying = false
                        pendingClipSeekMs = next.endMs
                    },
                    onToggleCollapse = { clipControlsCollapsed = !clipControlsCollapsed },
                    onToggleBurnSubtitles = { clipBurnSubtitles = !clipBurnSubtitles },
                    onTogglePreview = { clipPreviewPlaying = !clipPreviewPlaying },
                    onExportClick = {
                        if (Build.VERSION.SDK_INT <= 28 &&
                            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED
                        ) {
                            clipStoragePerm.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE)
                        } else {
                            startClipExport()
                        }
                    },
                    onCancelExport = {
                        clipExportJob?.cancel()
                        clipExportJob = null
                        snippetExporter.cancel()
                        clipExportState = SnippetExportState.Idle
                    },
                    onResetExport = { clipExportState = SnippetExportState.Idle },
                    onDismiss = ::closeClipStudio,
                )
            }

            val addOnSubtitles = selected?.subtitles.orEmpty().filter { Uri.parse(it.url).scheme == "https" }
            MoviePlaybackSettingsSheet(
                visible = showSettingsSheet && !inPip && !showClipStudio,
                isTv = isTv,
                showVideoSourcesFirst = showVideoSourcesFirst,
                options = options,
                onOptions = ::setOptions,
                sources = sources,
                isOffline = useOffline,
                offlineAvailable = activeOfflineFile?.isFile == true,
                selectedSource = selected,
                onSelectSource = ::chooseSource,
                onRetrySources = { lookupAttempt++ },
                onUseOffline = {
                    captureProgress()
                    useOffline = true
                    showSettingsSheet = false
                },
                tracks = ui.tracks,
                subtitleOptions = (offlineSubtitleTracks + addOnSubtitles + subtitleOptions.orEmpty()).distinctBy(SubtitleTrack::url),
                subtitlesLoading = subtitleOptions == null && !useOffline,
                selectedSubtitle = externalSubtitle,
                onSelectExternal = ::selectExternal,
                onSelectTrack = { type, track ->
                    if (type == C.TRACK_TYPE_TEXT) ensureTextOverride = null
                    selectTrack(type, track)
                },
                onDismiss = {
                    showSettingsSheet = false
                    resetControls()
                },
                episode = episode,
                seasonEpisodes = seasonEpisodes,
            )
        },
    )
}

private tailrec fun Context.findMoviesActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> if (baseContext === this) null else baseContext.findMoviesActivity()
    else -> null
}

private fun currentBrightness(activity: Activity?): Float {
    val windowValue = activity?.window?.attributes?.screenBrightness ?: -1f
    if (windowValue >= 0f) return windowValue
    val system = activity?.contentResolver?.let { Settings.System.getInt(it, Settings.System.SCREEN_BRIGHTNESS, 128) } ?: 128
    return system / 255f
}
