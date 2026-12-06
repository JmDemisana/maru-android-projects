package io.maru.movies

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
import android.provider.Settings
import android.util.Log
import android.util.Rational
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
import androidx.core.util.Consumer
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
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
import io.maru.manime.player.WatchOrientationMode
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.rememberDeviceFormFactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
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

    LaunchedEffect(orientationMode, isLandscapeConfig) {
        if (orientationMode == WatchOrientationMode.LOCKED_PORTRAIT && !isLandscapeConfig) {
            delay(1_500L)
            orientationMode = WatchOrientationMode.AUTO
        }
    }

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
        onSelectEpisode = onSelectEpisode,
        onNextEpisode = onNextEpisode,
        onPreviousEpisode = onPreviousEpisode,
    )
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
    onSelectEpisode: ((MovieEpisode) -> Unit)?,
    onNextEpisode: (() -> Unit)?,
    onPreviousEpisode: (() -> Unit)?,
) {
    val context = LocalContext.current
    val activity = context.findMoviesActivity()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val streamId = movieStreamId(title, episode)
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

    val player = remember(streamId) {
        ExoPlayer.Builder(context, DefaultRenderersFactory(context).setEnableDecoderFallback(true)).build().apply {
            setAudioAttributes(AudioAttributes.DEFAULT, true)
            setHandleAudioBecomingNoisy(true)
            setPlaybackSpeed(options.speed)
            trackSelectionParameters = trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
        }
    }

    var sources by remember(streamId) { mutableStateOf<List<StremioStreamResult>?>(null) }
    var selected by remember(streamId) { mutableStateOf<StremioStreamResult?>(null) }
    val attempted = remember(streamId) { mutableSetOf<StremioStreamResult>() }
    var lookupError by remember(streamId) { mutableStateOf(false) }
    var lookupAttempt by remember(streamId) { mutableIntStateOf(0) }
    var completedLookup by remember(streamId) { mutableIntStateOf(-1) }
    var sourceAttempt by remember(streamId) { mutableIntStateOf(0) }
    var useOffline by remember(streamId, offlineFile) { mutableStateOf(offlineFile?.isFile == true) }
    var activeMedia by remember(streamId) { mutableStateOf<PlayerMedia?>(null) }
    var resumePosition by remember(streamId) { mutableStateOf(startPosition.coerceAtLeast(0)) }
    var status by remember(streamId) { mutableStateOf("Finding fastest video source…") }
    var prebufferPercent by remember(streamId) { mutableIntStateOf(0) }
    var failure by remember(streamId) { mutableStateOf<String?>(null) }
    var ui by remember(streamId) { mutableStateOf(MoviePlaybackUi(position = startPosition.coerceAtLeast(0))) }
    var ended by remember(streamId) { mutableStateOf(false) }
    var nextCountdown by remember(streamId) { mutableStateOf<Int?>(null) }
    var playIntent by remember(streamId) { mutableStateOf(true) }
    var wasPlayingBeforeClip by remember(streamId) { mutableStateOf(false) }
    var showSettingsSheet by remember(streamId) { mutableStateOf(false) }
    var showVideoSourcesFirst by remember(streamId) { mutableStateOf(false) }
    var controls by remember(streamId) { mutableStateOf(true) }
    var isScrubbing by remember(streamId) { mutableStateOf(false) }
    var controlPulse by remember(streamId) { mutableIntStateOf(0) }
    var locked by remember(streamId) { mutableStateOf(false) }
    var videoBoundsRect by remember { mutableStateOf<Rect?>(null) }
    var wasInPip by remember { mutableStateOf(false) }
    val pipController = LocalNanamiPipController.current
    val supportsPip = remember(context) { context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) }
    var subtitleOptions by remember(streamId) { mutableStateOf<List<SubtitleTrack>?>(null) }
    var offlineSubtitleTracks by remember(streamId, offlineFile) { mutableStateOf<List<SubtitleTrack>>(emptyList()) }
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
        player.setPlaybackSpeed(value.speed)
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

    fun seekTo(position: Long) {
        if (!ui.seekable) return
        val value = position.coerceIn(0, ui.duration)
        player.seekTo(value)
        resumePosition = value
        ui = ui.copy(position = value)
        ended = false
        nextCountdown = null
        resetControls()
    }

    fun selectTrack(type: Int, track: MovieTrack?) {
        val builder = player.trackSelectionParameters.buildUpon().clearOverridesOfType(type)
        builder.setTrackTypeDisabled(type, type == C.TRACK_TYPE_TEXT && track == null)
        if (track != null) builder.setOverrideForType(TrackSelectionOverride(track.group.mediaTrackGroup, track.index))
        player.trackSelectionParameters = builder.build()
    }

    fun selectExternal(track: SubtitleTrack) {
        captureProgress()
        ensureTextOverride = track.url
        externalSubtitle = track
        if (player.currentTracks.groups.any { group ->
                group.type == C.TRACK_TYPE_TEXT && (0 until group.length).any { group.getTrackFormat(it).id == track.url }
            }) {
            val candidate = movieTrackChoices(player.currentTracks, C.TRACK_TYPE_TEXT)
                .firstOrNull { it.group.getTrackFormat(it.index).id == track.url }
            selectTrack(C.TRACK_TYPE_TEXT, candidate)
            ensureTextOverride = null
        }
    }

    // 4-Second Opening Content Advisory when first frame renders (identical to Nanami Anime!)
    LaunchedEffect(hasRenderedFrame) {
        if (hasRenderedFrame && !advisoryShownForStream) {
            advisoryShownForStream = true
            showOpeningAdvisory = true
            delay(4_200L)
            showOpeningAdvisory = false
        }
    }

    LaunchedEffect(isBufferingMidPlay, hasRenderedFrame) {
        showRebuffering = false
        if (isBufferingMidPlay && hasRenderedFrame) {
            delay(250L)
            showRebuffering = true
        }
    }

    BackHandler(!isMinimized && !inPip) {
        when {
            showSettingsSheet -> showSettingsSheet = false
            isTv && controls -> controls = false
            locked -> {
                locked = false
                resetControls()
            }
            !isTv && isFullscreen -> onRequestFullscreen(false)
            !isTv -> onMinimizedChange(true)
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
            controls = false
        } else {
            resetControls()
        }
    }

    DisposableEffect(player, lifecycle) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                hasRenderedFrame = true
                isBufferingMidPlay = false
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                isBufferingMidPlay = playbackState == Player.STATE_BUFFERING && hasRenderedFrame
                if (playbackState == Player.STATE_ENDED) {
                    captureProgress()
                    ended = true
                    resetControls()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                Log.w("MoviesPlayback", "Media3 playback failed: ${error.errorCodeName}")
                failure = "This video source stopped playing."
            }

            override fun onCues(cueGroup: CueGroup) {
                val text = cueGroup.cues.mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                liveCueRecorder.onCues(player.currentPosition.coerceAtLeast(0L), text)
            }
        }
        val session = runCatching {
            val intent = context.packageManager.getLaunchIntentForPackage(context.packageName)
                ?.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            MediaSession.Builder(context, player).setId(streamId).apply {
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

    LaunchedEffect(streamId, useOffline) {
        if (!useOffline && segmentOptions.isEmpty()) segmentOptions = findMovieSegments(title, episode)
    }

    val activeSegment = if (ui.seekable) segmentOptions.firstOrNull { it.at(ui.position, ui.duration) } else null
    LaunchedEffect(activeSegment, options.autoSkipIntro, ui.playing) {
        if (activeSegment?.type == MovieSegmentType.INTRO && options.autoSkipIntro && ui.playing && !autoSkipped) {
            autoSkipped = true
            seekTo(activeSegment.end)
        }
    }

    LaunchedEffect(streamId, selected, sourceAttempt, useOffline, offlineFile) {
        activeMedia = null
        failure = null
        ended = false
        hasRenderedFrame = false
        isBufferingMidPlay = false
        prebufferPercent = 0
        ui = MoviePlaybackUi(position = resumePosition)
        val source = selected
        val unitLabel = when {
            activeSetNumber != null -> "Set $activeSetNumber"
            episode != null -> "Episode ${episode.episode}"
            else -> "Movie"
        }
        if (useOffline && offlineFile != null) {
            status = "Opening saved download…"
            offlineSubtitleTracks = withContext(Dispatchers.IO) {
                NanamiCastSubtitleHelper.loadOfflineVttFiles(offlineFile, context.cacheDir)
            }.map { SubtitleTrack(url = Uri.fromFile(it.file).toString(), language = it.language) }
            activeMedia = PlayerMedia(Uri.fromFile(offlineFile), DefaultDataSource.Factory(context))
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
            withMoviesTorrent(context.cacheDir, source, episode, enforceTvBudget = isTv, onBufferProgress = { buf ->
                val speedLabel = if (buf.speedKbps >= 1024) {
                    String.format(Locale.US, "%.1f MB/s", buf.speedKbps / 1024.0)
                } else {
                    "${buf.speedKbps} KB/s"
                }
                withContext(Dispatchers.Main) {
                    prebufferPercent = buf.percent
                    status = if (buf.peers > 0 || buf.speedKbps > 0) {
                        "Buffering $unitLabel (${buf.percent}% • $speedLabel)"
                    } else {
                        "Buffering $unitLabel (${buf.percent}% • 0 KB/s)"
                    }
                }
            }) { uri, factory ->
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

    LaunchedEffect(player) {
        var ticks = 0
        while (true) {
            val duration = player.duration.coerceAtLeast(0)
            val tracks = player.currentTracks
            val pending = ensureTextOverride
            if (pending != null && player.playbackState == Player.STATE_READY) {
                val match = movieTrackChoices(tracks, C.TRACK_TYPE_TEXT)
                    .firstOrNull { it.group.getTrackFormat(it.index).id == pending }
                if (match != null) {
                    selectTrack(C.TRACK_TYPE_TEXT, match)
                    ensureTextOverride = null
                }
            }
            ui = MoviePlaybackUi(
                position = if (duration > 0) player.currentPosition.coerceIn(0, duration) else resumePosition,
                duration = duration,
                buffered = player.bufferedPosition.coerceAtLeast(0),
                playing = player.isPlaying,
                ready = hasRenderedFrame || player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_ENDED,
                seekable = player.isCurrentMediaItemSeekable && duration > 0,
                tracks = tracks,
            )
            if (++ticks % 8 == 0 && player.isPlaying) captureProgress()
            delay(200)
        }
    }

    LaunchedEffect(ui.playing, controlPulse, controls, showSettingsSheet, locked, isScrubbing) {
        if ((ui.playing || locked) && controls && !showSettingsSheet && !isScrubbing) {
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

    fun togglePlayPause() {
        playIntent = !player.playWhenReady || ended
        if (ended) seekTo(0)
        player.playWhenReady = playIntent
        resetControls()
    }

    val playerRootFocus = remember { FocusRequester() }
    LaunchedEffect(controls, showSettingsSheet, problem, isMinimized) {
        if (!isMinimized && !controls && !showSettingsSheet && problem == null) {
            runCatching { playerRootFocus.requestFocus() }
        }
    }

    val isCurrentlyPlaying = playIntent && !ended && (ui.playing || player.playWhenReady)
    LaunchedEffect(isCurrentlyPlaying) {
        onPlayingStateChanged(isCurrentlyPlaying)
    }

    val latestTogglePlayPause by rememberUpdatedState(::togglePlayPause)
    val latestSeekTo by rememberUpdatedState(::seekTo)
    val latestUiPosition by rememberUpdatedState(ui.position)
    LaunchedEffect(pipController, isTv, supportsPip, isCurrentlyPlaying, problem, videoBoundsRect) {
        pipController?.onTogglePlayPause = { latestTogglePlayPause() }
        pipController?.onSeekDelta = { delta -> latestSeekTo(latestUiPosition + delta) }
        pipController?.updateState(
            activity = activity,
            eligible = !isTv && supportsPip && isCurrentlyPlaying && problem == null,
            playing = isCurrentlyPlaying,
            sourceRect = videoBoundsRect,
        )
    }

    val enterPipNow: (() -> Unit)? = if (!isTv && supportsPip && activity != null) {
        {
            if (pipController != null) {
                pipController.enterPipNow(activity)
            } else {
                runCatching {
                    activity.enterPictureInPictureMode(
                        PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()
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
    val progressRatio = if (ui.duration > 0L) (ui.position.toFloat() / ui.duration.toFloat()).coerceIn(0f, 1f) else 0f

    NanamiWatchLayout(
        isTv = isTv,
        isInPip = inPip,
        isMinimized = isMinimized,
        onMinimizedChange = { mini ->
            if (mini) controls = false
            onMinimizedChange(mini)
        },
        isFullscreen = isFullscreen,
        onRequestFullscreen = onRequestFullscreen,
        canDragMinimize = !locked && !showSettingsSheet && !isScrubbing,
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
        progressFraction = progressRatio,
        onTogglePlayPause = ::togglePlayPause,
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
                                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE -> {
                                            togglePlayPause()
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                            if (!player.playWhenReady || ended) togglePlayPause()
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                                            if (player.playWhenReady) togglePlayPause()
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                                            seekTo(ui.position + 10_000L)
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_REWIND -> {
                                            seekTo(ui.position - 10_000L)
                                            true
                                        }
                                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                                            if (isTv && !controls && !showSettingsSheet && ui.seekable) {
                                                seekTo(ui.position - 10_000L)
                                                true
                                            } else false
                                        }
                                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                            if (isTv && !controls && !showSettingsSheet && ui.seekable) {
                                                seekTo(ui.position + 10_000L)
                                                true
                                            } else false
                                        }
                                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                                            if (isTv && !controls && !showSettingsSheet) {
                                                resetControls()
                                                true
                                            } else false
                                        }
                                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                            if (isTv && !controls && !showSettingsSheet) {
                                                togglePlayPause()
                                                true
                                            } else false
                                        }
                                        else -> false
                                    }
                                }
                        } else Modifier
                    ),
            ) {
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
                        view.resizeMode = if (isMini) AspectRatioFrameLayout.RESIZE_MODE_FIT else options.fit.resizeMode
                        view.subtitleView?.apply {
                            visibility = if (isMini) View.GONE else View.VISIBLE
                            setApplyEmbeddedFontSizes(false)
                            setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * options.subtitleSize)
                            setStyle(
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
                    },
                )

                val chromeBackAction: () -> Unit = when {
                    isCompactPortrait -> { { onMinimizedChange(true) } }
                    !isTv && isFullscreen -> { { onRequestFullscreen(false) } }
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
                    showOpeningAdvisory = !isMini && showOpeningAdvisory && !showSettingsSheet,
                    segments = segmentOptions,
                    loading = loading,
                    loadingProgressPercent = if (loading != null && !hasRenderedFrame) prebufferPercent else 0,
                    rebuffering = showRebuffering,
                    problem = problem,
                    controls = !isMini && controls && !inPip && !showSettingsSheet,
                    locked = !isMini && locked && !inPip,
                    hideChrome = inPip || isMini,
                    persistentProgress = options.persistentProgress && !showSettingsSheet,
                    swipeGestures = options.swipeGestures && !showSettingsSheet && !isCompactPortrait,
                    skipSegment = activeSegment.takeUnless { showSettingsSheet || isMini },
                    nextCountdown = nextCountdown.takeUnless { showSettingsSheet || isMini },
                    onScrubChange = { active ->
                        isScrubbing = active
                        if (active) resetControls()
                    },
                    onCancelNext = { nextCountdown = null },
                    onSkipSegment = { segment -> seekTo(segment.end) },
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
                    onPip = if (ui.ready) enterPipNow else null,
                    onTogglePlayback = { togglePlayPause() },
                    onSeek = ::seekTo,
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
                    tools = { visible ->
                        val clipSubSizeKey = when {
                            options.subtitleSize <= 0.85f -> "SMALL"
                            options.subtitleSize >= 1.40f -> "EXTRA_LARGE"
                            options.subtitleSize >= 1.20f -> "LARGE"
                            else -> "MEDIUM"
                        }
                        MoviesPlayerTools(
                            title = title,
                            episode = episode,
                            activeSource = selected.takeUnless { useOffline },
                            mediaUri = activeMedia?.uri,
                            dataSource = activeMedia?.factory,
                            position = ui.position,
                            duration = ui.duration,
                            activeSubtitle = externalSubtitle ?: offlineSubtitleTracks.firstOrNull(),
                            subtitleBlackFill = options.subtitleBackground,
                            subtitleSizeKey = clipSubSizeKey,
                            captureRecordedCues = {
                                liveCueRecorder.flush(player.currentPosition.coerceAtLeast(0L))
                                liveCueRecorder.snapshot()
                            },
                            visible = visible && !isMini,
                            onClipVisibilityChanged = { clipOpen ->
                                if (clipOpen) {
                                    if (!isFullscreen) onRequestFullscreen(true)
                                    wasPlayingBeforeClip = player.playWhenReady
                                    player.pause()
                                } else {
                                    if (wasPlayingBeforeClip && playIntent && !ended &&
                                        lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
                                    ) player.play()
                                    wasPlayingBeforeClip = false
                                }
                            },
                        )
                    },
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
                skipSegment = activeSegment.takeUnless { showSettingsSheet || isMinimized || loading != null || problem != null },
                nextCountdown = nextCountdown.takeUnless { showSettingsSheet || isMinimized },
                isSaved = saved,
                onToggleSaved = onToggleSaved,
                hasPrevEpisode = effectivePrevEpisodeAction != null,
                hasNextEpisode = effectiveNextEpisodeAction != null,
                onScrub = { active -> isScrubbing = active },
                onSeek = ::seekTo,
                onTogglePlayback = { togglePlayPause() },
                onSkipSegment = { segment -> seekTo(segment.end) },
                onCancelNext = { nextCountdown = null },
                onPreviousEpisode = effectivePrevEpisodeAction?.let { { captureProgress(); it() } },
                onNextEpisode = effectiveNextEpisodeAction?.let { { captureProgress(); it() } },
                onSelectEpisode = onSelectEpisode?.let { select -> { ep -> captureProgress(); select(ep) } },
                onOpenSettings = {
                    showVideoSourcesFirst = !hasRenderedFrame || loading != null || problem != null
                    showSettingsSheet = true
                },
                onMinimize = { onMinimizedChange(true) },
                onEnterPip = if (ui.ready) enterPipNow else null,
                onEnterFullscreen = { onRequestFullscreen(true) },
                onOpenTitleDetail = onOpenTitleDetail?.let { openDetail ->
                    { targetTitle ->
                        onMinimizedChange(true)
                        openDetail(targetTitle)
                    }
                },
                multiEpisodeCoverage = activeCoverage,
                setNumber = activeSetNumber,
                nextEpisodeLabel = nextEpisodeLabel,
            )
        },
        fullOverlayContent = {
            val addOnSubtitles = selected?.subtitles.orEmpty().filter { Uri.parse(it.url).scheme == "https" }
            MoviePlaybackSettingsSheet(
                visible = showSettingsSheet && !inPip,
                isTv = isTv,
                showVideoSourcesFirst = showVideoSourcesFirst,
                options = options,
                onOptions = ::setOptions,
                sources = sources,
                isOffline = useOffline,
                offlineAvailable = offlineFile?.isFile == true,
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
