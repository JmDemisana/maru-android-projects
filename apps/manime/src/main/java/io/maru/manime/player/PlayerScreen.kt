package io.maru.manime.player

import android.Manifest
import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Rational
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.util.Consumer
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.PlayerView
import androidx.media3.ui.SubtitleView
import io.maru.manime.*
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.extensions.AniScheduleRepository
import io.maru.manime.extensions.AniSkipInterval
import io.maru.manime.extensions.CrunchyEpisodeMeta
import io.maru.manime.extensions.CrunchyrollStreamEngine
import io.maru.manime.extensions.DubScheduleInfo
import io.maru.manime.extensions.ExternalSubtitleItem
import io.maru.manime.extensions.AdultStreamFallback
import io.maru.manime.extensions.PlaybackSourcePreference
import io.maru.manime.extensions.StreamLink
import io.maru.manime.extensions.StreamMatchUnverifiedException
import io.maru.manime.extensions.StreamSearchIncompleteException
import io.maru.manime.extensions.SubtitleTrack
import io.maru.manime.extensions.playbackIdentity
import io.maru.manime.extensions.sourceFamilyLabel
import io.maru.manime.torrent.OfflineBatchRequest
import io.maru.manime.torrent.OfflineDownloadState
import io.maru.manime.torrent.STREAM_READ_TIMEOUT_MS
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.torrent.canPlayWithRating
import io.maru.manime.torrent.selectDownloadCandidates
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberIsTheaterMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
@Composable
fun PlayerScreen(
    media: AnimeMedia,
    episodeNum: Int,
    episodeTitle: String,
    initialAudioMode: String, // "SUB" | "DUB"
    hasEnglishDub: Boolean = true,
    prefs: MAnimePrefs,
    episodes: List<CrunchyEpisodeMeta> = emptyList(),
    isMinimized: Boolean = false,
    onMinimizedChange: (Boolean) -> Unit = {},
    bottomNavClearance: Dp = 12.dp,
    onOpenSeriesDetail: ((AnimeMedia) -> Unit)? = null,
    onEpisodeWatched: (Int) -> Unit = {},
    onSwitchEpisode: (Int) -> Unit = {},
    hasPrevEpisode: Boolean = episodeNum > 1,
    hasNextEpisode: Boolean = episodeNum < (media.latestAiredEpisode ?: episodeNum),
    offlineOnly: Boolean = false,
    lastPlayableEpisode: Int? = media.latestAiredEpisode,
    onAudioModeChanged: ((String) -> Unit)? = null,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val pipController = LocalNanamiPipController.current
    val isTv = rememberDeviceFormFactor() == NanamiDeviceFormFactor.TV
    val isLandscapeConfig = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

    var orientationMode by remember { mutableStateOf(WatchOrientationMode.AUTO) }
    var isInPipMode by remember { mutableStateOf(activity?.isInPictureInPictureMode == true) }
    var isActivelyPlaying by remember { mutableStateOf(true) }

    val isFullscreen = isTv ||
        orientationMode == WatchOrientationMode.LOCKED_LANDSCAPE ||
        (orientationMode == WatchOrientationMode.AUTO && isLandscapeConfig)

    LaunchedEffect(isMinimized) {
        if (isMinimized) {
            orientationMode = WatchOrientationMode.AUTO
        }
    }

    DisposableEffect(context) {
        val compActivity = context as? ComponentActivity
        val pipConsumer = Consumer<androidx.core.app.PictureInPictureModeChangedInfo> { info ->
            isInPipMode = info.isInPictureInPictureMode
        }
        compActivity?.addOnPictureInPictureModeChangedListener(pipConsumer)
        onDispose {
            compActivity?.removeOnPictureInPictureModeChangedListener(pipConsumer)
            pipController?.clear(activity)
        }
    }

    NanamiWatchWindowEffect(
        activity = activity,
        isTv = isTv,
        isInPip = isInPipMode,
        isMinimized = isMinimized,
        isFullscreen = isFullscreen,
        orientationMode = orientationMode,
        keepScreenOn = !isMinimized || isActivelyPlaying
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

    key(media.mediaId, episodeNum) {
        EpisodePlayerScreen(
            media = media,
            episodeNum = episodeNum,
            episodeTitle = episodeTitle,
            initialAudioMode = initialAudioMode,
            hasEnglishDub = hasEnglishDub,
            prefs = prefs,
            isTv = isTv,
            episodes = episodes,
            isMinimized = isMinimized,
            onMinimizedChange = onMinimizedChange,
            isFullscreen = isFullscreen,
            onRequestFullscreen = requestFullscreen,
            isInPipMode = isInPipMode,
            bottomNavClearance = bottomNavClearance,
            onPlayingStateChanged = { isActivelyPlaying = it },
            onOpenSeriesDetail = onOpenSeriesDetail,
            onEpisodeWatched = onEpisodeWatched,
            onSwitchEpisode = onSwitchEpisode,
            hasPrevEpisode = hasPrevEpisode,
            hasNextEpisode = hasNextEpisode,
            offlineOnly = offlineOnly,
            lastPlayableEpisode = lastPlayableEpisode,
            onAudioModeChanged = onAudioModeChanged,
            onBack = onBack
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun EpisodePlayerScreen(
    media: AnimeMedia,
    episodeNum: Int,
    episodeTitle: String,
    initialAudioMode: String,
    hasEnglishDub: Boolean,
    prefs: MAnimePrefs,
    isTv: Boolean,
    episodes: List<CrunchyEpisodeMeta>,
    isMinimized: Boolean,
    onMinimizedChange: (Boolean) -> Unit,
    isFullscreen: Boolean,
    onRequestFullscreen: (Boolean) -> Unit,
    isInPipMode: Boolean,
    bottomNavClearance: Dp,
    onPlayingStateChanged: (Boolean) -> Unit,
    onOpenSeriesDetail: ((AnimeMedia) -> Unit)?,
    onEpisodeWatched: (Int) -> Unit,
    onSwitchEpisode: (Int) -> Unit,
    hasPrevEpisode: Boolean,
    hasNextEpisode: Boolean,
    offlineOnly: Boolean,
    lastPlayableEpisode: Int?,
    onAudioModeChanged: ((String) -> Unit)?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    var detectedDualOrDubInStreams by remember { mutableStateOf(hasEnglishDub) }
    val effectiveHasDub = hasEnglishDub || detectedDualOrDubInStreams
    LaunchedEffect(detectedDualOrDubInStreams) {
        if (detectedDualOrDubInStreams) {
            KnownDubRegistry.recordKnownDub(media.mediaId, context)
        }
    }

    var activeAudioMode by remember {
        mutableStateOf(if (!effectiveHasDub) "SUB" else initialAudioMode)
    }
    var activeQuality by remember { mutableStateOf("1080p") }
    var rankedStreams by remember { mutableStateOf<List<StreamLink>>(emptyList()) }
    var selectedStream by remember { mutableStateOf<StreamLink?>(null) }
    val attemptedSources = remember { mutableSetOf<Pair<String, Int?>>() }
    var isResolvingStreams by remember { mutableStateOf(true) }
    var waitingForAlternative by remember { mutableStateOf<String?>(null) }
    var resolveError by remember { mutableStateOf<String?>(null) }
    var isOfflinePlayback by remember { mutableStateOf(false) }
    var skipOffline by remember { mutableStateOf(false) }

    var openSubtitlesList by remember { mutableStateOf<List<ExternalSubtitleItem>>(emptyList()) }
    var selectedOpenSub by remember { mutableStateOf<ExternalSubtitleItem?>(null) }
    var expectedTorrentRequest by remember { mutableStateOf<String?>(null) }
    var playbackAttempt by remember { mutableIntStateOf(0) }
    var playbackTracks by remember { mutableStateOf(Tracks.EMPTY) }
    var autoAppliedAudioAttempt by remember { mutableIntStateOf(-1) }
    var autoAppliedAdultSubAttempt by remember { mutableIntStateOf(-1) }
    var sourceHeaders by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var sourceSubtitles by remember { mutableStateOf<List<SubtitleTrack>>(emptyList()) }
    var currentLoadedUri by remember { mutableStateOf<Uri?>(null) }
    var currentLoadedMime by remember { mutableStateOf<String?>(null) }
    var resumeAfterSwitch by remember { mutableLongStateOf(C.TIME_UNSET) }
    var playAfterSwitch by remember { mutableStateOf(true) }
    var subtitlesEnabled by remember { mutableStateOf<Boolean?>(null) }
    var selectExternalTrackOnLoad by remember { mutableStateOf(false) }

    val serviceStatus = TorrentStreamService.streamStatus.collectAsState()
    val allOfflineEpisodes by TorrentStreamService.offlineEpisodes.collectAsState()
    val currentEpisodeDownload = remember(allOfflineEpisodes, media.mediaId, episodeNum) {
        allOfflineEpisodes.firstOrNull { it.mediaId == media.mediaId && it.episodeNumber == episodeNum }
    }
    val torrentConnection by remember {
        derivedStateOf {
            val status = serviceStatus.value
            if (expectedTorrentRequest != null && status.requestId == expectedTorrentRequest) {
                TorrentConnection(
                    isReady = status.isReady,
                    url = status.streamUrl,
                    error = status.error,
                    phase = status.phase,
                    speedKbps = status.downloadSpeedKbps,
                    peers = status.connectedPeers
                )
            } else null
        }
    }

    // Wave 3 slow-buffering & Wave 4 undubbed episode state
    var slowBufferMessage by remember { mutableStateOf<String?>(null) }
    var dismissedSlowBanner by remember { mutableStateOf(false) }
    var initialLoadStartedAt by remember { mutableLongStateOf(SystemClock.elapsedRealtime()) }
    var activeStallStartedAt by remember { mutableLongStateOf(0L) }
    val recentStallTimestamps = remember { mutableStateListOf<Long>() }

    var dubScheduleInfo by remember(media.mediaId) { mutableStateOf<DubScheduleInfo?>(null) }
    var pendingUndubbedStreams by remember { mutableStateOf<List<StreamLink>?>(null) }
    var isTemporarySubFallback by remember { mutableStateOf(false) }
    var videoAspectRatio by remember { mutableStateOf(Rational(16, 9)) }

    // Modern gesture HUD state (2x speed hold, horizontal drag-to-scrub, pinch zoom)
    var isSpeedHold2x by remember { mutableStateOf(false) }
    var hScrubHudText by remember { mutableStateOf("") }
    var hScrubHudVisible by remember { mutableStateOf(false) }
    var zoomToastText by remember { mutableStateOf("") }
    var zoomToastTick by remember { mutableIntStateOf(0) }
    var lastAppliedVolStep by remember { mutableIntStateOf(-1) }
    var lastSnippetSeekAt by remember { mutableLongStateOf(0L) }
    var snippetPersistJob by remember { mutableStateOf<Job?>(null) }

    var wantsPlayback by remember { mutableStateOf(true) }
    var isPlayerBuffering by remember { mutableStateOf(true) }
    var hasRenderedFrame by remember { mutableStateOf(false) }
    var showRebuffering by remember { mutableStateOf(false) }
    val currentPosition = remember { mutableLongStateOf(0L) }
    val bufferedPosition = remember { mutableLongStateOf(0L) }
    val totalDuration = remember { mutableLongStateOf(0L) }
    var isSeekable by remember { mutableStateOf(false) }
    var isScrubbing by remember { mutableStateOf(false) }
    var controlsInteraction by remember { mutableIntStateOf(0) }
    var showControls by remember { mutableStateOf(false) }
    var isScreenLocked by remember { mutableStateOf(false) }
    var videoBoundsRect by remember { mutableStateOf<Rect?>(null) }
    var wasInPip by remember { mutableStateOf(false) }
    val pipController = LocalNanamiPipController.current
    val supportsPip = remember(context, isTv) {
        !isTv && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            context.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var playbackSpeed by remember { mutableFloatStateOf(1.0f) }
    var videoResizeMode by remember { mutableIntStateOf(AspectRatioFrameLayout.RESIZE_MODE_FIT) }
    var autoPlayCountdown by remember { mutableStateOf<Int?>(null) }
    var hasScrobbled80Percent by remember(media.mediaId, episodeNum) { mutableStateOf(false) }
    var savedPositionMs by remember { mutableStateOf<Long?>(null) }

    var skipIntervals by remember { mutableStateOf<List<AniSkipInterval>>(emptyList()) }
    var activeSkipInterval by remember { mutableStateOf<AniSkipInterval?>(null) }

    var showFullSettingsPage by remember { mutableStateOf(false) }
    var showVideoSourcesFirst by remember { mutableStateOf(false) }

    // Gallery MP4 snippet clipper state
    var showSnippetEditor by remember { mutableStateOf(false) }
    var snippetRange by remember { mutableStateOf(SnippetRange(0L, 0L)) }
    var snippetExportState by remember { mutableStateOf<SnippetExportState>(SnippetExportState.Idle) }
    var snippetPreviewPlaying by remember { mutableStateOf(false) }
    var snippetBurnSubtitles by remember { mutableStateOf(true) }
    var snippetControlsCollapsed by remember { mutableStateOf(false) }
    var snippetPanelHeightPx by remember { mutableIntStateOf(0) }
    var snippetExportJob by remember { mutableStateOf<Job?>(null) }
    val snippetExporter = remember(context) { SnippetExporter(context) }
    val liveCueRecorder = remember { LiveCueRecorder() }
    var cueCaptureVersion by remember { mutableIntStateOf(0) }
    val savedSnippetConfig by remember(media.mediaId, episodeNum) {
        prefs.getSnippetConfigFlow(media.mediaId, episodeNum)
    }.collectAsState(initial = null)

    // Swipe Brightness & Volume + Double-Tap Seek HUD states
    var viewportSize by remember { mutableStateOf(IntSize.Zero) }
    var activeGestureIsBrightness by remember { mutableStateOf(true) }
    var gestureHudFraction by remember { mutableFloatStateOf(0.5f) }
    var gestureHudVisible by remember { mutableStateOf(false) }
    var gestureHideTick by remember { mutableIntStateOf(0) }

    var doubleTapDeltaSec by remember { mutableIntStateOf(0) }
    var doubleTapLeftSide by remember { mutableStateOf(true) }
    var doubleTapVisible by remember { mutableStateOf(false) }
    var doubleTapTick by remember { mutableIntStateOf(0) }

    val reportProgress by prefs.reportProgress.collectAsState(initial = true)
    val trackWatchedPercent by prefs.trackWatchedPercent.collectAsState(initial = 80)
    val rememberPosition by prefs.rememberPosition.collectAsState(initial = true)
    val savedPlaybackSpeed by prefs.playbackSpeed.collectAsState(initial = 1.0f)
    val autoSkipIntro by prefs.autoSkipIntro.collectAsState(initial = false)
    val autoplayNextEpisode by prefs.autoplayNextEpisode.collectAsState(initial = true)
    val swipeGesturesEnabled by prefs.swipeGesturesEnabled.collectAsState(initial = true)
    val subtitleBlackFill by prefs.subtitleBlackFill.collectAsState(initial = true)
    val subtitleSize by prefs.subtitleSize.collectAsState(initial = "MEDIUM")
    val persistentDurationLine by prefs.persistentDurationLine.collectAsState(initial = false)
    val autoFallbackSubWhenUndubbed by prefs.autoFallbackSubWhenUndubbed.collectAsState(initial = false)

    var advisoryMedia by remember(media.mediaId) { mutableStateOf(media) }
    var showOpeningAdvisory by remember { mutableStateOf(false) }
    var hasShownOpeningAdvisory by remember { mutableStateOf(false) }
    val openingAdvisory = remember(advisoryMedia.isAdult, advisoryMedia.genres, advisoryMedia.tags) {
        advisoryMedia.contentAdvisory
    }

    val latestRememberPosition by rememberUpdatedState(rememberPosition)
    val latestWatchedCallback by rememberUpdatedState(onEpisodeWatched)
    val latestReportProgress by rememberUpdatedState(reportProgress)
    val latestTrackWatchedPercent by rememberUpdatedState(trackWatchedPercent)
    val latestMedia by rememberUpdatedState(media)
    val latestSwipeEnabled by rememberUpdatedState(swipeGesturesEnabled)
    val latestAutoplayNext by rememberUpdatedState(autoplayNextEpisode)
    val latestAutoFallbackSub by rememberUpdatedState(autoFallbackSubWhenUndubbed)
    val latestHasNextEpisode by rememberUpdatedState(hasNextEpisode)
    val latestHasPrevEpisode by rememberUpdatedState(hasPrevEpisode)
    val latestOnSwitchEpisode by rememberUpdatedState(onSwitchEpisode)

    val persistenceScope = remember(context) {
        (context as? ComponentActivity)?.lifecycleScope
            ?: CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
    var isAttached by remember { mutableStateOf(true) }

    fun markWatched() {
        if (hasScrobbled80Percent) return
        hasScrobbled80Percent = true
        val snapshot = if (advisoryMedia.hasKnownAdultRating && !latestMedia.hasKnownAdultRating) {
            latestMedia.copy(
                isAdult = advisoryMedia.isAdult,
                genres = advisoryMedia.genres,
                hasKnownAdultRating = true
            )
        } else {
            latestMedia
        }
        val shouldSyncRemote = latestReportProgress
        persistenceScope.launch {
            val accounts = prefs.trackingAccounts.first()
            val recorded = LocalLibraryStore.recordEpisodeWatchedAt80Percent(
                context = context.applicationContext,
                media = snapshot,
                episodeNum = episodeNum,
                reportProgress = shouldSyncRemote && (snapshot.hasKnownAdultRating || accounts.nsfw == null),
                accounts = accounts
            )
            if (recorded && isAttached) {
                kotlinx.coroutines.withContext(Dispatchers.Main) {
                    latestWatchedCallback(episodeNum)
                }
            }
        }
    }

    val exoPlayer = remember {
        val renderersFactory = DefaultRenderersFactory(context)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        ExoPlayer.Builder(context, renderersFactory).build().apply {
            setAudioAttributes(audioAttributes, true)
            setHandleAudioBecomingNoisy(true)
            playWhenReady = true
            playbackParameters = PlaybackParameters(playbackSpeed)
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage(if (activeAudioMode == "DUB") "en" else "ja")
                .setPreferredTextLanguage("en")
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, activeAudioMode == "DUB")
                .build()
        }
    }

    LaunchedEffect(savedPlaybackSpeed) {
        val clamped = savedPlaybackSpeed.coerceIn(0.5f, 3.0f)
        playbackSpeed = clamped
        if (!isSpeedHold2x && exoPlayer.playbackParameters.speed != clamped) {
            exoPlayer.playbackParameters = PlaybackParameters(clamped)
        }
    }

    fun refreshSeekabilityAndDuration() {
        val rawDur = exoPlayer.duration
        val safeDur = if (rawDur == C.TIME_UNSET || rawDur < 0L) 0L else rawDur
        if (safeDur > 0L) totalDuration.longValue = safeDur
        val knownDur = totalDuration.longValue
        isSeekable = knownDur > 0L && (exoPlayer.isCurrentMediaItemSeekable || isOfflinePlayback || selectedStream != null)
    }

    fun prepareVideo(videoUri: Uri, mimeType: String?) {
        currentLoadedUri = videoUri
        currentLoadedMime = mimeType
        val externalSub = selectedOpenSub
        selectExternalTrackOnLoad = externalSub != null && subtitlesEnabled != false
        val subConfigs = sourceSubtitles.map { sub ->
            val uri = Uri.parse(sub.url)
            val subMime = when (uri.lastPathSegment?.substringAfterLast('.')?.lowercase()) {
                "ass", "ssa" -> MimeTypes.TEXT_SSA
                "vtt" -> MimeTypes.TEXT_VTT
                "ttml", "xml" -> MimeTypes.APPLICATION_TTML
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            MediaItem.SubtitleConfiguration.Builder(uri)
                .setMimeType(subMime)
                .setLanguage(sub.language)
                .setLabel(sub.language)
                .build()
        }.toMutableList()
        if (externalSub != null) {
            val subMime = when (externalSub.format) {
                "ASS" -> MimeTypes.TEXT_SSA
                "VTT" -> MimeTypes.TEXT_VTT
                else -> MimeTypes.APPLICATION_SUBRIP
            }
            subConfigs.removeAll { it.uri.toString() == externalSub.url }
            subConfigs += MediaItem.SubtitleConfiguration.Builder(Uri.parse(externalSub.url))
                .setMimeType(subMime)
                .setLanguage(externalSub.langCode)
                .setLabel(externalSub.langName)
                .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
                .build()
        }
        val epTitleFormatted = if (episodeTitle.equals("Episode $episodeNum", true) || episodeTitle.isBlank()) {
            "Episode $episodeNum"
        } else {
            "Episode $episodeNum · $episodeTitle"
        }
        val artworkUri = (episodes.firstOrNull { it.episodeNumber == episodeNum }?.thumbnail ?: media.coverUrl)
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { Uri.parse(it) }.getOrNull() }
        val mediaMetadata = MediaMetadata.Builder()
            .setTitle(epTitleFormatted)
            .setArtist(media.title)
            .setAlbumTitle("Nanami Anime")
            .apply { if (artworkUri != null) setArtworkUri(artworkUri) }
            .build()
        val builder = MediaItem.Builder()
            .setMediaId(playbackAttempt.toString())
            .setUri(videoUri)
            .setMediaMetadata(mediaMetadata)
        if (mimeType != null) builder.setMimeType(mimeType)
        if (subConfigs.isNotEmpty()) builder.setSubtitleConfigurations(subConfigs)
        val dataSource = DefaultDataSource.Factory(
            context,
            DefaultHttpDataSource.Factory().setReadTimeoutMs(STREAM_READ_TIMEOUT_MS)
        )
        val headers = sourceHeaders
        val sourceFactory = if (headers.isEmpty()) dataSource else ResolvingDataSource.Factory(dataSource) { request ->
            if (request.uri.toString() == externalSub?.url) request else request.withAdditionalHeaders(headers)
        }
        val source = DefaultMediaSourceFactory(sourceFactory).createMediaSource(builder.build())
        val startMs = if (resumeAfterSwitch != C.TIME_UNSET && resumeAfterSwitch > 0L) {
            resumeAfterSwitch.also { resumeAfterSwitch = C.TIME_UNSET }
        } else {
            val saved = savedPositionMs ?: 0L
            if (saved >= 10_000L) {
                savedPositionMs = 0L
                saved
            } else C.TIME_UNSET
        }
        exoPlayer.setMediaSource(source, startMs)
        exoPlayer.playbackParameters = PlaybackParameters(if (isSpeedHold2x) 2.0f else playbackSpeed)
        exoPlayer.prepare()
        exoPlayer.playWhenReady = playAfterSwitch
    }

    fun enterPip() {
        if (!supportsPip) return
        val activity = context as? Activity ?: return
        if (pipController != null) {
            pipController.enterPipNow(activity)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            try {
                val params = PictureInPictureParams.Builder()
                    .setAspectRatio(videoAspectRatio)
                    .build()
                activity.enterPictureInPictureMode(params)
            } catch (_: Exception) {}
        }
    }

    LaunchedEffect(isInPipMode) {
        if (isInPipMode) {
            wasInPip = true
            showControls = false
            showFullSettingsPage = false
            if (showSnippetEditor) {
                snippetPreviewPlaying = false
                showSnippetEditor = false
                snippetPanelHeightPx = 0
            }
        }
    }

    DisposableEffect(context, lifecycle, exoPlayer) {
        val activity = context as? Activity
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && wasInPip && activity?.isInPictureInPictureMode != true) {
                wasInPip = false
                exoPlayer.pause()
            } else if (event == Lifecycle.Event.ON_RESUME && activity?.isInPictureInPictureMode != true) {
                wasInPip = false
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            isAttached = false
            lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(media.mediaId, episodeNum) {
        if (media.genres.isEmpty() && media.tags.isEmpty()) {
            launch {
                runCatching {
                    AniListClient.getMediaDetail(media.mediaId)
                }.onSuccess { detailed ->
                    advisoryMedia = detailed
                }
            }
        }
        launch {
            runCatching {
                AniScheduleRepository.getDubSchedule(media.mediaId)
            }.onSuccess { info ->
                dubScheduleInfo = info
            }
        }
        // Fetch AniSkip & OpenSubtitles even on offline downloads whenever online (non-blocking)
        if (!TorrentStreamService.hasActiveInternetConnection(context)) return@LaunchedEffect
        launch {
            try {
                val mappings = CrunchyrollStreamEngine.getAnimeMappings(
                    anilistId = media.mediaId,
                    fallbackTitle = media.title,
                    includeEpisodeMetadata = false,
                    candidateTitles = media.candidateTitlesForStream,
                    isAdult = isExplicitAdultAnime(media.isAdult, media.genres)
                )
                skipIntervals = CrunchyrollStreamEngine.getAniSkipIntervals(mappings.malId, episodeNum)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
        launch {
            try {
                openSubtitlesList = CrunchyrollStreamEngine.fetchOpenSubtitles(
                    anilistId = media.mediaId,
                    animeTitle = media.title,
                    episodeNum = episodeNum,
                    isMovie = media.format == "MOVIE",
                    candidateTitles = media.candidateTitlesForStream,
                    isAdult = isExplicitAdultAnime(media.isAdult, media.genres)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
    }

    fun capturePlaybackState() {
        if (exoPlayer.currentMediaItem == null) return
        val position = exoPlayer.currentPosition
        if (exoPlayer.duration > 0 || position > 0) resumeAfterSwitch = position.coerceAtLeast(0L)
        playAfterSwitch = exoPlayer.playWhenReady
    }

    fun stopTorrent() {
        val requestId = expectedTorrentRequest
        expectedTorrentRequest = null
        if (requestId != null) TorrentStreamService.stopStream(requestId)
    }

    fun resetPlayback(stopPreviousTorrent: Boolean = true) {
        capturePlaybackState()
        playbackAttempt++
        autoPlayCountdown = null
        activeSkipInterval = null
        playbackTracks = Tracks.EMPTY
        isPlayerBuffering = true
        hasRenderedFrame = false
        isSeekable = false
        exoPlayer.stop()
        exoPlayer.clearMediaItems()
        if (stopPreviousTorrent) stopTorrent()
    }

    fun useOpenSubtitle(sub: ExternalSubtitleItem?) {
        val current = exoPlayer.currentMediaItem?.localConfiguration ?: return
        selectedOpenSub = sub
        subtitlesEnabled = true
        resetPlayback(stopPreviousTorrent = false)
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverridesOfType(C.TRACK_TYPE_TEXT)
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setPreferredTextLanguage(sub?.langCode ?: "en")
            .build()
        prepareVideo(current.uri, current.mimeType)
    }

    fun playStream(chosen: StreamLink) {
        selectedStream = chosen
        attemptedSources.add(chosen.playbackIdentity)
        waitingForAlternative = null
        activeQuality = chosen.quality
        resolveError = null
        resetPlayback(stopPreviousTorrent = !chosen.isTorrent)
        sourceHeaders = if (chosen.isTorrent) emptyMap() else chosen.headers
        sourceSubtitles = chosen.subtitles
        val sourceAudio = chosen.audioType.takeIf { it == "SUB" || it == "DUB" } ?: activeAudioMode
        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
            .clearOverrides()
            .setPreferredAudioLanguage(if (sourceAudio == "DUB") "en" else "ja")
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !(subtitlesEnabled ?: (sourceAudio != "DUB")))
            .setPreferredTextLanguage(selectedOpenSub?.langCode ?: "en")
            .build()

        if (chosen.isTorrent) {
            expectedTorrentRequest = TorrentStreamService.startStream(
                context = context,
                magnetUri = chosen.url,
                fileIdx = chosen.fileIdx,
                animeTitle = media.title,
                episodeNum = episodeNum
            )
        } else {
            prepareVideo(Uri.parse(chosen.url), null)
        }
    }

    fun openPlaybackSettings(videoSourcesFirst: Boolean = false) {
        showVideoSourcesFirst = videoSourcesFirst
        showFullSettingsPage = true
    }

    fun selectVideoSource(stream: StreamLink) {
        showFullSettingsPage = false
        val audio = activeAudioMode
        val preference = PlaybackSourcePreference.from(stream, audio)
        persistenceScope.launch {
            prefs.savePlaybackSourcePreference(media.mediaId, episodeNum, audio, preference)
        }
        if (stream.playbackIdentity != selectedStream?.playbackIdentity ||
            resolveError != null || waitingForAlternative != null
        ) {
            attemptedSources.clear()
            playStream(stream)
        }
    }

    var streamReload by remember { mutableIntStateOf(0) }
    val isExplicitAdult = isExplicitAdultAnime(media.isAdult, media.genres)
    var triedAdultFallback by remember(media.mediaId, episodeNum) { mutableStateOf(false) }
    val canTryAdultFallback = isExplicitAdult && !triedAdultFallback &&
        AdultStreamFallback.supports(media.mediaId, episodeNum, media.candidateTitlesForStream)

    // Auto-attach standalone English subtitles (e.g., Hstream .ass/.vtt) when playing an unsubbed adult torrent/offline file
    LaunchedEffect(isExplicitAdult, hasRenderedFrame, playbackTracks, openSubtitlesList, selectedStream, isOfflinePlayback) {
        if (!isExplicitAdult || !hasRenderedFrame || selectedOpenSub != null || subtitlesEnabled == false) return@LaunchedEffect
        if (autoAppliedAdultSubAttempt == playbackAttempt) return@LaunchedEffect
        if (sourceSubtitles.isNotEmpty()) return@LaunchedEffect
        if (!isOfflinePlayback && selectedStream?.isTorrent != true) return@LaunchedEffect
        val hasEmbeddedText = playbackTracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
        if (hasEmbeddedText) return@LaunchedEffect
        val englishExt = openSubtitlesList.firstOrNull { it.langCode == "en" || it.langCode == "eng" } ?: return@LaunchedEffect
        autoAppliedAdultSubAttempt = playbackAttempt
        useOpenSubtitle(englishExt)
    }

    fun emptySearchMessage(incomplete: Boolean): String = when {
        !LocalLibraryStore.isNetworkAvailable(context) -> "You're offline. Reconnect to search for sources."
        incomplete -> "Couldn't finish checking sources for episode $episodeNum. Try again."
        isExplicitAdult -> "No verified source for episode $episodeNum."
        else -> "No playable source found for episode $episodeNum."
    }

    fun nextUntriedSource(streams: List<StreamLink>): StreamLink? {
        val untried = streams.filter { it.playbackIdentity !in attemptedSources }
        return untried.firstOrNull { !it.isTorrent || it.seeders != 0 } ?: untried.firstOrNull()
    }

    LaunchedEffect(streamReload) {
        var startFallback: Job? = null
        try {
            isResolvingStreams = true
            resolveError = null
            waitingForAlternative = null
            pendingUndubbedStreams = null
            isTemporarySubFallback = false
            slowBufferMessage = null
            dismissedSlowBanner = false
            initialLoadStartedAt = SystemClock.elapsedRealtime()
            activeStallStartedAt = 0L
            recentStallTimestamps.clear()
            selectedStream = null
            attemptedSources.clear()
            triedAdultFallback = false
            resetPlayback()
            rankedStreams = emptyList()
            val loadSpeed = async {
                prefs.playbackSpeed.first().coerceIn(0.5f, 3.0f)
            }
            val loadPosition = async {
                if (savedPositionMs == null && prefs.rememberPosition.first()) {
                    prefs.getPositionFlow(media.mediaId, episodeNum).first().coerceAtLeast(0) * 1000L
                } else null
            }
            val offlineEntry = if (skipOffline) null else {
                TorrentStreamService.getCompletedOfflineEpisode(context, media.mediaId, episodeNum)
            }
            val offlineNeedsVerifiedSource = offlineEntry?.let { entry ->
                !entry.canPlayWithRating(isExplicitAdult, media.hasKnownAdultRating)
            } ?: false
            val resolvedSpeed = loadSpeed.await()
            playbackSpeed = resolvedSpeed
            exoPlayer.playbackParameters = PlaybackParameters(resolvedSpeed)
            if (savedPositionMs == null) savedPositionMs = loadPosition.await() ?: 0L
            if (offlineEntry != null && !offlineNeedsVerifiedSource) {
                isOfflinePlayback = true
                isResolvingStreams = false
                activeQuality = offlineEntry.quality
                sourceHeaders = emptyMap()
                val offlineFile = File(offlineEntry.vaultFilePath)
                sourceSubtitles = kotlinx.coroutines.withContext(Dispatchers.IO) {
                    NanamiCastSubtitleHelper.loadOfflineVttFiles(offlineFile, context.cacheDir)
                }.map { SubtitleTrack(url = Uri.fromFile(it.file).toString(), language = it.language) }
                if (offlineEntry.audioType != "DUAL_AUDIO") activeAudioMode = offlineEntry.audioType
                if (offlineEntry.audioType != "SUB") detectedDualOrDubInStreams = true
                exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                    .setPreferredAudioLanguage(if (activeAudioMode == "DUB") "en" else "ja")
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !(subtitlesEnabled ?: (activeAudioMode != "DUB")))
                    .build()
                prepareVideo(Uri.fromFile(offlineFile), null)
                return@LaunchedEffect
            }
            if (offlineOnly) {
                isPlayerBuffering = false
                resolveError = if (offlineNeedsVerifiedSource) {
                    "Download this episode again from a verified source to watch it offline."
                } else {
                    "This episode is unavailable offline. Download it again to play it here."
                }
                return@LaunchedEffect
            }

            isOfflinePlayback = false
            val prefQual = prefs.preferredQuality.first()
            val savedSource = prefs.playbackSourcePreference(media.mediaId, episodeNum, activeAudioMode).first()
            val streams = CrunchyrollStreamEngine.resolveRankedStreams(
                anilistId = media.mediaId,
                animeTitle = media.title,
                episodeNum = episodeNum,
                preferredAudio = activeAudioMode,
                preferredQuality = prefQual,
                isMovie = media.format == "MOVIE",
                altTitles = media.candidateTitlesForStream,
                isStandalone = media.isStandaloneFeature,
                isAdult = media.isAdult,
                genres = media.genres,
                isMusicOrConcert = media.isMusicOrConcert,
                trailerYoutubeId = media.trailerYoutubeId,
                externalLinks = media.externalLinks,
                onStreamsUpdated = { options ->
                    rankedStreams = options
                    if (options.any { it.audioType == "DUAL_AUDIO" || it.audioType == "DUB" }) {
                        detectedDualOrDubInStreams = true
                    }
                    val candidates = options.filter {
                        it.playbackIdentity !in attemptedSources && (!it.isTorrent || it.seeders != 0)
                    }
                    if (selectedStream == null || waitingForAlternative != null) {
                        val remembered = savedSource.takeIf { selectedStream == null }
                        val preferred = if (remembered != null) {
                            remembered.pick(candidates, partial = true)
                        } else {
                            candidates.firstOrNull { it.audioType == activeAudioMode || it.audioType == "DUAL_AUDIO" }
                        }
                        if (preferred != null) {
                            startFallback?.cancel()
                            playStream(preferred)
                        } else if (activeAudioMode != "DUB" && candidates.isNotEmpty() && startFallback?.isActive != true) {
                            startFallback = launch {
                                delay(if (remembered == null) 750L else 3_000L)
                                if (selectedStream == null || waitingForAlternative != null) {
                                    val available = rankedStreams.filter {
                                        it.playbackIdentity !in attemptedSources && (!it.isTorrent || it.seeders != 0)
                                    }
                                    (remembered.takeIf { selectedStream == null }?.pick(available)
                                        ?: available.firstOrNull())?.let(::playStream)
                                }
                            }
                        }
                    }
                }
            )
            startFallback?.cancel()
            rankedStreams = streams
            triedAdultFallback = AdultStreamFallback.containsSource(streams) ||
                streams.none { !it.isTorrent || it.seeders != 0 }
            isResolvingStreams = false
            if (selectedStream == null || waitingForAlternative != null) {
                val hasDubStream = streams.any {
                    (it.audioType == "DUB" || it.audioType == "DUAL_AUDIO") && (!it.isTorrent || it.seeders != 0)
                }
                if (activeAudioMode == "DUB" && !hasDubStream && streams.isNotEmpty() && !isExplicitAdult) {
                    if (latestAutoFallbackSub) {
                        isTemporarySubFallback = true
                        subtitlesEnabled = true
                        val fallbackSub = nextUntriedSource(streams)
                        if (fallbackSub != null) playStream(fallbackSub)
                        else {
                            isPlayerBuffering = false
                            resolveError = waitingForAlternative ?: emptySearchMessage(incomplete = false)
                            waitingForAlternative = null
                        }
                    } else {
                        isPlayerBuffering = false
                        pendingUndubbedStreams = streams
                    }
                } else {
                    val remaining = savedSource.takeIf { selectedStream == null }?.pick(streams) ?: nextUntriedSource(streams)
                    if (remaining != null) playStream(remaining)
                    else {
                        isPlayerBuffering = false
                        resolveError = waitingForAlternative ?: emptySearchMessage(incomplete = false)
                        waitingForAlternative = null
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: StreamSearchIncompleteException) {
            isPlayerBuffering = false
            resolveError = waitingForAlternative ?: emptySearchMessage(incomplete = true)
            waitingForAlternative = null
        } catch (_: StreamMatchUnverifiedException) {
            isPlayerBuffering = false
            resolveError = "Found listings, but couldn't confirm a match for episode $episodeNum."
            waitingForAlternative = null
        } catch (_: Exception) {
            if (selectedStream == null || waitingForAlternative != null) {
                isPlayerBuffering = false
                resolveError = waitingForAlternative ?: "Could not find sources for this episode. Try again."
                waitingForAlternative = null
            }
        } finally {
            startFallback?.cancel()
            isResolvingStreams = false
        }
    }

    fun handlePlaybackFailure(message: String) {
        val next = nextUntriedSource(rankedStreams)
        if (!isOfflinePlayback && next != null) {
            playStream(next)
        } else {
            resetPlayback()
            isPlayerBuffering = false
            if (!isOfflinePlayback && isResolvingStreams) waitingForAlternative = message
            else resolveError = message
        }
    }

    LaunchedEffect(resolveError, streamReload) {
        if (resolveError == null || selectedStream == null || isOfflinePlayback || offlineOnly || !canTryAdultFallback) {
            return@LaunchedEffect
        }
        triedAdultFallback = true
        val failedAttempt = playbackAttempt
        val sources = AdultStreamFallback.resolve(media.mediaId, episodeNum, media.candidateTitlesForStream)
        if (sources.isNotEmpty() && resolveError != null && playbackAttempt == failedAttempt) {
            rankedStreams = (rankedStreams + sources).distinctBy { it.playbackIdentity }
            playStream(sources.first())
        }
    }

    val hasFallback = canTryAdultFallback || rankedStreams.any { it.playbackIdentity !in attemptedSources }
    val torrentReady = torrentConnection?.isReady == true
    LaunchedEffect(playbackAttempt, hasRenderedFrame, hasFallback, torrentReady) {
        val source = selectedStream ?: return@LaunchedEffect
        if (hasRenderedFrame || resolveError != null || waitingForAlternative != null) {
            return@LaunchedEffect
        }
        val timeoutMs = when {
            source.isTorrent && hasFallback -> 45_000L
            source.isTorrent && !torrentReady -> return@LaunchedEffect
            hasFallback -> 15_000L
            else -> 30_000L
        }
        val attempt = playbackAttempt
        delay(timeoutMs)
        if (attempt == playbackAttempt && !hasRenderedFrame && resolveError == null && waitingForAlternative == null) {
            handlePlaybackFailure("This source took too long to start.")
        }
    }

    LaunchedEffect(torrentConnection, expectedTorrentRequest) {
        val connection = torrentConnection ?: return@LaunchedEffect
        if (connection.error != null) {
            android.util.Log.w("NanamiPlayer", "Source failed: ${connection.phase}")
            handlePlaybackFailure(connection.error)
        } else if (connection.isReady && connection.url != null &&
            exoPlayer.currentMediaItem?.localConfiguration?.uri?.toString() != connection.url
        ) {
            val url = connection.url
            val mime = when {
                url.endsWith(".mp4") -> MimeTypes.VIDEO_MP4
                url.endsWith(".webm") -> MimeTypes.VIDEO_WEBM
                else -> MimeTypes.APPLICATION_MATROSKA
            }
            prepareVideo(Uri.parse(url), mime)
        }
    }

    val latestListener by rememberUpdatedState(object : Player.Listener {
        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            wantsPlayback = playWhenReady
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            wantsPlayback = exoPlayer.playWhenReady
            refreshSeekabilityAndDuration()
        }

        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            refreshSeekabilityAndDuration()
        }

        override fun onPlaybackStateChanged(state: Int) {
            isPlayerBuffering = state == Player.STATE_BUFFERING || (state == Player.STATE_IDLE && resolveError == null)
            if (state == Player.STATE_READY) {
                refreshSeekabilityAndDuration()
                val duration = totalDuration.longValue
                savedPositionMs?.let { position ->
                    savedPositionMs = 0L
                    if (isSeekable && duration > 45_000L && position in 10_000..(duration - 25_000)) {
                        exoPlayer.seekTo(position)
                        currentPosition.longValue = position
                    }
                }
            } else if (state == Player.STATE_ENDED) {
                markWatched()
                if (hasNextEpisode && latestAutoplayNext) {
                    autoPlayCountdown = 5
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width > 0 && videoSize.height > 0) {
                videoAspectRatio = Rational(videoSize.width, videoSize.height)
            }
        }

        override fun onRenderedFirstFrame() {
            refreshSeekabilityAndDuration()
            if (!hasRenderedFrame && !isInPipMode && !isScreenLocked) showControls = true
            hasRenderedFrame = true
        }

        override fun onTracksChanged(tracks: Tracks) {
            playbackTracks = tracks
            if (findAudioTrack(tracks, "DUB") != null) detectedDualOrDubInStreams = true

            // Keep SUB/DUB badge accurate when user selects an audio track inside a dual-audio MKV
            for (group in tracks.groups) {
                if (group.type != C.TRACK_TYPE_AUDIO) continue
                for (i in 0 until group.length) {
                    if (group.isTrackSelected(i)) {
                        val lang = group.getTrackFormat(i).language.orEmpty().lowercase().substringBefore('-').substringBefore('_')
                        if (lang in setOf("en", "eng", "english") && !isTemporarySubFallback) {
                            activeAudioMode = "DUB"
                        } else if (lang in setOf("ja", "jpn", "japanese") && !isTemporarySubFallback) {
                            activeAudioMode = "SUB"
                        }
                    }
                }
            }

            // Ensure Dual-Audio MKVs honor the chosen SUB/DUB mode even if Japanese is flagged default in the container
            if (autoAppliedAudioAttempt != playbackAttempt && tracks.groups.any { it.type == C.TRACK_TYPE_AUDIO }) {
                val desiredAudio = selectedStream?.audioType?.takeIf { it == "SUB" || it == "DUB" } ?: activeAudioMode
                if (applyPreferredAudioTrack(exoPlayer, desiredAudio)) {
                    autoAppliedAudioAttempt = playbackAttempt
                }
            }

            val sub = selectedOpenSub
            if (selectExternalTrackOnLoad && sub != null) {
                val label = sub.langName
                for (group in tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }) {
                    val trackIndex = (0 until group.length).firstOrNull { group.getTrackFormat(it).label == label }
                    if (trackIndex != null) {
                        selectExternalTrackOnLoad = false
                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
                            .build()
                        break
                    }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val failedAttempt = exoPlayer.currentMediaItem?.mediaId ?: return
            scope.launch {
                if (failedAttempt != playbackAttempt.toString()) return@launch
                if (selectedOpenSub != null) {
                    useOpenSubtitle(null)
                    return@launch
                }
                android.util.Log.w("NanamiPlayer", "Playback failed: ${error.errorCodeName} (${torrentConnection?.phase ?: "media"})")
                val reason = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
                    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ->
                        "This device couldn't decode this source."
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
                        "Couldn't connect to this playback source."
                    else -> "Couldn't play this source."
                }
                handlePlaybackFailure(reason)
            }
        }
    })

    DisposableEffect(exoPlayer) {
        val sessionPlayer = object : ForwardingPlayer(exoPlayer) {
            override fun getAvailableCommands(): Player.Commands {
                val builder = super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_PLAY_PAUSE)
                    .add(Player.COMMAND_SEEK_BACK)
                    .add(Player.COMMAND_SEEK_FORWARD)
                    .add(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                if (latestHasNextEpisode) {
                    builder.add(Player.COMMAND_SEEK_TO_NEXT)
                    builder.add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                }
                if (latestHasPrevEpisode) {
                    builder.add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    builder.add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                }
                return builder.build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> latestHasNextEpisode
                    Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> latestHasPrevEpisode
                    else -> super.isCommandAvailable(command)
                }
            }

            override fun play() {
                if (playbackState == Player.STATE_ENDED) {
                    autoPlayCountdown = null
                    seekToDefaultPosition()
                }
                super.play()
            }

            override fun seekToNext() {
                if (latestHasNextEpisode) {
                    autoPlayCountdown = null
                    latestOnSwitchEpisode(episodeNum + 1)
                }
            }

            override fun seekToNextMediaItem() = seekToNext()

            override fun seekToPrevious() {
                if (latestHasPrevEpisode) {
                    autoPlayCountdown = null
                    latestOnSwitchEpisode(episodeNum - 1)
                }
            }

            override fun seekToPreviousMediaItem() = seekToPrevious()
        }

        val sessionActivityIntent = context.packageManager.getLaunchIntentForPackage(context.packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }?.let { launch ->
            PendingIntent.getActivity(
                context,
                9001,
                launch,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val mediaSession = runCatching {
            MediaSession.Builder(context, sessionPlayer)
                .setId("nanami_anime_${media.mediaId}_${episodeNum}_${SystemClock.elapsedRealtime()}")
                .apply { if (sessionActivityIntent != null) setSessionActivity(sessionActivityIntent) }
                .build()
        }.getOrNull()
        if (mediaSession != null) {
            PlayerForegroundService.attach(context, mediaSession)
        }

        val mediaKeyHandler: (KeyEvent) -> Boolean = { key ->
            when (key.keyCode) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> {
                    if (exoPlayer.playbackState == Player.STATE_ENDED) {
                        autoPlayCountdown = null
                        exoPlayer.seekToDefaultPosition()
                        exoPlayer.play()
                    } else if (exoPlayer.playWhenReady) {
                        exoPlayer.pause()
                    } else {
                        exoPlayer.play()
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> {
                    if (exoPlayer.playbackState == Player.STATE_ENDED) {
                        autoPlayCountdown = null
                        exoPlayer.seekToDefaultPosition()
                    }
                    exoPlayer.play()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    exoPlayer.pause()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_STOP -> {
                    exoPlayer.pause()
                    true
                }
                KeyEvent.KEYCODE_MEDIA_NEXT -> {
                    if (latestHasNextEpisode) {
                        autoPlayCountdown = null
                        latestOnSwitchEpisode(episodeNum + 1)
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                    if (latestHasPrevEpisode) {
                        autoPlayCountdown = null
                        latestOnSwitchEpisode(episodeNum - 1)
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (isSeekable) {
                        val next = (exoPlayer.currentPosition + 10_000L).coerceAtLeast(0L)
                        exoPlayer.seekTo(next)
                        currentPosition.longValue = next
                    }
                    true
                }
                KeyEvent.KEYCODE_MEDIA_REWIND -> {
                    if (isSeekable) {
                        val prev = (exoPlayer.currentPosition - 10_000L).coerceAtLeast(0L)
                        exoPlayer.seekTo(prev)
                        currentPosition.longValue = prev
                    }
                    true
                }
                else -> false
            }
        }
        ActiveMediaKeyBridge.handler = mediaKeyHandler

        val listener = object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) =
                latestListener.onPlayWhenReadyChanged(playWhenReady, reason)
            override fun onIsPlayingChanged(isPlaying: Boolean) =
                latestListener.onIsPlayingChanged(isPlaying)
            override fun onTimelineChanged(timeline: Timeline, reason: Int) =
                latestListener.onTimelineChanged(timeline, reason)
            override fun onPlaybackStateChanged(state: Int) =
                latestListener.onPlaybackStateChanged(state)
            override fun onVideoSizeChanged(videoSize: VideoSize) =
                latestListener.onVideoSizeChanged(videoSize)
            override fun onRenderedFirstFrame() =
                latestListener.onRenderedFirstFrame()
            override fun onTracksChanged(tracks: Tracks) =
                latestListener.onTracksChanged(tracks)
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                val combined = cueGroup.cues
                    .mapNotNull { it.text?.toString()?.trim() }
                    .filter { it.isNotEmpty() }
                    .joinToString("\n")
                liveCueRecorder.onCues(exoPlayer.currentPosition.coerceAtLeast(0L), combined)
                if (combined.isNotEmpty()) cueCaptureVersion++
            }
            override fun onPlayerError(error: PlaybackException) =
                latestListener.onPlayerError(error)
        }
        exoPlayer.addListener(listener)

        onDispose {
            if (ActiveMediaKeyBridge.handler === mediaKeyHandler) {
                ActiveMediaKeyBridge.handler = null
            }
            val ended = exoPlayer.playbackState == Player.STATE_ENDED
            val position = if (exoPlayer.currentMediaItem != null) {
                exoPlayer.currentPosition
            } else {
                resumeAfterSwitch
            }
            val posSec = (position / 1000L).coerceAtLeast(0L)
            persistenceScope.launch {
                if (latestRememberPosition && (ended || posSec > 5)) {
                    prefs.savePosition(media.mediaId, episodeNum, if (ended) 0L else posSec)
                }
            }
            exoPlayer.removeListener(listener)
            if (mediaSession != null) {
                PlayerForegroundService.detach(context, mediaSession)
                runCatching { mediaSession.release() }
            }
            exoPlayer.release()
            snippetPersistJob?.cancel()
            snippetExportJob?.cancel()
            snippetExporter.cancel()
            stopTorrent()
        }
    }

    // Fast, smooth 150ms position & 80% watch scrobble loop
    LaunchedEffect(exoPlayer, skipIntervals, autoSkipIntro) {
        var lastSavedPosition = 0L
        while (true) {
            val rawPos = exoPlayer.currentPosition.coerceAtLeast(0L)
            val rawBuf = exoPlayer.bufferedPosition.coerceAtLeast(0L)
            if (!isScrubbing) {
                currentPosition.longValue = rawPos
            }
            bufferedPosition.longValue = rawBuf
            refreshSeekabilityAndDuration()

            val position = currentPosition.longValue
            val duration = totalDuration.longValue

            val posSec = position / 1000.0
            val matchedSkip = skipIntervals.firstOrNull { posSec >= it.startTimeSeconds && posSec < it.endTimeSeconds - 1.0 }
            activeSkipInterval = matchedSkip

            if (matchedSkip != null && autoSkipIntro && exoPlayer.isPlaying &&
                matchedSkip.skipType.equals("op", ignoreCase = true)
            ) {
                val target = (matchedSkip.endTimeSeconds * 1000).toLong()
                exoPlayer.seekTo(target)
                currentPosition.longValue = target
            }

            // Mark watched at configured N% threshold (default 80%; works offline & in guest mode!)
            if (duration > 15_000L && !hasScrobbled80Percent) {
                val threshold = latestTrackWatchedPercent.coerceIn(10, 100) / 100.0
                val ratio = position.toDouble() / duration.toDouble()
                if (ratio >= threshold) {
                    markWatched()
                }
            }

            if (latestRememberPosition && position > 5_000L && abs(position - lastSavedPosition) >= 10_000L) {
                prefs.savePosition(media.mediaId, episodeNum, position / 1000L)
                lastSavedPosition = position
            }

            delay(if (showControls && hasRenderedFrame) 150 else 500)
        }
    }

    LaunchedEffect(autoPlayCountdown) {
        val count = autoPlayCountdown ?: return@LaunchedEffect
        if (count <= 0) {
            autoPlayCountdown = null
            onSwitchEpisode(episodeNum + 1)
        } else {
            delay(1000)
            if (autoPlayCountdown != null) {
                autoPlayCountdown = count - 1
            }
        }
    }

    LaunchedEffect(showSnippetEditor, snippetPreviewPlaying, snippetRange) {
        if (!showSnippetEditor || !snippetPreviewPlaying) return@LaunchedEffect
        val cur = exoPlayer.currentPosition
        if (cur < snippetRange.startMs || cur >= snippetRange.endMs) {
            exoPlayer.seekTo(snippetRange.startMs)
            currentPosition.longValue = snippetRange.startMs
        }
        exoPlayer.play()
        while (showSnippetEditor && snippetPreviewPlaying) {
            val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
            currentPosition.longValue = pos
            if (pos >= snippetRange.endMs) {
                exoPlayer.seekTo(snippetRange.startMs)
                currentPosition.longValue = snippetRange.startMs
            }
            delay(80L)
        }
    }

    LaunchedEffect(showControls, wantsPlayback, isScreenLocked, showFullSettingsPage, showSnippetEditor, hasRenderedFrame, controlsInteraction, isScrubbing) {
        if (showControls && (wantsPlayback || isScreenLocked) && hasRenderedFrame && !showFullSettingsPage && !showSnippetEditor && !isScrubbing) {
            delay(4000)
            showControls = false
        }
    }

    LaunchedEffect(isPlayerBuffering, hasRenderedFrame) {
        showRebuffering = false
        if (isPlayerBuffering && hasRenderedFrame) {
            delay(250)
            showRebuffering = true
            val now = SystemClock.elapsedRealtime()
            activeStallStartedAt = now
            recentStallTimestamps.removeAll { now - it > 90_000L }
            recentStallTimestamps.add(now)
        } else {
            activeStallStartedAt = 0L
        }
    }

    // Wave 3 Slow-Buffering Detector: recommends "Download Instead" on slow startup, 8s+ stalls, range_wait, or rebuffer loops
    LaunchedEffect(
        isPlayerBuffering,
        hasRenderedFrame,
        resolveError,
        isOfflinePlayback,
        offlineOnly,
        isTv,
        dismissedSlowBanner,
        pendingUndubbedStreams,
        torrentConnection?.phase,
        torrentConnection?.speedKbps
    ) {
        if (isOfflinePlayback || offlineOnly || isTv || dismissedSlowBanner || pendingUndubbedStreams != null) {
            if (isOfflinePlayback || offlineOnly || dismissedSlowBanner) slowBufferMessage = null
            return@LaunchedEffect
        }
        fun formatSlowSpeedSuffix(kbps: Int): String = when {
            kbps in 1..1023 -> " ($kbps KB/s)"
            else -> ""
        }
        val speedKbps = torrentConnection?.speedKbps ?: 0
        val speedSuffix = formatSlowSpeedSuffix(speedKbps)

        if (torrentConnection?.phase == "range_wait" && speedKbps < 1024) {
            slowBufferMessage = "Buffering slowly$speedSuffix"
            return@LaunchedEffect
        }
        if (recentStallTimestamps.size >= 3) {
            slowBufferMessage = "Frequent rebuffering$speedSuffix"
            return@LaunchedEffect
        }
        if (!hasRenderedFrame && resolveError == null) {
            val elapsed = SystemClock.elapsedRealtime() - initialLoadStartedAt
            val waitTarget = when {
                speedKbps >= 1024 -> 28_000L
                speedKbps in 1..320 -> 11_000L
                else -> 16_000L
            }
            val remaining = (waitTarget - elapsed).coerceAtLeast(0L)
            if (remaining > 0L) delay(remaining)
            if (!hasRenderedFrame && resolveError == null && !dismissedSlowBanner && pendingUndubbedStreams == null) {
                val curSpeed = torrentConnection?.speedKbps ?: 0
                val curSuffix = formatSlowSpeedSuffix(curSpeed)
                slowBufferMessage = if (curSpeed >= 1024) {
                    "Taking a while to start"
                } else {
                    "Taking a while to buffer$curSuffix"
                }
            }
        } else if (isPlayerBuffering && hasRenderedFrame && resolveError == null) {
            delay(8_000L)
            if (isPlayerBuffering && hasRenderedFrame && resolveError == null && !dismissedSlowBanner) {
                val curSpeed = torrentConnection?.speedKbps ?: 0
                val curSuffix = formatSlowSpeedSuffix(curSpeed)
                slowBufferMessage = "Buffering slowly$curSuffix"
            }
        }
    }

    LaunchedEffect(zoomToastTick) {
        if (zoomToastTick > 0) {
            delay(1_100L)
            zoomToastText = ""
        }
    }

    LaunchedEffect(hasRenderedFrame) {
        if (hasRenderedFrame && !hasShownOpeningAdvisory) {
            hasShownOpeningAdvisory = true
            showOpeningAdvisory = true
            delay(3800)
            showOpeningAdvisory = false
        }
    }

    LaunchedEffect(gestureHideTick) {
        if (gestureHideTick > 0) {
            delay(900)
            gestureHudVisible = false
        }
    }

    LaunchedEffect(doubleTapTick) {
        if (doubleTapTick > 0) {
            delay(750)
            doubleTapVisible = false
            delay(200)
            if (!doubleTapVisible) doubleTapDeltaSec = 0
        }
    }

    fun persistSnippetConfig(
        range: SnippetRange = snippetRange,
        burnSubs: Boolean = snippetBurnSubtitles,
        collapsed: Boolean = snippetControlsCollapsed
    ) {
        persistenceScope.launch {
            prefs.saveSnippetConfig(
                mediaId = media.mediaId,
                ep = episodeNum,
                config = SavedEpisodeSnippetConfig(
                    startMs = range.startMs,
                    endMs = range.endMs,
                    burnSubtitles = burnSubs,
                    controlsCollapsed = collapsed
                )
            )
        }
    }

    fun dismissSnippetEditor() {
        snippetExportJob?.cancel()
        snippetExportJob = null
        snippetExporter.cancel()
        snippetPreviewPlaying = false
        showSnippetEditor = false
        snippetPanelHeightPx = 0
        snippetExportState = SnippetExportState.Idle
        showControls = true
        controlsInteraction++
    }

    fun resolveActiveExternalSubtitle(): Pair<String?, Map<String, String>> {
        val openSub = selectedOpenSub
        if (openSub != null && openSub.url.isNotBlank()) {
            return openSub.url to emptyMap()
        }
        val preferredSourceSub = sourceSubtitles.firstOrNull {
            it.language.startsWith("en", ignoreCase = true)
        } ?: sourceSubtitles.firstOrNull()
        if (preferredSourceSub != null && preferredSourceSub.url.isNotBlank()) {
            return preferredSourceSub.url to sourceHeaders
        }
        val fallbackOpenSub = openSubtitlesList.firstOrNull {
            it.langCode.equals("en", true) || it.langCode.equals("eng", true)
        }
        if (fallbackOpenSub != null && fallbackOpenSub.url.isNotBlank()) {
            return fallbackOpenSub.url to emptyMap()
        }
        return null to emptyMap()
    }

    fun startSnippetExport() {
        val uri = currentLoadedUri ?: return
        snippetPreviewPlaying = false
        exoPlayer.pause()
        liveCueRecorder.flush(exoPlayer.currentPosition.coerceAtLeast(0L))
        val (extSubUrl, extSubHeaders) = resolveActiveExternalSubtitle()
        val recordedCues = liveCueRecorder.snapshot()
        val audioSelection = captureCurrentClipAudioSelection(exoPlayer.currentTracks, activeAudioMode)
        snippetExportJob?.cancel()
        snippetExportJob = scope.launch {
            try {
                val saved = snippetExporter.exportToGallery(
                    videoUri = uri,
                    mimeType = currentLoadedMime,
                    headers = sourceHeaders,
                    animeTitle = media.title,
                    episodeNum = episodeNum,
                    range = snippetRange,
                    audioSelection = audioSelection,
                    burnSubtitles = snippetBurnSubtitles,
                    externalSubtitleUrl = extSubUrl,
                    externalSubtitleHeaders = extSubHeaders,
                    fallbackSubtitleCues = recordedCues,
                    subtitleBlackFill = subtitleBlackFill,
                    subtitleSize = subtitleSize,
                    onProgress = { progress -> snippetExportState = progress }
                )
                snippetExportState = saved
            } catch (_: CancellationException) {
                snippetExportState = SnippetExportState.Idle
            } catch (e: Exception) {
                val msg = e.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "Could not export snippet from this stream."
                snippetExportState = SnippetExportState.Error(msg)
            }
        }
    }

    val galleryPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (showSnippetEditor) {
            if (granted) startSnippetExport()
            else snippetExportState = SnippetExportState.Error("Allow storage access to save clips to your Gallery.")
        }
    }

    fun exportSnippetToGallery() {
        val permission = Manifest.permission.WRITE_EXTERNAL_STORAGE
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q &&
            ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
        ) {
            galleryPermission.launch(permission)
        } else {
            startSnippetExport()
        }
    }

    val isTheaterMode = rememberIsTheaterMode()
    val noMiniplayer = isTv || isTheaterMode

    BackHandler(enabled = !isMinimized && !isInPipMode) {
        when {
            showSnippetEditor -> dismissSnippetEditor()
            showFullSettingsPage -> showFullSettingsPage = false
            isScreenLocked -> {
                isScreenLocked = false
                showControls = true
                controlsInteraction++
            }
            noMiniplayer && showControls -> showControls = false
            !noMiniplayer && isFullscreen -> onRequestFullscreen(false)
            !noMiniplayer -> onMinimizedChange(true)
            else -> onBack()
        }
    }

    val canToggleChrome = hasRenderedFrame && resolveError == null && !isInPipMode && !showFullSettingsPage && !showSnippetEditor
    val controlsShowing = canToggleChrome && showControls && !isScreenLocked
    val episodeLabel = if (episodeTitle.equals("Episode $episodeNum", true) || episodeTitle.isBlank()) {
        "Episode $episodeNum"
    } else {
        "Episode $episodeNum · $episodeTitle"
    }
    val sourceAudio = selectedStream?.audioType?.takeIf { it == "SUB" || it == "DUB" } ?: activeAudioMode
    val englishSubtitle = if (sourceAudio == "SUB" && subtitlesEnabled != false && selectedOpenSub == null &&
        playbackTracks.groups.none { it.type == C.TRACK_TYPE_TEXT }
    ) {
        openSubtitlesList.firstOrNull { it.langCode.equals("en", true) || it.langCode.equals("eng", true) }
    } else null

    fun performSeekTo(targetMs: Long) {
        val clamped = if (totalDuration.longValue > 0L) targetMs.coerceIn(0L, totalDuration.longValue) else targetMs.coerceAtLeast(0L)
        exoPlayer.seekTo(clamped)
        currentPosition.longValue = clamped
        controlsInteraction++
    }

    fun jumpBy(offsetMs: Long) {
        if (!isSeekable) return
        val base = exoPlayer.currentPosition
        performSeekTo(base + offsetMs)
    }

    fun togglePlayPause() {
        if (exoPlayer.playbackState == Player.STATE_ENDED) {
            autoPlayCountdown = null
            exoPlayer.seekToDefaultPosition()
            exoPlayer.play()
        } else if (exoPlayer.playWhenReady) {
            exoPlayer.pause()
        } else {
            exoPlayer.play()
        }
        controlsInteraction++
    }

    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }

    fun readInitialBrightness(): Float {
        val activity = context as? Activity ?: return 0.5f
        val currentAttr = activity.window.attributes.screenBrightness
        if (currentAttr in 0.0f..1.0f) return currentAttr
        return runCatching {
            Settings.System.getInt(context.contentResolver, Settings.System.SCREEN_BRIGHTNESS, 128) / 255f
        }.getOrDefault(0.5f).coerceIn(0.05f, 1.0f)
    }

    fun applyBrightness(fraction: Float) {
        val activity = context as? Activity ?: return
        val clamped = fraction.coerceIn(0.02f, 1.0f)
        val lp = activity.window.attributes
        lp.screenBrightness = clamped
        activity.window.attributes = lp
        activeGestureIsBrightness = true
        gestureHudFraction = clamped
        gestureHudVisible = true
        gestureHideTick++
    }

    fun readInitialVolumeFraction(): Float {
        val am = audioManager ?: return 0.5f
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = am.getStreamVolume(AudioManager.STREAM_MUSIC).coerceIn(0, max)
        return cur.toFloat() / max.toFloat()
    }

    fun applyVolumeFraction(fraction: Float) {
        val am = audioManager ?: return
        val clamped = fraction.coerceIn(0f, 1f)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val targetStep = (clamped * max).roundToInt().coerceIn(0, max)
        if (targetStep != lastAppliedVolStep) {
            lastAppliedVolStep = targetStep
            runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, targetStep, 0) }
        }
        activeGestureIsBrightness = false
        gestureHudFraction = clamped
        gestureHudVisible = true
        gestureHideTick++
    }

    fun triggerDownloadInstead() {
        if (isTv) return
        val existing = currentEpisodeDownload
        if (existing != null && !existing.isCompleted && existing.state.isActiveOrQueued) return
        val epMeta = episodes.firstOrNull { it.episodeNumber == episodeNum }
        val candidates = selectDownloadCandidates(
            streams = rankedStreams,
            preferredAudio = activeAudioMode,
            requireVerifiedAdultEpisode = isExplicitAdult
        )
        if (candidates.isNotEmpty()) {
            val first = candidates.first()
            TorrentStreamService.startOfflineDownload(
                context = context,
                magnetUri = first.url,
                fileIdx = first.fileIdx,
                mediaId = media.mediaId,
                animeTitle = media.title,
                episodeNum = episodeNum,
                episodeTitle = episodeTitle.ifBlank { epMeta?.title ?: "Episode $episodeNum" },
                coverUrl = media.coverUrl,
                thumbnailUrl = epMeta?.thumbnail ?: media.bannerUrl ?: media.coverUrl,
                audioType = first.audioType,
                quality = first.quality,
                candidates = candidates,
                isAdultContent = isExplicitAdult.takeIf { media.hasKnownAdultRating }
            )
        } else {
            TorrentStreamService.enqueueOfflineBatch(
                context = context,
                requests = listOf(
                    OfflineBatchRequest(
                        anime = media,
                        episodeNum = episodeNum,
                        episodeTitle = episodeTitle.ifBlank { epMeta?.title ?: "Episode $episodeNum" },
                        thumbnailUrl = epMeta?.thumbnail ?: media.bannerUrl ?: media.coverUrl,
                        preferredAudio = activeAudioMode,
                        preferredQuality = activeQuality
                    )
                )
            )
        }
        // If user was stuck on initial prebuffer, pause live torrent stream so the offline download gets full bandwidth
        if (!hasRenderedFrame && selectedStream?.isTorrent == true) {
            stopTorrent()
        }
    }

    fun playOfflineCopy() {
        skipOffline = false
        slowBufferMessage = null
        dismissedSlowBanner = true
        streamReload++
    }

    val snippetVideoBottomInset by animateDpAsState(
        targetValue = if (showSnippetEditor && !snippetControlsCollapsed && !isInPipMode && !showFullSettingsPage && snippetPanelHeightPx > 0) {
            with(density) { snippetPanelHeightPx.toDp() } + 10.dp
        } else {
            0.dp
        },
        animationSpec = tween(200),
        label = "snippet_video_bottom_inset"
    )

    val playerRootFocus = remember { FocusRequester() }
    LaunchedEffect(controlsShowing, showFullSettingsPage, showSnippetEditor, resolveError, isMinimized) {
        if (!isMinimized && !controlsShowing && !showFullSettingsPage && !showSnippetEditor && resolveError == null) {
            runCatching { playerRootFocus.requestFocus() }
        }
    }

    val isCurrentlyPlaying = wantsPlayback && exoPlayer.playbackState != Player.STATE_ENDED
    LaunchedEffect(isCurrentlyPlaying) {
        onPlayingStateChanged(isCurrentlyPlaying)
    }

    val latestTogglePlayPause by rememberUpdatedState(::togglePlayPause)
    val latestJumpBy by rememberUpdatedState(::jumpBy)
    LaunchedEffect(pipController, isTv, isMinimized, isCurrentlyPlaying, hasRenderedFrame, resolveError, videoBoundsRect, videoAspectRatio) {
        val activity = context as? Activity ?: return@LaunchedEffect
        pipController?.onTogglePlayPause = { latestTogglePlayPause() }
        pipController?.onSeekDelta = { delta -> latestJumpBy(delta) }
        pipController?.updateState(
            activity = activity,
            eligible = supportsPip && !isMinimized && isCurrentlyPlaying && hasRenderedFrame && resolveError == null,
            playing = isCurrentlyPlaying,
            sourceRect = videoBoundsRect,
            aspectRatio = videoAspectRatio
        )
    }

    val qualityBadgeLabel = buildString {
        append(activeQuality)
        append(" · ")
        append(
            when {
                isTemporarySubFallback -> "Sub (Dub N/A)"
                sourceAudio == "DUB" -> "Dub"
                else -> "Sub"
            }
        )
        if (playbackSpeed != 1.0f) append(" · ${playbackSpeed}×")
    }
    val subFallbackNote = if (isTemporarySubFallback) {
        val cd = dubScheduleInfo?.upcomingDubCountdownLabel()
        if (cd != null) "Playing Sub • $cd" else "Playing Japanese (Sub) • Dub not released yet"
    } else null

    val downloadProgressLabel = currentEpisodeDownload?.takeIf { !it.isCompleted }?.let { dl ->
        when (dl.state) {
            OfflineDownloadState.WAITING_FOR_NETWORK -> "Queued • Waiting for internet"
            OfflineDownloadState.WAITING_FOR_WIFI -> "Queued • Waiting for Wi-Fi"
            OfflineDownloadState.PAUSED -> "Download paused (${dl.progressPercent}%)"
            OfflineDownloadState.FAILED -> "Download failed • Tap Downloads to retry"
            else -> dl.statusText ?: "Downloading ${dl.progressPercent}%…"
        }
    }
    val isOfflineCopyReady = !isOfflinePlayback && currentEpisodeDownload?.isCompleted == true

    NanamiWatchLayout(
        isTv = isTv,
        isInPip = isInPipMode,
        isMinimized = if (noMiniplayer) false else isMinimized,
        onMinimizedChange = { mini ->
            if (mini) showControls = false
            if (noMiniplayer && mini) onBack() else onMinimizedChange(mini)
        },
        isFullscreen = isFullscreen,
        onRequestFullscreen = onRequestFullscreen,
        canDragMinimize = !noMiniplayer && !isScreenLocked && !showFullSettingsPage && !showSnippetEditor && !isScrubbing && !isSpeedHold2x,
        bottomNavClearance = bottomNavClearance,
        accentColor = CrunchyOrange,
        backgroundColor = CrunchyBgBlack,
        surfaceColor = CrunchySurface,
        borderColor = CrunchyBorder,
        mutedTextColor = MaruTextMuted,
        title = media.title,
        subtitle = episodeLabel,
        isPlaying = isCurrentlyPlaying,
        isBuffering = resolveError == null && pendingUndubbedStreams == null && (!hasRenderedFrame || showRebuffering),
        progressFractionProvider = {
            val dur = totalDuration.longValue
            if (dur > 0L) (currentPosition.longValue.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
        },
        onTogglePlayPause = ::togglePlayPause,
        onClose = onBack,
        onVideoBoundsChanged = { videoBoundsRect = it },
        videoContent = { isMini, isCompactPortrait ->
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clipToBounds()
                    .onSizeChanged { viewportSize = it }
                    .then(
                        if (!isMini) {
                            Modifier
                                .focusRequester(playerRootFocus)
                                .focusable()
                                .onPreviewKeyEvent { keyEvent ->
                                    val native = keyEvent.nativeKeyEvent
                                    if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                                    when (native.keyCode) {
                                        KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_SPACE -> {
                                            togglePlayPause()
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                            if (!exoPlayer.playWhenReady || exoPlayer.playbackState == Player.STATE_ENDED) togglePlayPause()
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                                            if (exoPlayer.playWhenReady) exoPlayer.pause()
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_NEXT -> {
                                            if (hasNextEpisode) {
                                                autoPlayCountdown = null
                                                onSwitchEpisode(episodeNum + 1)
                                            }
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_PREVIOUS -> {
                                            if (hasPrevEpisode) {
                                                autoPlayCountdown = null
                                                onSwitchEpisode(episodeNum - 1)
                                            }
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                                            jumpBy(10_000L)
                                            true
                                        }
                                        KeyEvent.KEYCODE_MEDIA_REWIND -> {
                                            jumpBy(-10_000L)
                                            true
                                        }
                                        KeyEvent.KEYCODE_DPAD_LEFT -> {
                                            if (isTv && !controlsShowing && !showFullSettingsPage && !showSnippetEditor && resolveError == null && isSeekable) {
                                                jumpBy(-10_000L)
                                                true
                                            } else {
                                                if (controlsShowing) controlsInteraction++
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_RIGHT -> {
                                            if (isTv && !controlsShowing && !showFullSettingsPage && !showSnippetEditor && resolveError == null && isSeekable) {
                                                jumpBy(10_000L)
                                                true
                                            } else {
                                                if (controlsShowing) controlsInteraction++
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                                            if (isTv && !controlsShowing && !showFullSettingsPage && !showSnippetEditor && resolveError == null && canToggleChrome) {
                                                showControls = true
                                                controlsInteraction++
                                                true
                                            } else {
                                                if (controlsShowing) controlsInteraction++
                                                false
                                            }
                                        }
                                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                                            if (isTv && !controlsShowing && !showFullSettingsPage && !showSnippetEditor && resolveError == null) {
                                                togglePlayPause()
                                                true
                                            } else {
                                                if (controlsShowing) controlsInteraction++
                                                false
                                            }
                                        }
                                        else -> false
                                    }
                                }
                        } else Modifier
                    )
            ) {
                AndroidView(
                    factory = { ctx ->
                        (LayoutInflater.from(ctx).inflate(io.maru.manime.R.layout.nanami_player_view, null) as PlayerView).apply {
                            player = exoPlayer
                            useController = false
                            resizeMode = videoResizeMode
                            layoutParams = FrameLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            subtitleView?.let { subView ->
                                subView.setBottomPaddingFraction(0.06f)
                                applySubtitleAppearance(subView, subtitleBlackFill, subtitleSize)
                            }
                        }
                    },
                    update = { view ->
                        if (view.player !== exoPlayer) view.player = exoPlayer
                        val targetResize = if (isMini) AspectRatioFrameLayout.RESIZE_MODE_FIT else videoResizeMode
                        if (view.resizeMode != targetResize) view.resizeMode = targetResize
                        view.subtitleView?.let { subView ->
                            val targetVis = if (isMini) View.GONE else View.VISIBLE
                            if (subView.visibility != targetVis) subView.visibility = targetVis
                            val padFrac = if (!isCompactPortrait && controlsShowing) 0.18f else 0.06f
                            val styleKey = "${subtitleBlackFill}_${subtitleSize}_$padFrac"
                            if (subView.tag != styleKey) {
                                subView.tag = styleKey
                                subView.setBottomPaddingFraction(padFrac)
                                applySubtitleAppearance(subView, subtitleBlackFill, subtitleSize)
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = if (isMini) 0.dp else snippetVideoBottomInset)
                )

                // Dedicated Touch Gesture Surface:
                // - Single tap: toggle controls (fullscreen) or Play/Pause (portrait)
                // - Double tap: -10s / Play / +10s (accumulating)
                // - Long-press hold: temporary 2x speed boost
                // - Fullscreen vertical drag (edge-safe via systemGestures): brightness / volume
                // - Fullscreen horizontal drag: live scrub with delta HUD
                // - Fullscreen pinch-to-zoom: Fit <-> Crop toggle
                if (!isMini && canToggleChrome) {
                    val layoutDir = LocalLayoutDirection.current
                    val sysGestures = WindowInsets.systemGestures
                    val edgeLeftPx = maxOf(sysGestures.getLeft(density, layoutDir).toFloat(), with(density) { 28.dp.toPx() })
                    val edgeRightPx = maxOf(sysGestures.getRight(density, layoutDir).toFloat(), with(density) { 28.dp.toPx() })
                    val edgeTopPx = maxOf(sysGestures.getTop(density).toFloat(), with(density) { 44.dp.toPx() })
                    val edgeBottomPx = maxOf(sysGestures.getBottom(density).toFloat(), with(density) { 44.dp.toPx() })
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(isScreenLocked, isSeekable, isCompactPortrait) {
                                detectTapGestures(
                                    onTap = {
                                        if (isCompactPortrait) {
                                            togglePlayPause()
                                        } else {
                                            showControls = !showControls
                                            if (showControls) controlsInteraction++
                                        }
                                    },
                                    onPress = {
                                        try {
                                            awaitRelease()
                                        } finally {
                                            if (isSpeedHold2x) {
                                                isSpeedHold2x = false
                                                exoPlayer.playbackParameters = PlaybackParameters(playbackSpeed)
                                            }
                                        }
                                    },
                                    onLongPress = {
                                        if (!isScreenLocked && !isTv && wantsPlayback && exoPlayer.playbackState == Player.STATE_READY) {
                                            isSpeedHold2x = true
                                            exoPlayer.playbackParameters = PlaybackParameters(2.0f)
                                        }
                                    },
                                    onDoubleTap = { offset ->
                                        if (isScreenLocked) {
                                            showControls = true
                                            return@detectTapGestures
                                        }
                                        val width = size.width.coerceAtLeast(1)
                                        when {
                                            offset.x < width * 0.35f && isSeekable -> {
                                                jumpBy(-10_000L)
                                                doubleTapLeftSide = true
                                                doubleTapDeltaSec = if (doubleTapVisible && doubleTapDeltaSec < 0) doubleTapDeltaSec - 10 else -10
                                                doubleTapVisible = true
                                                doubleTapTick++
                                            }
                                            offset.x > width * 0.65f && isSeekable -> {
                                                jumpBy(10_000L)
                                                doubleTapLeftSide = false
                                                doubleTapDeltaSec = if (doubleTapVisible && doubleTapDeltaSec > 0) doubleTapDeltaSec + 10 else 10
                                                doubleTapVisible = true
                                                doubleTapTick++
                                            }
                                            else -> togglePlayPause()
                                        }
                                    }
                                )
                            }
                            .then(
                                if (!isCompactPortrait) {
                                    Modifier
                                        .pointerInput(isScreenLocked, swipeGesturesEnabled, isTv, edgeLeftPx, edgeRightPx, edgeTopPx, edgeBottomPx) {
                                            if (isScreenLocked || !latestSwipeEnabled || isTv) return@pointerInput
                                            var dragIsBrightness = true
                                            var dragFraction = 0.5f
                                            var validGestureZone = false

                                            detectVerticalDragGestures(
                                                onDragStart = { start ->
                                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                                    validGestureZone = start.x in edgeLeftPx..(w - edgeRightPx) &&
                                                        start.y in edgeTopPx..(h - edgeBottomPx)
                                                    if (!validGestureZone) return@detectVerticalDragGestures
                                                    lastAppliedVolStep = -1
                                                    dragIsBrightness = start.x < (w * 0.5f)
                                                    dragFraction = if (dragIsBrightness) readInitialBrightness() else readInitialVolumeFraction()
                                                },
                                                onVerticalDrag = { change, dragAmount ->
                                                    if (!validGestureZone) return@detectVerticalDragGestures
                                                    change.consume()
                                                    val gestureRangePx = (size.height * 0.68f).coerceAtLeast(180f)
                                                    val delta = -dragAmount / gestureRangePx
                                                    dragFraction = (dragFraction + delta).coerceIn(if (dragIsBrightness) 0.02f else 0f, 1f)
                                                    if (dragIsBrightness) applyBrightness(dragFraction) else applyVolumeFraction(dragFraction)
                                                },
                                                onDragEnd = {
                                                    if (validGestureZone) gestureHideTick++
                                                    validGestureZone = false
                                                },
                                                onDragCancel = {
                                                    if (validGestureZone) gestureHideTick++
                                                    validGestureZone = false
                                                }
                                            )
                                        }
                                        .pointerInput(isScreenLocked, isSeekable, isTv, edgeLeftPx, edgeRightPx, edgeTopPx, edgeBottomPx) {
                                            if (isScreenLocked || !isSeekable || isTv) return@pointerInput
                                            var validZone = false
                                            var startPosMs = 0L
                                            var totalDx = 0f
                                            var previewTargetMs = 0L
                                            detectHorizontalDragGestures(
                                                onDragStart = { start ->
                                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                                    val h = size.height.toFloat().coerceAtLeast(1f)
                                                    validZone = totalDuration.longValue > 0L &&
                                                        start.x in edgeLeftPx..(w - edgeRightPx) &&
                                                        start.y in edgeTopPx..(h - edgeBottomPx)
                                                    if (!validZone) return@detectHorizontalDragGestures
                                                    startPosMs = exoPlayer.currentPosition.coerceAtLeast(0L)
                                                    totalDx = 0f
                                                    previewTargetMs = startPosMs
                                                },
                                                onHorizontalDrag = { change, dragAmount ->
                                                    if (!validZone) return@detectHorizontalDragGestures
                                                    change.consume()
                                                    totalDx += dragAmount
                                                    val w = size.width.toFloat().coerceAtLeast(1f)
                                                    // Full-width drag spans ~90 seconds for effortless precision seeking
                                                    val deltaMs = ((totalDx / w) * 90_000f).toLong()
                                                    val dur = totalDuration.longValue.coerceAtLeast(1L)
                                                    previewTargetMs = (startPosMs + deltaMs).coerceIn(0L, dur)
                                                    val deltaSec = ((previewTargetMs - startPosMs) / 1000L).toInt()
                                                    val signStr = if (deltaSec >= 0) "+" else ""
                                                    hScrubHudText = "${signStr}${deltaSec}s  •  ${formatPlayerTime(previewTargetMs)}"
                                                    hScrubHudVisible = true
                                                },
                                                onDragEnd = {
                                                    if (validZone && hScrubHudVisible) {
                                                        performSeekTo(previewTargetMs)
                                                    }
                                                    validZone = false
                                                    hScrubHudVisible = false
                                                },
                                                onDragCancel = {
                                                    validZone = false
                                                    hScrubHudVisible = false
                                                }
                                            )
                                        }
                                        .pointerInput(isScreenLocked, isTv) {
                                            if (isScreenLocked || isTv) return@pointerInput
                                            awaitEachGesture {
                                                awaitFirstDown(requireUnconsumed = false)
                                                var zoomAccum = 1f
                                                var toggledThisPinch = false
                                                while (true) {
                                                    val event = awaitPointerEvent()
                                                    val pressedCount = event.changes.count { it.pressed }
                                                    if (pressedCount == 0) break
                                                    if (pressedCount >= 2 && !toggledThisPinch) {
                                                        val zoom = event.calculateZoom()
                                                        zoomAccum *= zoom
                                                        if (zoomAccum > 1.18f && videoResizeMode != AspectRatioFrameLayout.RESIZE_MODE_ZOOM) {
                                                            videoResizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                                                            zoomToastText = "Crop / Zoom"
                                                            zoomToastTick++
                                                            toggledThisPinch = true
                                                        } else if (zoomAccum < 0.85f && videoResizeMode != AspectRatioFrameLayout.RESIZE_MODE_FIT) {
                                                            videoResizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
                                                            zoomToastText = "Fit Screen"
                                                            zoomToastTick++
                                                            toggledThisPinch = true
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                } else Modifier
                            )
                    )
                }

                val next = autoPlayCountdown
                val jumpToNext: () -> Unit = {
                    autoPlayCountdown = null
                    onSwitchEpisode(episodeNum + 1)
                }

                val headerBackAction: () -> Unit = when {
                    isCompactPortrait && !noMiniplayer -> { { onMinimizedChange(true) } }
                    !noMiniplayer && isFullscreen -> { { onRequestFullscreen(false) } }
                    else -> onBack
                }

                // Undubbed Episode Prompt (when user prefers English Dub and this episode is Sub-only so far)
                AnimatedVisibility(
                    visible = !isMini && !isInPipMode && !showFullSettingsPage && pendingUndubbedStreams != null && resolveError == null,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150))
                ) {
                    val subCandidates = pendingUndubbedStreams.orEmpty()
                    val dubCountdownText = dubScheduleInfo?.upcomingDubCountdownLabel()
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(Color(0xF008090C))
                            .then(if (isCompactPortrait) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing))
                    ) {
                        PlayerHeader(
                            title = media.title,
                            episode = episodeLabel,
                            onBack = headerBackAction,
                            isMinimizeChevron = isCompactPortrait,
                            compact = isCompactPortrait
                        )
                        Box(
                            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 20.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(if (isCompactPortrait) 6.dp else 10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Subtitles,
                                    contentDescription = null,
                                    tint = CrunchyOrange,
                                    modifier = Modifier.size(if (isCompactPortrait) 26.dp else 34.dp)
                                )
                                Text(
                                    text = "Episode $episodeNum isn't dubbed yet",
                                    color = Color.White,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = if (isCompactPortrait) 14.sp else 17.sp,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = dubCountdownText ?: "Japanese (Sub) is available right now. Your English Dub preference will stay enabled for dubbed episodes.",
                                    color = if (dubCountdownText != null) CrunchyGold else Color(0xFFD0D3DC),
                                    fontSize = if (isCompactPortrait) 11.5.sp else 13.sp,
                                    textAlign = TextAlign.Center
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = {
                                            pendingUndubbedStreams = null
                                            isTemporarySubFallback = true
                                            subtitlesEnabled = true
                                            val firstSub = nextUntriedSource(subCandidates)
                                            if (firstSub != null) playStream(firstSub)
                                            else resolveError = emptySearchMessage(incomplete = false)
                                        },
                                        colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                                        shape = RoundedCornerShape(6.dp),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                                    ) {
                                        Text("Watch in Sub", fontWeight = FontWeight.ExtraBold, fontSize = if (isCompactPortrait) 12.sp else 13.5.sp)
                                    }
                                    OutlinedButton(
                                        onClick = {
                                            scope.launch { prefs.setAutoFallbackSubWhenUndubbed(true) }
                                            pendingUndubbedStreams = null
                                            isTemporarySubFallback = true
                                            subtitlesEnabled = true
                                            val firstSub = nextUntriedSource(subCandidates)
                                            if (firstSub != null) playStream(firstSub)
                                        },
                                        border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                                        shape = RoundedCornerShape(6.dp),
                                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                                    ) {
                                        Text("Always Sub", color = Color.White, fontWeight = FontWeight.Bold, fontSize = if (isCompactPortrait) 11.5.sp else 13.sp)
                                    }
                                }
                            }
                        }
                    }
                }

                // Loading & Error States
                AnimatedVisibility(
                    visible = !isMini && !isInPipMode && !showFullSettingsPage && resolveError != null,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(150))
                ) {
                    PlayerProblem(
                        title = media.title,
                        episode = episodeLabel,
                        message = resolveError.orEmpty(),
                        retryLabel = if (isOfflinePlayback && !offlineOnly) "Try Streaming Instead" else "Retry",
                        onBack = headerBackAction,
                        onRetry = {
                            skipOffline = isOfflinePlayback && !offlineOnly
                            streamReload++
                        },
                        onSettings = if (!isOfflinePlayback && rankedStreams.isNotEmpty()) {
                            { openPlaybackSettings(videoSourcesFirst = true) }
                        } else null,
                        onDownloadInstead = if (!isTv && !isOfflinePlayback && !offlineOnly && rankedStreams.isNotEmpty()) {
                            { triggerDownloadInstead() }
                        } else null,
                        isMinimizeChevron = isCompactPortrait,
                        compact = isCompactPortrait
                    )
                }

                AnimatedVisibility(
                    visible = !isMini && !isInPipMode && !showFullSettingsPage && resolveError == null && pendingUndubbedStreams == null && !hasRenderedFrame,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(220))
                ) {
                    PlayerLoading(
                        title = media.title,
                        episode = episodeLabel,
                        lookingForSource = waitingForAlternative != null || (selectedStream == null && isResolvingStreams),
                        torrentRequest = expectedTorrentRequest,
                        serviceStatus = serviceStatus,
                        onBack = headerBackAction,
                        onSettings = { openPlaybackSettings(videoSourcesFirst = !offlineOnly && !isOfflinePlayback) },
                        isMinimizeChevron = isCompactPortrait,
                        compact = isCompactPortrait,
                        slowBufferMessage = slowBufferMessage,
                        downloadProgressLabel = downloadProgressLabel,
                        isOfflineCopyReady = isOfflineCopyReady,
                        onDownloadInstead = if (!isTv && !isOfflinePlayback && !offlineOnly) {
                            { triggerDownloadInstead() }
                        } else null,
                        onPlayOfflineCopy = if (isOfflineCopyReady) {
                            { playOfflineCopy() }
                        } else null
                    )
                }

                // Smooth Animated Main Transport & Seekbar Chrome (Landscape / Fullscreen only;
                // Portrait places all controls cleanly below the video so the video stays unobstructed!)
                AnimatedVisibility(
                    visible = !isMini && !isCompactPortrait && controlsShowing,
                    enter = fadeIn(tween(180)),
                    exit = fadeOut(tween(180))
                ) {
                    Column(
                        Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    listOf(Color(0xD8000000), Color(0x28000000), Color(0xEB000000))
                                )
                            )
                            .then(if (isCompactPortrait) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing))
                    ) {
                        PlayerHeader(
                            title = media.title,
                            episode = episodeLabel,
                            onBack = headerBackAction,
                            isMinimizeChevron = isCompactPortrait,
                            compact = isCompactPortrait,
                            onClipClick = if (!isTv && isSeekable && currentLoadedUri != null && totalDuration.longValue > SNIPPET_MIN_DURATION_MS) {
                                {
                                    exoPlayer.pause()
                                    showControls = false
                                    snippetPreviewPlaying = false
                                    snippetExportState = SnippetExportState.Idle
                                    val saved = savedSnippetConfig
                                    if (saved != null) {
                                        snippetRange = normalizeSnippetRange(saved.startMs, saved.endMs, totalDuration.longValue)
                                        snippetBurnSubtitles = saved.burnSubtitles
                                        snippetControlsCollapsed = saved.controlsCollapsed
                                    } else {
                                        snippetRange = defaultSnippetRange(currentPosition.longValue, totalDuration.longValue)
                                        snippetBurnSubtitles = subtitlesEnabled != false && sourceAudio != "DUB"
                                        snippetControlsCollapsed = false
                                    }
                                    if (!isFullscreen) onRequestFullscreen(true)
                                    showSnippetEditor = true
                                }
                            } else null,
                            onLockClick = if (!isTv && !isCompactPortrait) {
                                {
                                    isScreenLocked = true
                                    showControls = false
                                }
                            } else null,
                            onPipClick = if (supportsPip) {
                                { enterPip() }
                            } else null,
                            onSettings = { openPlaybackSettings() }
                        )

                        BoxWithConstraints(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            if (next != null) {
                                PlayerUpNext(episodeNum + 1, next, jumpToNext, { autoPlayCountdown = null })
                            } else {
                                val spacing = if (isCompactPortrait || maxWidth < 380.dp) 12.dp else 24.dp
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(spacing),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (hasPrevEpisode) {
                                        PlayerTransportButton(
                                            icon = Icons.Default.SkipPrevious,
                                            label = "Previous episode",
                                            onClick = { onSwitchEpisode(episodeNum - 1) },
                                            compact = isCompactPortrait
                                        )
                                    }
                                    PlayerTransportButton(
                                        icon = Icons.Default.Replay10,
                                        label = "Rewind 10 seconds",
                                        onClick = { jumpBy(-10_000L) },
                                        enabled = isSeekable,
                                        compact = isCompactPortrait
                                    )
                                    val canPause = wantsPlayback && exoPlayer.playbackState != Player.STATE_ENDED
                                    PlayerTransportButton(
                                        icon = if (canPause) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        label = if (canPause) "Pause" else "Play",
                                        onClick = ::togglePlayPause,
                                        primary = true,
                                        compact = isCompactPortrait
                                    )
                                    PlayerTransportButton(
                                        icon = Icons.Default.Forward10,
                                        label = "Forward 10 seconds",
                                        onClick = { jumpBy(10_000L) },
                                        enabled = isSeekable,
                                        compact = isCompactPortrait
                                    )
                                    if (hasNextEpisode) {
                                        PlayerTransportButton(
                                            icon = Icons.Default.SkipNext,
                                            label = "Next episode",
                                            onClick = { onSwitchEpisode(episodeNum + 1) },
                                            compact = isCompactPortrait
                                        )
                                    }
                                }
                            }
                        }

                        val interval = activeSkipInterval
                        val hasSubtitlePrompt = englishSubtitle != null && !showRebuffering
                        val showFsSlowBanner = !isCompactPortrait && !isTv && (isOfflineCopyReady ||
                            !downloadProgressLabel.isNullOrBlank() ||
                            (!slowBufferMessage.isNullOrBlank() && !dismissedSlowBanner))
                        if (next == null && !isCompactPortrait && (hasSubtitlePrompt || showRebuffering || showFsSlowBanner || isSeekable)) {
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.weight(1f)
                                ) {
                                    if (showFsSlowBanner) {
                                        SlowBufferRecommendationBanner(
                                            message = slowBufferMessage ?: "Buffering slowly",
                                            downloadProgressLabel = downloadProgressLabel,
                                            isOfflineCopyReady = isOfflineCopyReady,
                                            onDownloadInstead = { triggerDownloadInstead() },
                                            onPlayOfflineCopy = if (isOfflineCopyReady) { { playOfflineCopy() } } else null,
                                            onSwitchSource = { openPlaybackSettings(videoSourcesFirst = true) },
                                            onDismiss = {
                                                dismissedSlowBanner = true
                                                slowBufferMessage = null
                                            }
                                        )
                                    } else if (hasSubtitlePrompt && englishSubtitle != null) {
                                        Surface(
                                            onClick = { useOpenSubtitle(englishSubtitle) },
                                            shape = RoundedCornerShape(4.dp),
                                            color = Color(0xCC16181D),
                                            border = BorderStroke(1.dp, CrunchyOrange)
                                        ) {
                                            Text(
                                                text = "Load English Subtitles",
                                                color = CrunchyOrange,
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 11.5.sp,
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                                            )
                                        }
                                    } else if (showRebuffering) {
                                        val liveSpd = torrentConnection?.speedKbps?.takeIf { it > 0 }?.let { kbps ->
                                            if (kbps >= 1024) String.format(java.util.Locale.US, " (%.1f MB/s)", kbps / 1024.0)
                                            else " ($kbps KB/s)"
                                        }.orEmpty()
                                        Text(
                                            text = "Buffering…$liveSpd",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = CrunchyOrange
                                        )
                                    } else if (!subFallbackNote.isNullOrBlank()) {
                                        Text(
                                            text = subFallbackNote,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = CrunchyGold
                                        )
                                    }
                                }

                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (isSeekable) {
                                        QuickSkip85Button(
                                            onClick = { jumpBy(85_000L) },
                                            label = "+85s OP"
                                        )
                                    }
                                    if (interval != null && isSeekable) {
                                        CrunchySkipButton(
                                            label = interval.skipLabel,
                                            onClick = { performSeekTo((interval.endTimeSeconds * 1000).toLong()) }
                                        )
                                    }
                                }
                            }
                        }

                        PlayerTimeline(
                            position = currentPosition,
                            buffered = bufferedPosition,
                            duration = totalDuration,
                            isSeekable = isSeekable,
                            label = qualityBadgeLabel,
                            skipIntervals = skipIntervals,
                            onScrub = { scrubbing ->
                                isScrubbing = scrubbing
                                if (!scrubbing) controlsInteraction++
                            },
                            onSeek = ::performSeekTo,
                            onOpenSettings = { openPlaybackSettings() },
                            isFullscreen = isFullscreen,
                            onToggleFullscreen = if (!isTv) { { onRequestFullscreen(!isFullscreen) } } else null,
                            compact = isCompactPortrait
                        )
                    }
                }

                // Ambient Overlays when Main Controls are Hidden (Rebuffering, Screen Unlock, Autoplay, AniSkip Intro, Slow Buffer)
                if (!isMini && !isInPipMode && !showFullSettingsPage && hasRenderedFrame && resolveError == null) {
                    Box(
                        Modifier
                            .fillMaxSize()
                            .then(if (isCompactPortrait) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing))
                    ) {
                        // Show rebuffering spinner in portrait unconditionally (portrait has no fullscreen controls over video!)
                        if (showRebuffering && (!controlsShowing || isCompactPortrait)) {
                            CircularProgressIndicator(
                                color = CrunchyOrange,
                                strokeWidth = 3.dp,
                                modifier = Modifier
                                    .align(Alignment.Center)
                                    .size(if (isCompactPortrait) 28.dp else 34.dp)
                            )
                        }

                        // Ambient Slow-Buffering -> Download Instead banner in fullscreen when controls are hidden
                        val showAmbientSlow = !isCompactPortrait && !controlsShowing && !isScreenLocked && !isTv &&
                            (isOfflineCopyReady || !downloadProgressLabel.isNullOrBlank() || (!slowBufferMessage.isNullOrBlank() && !dismissedSlowBanner))
                        AnimatedVisibility(
                            visible = showAmbientSlow,
                            enter = fadeIn(tween(180)) + slideInVertically(tween(200)) { it / 2 },
                            exit = fadeOut(tween(150)),
                            modifier = Modifier
                                .align(Alignment.BottomStart)
                                .padding(start = 20.dp, bottom = 22.dp, end = 160.dp)
                        ) {
                            SlowBufferRecommendationBanner(
                                message = slowBufferMessage ?: "Buffering slowly",
                                downloadProgressLabel = downloadProgressLabel,
                                isOfflineCopyReady = isOfflineCopyReady,
                                onDownloadInstead = { triggerDownloadInstead() },
                                onPlayOfflineCopy = if (isOfflineCopyReady) { { playOfflineCopy() } } else null,
                                onSwitchSource = { openPlaybackSettings(videoSourcesFirst = true) },
                                onDismiss = {
                                    dismissedSlowBanner = true
                                    slowBufferMessage = null
                                }
                            )
                        }

                        AnimatedVisibility(
                            visible = isScreenLocked && showControls,
                            enter = fadeIn(tween(150)) + scaleIn(tween(150)),
                            exit = fadeOut(tween(150)),
                            modifier = Modifier
                                .align(Alignment.TopEnd)
                                .padding(16.dp)
                        ) {
                            Surface(
                                onClick = {
                                    isScreenLocked = false
                                    showControls = true
                                    controlsInteraction++
                                },
                                shape = RoundedCornerShape(24.dp),
                                color = Color(0xE014151A),
                                border = BorderStroke(1.dp, CrunchyOrange)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(Icons.Default.Lock, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                                    Text("Tap to Unlock", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                                }
                            }
                        }

                        AnimatedVisibility(
                            visible = !isCompactPortrait && !controlsShowing && !isScreenLocked && next != null,
                            enter = slideInHorizontally(tween(220)) { it / 2 } + fadeIn(tween(180)),
                            exit = slideOutHorizontally(tween(180)) { it / 2 } + fadeOut(tween(150)),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(18.dp)
                        ) {
                            if (next != null) {
                                PlayerUpNext(episodeNum + 1, next, jumpToNext, { autoPlayCountdown = null })
                            }
                        }

                        val floatingSkip = activeSkipInterval
                        AnimatedVisibility(
                            visible = !isCompactPortrait && !controlsShowing && !isScreenLocked && next == null && isSeekable && !isPlayerBuffering && floatingSkip != null,
                            enter = slideInHorizontally(tween(220)) { it / 2 } + fadeIn(tween(180)),
                            exit = slideOutHorizontally(tween(180)) { it / 2 } + fadeOut(tween(150)),
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 22.dp, bottom = 24.dp)
                        ) {
                            if (floatingSkip != null) {
                                CrunchySkipButton(
                                    label = floatingSkip.skipLabel,
                                    onClick = { performSeekTo((floatingSkip.endTimeSeconds * 1000).toLong()) }
                                )
                            }
                        }
                    }
                }

                // Netflix / Crunchyroll Opening Content Warning Toast (first ~4 seconds of video playback!)
                val advisoryTopPad by animateDpAsState(
                    targetValue = if (!isCompactPortrait && controlsShowing) 64.dp else (if (isCompactPortrait) 10.dp else 20.dp),
                    animationSpec = tween(200),
                    label = "advisory_top_pad"
                )
                if (!isMini) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (isCompactPortrait) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)),
                        contentAlignment = Alignment.TopStart
                    ) {
                        PlayerOpeningAdvisory(
                            advisory = openingAdvisory,
                            visible = showOpeningAdvisory && !isInPipMode && !showFullSettingsPage && resolveError == null,
                            modifier = Modifier.padding(start = if (isCompactPortrait) 10.dp else 20.dp, top = advisoryTopPad)
                        )
                    }

                    // Brightness / Volume Swipe HUD Pill (positioned cleanly below PlayerHeader when controls open)
                    val hudTopPad by animateDpAsState(
                        targetValue = if (!isCompactPortrait && controlsShowing) 64.dp else 20.dp,
                        animationSpec = tween(180),
                        label = "gesture_hud_top"
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(if (isCompactPortrait) Modifier else Modifier.windowInsetsPadding(WindowInsets.safeDrawing)),
                        contentAlignment = Alignment.TopCenter
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(top = hudTopPad)
                        ) {
                            PlayerGestureHud(
                                isBrightness = activeGestureIsBrightness,
                                fraction = gestureHudFraction,
                                visible = gestureHudVisible && !isInPipMode
                            )
                            PlayerStatusPillHud(
                                icon = Icons.Default.FastForward,
                                text = "2× Speed",
                                visible = isSpeedHold2x && !isInPipMode
                            )
                            PlayerStatusPillHud(
                                icon = Icons.Default.SwapHoriz,
                                text = hScrubHudText,
                                visible = hScrubHudVisible && !isInPipMode
                            )
                            PlayerStatusPillHud(
                                icon = Icons.Default.AspectRatio,
                                text = zoomToastText,
                                visible = zoomToastText.isNotBlank() && !isInPipMode
                            )
                        }
                    }

                    // Double-Tap -10s / +10s Seek Feedback Pill on Left / Right
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(horizontal = if (isCompactPortrait) 24.dp else 48.dp),
                        contentAlignment = if (doubleTapLeftSide) Alignment.CenterStart else Alignment.CenterEnd
                    ) {
                        DoubleTapSeekBadge(
                            deltaSeconds = doubleTapDeltaSec,
                            visible = doubleTapVisible && !isInPipMode
                        )
                    }

                    // YouTube-style Persistent Bottom Progress Bar (reads LongStates in DrawScope -> zero 150ms recomposition!)
                    if (persistentDurationLine && !isCompactPortrait && !isInPipMode && !showFullSettingsPage && !showSnippetEditor && hasRenderedFrame && resolveError == null) {
                        PersistentMiniProgressBar(
                            positionState = currentPosition,
                            bufferedState = bufferedPosition,
                            durationState = totalDuration,
                            visible = !controlsShowing,
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        },
        portraitInfoContent = {
            AnimeWatchInfoSheet(
                media = media,
                episodeNum = episodeNum,
                episodeTitle = episodeTitle,
                episodes = episodes,
                qualityBadge = qualityBadgeLabel,
                isOffline = isOfflinePlayback || offlineOnly,
                position = currentPosition,
                buffered = bufferedPosition,
                duration = totalDuration,
                isSeekable = isSeekable,
                isPlaying = wantsPlayback && exoPlayer.playbackState != Player.STATE_ENDED,
                isBuffering = resolveError == null && (!hasRenderedFrame || showRebuffering),
                isLoadingOrError = !hasRenderedFrame || resolveError != null,
                hasError = resolveError != null,
                skipIntervals = skipIntervals,
                activeSkipInterval = activeSkipInterval,
                autoPlayCountdown = autoPlayCountdown,
                hasPrevEpisode = hasPrevEpisode,
                hasNextEpisode = hasNextEpisode,
                onScrub = { scrubbing -> isScrubbing = scrubbing },
                onSeek = ::performSeekTo,
                onJumpBy = ::jumpBy,
                onTogglePlayPause = ::togglePlayPause,
                onCancelAutoPlay = { autoPlayCountdown = null },
                onSwitchEpisode = { nextEp ->
                    autoPlayCountdown = null
                    onSwitchEpisode(nextEp)
                },
                onOpenSettings = { openPlaybackSettings(videoSourcesFirst = !hasRenderedFrame || resolveError != null) },
                onMinimize = { if (noMiniplayer) onBack() else onMinimizedChange(true) },
                onClipClick = if (!isTv && isSeekable && currentLoadedUri != null && totalDuration.longValue > SNIPPET_MIN_DURATION_MS) {
                    {
                        exoPlayer.pause()
                        showControls = false
                        snippetPreviewPlaying = false
                        snippetExportState = SnippetExportState.Idle
                        val saved = savedSnippetConfig
                        if (saved != null) {
                            snippetRange = normalizeSnippetRange(saved.startMs, saved.endMs, totalDuration.longValue)
                            snippetBurnSubtitles = saved.burnSubtitles
                            snippetControlsCollapsed = saved.controlsCollapsed
                        } else {
                            snippetRange = defaultSnippetRange(currentPosition.longValue, totalDuration.longValue)
                            snippetBurnSubtitles = subtitlesEnabled != false && sourceAudio != "DUB"
                            snippetControlsCollapsed = false
                        }
                        if (!isFullscreen) onRequestFullscreen(true)
                        showSnippetEditor = true
                    }
                } else null,
                onEnterPip = if (supportsPip) {
                    { enterPip() }
                } else null,
                onEnterFullscreen = { onRequestFullscreen(true) },
                onOpenSeriesDetail = onOpenSeriesDetail?.let { openDetail ->
                    {
                        if (noMiniplayer) onBack() else onMinimizedChange(true)
                        openDetail(media)
                    }
                },
                slowBufferMessage = slowBufferMessage,
                downloadProgressLabel = downloadProgressLabel,
                isOfflineCopyReady = isOfflineCopyReady,
                onDownloadInstead = if (!isTv && !isOfflinePlayback && !offlineOnly) {
                    { triggerDownloadInstead() }
                } else null,
                onPlayOfflineCopy = if (isOfflineCopyReady) {
                    { playOfflineCopy() }
                } else null,
                onSwitchSource = if (!isOfflinePlayback && rankedStreams.isNotEmpty()) {
                    { openPlaybackSettings(videoSourcesFirst = true) }
                } else null,
                onDismissSlowBuffer = {
                    dismissedSlowBanner = true
                    slowBufferMessage = null
                },
                subFallbackNote = subFallbackNote
            )
        },
        fullOverlayContent = {
            // Gallery MP4 Snippet Clipper Overlay
            AnimatedVisibility(
                visible = showSnippetEditor && !isInPipMode && !showFullSettingsPage,
                enter = fadeIn(tween(180)),
                exit = fadeOut(tween(160))
            ) {
            val (extSubUrl, _) = resolveActiveExternalSubtitle()
            val hasEmbeddedTextTrack = playbackTracks.groups.any { it.type == C.TRACK_TYPE_TEXT }
            val hasCapturedInRange = remember(cueCaptureVersion, snippetRange) {
                liveCueRecorder.hasCuesInRange(snippetRange.startMs, snippetRange.endMs)
            }
            SnippetClipOverlay(
                durationMs = totalDuration.longValue,
                currentPositionMs = currentPosition.longValue,
                range = snippetRange,
                isPreviewPlaying = snippetPreviewPlaying,
                controlsCollapsed = snippetControlsCollapsed,
                burnSubtitles = snippetBurnSubtitles,
                hasExternalSubtitles = !extSubUrl.isNullOrBlank(),
                hasEmbeddedSubtitles = hasEmbeddedTextTrack,
                hasCapturedEmbeddedCues = hasCapturedInRange,
                exportState = snippetExportState,
                skipIntervals = skipIntervals,
                onRangeChange = { nextRange, previewSeekMs ->
                    snippetRange = nextRange
                    // Debounce DataStore disk writes instead of spamming on every 120Hz drag frame
                    snippetPersistJob?.cancel()
                    snippetPersistJob = scope.launch {
                        delay(350L)
                        persistSnippetConfig(range = nextRange)
                    }
                    if (snippetExportState is SnippetExportState.Error || snippetExportState is SnippetExportState.Saved) {
                        snippetExportState = SnippetExportState.Idle
                    }
                    if (snippetPreviewPlaying) {
                        snippetPreviewPlaying = false
                        exoPlayer.pause()
                    }
                    currentPosition.longValue = previewSeekMs
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastSnippetSeekAt >= 90L) {
                        lastSnippetSeekAt = now
                        exoPlayer.seekTo(previewSeekMs)
                    }
                },
                onSetStartAtCurrent = {
                    val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    val next = setSnippetStartTo(snippetRange, pos, totalDuration.longValue)
                    snippetRange = next
                    persistSnippetConfig(range = next)
                    if (snippetExportState is SnippetExportState.Error || snippetExportState is SnippetExportState.Saved) {
                        snippetExportState = SnippetExportState.Idle
                    }
                },
                onSetEndAtCurrent = {
                    val pos = exoPlayer.currentPosition.coerceAtLeast(0L)
                    val next = setSnippetEndTo(snippetRange, pos, totalDuration.longValue)
                    snippetRange = next
                    persistSnippetConfig(range = next)
                    if (snippetExportState is SnippetExportState.Error || snippetExportState is SnippetExportState.Saved) {
                        snippetExportState = SnippetExportState.Idle
                    }
                },
                onToggleCollapse = {
                    val nextCollapsed = !snippetControlsCollapsed
                    snippetControlsCollapsed = nextCollapsed
                    if (nextCollapsed) snippetPanelHeightPx = 0
                    persistSnippetConfig(collapsed = nextCollapsed)
                },
                onPanelHeightChange = { heightPx ->
                    snippetPanelHeightPx = heightPx
                },
                onToggleBurnSubtitles = {
                    val nextSubs = !snippetBurnSubtitles
                    snippetBurnSubtitles = nextSubs
                    persistSnippetConfig(burnSubs = nextSubs)
                },
                onTogglePreview = {
                    if (snippetPreviewPlaying) {
                        snippetPreviewPlaying = false
                        exoPlayer.pause()
                    } else {
                        exoPlayer.seekTo(snippetRange.startMs)
                        currentPosition.longValue = snippetRange.startMs
                        snippetPreviewPlaying = true
                    }
                },
                onExportClick = ::exportSnippetToGallery,
                onCancelExport = {
                    snippetExportJob?.cancel()
                    snippetExportJob = null
                    snippetExporter.cancel()
                    snippetExportState = SnippetExportState.Idle
                },
                onResetExport = {
                    snippetExportState = SnippetExportState.Idle
                },
                onDismiss = ::dismissSnippetEditor
            )
        }

        // Sleek Translucent Playback Settings Sheet (keeps live video visible behind!)
        AnimatedVisibility(
            visible = showFullSettingsPage && !isInPipMode,
            enter = fadeIn(tween(180)) + slideInHorizontally(tween(220)) { it / 4 },
            exit = fadeOut(tween(160)) + slideOutHorizontally(tween(180)) { it / 4 }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color(0x99000000))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) { showFullSettingsPage = false },
                contentAlignment = Alignment.CenterEnd
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxHeight()
                        .widthIn(max = 460.dp)
                        .fillMaxWidth(0.88f)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {},
                    color = Color(0xF50E0F13),
                    border = BorderStroke(1.dp, CrunchyBorder)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(CrunchySurface)
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            IconButton(
                                onClick = { showFullSettingsPage = false },
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back to video", tint = Color.White)
                            }
                            Text(
                                text = "Playback Settings",
                                color = Color.White,
                                fontWeight = FontWeight.ExtraBold,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        HorizontalDivider(color = CrunchyBorder, thickness = 1.dp)

                        LazyColumn(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp),
                            contentPadding = PaddingValues(top = 16.dp, bottom = 36.dp),
                            verticalArrangement = Arrangement.spacedBy(18.dp)
                        ) {
                            if (showVideoSourcesFirst && !isOfflinePlayback) {
                                videoSourceItems(rankedStreams, selectedStream, isResolvingStreams, ::selectVideoSource)
                            }

                            item(key = "section_playback") {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Playback & Gestures", color = CrunchyOrange, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)

                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        listOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f).forEach { spd ->
                                            val sel = playbackSpeed == spd
                                            val speedLabel = "${spd.toString().removeSuffix(".0")}×"
                                            Surface(
                                                onClick = {
                                                    playbackSpeed = spd
                                                    exoPlayer.playbackParameters = PlaybackParameters(spd)
                                                    persistenceScope.launch { prefs.setPlaybackSpeed(spd) }
                                                },
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (sel) CrunchyOrange else CrunchyCardBg,
                                                border = BorderStroke(1.dp, if (sel) CrunchyOrange else CrunchyBorder),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .nanamiFocusHighlight(if (sel) Color.White else CrunchyOrange, cornerRadius = 4.dp)
                                            ) {
                                                Box(modifier = Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = speedLabel,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = if (sel) Color.Black else Color.White
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(
                                            AspectRatioFrameLayout.RESIZE_MODE_FIT to "Fit Screen",
                                            AspectRatioFrameLayout.RESIZE_MODE_ZOOM to "Crop / Zoom",
                                            AspectRatioFrameLayout.RESIZE_MODE_FILL to "Stretch"
                                        ).forEach { (mode, label) ->
                                            val sel = videoResizeMode == mode
                                            Surface(
                                                onClick = { videoResizeMode = mode },
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (sel) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                                border = BorderStroke(1.dp, if (sel) CrunchyOrange else CrunchyBorder),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                            ) {
                                                Box(modifier = Modifier.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = label,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = if (sel) CrunchyOrange else Color.White
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (!isTv) {
                                        GlassFeatureRow(
                                            label = "Swipe up/down for brightness & volume",
                                            subtitle = "Left side adjusts brightness, right side adjusts volume",
                                            checked = swipeGesturesEnabled,
                                            onCheckedChange = { enabled ->
                                                scope.launch { prefs.setSwipeGesturesEnabled(enabled) }
                                            }
                                        )
                                    }

                                    GlassFeatureRow(
                                        label = "Autoplay next episode",
                                        subtitle = "Starts the next episode automatically after finishing",
                                        checked = autoplayNextEpisode,
                                        onCheckedChange = { enabled ->
                                            scope.launch { prefs.setAutoplayNextEpisode(enabled) }
                                        }
                                    )

                                    GlassFeatureRow(
                                        label = "Skip intros automatically",
                                        subtitle = "Jump past openings automatically using AniSkip timestamps",
                                        checked = autoSkipIntro,
                                        onCheckedChange = { enabled ->
                                            scope.launch { prefs.setAutoSkipIntro(enabled) }
                                        }
                                    )

                                    GlassFeatureRow(
                                        label = "Persistent bottom progress bar",
                                        subtitle = "Shows a slim elapsed ratio line at the bottom like YouTube when controls are hidden",
                                        checked = persistentDurationLine,
                                        onCheckedChange = { enabled ->
                                            scope.launch { prefs.setPersistentDurationLine(enabled) }
                                        }
                                    )
                                }
                            }

                            item(key = "section_audio") {
                                val audioGroups = playbackTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
                                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Audio Track", color = CrunchyOrange, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)

                                    if (audioGroups.sumOf { it.length } > 1) {
                                        audioGroups.forEach { group ->
                                            for (i in 0 until group.length) {
                                                val format = group.getTrackFormat(i)
                                                val isSelected = group.isTrackSelected(i)
                                                val label = formatAudioTrackName(format.label, format.language, i)
                                                Surface(
                                                    onClick = {
                                                        exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                            .buildUpon()
                                                            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                                                            .build()
                                                        val pickedLang = format.language.orEmpty().lowercase().substringBefore('-').substringBefore('_')
                                                        if (pickedLang in setOf("en", "eng", "english")) {
                                                            activeAudioMode = "DUB"
                                                            isTemporarySubFallback = false
                                                            onAudioModeChanged?.invoke("DUB")
                                                        } else if (pickedLang in setOf("ja", "jpn", "japanese")) {
                                                            activeAudioMode = "SUB"
                                                            onAudioModeChanged?.invoke("SUB")
                                                        }
                                                        showFullSettingsPage = false
                                                    },
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = if (isSelected) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                                    border = BorderStroke(1.dp, if (isSelected) CrunchyOrange else CrunchyBorder),
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1.015f)
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(14.dp),
                                                        horizontalArrangement = Arrangement.SpaceBetween,
                                                        verticalAlignment = Alignment.CenterVertically
                                                    ) {
                                                        Text(label, color = Color.White, fontSize = 14.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                                                        if (isSelected) {
                                                            Icon(Icons.Default.Check, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        val modes = if (isOfflinePlayback) {
                                            listOf(activeAudioMode to if (activeAudioMode == "DUB") "Dubbed Audio" else "Japanese (Original Audio)")
                                        } else if (effectiveHasDub) {
                                            listOf("SUB" to "Japanese (Sub)", "DUB" to "English Dub")
                                        } else {
                                            listOf("SUB" to "Japanese (Original Audio)")
                                        }
                                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            modes.forEach { (mode, label) ->
                                                val selected = sourceAudio == mode
                                                Surface(
                                                    onClick = {
                                                        if (!selected) {
                                                            activeAudioMode = mode
                                                            isTemporarySubFallback = false
                                                            onAudioModeChanged?.invoke(mode)
                                                            if (!applyPreferredAudioTrack(exoPlayer, mode)) streamReload++
                                                            scope.launch { prefs.setPreferredAudio(mode) }
                                                        }
                                                        showFullSettingsPage = false
                                                    },
                                                    shape = RoundedCornerShape(4.dp),
                                                    color = if (selected) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                                    border = BorderStroke(1.dp, if (selected) CrunchyOrange else CrunchyBorder),
                                                    modifier = Modifier
                                                        .weight(1f)
                                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                                ) {
                                                    Box(modifier = Modifier.padding(vertical = 13.dp, horizontal = 10.dp), contentAlignment = Alignment.Center) {
                                                        Text(label, color = if (selected) CrunchyOrange else Color.White, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            item(key = "section_subs") {
                                val subGroups = playbackTracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
                                val subsCurrentlyOff = subtitlesEnabled == false ||
                                    exoPlayer.trackSelectionParameters.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("Subtitles", color = CrunchyOrange, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)

                                    GlassFeatureRow(
                                        label = "Black fill behind subtitles",
                                        subtitle = "Adds Crunchyroll-style dark background box behind subtitle lines",
                                        checked = subtitleBlackFill,
                                        onCheckedChange = { enabled ->
                                            scope.launch { prefs.setSubtitleBlackFill(enabled) }
                                        }
                                    )

                                    Text("Subtitle size", color = MaruTextStrong, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(
                                            "SMALL" to "Small",
                                            "MEDIUM" to "Normal",
                                            "LARGE" to "Large",
                                            "EXTRA_LARGE" to "XL"
                                        ).forEach { (sizeKey, sizeLabel) ->
                                            val sel = subtitleSize == sizeKey
                                            Surface(
                                                onClick = {
                                                    scope.launch { prefs.setSubtitleSize(sizeKey) }
                                                },
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (sel) CrunchyOrange else CrunchyCardBg,
                                                border = BorderStroke(1.dp, if (sel) CrunchyOrange else CrunchyBorder),
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .nanamiFocusHighlight(if (sel) Color.White else CrunchyOrange, cornerRadius = 4.dp)
                                            ) {
                                                Box(modifier = Modifier.padding(vertical = 9.dp), contentAlignment = Alignment.Center) {
                                                    Text(
                                                        text = sizeLabel,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        color = if (sel) Color.Black else Color.White,
                                                        maxLines = 1,
                                                        softWrap = false
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    Surface(
                                        onClick = {
                                            subtitlesEnabled = false
                                            selectExternalTrackOnLoad = false
                                            exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                .buildUpon()
                                                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                                                .build()
                                            showFullSettingsPage = false
                                        },
                                        shape = RoundedCornerShape(4.dp),
                                        color = if (subsCurrentlyOff) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                        border = BorderStroke(1.dp, if (subsCurrentlyOff) CrunchyOrange else CrunchyBorder),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1.015f)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(14.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text("Subtitles Off", color = Color.White, fontSize = 14.sp, fontWeight = if (subsCurrentlyOff) FontWeight.Bold else FontWeight.Normal)
                                            if (subsCurrentlyOff) {
                                                Icon(Icons.Default.Check, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                                            }
                                        }
                                    }

                                    subGroups.forEach { group ->
                                        for (i in 0 until group.length) {
                                            val format = group.getTrackFormat(i)
                                            // Avoid duplicating the active external subtitle track (already rendered cleanly below)
                                            if (selectedOpenSub != null && format.label == selectedOpenSub?.langName) {
                                                continue
                                            }
                                            val isSelected = !subsCurrentlyOff && group.isTrackSelected(i)
                                            val isAss = format.sampleMimeType == MimeTypes.TEXT_SSA ||
                                                (format.codecs?.contains("ssa", true) == true) ||
                                                (format.codecs?.contains("ass", true) == true)
                                            val baseName = formatSubtitleTrackName(format.label, format.language, i)
                                            val trackName = if (isAss) "$baseName • Styled ASS" else baseName

                                            Surface(
                                                onClick = {
                                                    subtitlesEnabled = true
                                                    selectExternalTrackOnLoad = false
                                                    if (format.label != selectedOpenSub?.langName) selectedOpenSub = null
                                                    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters
                                                        .buildUpon()
                                                        .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                                                        .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, i))
                                                        .build()
                                                    showFullSettingsPage = false
                                                },
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (isSelected) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                                border = BorderStroke(1.dp, if (isSelected) CrunchyOrange else CrunchyBorder),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1.015f)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(14.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text(trackName, color = Color.White, fontSize = 13.5.sp, fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal, modifier = Modifier.weight(1f))
                                                    if (isSelected) {
                                                        Icon(Icons.Default.Check, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }

                                    if (openSubtitlesList.isNotEmpty() && exoPlayer.currentMediaItem != null) {
                                        openSubtitlesList.take(10).forEach { extSub ->
                                            val isSelected = selectedOpenSub?.url == extSub.url && !subsCurrentlyOff
                                            Surface(
                                                onClick = {
                                                    if (!isSelected) useOpenSubtitle(extSub)
                                                    showFullSettingsPage = false
                                                },
                                                shape = RoundedCornerShape(4.dp),
                                                color = if (isSelected) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
                                                border = BorderStroke(1.dp, if (isSelected) CrunchyOrange else CrunchyBorder),
                                                modifier = Modifier
                                                    .fillMaxWidth()
                                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1.015f)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(14.dp),
                                                    horizontalArrangement = Arrangement.SpaceBetween,
                                                    verticalAlignment = Alignment.CenterVertically
                                                ) {
                                                    Text("${extSub.langName} (${extSub.format})", color = Color.White, fontSize = 13.5.sp, modifier = Modifier.weight(1f))
                                                    if (isSelected) {
                                                        Icon(Icons.Default.Check, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }

                            if (!showVideoSourcesFirst && !isOfflinePlayback && rankedStreams.isNotEmpty()) {
                                videoSourceItems(rankedStreams, selectedStream, isResolvingStreams, ::selectVideoSource)
                            }
                        }
                    }
                }
            }
        }
    }
    )
}

private fun LazyListScope.videoSourceItems(
    streams: List<StreamLink>,
    current: StreamLink?,
    searching: Boolean,
    onSelect: (StreamLink) -> Unit
) {
    item(key = "section_video_sources") {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Video Sources", color = CrunchyOrange, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
            if (streams.isEmpty()) {
                Text(
                    if (searching) "Looking for video sources…" else "No video sources available.",
                    color = MaruTextMuted,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
    val uniqueStreams = streams.distinctBy { it.playbackIdentity }
    itemsIndexed(uniqueStreams, key = { _, stream -> stream.playbackIdentity.toString() }) { index, stream ->
        val isCurrent = stream.playbackIdentity == current?.playbackIdentity
        val seedCount = stream.seeders?.takeIf { stream.isTorrent }
        val sourceDetails = listOfNotNull(
            stream.sourceName,
            stream.sourceFamilyLabel(),
            seedCount?.let { "$it ${if (it == 1) "seed" else "seeds"}" }
        ).distinct().joinToString(" • ")
        Surface(
            onClick = { onSelect(stream) },
            shape = RoundedCornerShape(4.dp),
            color = if (isCurrent) CrunchyOrange.copy(alpha = 0.2f) else CrunchyCardBg,
            border = BorderStroke(1.dp, if (isCurrent) CrunchyOrange else CrunchyBorder),
            modifier = Modifier
                .fillMaxWidth()
                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp, focusedScale = 1.015f)
        ) {
            Row(
                modifier = Modifier.padding(14.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text("Source ${index + 1} • ${stream.quality}", color = Color.White, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(sourceDetails, color = MaruTextMuted, fontSize = 12.sp)
                }
                if (isCurrent) {
                    Icon(Icons.Default.Check, contentDescription = "Current source", tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                }
            }
        }
    }
}

@OptIn(UnstableApi::class)
private fun applySubtitleAppearance(
    subtitleView: SubtitleView,
    blackFill: Boolean,
    sizeKey: String
) {
    val scale = when (sizeKey) {
        "SMALL" -> 0.80f
        "LARGE" -> 1.25f
        "EXTRA_LARGE" -> 1.50f
        else -> 1.00f
    }
    subtitleView.setApplyEmbeddedFontSizes(false)
    subtitleView.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * scale)
    if (blackFill) {
        subtitleView.setApplyEmbeddedStyles(false)
        subtitleView.setStyle(
            CaptionStyleCompat(
                android.graphics.Color.WHITE,
                android.graphics.Color.argb(204, 0, 0, 0),
                android.graphics.Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_NONE,
                android.graphics.Color.BLACK,
                Typeface.DEFAULT_BOLD
            )
        )
    } else {
        subtitleView.setApplyEmbeddedStyles(true)
        subtitleView.setStyle(
            CaptionStyleCompat(
                android.graphics.Color.WHITE,
                android.graphics.Color.TRANSPARENT,
                android.graphics.Color.TRANSPARENT,
                CaptionStyleCompat.EDGE_TYPE_OUTLINE,
                android.graphics.Color.BLACK,
                Typeface.DEFAULT_BOLD
            )
        )
    }
}

@OptIn(UnstableApi::class)
private fun applyPreferredAudioTrack(exoPlayer: ExoPlayer, preferredAudioMode: String): Boolean {
    val override = findAudioTrack(exoPlayer.currentTracks, preferredAudioMode) ?: return false
    exoPlayer.trackSelectionParameters = exoPlayer.trackSelectionParameters.buildUpon()
        .setOverrideForType(override)
        .build()
    return true
}

@OptIn(UnstableApi::class)
private fun captureCurrentClipAudioSelection(
    tracks: Tracks,
    preferredAudioMode: String
): ClipAudioSelection {
    var flatAudioIdx = 0
    for (group in tracks.groups) {
        if (group.type != C.TRACK_TYPE_AUDIO) continue
        for (i in 0 until group.length) {
            if (group.isTrackSelected(i)) {
                val fmt = group.getTrackFormat(i)
                return ClipAudioSelection(
                    preferredAudioMode = preferredAudioMode,
                    selectedTrackId = fmt.id,
                    selectedLanguage = fmt.language,
                    selectedLabel = fmt.label,
                    selectedAudioIndex = flatAudioIdx
                )
            }
            flatAudioIdx++
        }
    }
    return ClipAudioSelection(preferredAudioMode = preferredAudioMode)
}

@OptIn(UnstableApi::class)
private fun findAudioTrack(tracks: Tracks, preferredAudioMode: String): TrackSelectionOverride? {
    val isDub = preferredAudioMode == "DUB"
    val targetLangs = if (isDub) setOf("en", "eng", "english") else setOf("ja", "jpn", "japanese")
    val targetLabel = if (isDub) "english" else "japanese"
    val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
    for (group in audioGroups) {
        for (i in 0 until group.length) {
            if (!group.isTrackSupported(i)) continue
            val fmt = group.getTrackFormat(i)
            val lang = fmt.language.orEmpty().lowercase().substringBefore('-').substringBefore('_')
            val labelWords = fmt.label.orEmpty().lowercase().split(Regex("[^a-z]+"))
            if (lang in targetLangs || ((lang.isBlank() || lang == "und") && targetLabel in labelWords)) {
                return TrackSelectionOverride(group.mediaTrackGroup, i)
            }
        }
    }
    return null
}

private fun formatAudioTrackName(label: String?, lang: String?, index: Int): String {
    val cleanLang = when (lang?.lowercase()?.substringBefore('-')?.substringBefore('_')) {
        "ja", "jpn" -> "Japanese"
        "en", "eng" -> "English"
        "es", "spa" -> "Spanish"
        "pt", "por" -> "Portuguese"
        "fr", "fre", "fra" -> "French"
        "de", "ger", "deu" -> "German"
        "zh", "chi", "zho" -> "Chinese"
        "ko", "kor" -> "Korean"
        else -> lang?.uppercase() ?: "Audio Track ${index + 1}"
    }
    return if (!label.isNullOrBlank() && !label.equals(cleanLang, ignoreCase = true)) {
        "$cleanLang ($label)"
    } else {
        cleanLang
    }
}

private fun formatSubtitleTrackName(label: String?, lang: String?, index: Int): String {
    val cleanLang = when (lang?.lowercase()?.substringBefore('-')?.substringBefore('_')) {
        "en", "eng" -> "English"
        "es", "spa" -> "Español"
        "pt", "por" -> "Português"
        "fr", "fre", "fra" -> "Français"
        "de", "ger", "deu" -> "Deutsch"
        else -> lang?.uppercase() ?: "Subtitle ${index + 1}"
    }
    return if (!label.isNullOrBlank()) "$cleanLang • $label" else cleanLang
}

private data class TorrentConnection(
    val isReady: Boolean,
    val url: String?,
    val error: String?,
    val phase: String,
    val speedKbps: Int = 0,
    val peers: Int = 0
)

private val AniSkipInterval.skipLabel: String
    get() = if (skipType.equals("ed", true)) "Skip ending" else "Skip intro"
