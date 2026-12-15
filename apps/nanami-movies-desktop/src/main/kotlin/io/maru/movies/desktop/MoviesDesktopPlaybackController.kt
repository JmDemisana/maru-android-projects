package io.maru.movies.desktop

import android.content.Context
import android.content.SharedPreferences
import android.widget.DesktopToastBus
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.desktop.engine.DeferredExternalSubtitle
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.manime.desktop.engine.MpvPlaybackState
import io.maru.manime.desktop.engine.RenderedVideoFrame
import io.maru.manime.extensions.StremioStreamResult
import io.maru.manime.extensions.SubtitleTrack
import io.maru.manime.tv.NanamiTheaterModeState
import io.maru.movies.*
import io.maru.movies.desktop.engine.MoviesDesktopStore
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import kotlin.math.roundToLong

internal data class MovieWatchSessionState(
    val title: MovieTitle,
    val currentEpisode: MovieEpisode?,
    val episodes: List<MovieEpisode>,
    val streams: List<StremioStreamResult> = emptyList(),
    val selectedStream: StremioStreamResult? = null,
    val isOfflineFile: Boolean = false,
    val offlineFilePath: String? = null,
    val resolvingStreams: Boolean = false,
    val resolveMessage: String = "Finding fastest video source...",
    val resolveError: String? = null,
    val externalSubtitles: List<SubtitleTrack> = emptyList(),
    val loadingExternalSubs: Boolean = false,
    val selectedExternalSub: SubtitleTrack? = null,
    val segments: List<MovieSegment> = emptyList(),
    val advisory: MovieContentAdvisory? = null,
    val showAdvisory: Boolean = false,
    val slowBufferingDetected: Boolean = false,
    val slowBufferingDismissed: Boolean = false,
    val isMinimized: Boolean = false,
    val isVideoFullscreen: Boolean = false,
    val fullscreenControlsVisible: Boolean = true,
    val fullscreenControlsTick: Long = 0L,
    val isPip: Boolean = false,
    val settingsSheetOpen: Boolean = false,
    val settingsSourcesFirst: Boolean = false,
    val drawerOpen: Boolean = true,
    val theaterEpisodesOpen: Boolean = false,
    val clipStudioOpen: Boolean = false,
    val clipStartMs: Long = 0L,
    val clipEndMs: Long = 15_000L,
    val clipBurnSubtitles: Boolean = true,
    val clipExporting: Boolean = false,
    val clipProgressPct: Int = 0,
    val clipStatusMessage: String? = null,
    val clipSavedPath: String? = null,
    val videoFitMode: String = "FIT", // "FIT" | "CROP" | "STRETCH"
    val subtitleDelaySec: Double = 0.0,
    val progressSyncedForItem: Boolean = false
)

internal class MoviesDesktopPlaybackController(
    private val context: Context,
    private val library: MovieLibrary,
    val mpv: LibMpvPlayer,
    private val scope: CoroutineScope,
    private val onProgressRecorded: (WatchProgress, Boolean) -> Unit
) {
    val mpvState: StateFlow<MpvPlaybackState> = mpv.state
    val videoFrame: StateFlow<RenderedVideoFrame?> = mpv.frame
    val streamStatus: StateFlow<MoviesActiveStreamStatus> = MoviesDownloadVault.streamStatus
    val downloads: StateFlow<List<MovieDownload>> = MoviesDownloadVault.items

    private val _session = MutableStateFlow<MovieWatchSessionState?>(null)
    val session: StateFlow<MovieWatchSessionState?> = _session.asStateFlow()

    private val sourceMemory = MovieSourceMemory(context)
    private val playerPrefs = MoviesPreferences.player(context)
    private var resolveJob: Job? = null
    private var streamForwardJob: Job? = null
    private var monitorJob: Job? = null
    private var clipExportJob: Job? = null
    private var slowBufferStartMs: Long = 0L

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        when (key) {
            "speed" -> mpv.setSpeed(prefs.getFloat("speed", 1f).coerceIn(0.5f, 2f).toDouble())
            "subtitle_background", "subtitle_size" -> applyLiveSubtitleStyle()
        }
    }

    init {
        playerPrefs.registerOnSharedPreferenceChangeListener(prefListener)
        startMonitorLoop()
    }

    fun applyLiveSubtitleStyle() {
        val sz = playerPrefs.getFloat("subtitle_size", 1f).coerceIn(0.75f, 1.5f)
        val bg = playerPrefs.getBoolean("subtitle_background", true)
        mpv.applySubtitleStyle(
            scale = sz,
            marginY = 26,
            colorHex = "#FFFFFF",
            bgOpacity = if (bg) 0.65f else 0.0f
        )
    }

    fun startPlayback(title: MovieTitle, episode: MovieEpisode?, offlineOverride: File? = null) {
        val current = _session.value
        if (current != null && current.title.ref == title.ref && current.currentEpisode?.id == episode?.id) {
            expand()
            return
        }

        resolveJob?.cancel()
        streamForwardJob?.cancel()
        clipExportJob?.cancel()
        MoviesDownloadVault.stopLiveStream()
        mpv.stopMedia()
        slowBufferStartMs = System.currentTimeMillis()

        val episodes = title.episodes.filter { it.available && (it.season > 0 || episode?.season == 0) }
        val offlineFile = offlineOverride?.takeIf(File::isFile) ?: MoviesDownloadVault.completedFile(context, title, episode)
        val advisory = deriveMovieAdvisory(title)
        val startVideoFs = current?.isVideoFullscreen == true || NanamiTheaterModeState.isTheaterMode.value
        val prevDrawer = current?.drawerOpen ?: (title.kind == MovieKind.SERIES && episodes.isNotEmpty())
        val startMs = if (MoviesPreferences.rememberPosition(context)) library.resumePositionFor(title.ref, episode) else 0L
        val startSec = (startMs / 1000.0).coerceAtLeast(0.0)

        _session.value = MovieWatchSessionState(
            title = title,
            currentEpisode = episode,
            episodes = episodes,
            isOfflineFile = offlineFile != null,
            offlineFilePath = offlineFile?.absolutePath,
            resolvingStreams = offlineFile == null,
            resolveMessage = if (offlineFile != null) "Loading downloaded copy..." else "Finding fastest video source...",
            advisory = advisory,
            showAdvisory = true,
            isMinimized = false,
            isVideoFullscreen = startVideoFs,
            fullscreenControlsVisible = true,
            fullscreenControlsTick = System.currentTimeMillis(),
            isPip = false,
            drawerOpen = prevDrawer,
            theaterEpisodesOpen = false
        )

        scope.launch {
            delay(6_000L)
            _session.update { it?.copy(showAdvisory = false) }
        }

        // Fetch IntroDB skip segments & OpenSubtitles in parallel
        scope.launch(Dispatchers.IO) {
            val segs = runCatching { findMovieSegments(title, episode) }.getOrDefault(emptyList())
            _session.update { cur ->
                if (cur?.title?.ref == title.ref && cur.currentEpisode?.id == episode?.id) cur.copy(segments = segs)
                else cur
            }
        }
        fetchExternalSubtitles(autoAttach = false)

        resolveJob = scope.launch {
            val speed = playerPrefs.getFloat("speed", 1f).coerceIn(0.5f, 2f).toDouble()
            val subScale = playerPrefs.getFloat("subtitle_size", 1f).coerceIn(0.75f, 1.5f)
            val subBg = if (playerPrefs.getBoolean("subtitle_background", true)) 0.65f else 0.0f

            if (offlineFile != null) {
                val sidecar = NanamiCastSubtitleHelper.findSidecarForVideo(offlineFile)
                    ?.let { DeferredExternalSubtitle(it.absolutePath, "Downloaded Subtitles") }
                mpv.loadMedia(
                    url = offlineFile.absolutePath,
                    startSec = startSec,
                    volume = 100,
                    muted = false,
                    speed = speed,
                    externalSubtitle = sidecar,
                    subtitleScale = subScale,
                    subtitleBgOpacity = subBg
                )
                return@launch
            }

            try {
                val sources = withContext(Dispatchers.IO) {
                    findMovieSources(title, episode, context = context, preferredQuality = MoviesPreferences.preferredQuality(context))
                }
                if (sources.isEmpty()) {
                    _session.update { it?.copy(resolvingStreams = false, resolveError = "No playable video sources found for this title.") }
                    return@launch
                }
                val preferred = sourceMemory.preferred(title, episode, sources) ?: sources.first()
                _session.update { it?.copy(streams = sources, resolvingStreams = false) }
                playSource(preferred, startSec = startSec)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _session.update { it?.copy(resolvingStreams = false, resolveError = e.message ?: "Could not find video sources.") }
            }
        }
    }

    fun retrySources() {
        val cur = _session.value ?: return
        val t = cur.title
        val ep = cur.currentEpisode
        _session.value = null
        startPlayback(t, ep)
    }

    fun selectSource(source: StremioStreamResult) {
        val cur = _session.value ?: return
        sourceMemory.save(cur.title, cur.currentEpisode, source)
        val pos = mpvState.value.positionSec
        scope.launch { playSource(source, startSec = pos) }
    }

    private suspend fun playSource(source: StremioStreamResult, startSec: Double) {
        streamForwardJob?.cancel()
        MoviesDownloadVault.stopLiveStream()
        slowBufferStartMs = System.currentTimeMillis()

        val speed = playerPrefs.getFloat("speed", 1f).coerceIn(0.5f, 2f).toDouble()
        val subScale = playerPrefs.getFloat("subtitle_size", 1f).coerceIn(0.75f, 1.5f)
        val subBg = if (playerPrefs.getBoolean("subtitle_background", true)) 0.65f else 0.0f

        _session.update {
            it?.copy(
                selectedStream = source,
                isOfflineFile = false,
                offlineFilePath = null,
                resolveError = null,
                slowBufferingDetected = false,
                slowBufferingDismissed = false
            )
        }

        val directHttp = source.httpUri()?.toString()
        if (!directHttp.isNullOrBlank()) {
            mpv.loadMedia(
                url = directHttp,
                startSec = startSec,
                volume = 100,
                muted = false,
                speed = speed,
                subtitleScale = subScale,
                subtitleBgOpacity = subBg
            )
            return
        }

        val magnet = source.magnetUri()
        if (magnet.isNullOrBlank()) {
            _session.update { it?.copy(resolveError = "This source could not be opened. Try switching sources.") }
            return
        }
        val cur = _session.value ?: return
        val label = cur.currentEpisode?.let { "S${it.season}:E${it.episode}" } ?: cur.title.title
        val reqId = MoviesDownloadVault.startLiveStream(
            context = context,
            magnetUri = magnet,
            preferredFileIdx = source.fileIdx,
            label = label
        )
        streamForwardJob = scope.launch {
            MoviesDownloadVault.streamStatus.collect { st ->
                if (st.requestId != reqId) return@collect
                if (st.error != null) {
                    _session.update { it?.copy(resolveError = st.error) }
                    cancel()
                    return@collect
                }
                val localUrl = st.streamUrl
                if (st.isReady && !localUrl.isNullOrBlank()) {
                    mpv.loadMedia(
                        url = localUrl,
                        startSec = startSec,
                        volume = 100,
                        muted = false,
                        speed = speed,
                        subtitleScale = subScale,
                        subtitleBgOpacity = subBg
                    )
                    cancel()
                }
            }
        }
    }

    fun fetchExternalSubtitles(autoAttach: Boolean = false) {
        val cur = _session.value ?: return
        if (cur.loadingExternalSubs) return
        _session.update { it?.copy(loadingExternalSubs = true) }
        scope.launch {
            val subs = runCatching {
                withContext(Dispatchers.IO) { findMovieSubtitles(cur.title, cur.currentEpisode) }
            }.getOrDefault(emptyList())
            _session.update { state ->
                if (state?.title?.ref == cur.title.ref && state.currentEpisode?.id == cur.currentEpisode?.id) {
                    state.copy(externalSubtitles = subs, loadingExternalSubs = false)
                } else state
            }
            if (autoAttach && subs.isNotEmpty() && mpvState.value.subTracks.isEmpty()) {
                attachExternalSubtitle(subs.first())
            }
        }
    }

    fun attachExternalSubtitle(sub: SubtitleTrack) {
        val label = languageName(sub.language)
        mpv.loadExternalSubtitle(sub.url, label)
        _session.update { it?.copy(selectedExternalSub = sub) }
        DesktopToastBus.emit("Loaded $label subtitles")
    }

    fun switchEpisode(episode: MovieEpisode) {
        val cur = _session.value ?: return
        saveCurrentPosition()
        _session.value = null
        startPlayback(cur.title, episode)
    }

    fun playNextEpisode(): Boolean {
        val cur = _session.value ?: return false
        val ep = cur.currentEpisode ?: return false
        val idx = cur.episodes.indexOfFirst { it.id == ep.id }
        val next = cur.episodes.getOrNull(idx + 1) ?: return false
        switchEpisode(next)
        return true
    }

    fun playPreviousEpisode(): Boolean {
        val cur = _session.value ?: return false
        val ep = cur.currentEpisode ?: return false
        val idx = cur.episodes.indexOfFirst { it.id == ep.id }
        val prev = cur.episodes.getOrNull(idx - 1) ?: return false
        switchEpisode(prev)
        return true
    }

    fun downloadCurrentInstead() {
        val cur = _session.value ?: return
        scope.launch {
            runCatching {
                val count = MoviesDownloadVault.enqueue(context, cur.title, listOf(cur.currentEpisode))
                if (count > 0) DesktopToastBus.emit("Downloading offline copy...")
                else DesktopToastBus.emit("Already queued in Downloads")
            }.onFailure { err ->
                DesktopToastBus.emit(err.message ?: "Couldn't start download")
            }
        }
    }

    fun switchToOfflineCopyNow() {
        val cur = _session.value ?: return
        val file = MoviesDownloadVault.completedFile(context, cur.title, cur.currentEpisode) ?: return
        val pos = mpvState.value.positionSec
        MoviesDownloadVault.stopLiveStream()
        val speed = playerPrefs.getFloat("speed", 1f).coerceIn(0.5f, 2f).toDouble()
        val subScale = playerPrefs.getFloat("subtitle_size", 1f).coerceIn(0.75f, 1.5f)
        val subBg = if (playerPrefs.getBoolean("subtitle_background", true)) 0.65f else 0.0f
        val sidecar = NanamiCastSubtitleHelper.findSidecarForVideo(file)
            ?.let { DeferredExternalSubtitle(it.absolutePath, "Downloaded Subtitles") }
        _session.update {
            it?.copy(
                isOfflineFile = true,
                offlineFilePath = file.absolutePath,
                slowBufferingDetected = false,
                resolveError = null
            )
        }
        mpv.loadMedia(
            url = file.absolutePath,
            startSec = pos,
            volume = 100,
            muted = false,
            speed = speed,
            externalSubtitle = sidecar,
            subtitleScale = subScale,
            subtitleBgOpacity = subBg
        )
        DesktopToastBus.emit("Switched to Offline Copy!")
    }

    fun openClipStudio() {
        val st = mpvState.value
        val durMs = (st.durationSec * 1000.0).roundToLong().coerceAtLeast(10_000L)
        val posMs = (st.positionSec * 1000.0).roundToLong().coerceIn(0L, durMs)
        val start = (posMs - 5_000L).coerceAtLeast(0L)
        val end = (start + 15_000L).coerceAtMost(durMs)
        _session.update {
            it?.copy(
                clipStudioOpen = true,
                settingsSheetOpen = false,
                clipStartMs = start,
                clipEndMs = end.coerceAtLeast((start + 2_000L).coerceAtMost(durMs)),
                clipExporting = false,
                clipProgressPct = 0,
                clipStatusMessage = null,
                clipSavedPath = null
            )
        }
    }

    fun closeClipStudio() {
        clipExportJob?.cancel()
        _session.update { it?.copy(clipStudioOpen = false, clipExporting = false, clipStatusMessage = null) }
    }

    fun updateClipBounds(startMs: Long, endMs: Long, seekPreviewMs: Long? = null) {
        val durMs = (mpvState.value.durationSec * 1000.0).roundToLong().coerceAtLeast(10_000L)
        val s = startMs.coerceIn(0L, (durMs - 2_000L).coerceAtLeast(0L))
        val e = endMs.coerceIn((s + 2_000L).coerceAtMost(durMs), minOf(s + 90_000L, durMs))
        _session.update { it?.copy(clipStartMs = s, clipEndMs = e) }
        if (seekPreviewMs != null) mpv.seekAbsolute(seekPreviewMs / 1000.0)
    }

    fun toggleClipBurnSubtitles() = _session.update { it?.copy(clipBurnSubtitles = !it.clipBurnSubtitles) }

    fun startClipExport() {
        val cur = _session.value ?: return
        val safeName = cur.title.title.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(36)
        val epTag = cur.currentEpisode?.let { "_S${it.season}E${it.episode}" } ?: ""
        val out = File(MoviesDesktopStore.clipsDir(), "${safeName}${epTag}_${System.currentTimeMillis()}.mp4")
        val activeSub = if (cur.clipBurnSubtitles) mpvState.value.subTracks.firstOrNull { it.selected } else null
        val subTrackId = activeSub?.takeIf { !it.external }?.id
        val externalSubPath = activeSub?.takeIf { it.external }?.externalFilename
        if (!mpvState.value.paused) mpv.setPaused(true)

        clipExportJob?.cancel()
        _session.update { it?.copy(clipExporting = true, clipProgressPct = 5, clipStatusMessage = "Preparing MP4 clip...", clipSavedPath = null) }
        clipExportJob = scope.launch {
            val res = mpv.exportClip(
                outputFile = out,
                startSec = cur.clipStartMs / 1000.0,
                endSec = cur.clipEndMs / 1000.0,
                burnSubTrackId = subTrackId,
                externalSubtitlePath = externalSubPath
            ) { pct ->
                _session.update { it?.copy(clipProgressPct = pct, clipStatusMessage = "Encoding MP4 ($pct%)...") }
            }
            res.onSuccess { file ->
                _session.update {
                    it?.copy(
                        clipExporting = false,
                        clipProgressPct = 100,
                        clipStatusMessage = "Saved to ${file.name}",
                        clipSavedPath = file.absolutePath
                    )
                }
                DesktopToastBus.emit("Clip saved: ${file.name}")
            }.onFailure { err ->
                _session.update {
                    it?.copy(
                        clipExporting = false,
                        clipStatusMessage = err.message ?: "Clip export failed"
                    )
                }
            }
        }
    }

    fun minimize() = _session.update {
        it?.copy(isMinimized = true, isVideoFullscreen = false, isPip = false, settingsSheetOpen = false, clipStudioOpen = false)
    }
    fun expand() = _session.update { it?.copy(isMinimized = false, isPip = false) }
    fun toggleVideoFullscreen() = _session.update { cur ->
        val current = cur ?: return@update null
        val nextFs = !current.isVideoFullscreen
        current.copy(
            isVideoFullscreen = nextFs,
            fullscreenControlsVisible = true,
            fullscreenControlsTick = System.currentTimeMillis(),
            theaterEpisodesOpen = false,
            isPip = false,
            isMinimized = false
        )
    }
    fun setVideoFullscreen(fullscreen: Boolean) = _session.update { cur ->
        val current = cur ?: return@update null
        if (current.isVideoFullscreen == fullscreen) current else current.copy(
            isVideoFullscreen = fullscreen,
            fullscreenControlsVisible = true,
            fullscreenControlsTick = System.currentTimeMillis(),
            theaterEpisodesOpen = false,
            isPip = false,
            isMinimized = false
        )
    }
    fun toggleTheaterEpisodes() = _session.update {
        it?.copy(
            theaterEpisodesOpen = !it.theaterEpisodesOpen,
            settingsSheetOpen = false,
            clipStudioOpen = false,
            fullscreenControlsVisible = true,
            fullscreenControlsTick = System.currentTimeMillis()
        )
    }
    fun closeTheaterEpisodes() = _session.update { it?.copy(theaterEpisodesOpen = false) }
    fun showFullscreenControls() = _session.update {
        it?.copy(fullscreenControlsVisible = true, fullscreenControlsTick = System.currentTimeMillis())
    }
    fun hideFullscreenControls() = _session.update {
        it?.copy(fullscreenControlsVisible = false)
    }
    fun pingFullscreenControls() = _session.update {
        if (it != null && it.fullscreenControlsVisible) it.copy(fullscreenControlsTick = System.currentTimeMillis()) else it
    }
    fun togglePip() = _session.update {
        if (it == null) null else it.copy(isPip = !it.isPip, isVideoFullscreen = false, isMinimized = false, settingsSheetOpen = false, clipStudioOpen = false)
    }
    fun toggleSettingsSheet() = _session.update {
        it?.copy(settingsSheetOpen = !it.settingsSheetOpen, settingsSourcesFirst = false, theaterEpisodesOpen = false)
    }
    fun openSettingsSheet(sourcesFirst: Boolean = false) = _session.update {
        it?.copy(settingsSheetOpen = true, settingsSourcesFirst = sourcesFirst, clipStudioOpen = false, theaterEpisodesOpen = false)
    }
    fun toggleDrawer() = _session.update { it?.copy(drawerOpen = !it.drawerOpen) }
    fun setVideoFitMode(mode: String) = _session.update { it?.copy(videoFitMode = mode) }
    fun dismissSlowBuffering() = _session.update { it?.copy(slowBufferingDismissed = true) }

    fun setSubtitleDelay(deltaSec: Double) {
        val next = ((_session.value?.subtitleDelaySec ?: 0.0) + deltaSec).coerceIn(-10.0, 10.0)
        _session.update { it?.copy(subtitleDelaySec = next) }
        mpv.setSubtitleDelay(next)
    }

    fun closeSession() {
        saveCurrentPosition()
        resolveJob?.cancel()
        streamForwardJob?.cancel()
        clipExportJob?.cancel()
        MoviesDownloadVault.stopLiveStream()
        mpv.stopMedia()
        _session.value = null
    }

    fun saveCurrentPosition() {
        val cur = _session.value ?: return
        val st = mpvState.value
        if (!st.loaded || st.durationSec < 10.0) return
        if (MoviesPreferences.doNotTrackMature(context) && cur.title.isMature) return
        val report = MoviesPreferences.reportProgress(context)
        val remember = MoviesPreferences.rememberPosition(context)
        if (!report && !remember) return
        val posMs = (st.positionSec * 1000.0).roundToLong()
        val durMs = (st.durationSec * 1000.0).roundToLong()
        val progress = library.record(
            title = cur.title.ref,
            episode = cur.currentEpisode,
            position = posMs,
            duration = durMs,
            completion = MoviesPreferences.completion(context),
            allowCompletion = report
        )
        if (progress != null) {
            onProgressRecorded(progress, report && progress.completed && !cur.progressSyncedForItem)
            if (progress.completed) {
                _session.update { it?.copy(progressSyncedForItem = true) }
            }
        }
    }

    fun shutdown() {
        saveCurrentPosition()
        playerPrefs.unregisterOnSharedPreferenceChangeListener(prefListener)
        monitorJob?.cancel()
        closeSession()
    }

    private fun startMonitorLoop() {
        monitorJob?.cancel()
        monitorJob = scope.launch {
            var lastSaveMs = 0L
            while (isActive) {
                delay(1_000L)
                val cur = _session.value ?: continue
                val st = mpvState.value
                val now = System.currentTimeMillis()

                if (st.loaded && now - lastSaveMs >= 8_000L) {
                    lastSaveMs = now
                    saveCurrentPosition()
                }

                // Slow buffering detection -> below-controls "Download Instead" bar
                if (!cur.isOfflineFile && !cur.slowBufferingDismissed) {
                    val stuck = (!st.loaded && (cur.resolvingStreams || streamStatus.value.isBuffering)) ||
                        (st.loaded && st.buffering && !st.paused)
                    if (stuck) {
                        if (slowBufferStartMs == 0L) slowBufferStartMs = now
                        if (now - slowBufferStartMs >= 11_000L && !cur.slowBufferingDetected) {
                            _session.update { it?.copy(slowBufferingDetected = true) }
                        }
                    } else {
                        slowBufferStartMs = 0L
                    }
                }

                // Auto-skip IntroDB verified intro
                if (st.loaded && !st.paused && cur.segments.isNotEmpty() && playerPrefs.getBoolean("auto_skip_intro", false)) {
                    val posMs = (st.positionSec * 1000.0).roundToLong()
                    val durMs = (st.durationSec * 1000.0).roundToLong()
                    val intro = cur.segments.firstOrNull { it.type == MovieSegmentType.INTRO && it.at(posMs, durMs) }
                    if (intro != null) {
                        mpv.seekAbsolute(intro.end / 1000.0)
                        DesktopToastBus.emit("Auto-skipped Intro")
                    }
                }

                // Autoplay next episode
                if (st.loaded && st.eof && playerPrefs.getBoolean("autoplay", true) && !cur.clipStudioOpen) {
                    if (playNextEpisode()) {
                        DesktopToastBus.emit("Playing next episode...")
                    }
                }
            }
        }
    }
}
