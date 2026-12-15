package io.maru.manime.desktop

import android.content.Context
import android.net.Uri
import android.widget.DesktopToastBus
import io.maru.manime.*
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.desktop.engine.DeferredExternalSubtitle
import io.maru.manime.desktop.engine.DesktopStore
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.manime.desktop.engine.MpvPlaybackState
import io.maru.manime.desktop.engine.RenderedVideoFrame
import io.maru.manime.extensions.*
import io.maru.manime.player.SNIPPET_DEFAULT_DURATION_MS
import io.maru.manime.player.SnippetExportState
import io.maru.manime.player.SnippetRange
import io.maru.manime.player.normalizeSnippetRange
import io.maru.manime.torrent.ActiveStreamStatus
import io.maru.manime.torrent.OfflineEpisodeEntry
import io.maru.manime.torrent.OfflineVault
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.torrent.selectDownloadCandidates
import io.maru.manime.tv.NanamiTheaterModeState
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import kotlin.math.roundToLong

data class WatchSessionState(
    val playback: ActiveAnimePlayback,
    val currentEpisode: CrunchyEpisodeMeta,
    val episodes: List<CrunchyEpisodeMeta>,
    val mappings: AnimeIdMappings? = null,
    val dubSchedule: DubScheduleInfo? = null,
    val streams: List<StreamLink> = emptyList(),
    val selectedStream: StreamLink? = null,
    val isOfflineFile: Boolean = false,
    val offlineFilePath: String? = null,
    val resolvingStreams: Boolean = false,
    val resolveMessage: String = "Finding fastest anime source...",
    val resolveError: String? = null,
    val externalSubtitles: List<ExternalSubtitleItem> = emptyList(),
    val loadingExternalSubs: Boolean = false,
    val skipIntervals: List<AniSkipInterval> = emptyList(),
    val advisory: ContentAdvisory? = null,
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
    val theaterEpisodesOpen: Boolean = false,
    val clipStudioOpen: Boolean = false,
    val clipRange: SnippetRange = SnippetRange(0L, SNIPPET_DEFAULT_DURATION_MS),
    val clipBurnSubtitles: Boolean = true,
    val clipControlsCollapsed: Boolean = false,
    val clipExportState: SnippetExportState = SnippetExportState.Idle,
    val videoFitMode: String = "FIT", // "FIT" | "CROP" | "STRETCH"
    val activeAudioMode: String = "SUB",
    val subtitleDelaySec: Double = 0.0,
    val progressSyncedForEpisode: Boolean = false
) {
    val aspectCrop: Boolean get() = videoFitMode == "CROP"
}

/**
 * Playback orchestrator connecting Android's ActiveAnimePlayback, MAnimePrefs,
 * LocalLibraryStore, OfflineVault, TorrentStreamService, and CrunchyrollStreamEngine
 * to our JNA libmpv Skia rendering engine.
 */
class DesktopPlaybackController(
    private val context: Context,
    val prefs: MAnimePrefs,
    val mpv: LibMpvPlayer,
    private val scope: CoroutineScope,
    private val onProgressUpdated: (AnimeMedia) -> Unit
) {
    val mpvState: StateFlow<MpvPlaybackState> = mpv.state
    val videoFrame: StateFlow<RenderedVideoFrame?> = mpv.frame
    val streamStatus: StateFlow<ActiveStreamStatus> = TorrentStreamService.streamStatus
    val offlineEpisodes: StateFlow<List<OfflineEpisodeEntry>> = TorrentStreamService.offlineEpisodes

    private val _session = MutableStateFlow<WatchSessionState?>(null)
    val session: StateFlow<WatchSessionState?> = _session.asStateFlow()

    private var resolveJob: Job? = null
    private var streamForwardJob: Job? = null
    private var monitorJob: Job? = null
    private var clipExportJob: Job? = null
    private var slowBufferStartMs: Long = 0L

    init {
        startMonitorLoop()
        observeLivePlayerPrefs()
    }

    private fun observeLivePlayerPrefs() {
        scope.launch {
            combine(prefs.subtitleSize, prefs.subtitleBlackFill) { sz, bg -> sz to bg }
                .collect { (sz, bg) ->
                    mpv.applySubtitleStyle(
                        scale = subtitleScaleForPref(sz),
                        marginY = 26,
                        colorHex = "#FFFFFF",
                        bgOpacity = if (bg) 0.65f else 0.0f
                    )
                }
        }
        scope.launch {
            prefs.playbackSpeed.collect { spd ->
                mpv.setSpeed(spd.toDouble())
            }
        }
    }

    fun startPlayback(playback: ActiveAnimePlayback) {
        resolveJob?.cancel()
        streamForwardJob?.cancel()
        clipExportJob?.cancel()
        TorrentStreamService.stopStream()
        mpv.stopMedia()
        slowBufferStartMs = System.currentTimeMillis()

        val epList = playback.episodes.ifEmpty {
            listOf(CrunchyEpisodeMeta(episodeNumber = playback.episodeNum, title = playback.episodeTitle.ifBlank { "Episode ${playback.episodeNum}" }))
        }
        val currentEp = epList.firstOrNull { it.episodeNumber == playback.episodeNum }
            ?: CrunchyEpisodeMeta(episodeNumber = playback.episodeNum, title = playback.episodeTitle.ifBlank { "Episode ${playback.episodeNum}" })

        val offline = OfflineVault.getCompleted(context, playback.media.mediaId, currentEp.episodeNumber)
            ?.takeIf { File(it.vaultFilePath).isFile }
        val advisory = deriveContentAdvisory(playback.media.isAdult, playback.media.genres, playback.media.tags)
        val startVideoFs = _session.value?.isVideoFullscreen == true || NanamiTheaterModeState.isTheaterMode.value

        _session.value = WatchSessionState(
            playback = playback,
            currentEpisode = currentEp,
            episodes = epList,
            isOfflineFile = offline != null,
            offlineFilePath = offline?.vaultFilePath,
            resolvingStreams = offline == null,
            resolveMessage = if (offline != null) "Loading downloaded copy..." else "Finding fastest anime source...",
            advisory = advisory,
            showAdvisory = true,
            isMinimized = false,
            isVideoFullscreen = startVideoFs,
            fullscreenControlsVisible = true,
            fullscreenControlsTick = System.currentTimeMillis(),
            isPip = false
        )

        scope.launch {
            delay(6_000L)
            _session.update { it?.copy(showAdvisory = false) }
        }

        // Load AniSkip intervals & dub schedule in background
        scope.launch(Dispatchers.IO) {
            val isAdult = isExplicitAdultAnime(playback.media.isAdult, playback.media.genres)
            val mappings = runCatching {
                CrunchyrollStreamEngine.getAnimeMappings(
                    anilistId = playback.media.mediaId,
                    fallbackTitle = playback.media.title,
                    includeEpisodeMetadata = false,
                    candidateTitles = playback.media.candidateTitlesForStream,
                    isAdult = isAdult
                )
            }.getOrNull()
            if (mappings != null) {
                val skips = runCatching {
                    CrunchyrollStreamEngine.getAniSkipIntervals(mappings.malId, currentEp.episodeNumber)
                }.getOrDefault(emptyList())
                val dub = runCatching {
                    AniScheduleRepository.getDubSchedule(playback.media.mediaId, mappings.malId)
                }.getOrNull()
                _session.update { cur ->
                    if (cur?.playback?.media?.mediaId == playback.media.mediaId && cur.currentEpisode.episodeNumber == currentEp.episodeNumber) {
                        cur.copy(mappings = mappings, skipIntervals = skips, dubSchedule = dub)
                    } else cur
                }
            }
        }

        resolveJob = scope.launch {
            val rememberPos = prefs.rememberPosition.first()
            val resumeSec = if (rememberPos) prefs.getPositionFlow(playback.media.mediaId, currentEp.episodeNumber).first().toDouble() else 0.0
            val speed = prefs.playbackSpeed.first().toDouble()
            val subScale = subtitleScaleForPref(prefs.subtitleSize.first())
            val subBg = if (prefs.subtitleBlackFill.first()) 0.65f else 0.0f
            val initAudio = playback.initialAudioMode.ifBlank { prefs.preferredAudio.first() }
            _session.update { it?.copy(activeAudioMode = initAudio) }

            if (offline != null) {
                val sidecar = NanamiCastSubtitleHelper.findSidecarForVideo(File(offline.vaultFilePath))
                    ?.let { DeferredExternalSubtitle(it.absolutePath, "Downloaded Subtitles") }
                mpv.loadMedia(
                    url = offline.vaultFilePath,
                    startSec = resumeSec,
                    volume = 100,
                    muted = false,
                    speed = speed,
                    externalSubtitle = sidecar,
                    subtitleScale = subScale,
                    subtitleBgOpacity = subBg
                )
                if (sidecar == null && isExplicitAdultAnime(playback.media.isAdult, playback.media.genres)) {
                    fetchExternalSubtitles(autoAttach = true)
                }
                return@launch
            }

            if (playback.offlineOnly) {
                _session.update { it?.copy(resolvingStreams = false, resolveError = "Downloaded file not found.") }
                return@launch
            }

            try {
                val prefAudio = playback.initialAudioMode.ifBlank { prefs.preferredAudio.first() }
                val prefQuality = prefs.preferredQuality.first()
                val isAdult = isExplicitAdultAnime(playback.media.isAdult, playback.media.genres)
                val ranked = withContext(Dispatchers.IO) {
                    CrunchyrollStreamEngine.resolveRankedStreams(
                        anilistId = playback.media.mediaId,
                        animeTitle = playback.media.title,
                        episodeNum = currentEp.episodeNumber,
                        preferredAudio = prefAudio,
                        preferredQuality = prefQuality,
                        isMovie = playback.media.format.equals("MOVIE", true),
                        altTitles = playback.media.candidateTitlesForStream,
                        isStandalone = playback.isSingleStandalone || playback.media.format.equals("MOVIE", true),
                        isAdult = playback.media.isAdult,
                        genres = playback.media.genres,
                        trailerYoutubeId = playback.media.trailerYoutubeId,
                        externalLinks = playback.media.externalLinks,
                        onStreamsUpdated = { partial -> _session.update { it?.copy(streams = partial) } }
                    )
                }
                if (ranked.isEmpty()) {
                    _session.update {
                        it?.copy(resolvingStreams = false, resolveError = "No playable streams found for Episode ${currentEp.episodeNumber}.")
                    }
                    return@launch
                }
                val savedPref = prefs.playbackSourcePreference(playback.media.mediaId, currentEp.episodeNumber, prefAudio).first()
                val chosen = savedPref?.pick(ranked) ?: ranked.first()
                _session.update { it?.copy(streams = ranked, resolvingStreams = false) }
                playStreamLink(chosen, startSec = resumeSec, isAdult = isAdult)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _session.update { it?.copy(resolvingStreams = false, resolveError = e.message ?: "Failed to resolve stream.") }
            }
        }
    }

    fun switchEpisode(episodeNum: Int) {
        val cur = _session.value ?: return
        val target = cur.episodes.firstOrNull { it.episodeNumber == episodeNum } ?: return
        saveCurrentPosition()
        startPlayback(
            cur.playback.copy(
                episodeNum = target.episodeNumber,
                episodeTitle = target.title
            )
        )
    }

    fun playNextEpisode(): Boolean {
        val cur = _session.value ?: return false
        val idx = cur.episodes.indexOfFirst { it.episodeNumber == cur.currentEpisode.episodeNumber }
        val next = cur.episodes.getOrNull(idx + 1) ?: return false
        switchEpisode(next.episodeNumber)
        return true
    }

    fun playPreviousEpisode(): Boolean {
        val cur = _session.value ?: return false
        val idx = cur.episodes.indexOfFirst { it.episodeNumber == cur.currentEpisode.episodeNumber }
        val prev = cur.episodes.getOrNull(idx - 1) ?: return false
        switchEpisode(prev.episodeNumber)
        return true
    }

    fun selectStream(stream: StreamLink, rememberSeries: Boolean = false) {
        val cur = _session.value ?: return
        scope.launch {
            if (rememberSeries) {
                val audio = prefs.preferredAudio.first()
                prefs.savePlaybackSourcePreference(
                    cur.playback.media.mediaId,
                    cur.currentEpisode.episodeNumber,
                    audio,
                    PlaybackSourcePreference.from(stream, audio)
                )
            }
            val pos = mpvState.value.positionSec
            val isAdult = isExplicitAdultAnime(cur.playback.media.isAdult, cur.playback.media.genres)
            playStreamLink(stream, startSec = pos, isAdult = isAdult)
        }
    }

    private suspend fun playStreamLink(stream: StreamLink, startSec: Double, isAdult: Boolean) {
        streamForwardJob?.cancel()
        TorrentStreamService.stopStream()
        slowBufferStartMs = System.currentTimeMillis()

        val speed = prefs.playbackSpeed.first().toDouble()
        val subScale = subtitleScaleForPref(prefs.subtitleSize.first())
        val subBg = if (prefs.subtitleBlackFill.first()) 0.65f else 0.0f

        val inlineSub = stream.subtitles.firstOrNull { it.isDefault } ?: stream.subtitles.firstOrNull()
        val deferredSub = inlineSub?.let { DeferredExternalSubtitle(it.url, "${it.language.uppercase()} Subtitles") }

        _session.update {
            it?.copy(
                selectedStream = stream,
                isOfflineFile = false,
                offlineFilePath = null,
                resolveError = null,
                slowBufferingDetected = false,
                slowBufferingDismissed = false
            )
        }

        if (!stream.isTorrent) {
            mpv.loadMedia(
                url = stream.url,
                headers = stream.headers,
                startSec = startSec,
                volume = 100,
                muted = false,
                speed = speed,
                externalSubtitle = deferredSub,
                subtitleScale = subScale,
                subtitleBgOpacity = subBg
            )
            val isHardsubDirect = stream.sourceName.contains("HentaiMama", true) ||
                stream.sourceName.contains("HentaiCity", true) ||
                stream.sourceName.contains("HentaiGasm", true)
            if (deferredSub == null && isAdult && !isHardsubDirect) {
                fetchExternalSubtitles(autoAttach = true)
            }
            return
        }

        val cur = _session.value ?: return
        val reqId = TorrentStreamService.startStream(
            context = context,
            magnetUri = stream.url,
            preferredFileIdx = stream.fileIdx,
            episodeNum = cur.currentEpisode.episodeNumber
        )
        streamForwardJob = scope.launch {
            TorrentStreamService.streamStatus.collect { st ->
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
                        externalSubtitle = deferredSub,
                        subtitleScale = subScale,
                        subtitleBgOpacity = subBg
                    )
                    if (deferredSub == null && isAdult) {
                        fetchExternalSubtitles(autoAttach = true)
                    }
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
            try {
                val isAdult = isExplicitAdultAnime(cur.playback.media.isAdult, cur.playback.media.genres)
                val subs = withContext(Dispatchers.IO) {
                    CrunchyrollStreamEngine.fetchOpenSubtitles(
                        anilistId = cur.playback.media.mediaId,
                        animeTitle = cur.playback.media.title,
                        episodeNum = cur.currentEpisode.episodeNumber,
                        isMovie = cur.playback.media.format.equals("MOVIE", true),
                        candidateTitles = cur.playback.media.candidateTitlesForStream,
                        isAdult = isAdult
                    )
                }
                _session.update { it?.copy(externalSubtitles = subs, loadingExternalSubs = false) }
                if (autoAttach && subs.isNotEmpty() && mpvState.value.subTracks.isEmpty()) {
                    val best = subs.first()
                    mpv.loadExternalSubtitle(best.url, best.langName)
                    DesktopToastBus.emit("Loaded ${best.langName}")
                }
            } catch (_: Exception) {
                _session.update { it?.copy(loadingExternalSubs = false) }
            }
        }
    }

    fun attachExternalSubtitle(sub: ExternalSubtitleItem) {
        mpv.loadExternalSubtitle(sub.url, sub.langName)
        DesktopToastBus.emit("Attached ${sub.langName}")
    }

    fun downloadCurrentEpisodeInstead() {
        val cur = _session.value ?: return
        scope.launch {
            val prefAudio = prefs.preferredAudio.first()
            val isAdult = isExplicitAdultAnime(cur.playback.media.isAdult, cur.playback.media.genres)
            val candidates = selectDownloadCandidates(cur.streams, prefAudio, requireVerifiedAdultEpisode = isAdult)
            val primary = candidates.firstOrNull()
            if (primary != null) {
                TorrentStreamService.startOfflineDownload(
                    context = context,
                    magnetUri = primary.url,
                    fileIdx = primary.fileIdx,
                    mediaId = cur.playback.media.mediaId,
                    animeTitle = cur.playback.media.title,
                    episodeNum = cur.currentEpisode.episodeNumber,
                    episodeTitle = cur.currentEpisode.title,
                    coverUrl = cur.playback.media.coverUrl,
                    thumbnailUrl = cur.currentEpisode.thumbnail,
                    audioType = primary.audioType,
                    quality = primary.quality,
                    candidates = candidates,
                    isAdultContent = isAdult
                )
            } else {
                TorrentStreamService.enqueueOfflineBatch(
                    context,
                    listOf(
                        io.maru.manime.torrent.OfflineBatchRequest(
                            anime = cur.playback.media,
                            episodeNum = cur.currentEpisode.episodeNumber,
                            episodeTitle = cur.currentEpisode.title,
                            thumbnailUrl = cur.currentEpisode.thumbnail,
                            preferredAudio = prefAudio,
                            preferredQuality = prefs.preferredQuality.first()
                        )
                    )
                )
            }
            DesktopToastBus.emit("Downloading Episode ${cur.currentEpisode.episodeNumber} for offline playback")
        }
    }

    fun switchToOfflineCopyNow() {
        val cur = _session.value ?: return
        val completed = OfflineVault.getCompleted(context, cur.playback.media.mediaId, cur.currentEpisode.episodeNumber)
            ?.takeIf { File(it.vaultFilePath).isFile } ?: return
        val pos = mpvState.value.positionSec
        TorrentStreamService.stopStream()
        scope.launch {
            val speed = prefs.playbackSpeed.first().toDouble()
            val subScale = subtitleScaleForPref(prefs.subtitleSize.first())
            val subBg = if (prefs.subtitleBlackFill.first()) 0.65f else 0.0f
            val sidecar = NanamiCastSubtitleHelper.findSidecarForVideo(File(completed.vaultFilePath))
                ?.let { DeferredExternalSubtitle(it.absolutePath, "Downloaded Subtitles") }
            _session.update {
                it?.copy(
                    isOfflineFile = true,
                    offlineFilePath = completed.vaultFilePath,
                    slowBufferingDetected = false,
                    resolveError = null
                )
            }
            mpv.loadMedia(
                url = completed.vaultFilePath,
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
    }

    fun switchAudioMode(mode: String) {
        val cur = _session.value ?: return
        val normalized = if (mode.equals("DUB", ignoreCase = true)) "DUB" else "SUB"
        _session.update { it?.copy(activeAudioMode = normalized) }
        scope.launch {
            prefs.setPreferredAudio(normalized)
            val embedded = mpvState.value.audioTracks.firstOrNull { track ->
                val lang = (track.lang.orEmpty() + " " + track.title.orEmpty()).lowercase()
                if (normalized == "DUB") lang.contains("en") || lang.contains("dub")
                else lang.contains("ja") || lang.contains("jp") || lang.contains("orig")
            }
            if (embedded != null) {
                mpv.selectAudioTrack(embedded.id)
                return@launch
            }
            if (!cur.isOfflineFile) {
                val pos = mpvState.value.positionSec
                val matching = cur.streams.firstOrNull {
                    it.audioType.equals(normalized, ignoreCase = true) || it.audioType.equals("DUAL_AUDIO", ignoreCase = true)
                }
                if (matching != null && matching != cur.selectedStream) {
                    val isAdult = isExplicitAdultAnime(cur.playback.media.isAdult, cur.playback.media.genres)
                    playStreamLink(matching, startSec = pos, isAdult = isAdult)
                } else {
                    startPlayback(cur.playback.copy(initialAudioMode = normalized))
                }
            }
        }
    }

    fun openClipStudio() {
        val cur = _session.value ?: return
        val st = mpvState.value
        val durMs = (st.durationSec * 1000.0).roundToLong().coerceAtLeast(10_000L)
        val posMs = (st.positionSec * 1000.0).roundToLong().coerceIn(0L, durMs)
        val initialRange = normalizeSnippetRange((posMs - 5_000L).coerceAtLeast(0L), posMs + 10_000L, durMs)
        _session.update {
            it?.copy(
                clipStudioOpen = true,
                settingsSheetOpen = false,
                clipRange = initialRange,
                clipExportState = SnippetExportState.Idle
            )
        }
    }

    fun closeClipStudio() {
        clipExportJob?.cancel()
        _session.update { it?.copy(clipStudioOpen = false, clipExportState = SnippetExportState.Idle) }
    }

    fun updateClipRange(range: SnippetRange, previewSeekMs: Long) {
        _session.update { it?.copy(clipRange = range) }
        mpv.seekAbsolute(previewSeekMs / 1000.0)
    }

    fun toggleClipBurnSubtitles() {
        _session.update { it?.copy(clipBurnSubtitles = !it.clipBurnSubtitles) }
    }

    fun toggleClipControlsCollapsed() {
        _session.update { it?.copy(clipControlsCollapsed = !it.clipControlsCollapsed) }
    }

    fun startClipExport() {
        val cur = _session.value ?: return
        val range = cur.clipRange
        val safeName = cur.playback.media.title.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(36)
        val out = File(DesktopStore.clipsDir(), "${safeName}_E${cur.currentEpisode.episodeNumber}_${System.currentTimeMillis()}.mp4")
        val activeSub = if (cur.clipBurnSubtitles) mpvState.value.subTracks.firstOrNull { it.selected } else null
        val subTrackId = activeSub?.takeIf { !it.external }?.id
        val externalSubPath = activeSub?.takeIf { it.external }?.externalFilename
        val wasPlaying = !mpvState.value.paused
        if (wasPlaying) mpv.setPaused(true)

        clipExportJob?.cancel()
        _session.update { it?.copy(clipExportState = SnippetExportState.Exporting(5, "Preparing MP4 clip...")) }
        clipExportJob = scope.launch {
            val res = mpv.exportClip(
                outputFile = out,
                startSec = range.startMs / 1000.0,
                endSec = range.endMs / 1000.0,
                burnSubTrackId = subTrackId,
                externalSubtitlePath = externalSubPath
            ) { pct ->
                _session.update { it?.copy(clipExportState = SnippetExportState.Exporting(pct, "Encoding MP4 ($pct%)...")) }
            }
            res.onSuccess { file ->
                _session.update {
                    it?.copy(
                        clipExportState = SnippetExportState.Saved(
                            displayName = file.name,
                            galleryPath = file.absolutePath,
                            savedUri = Uri.fromFile(file)
                        )
                    )
                }
                DesktopToastBus.emit("Clip saved: ${file.name}")
            }.onFailure { err ->
                _session.update { it?.copy(clipExportState = SnippetExportState.Error(err.message ?: "Clip export failed")) }
            }
        }
    }

    fun cancelClipExport() {
        clipExportJob?.cancel()
        _session.update { it?.copy(clipExportState = SnippetExportState.Idle) }
    }

    fun resetClipExport() {
        _session.update { it?.copy(clipExportState = SnippetExportState.Idle) }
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
        if (it != null && it.fullscreenControlsVisible) {
            it.copy(fullscreenControlsTick = System.currentTimeMillis())
        } else it
    }
    fun togglePip() = _session.update {
        if (it == null) null else it.copy(isPip = !it.isPip, isVideoFullscreen = false, isMinimized = false, settingsSheetOpen = false, clipStudioOpen = false)
    }
    fun toggleSettingsSheet() = _session.update {
        it?.copy(
            settingsSheetOpen = !it.settingsSheetOpen,
            settingsSourcesFirst = false,
            theaterEpisodesOpen = false
        )
    }
    fun openSettingsSheet(sourcesFirst: Boolean = false) = _session.update {
        it?.copy(settingsSheetOpen = true, settingsSourcesFirst = sourcesFirst, clipStudioOpen = false, theaterEpisodesOpen = false)
    }
    fun setVideoFitMode(mode: String) = _session.update { it?.copy(videoFitMode = mode) }
    fun toggleAspectCrop() = _session.update {
        it?.copy(videoFitMode = if (it.videoFitMode == "CROP") "FIT" else "CROP")
    }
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
        TorrentStreamService.stopStream()
        mpv.stopMedia()
        _session.value = null
    }

    fun saveCurrentPosition() {
        val cur = _session.value ?: return
        val st = mpvState.value
        if (!st.loaded || st.durationSec < 10.0) return
        val sec = if (st.positionSec / st.durationSec >= 0.92) 0L else st.positionSec.roundToLong()
        scope.launch { prefs.savePosition(cur.playback.media.mediaId, cur.currentEpisode.episodeNumber, sec) }
    }

    private fun subtitleScaleForPref(sizePref: String): Float = when (sizePref.uppercase()) {
        "SMALL" -> 0.8f
        "LARGE" -> 1.25f
        "EXTRA_LARGE" -> 1.5f
        else -> 1.0f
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

                // Auto-Skip OP
                if (st.loaded && !st.paused && cur.skipIntervals.isNotEmpty() && prefs.autoSkipIntro.first()) {
                    val op = cur.skipIntervals.firstOrNull {
                        it.skipType == "op" && st.positionSec >= it.startTimeSeconds && st.positionSec < (it.endTimeSeconds - 1.5)
                    }
                    if (op != null) {
                        mpv.seekAbsolute(op.endTimeSeconds)
                        DesktopToastBus.emit("Auto-skipped Opening")
                    }
                }

                // Auto-sync progress at configured percentage (default 80%)
                val threshold = (prefs.trackWatchedPercent.first().coerceIn(10, 100)) / 100.0
                if (st.loaded && st.durationSec > 60.0 && !cur.progressSyncedForEpisode &&
                    st.positionSec / st.durationSec >= threshold && prefs.reportProgress.first()
                ) {
                    _session.update { it?.copy(progressSyncedForEpisode = true) }
                    val media = cur.playback.media
                    val epNum = cur.currentEpisode.episodeNumber
                    if (epNum > media.progress) {
                        val total = media.episodes ?: 0
                        val nextStatus = if (total > 0 && epNum >= total) "COMPLETED" else "CURRENT"
                        syncWatchedProgress(media, nextStatus, epNum)
                    }
                }

                // Autoplay next episode
                if (st.loaded && st.eof && prefs.autoplayNextEpisode.first() && !cur.clipStudioOpen) {
                    if (playNextEpisode()) {
                        DesktopToastBus.emit("Up next: Episode ${cur.currentEpisode.episodeNumber + 1}")
                    }
                }
            }
        }
    }

    private fun syncWatchedProgress(media: AnimeMedia, status: String, progress: Int) {
        scope.launch {
            val accounts = prefs.trackingAccounts.first()
            val isAdult = isExplicitAdultAnime(media.isAdult, media.genres)
            val account = accounts.forTitle(isAdult)
            val updated = media.copy(listStatus = status, progress = progress)
            if (account == null) {
                if (accounts.active == null) {
                    val saved = LocalLibraryStore.saveLocalEntry(context, media, status, progress, media.score)
                    onProgressUpdated(saved)
                }
                return@launch
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    AniListClient.saveEntry(
                        mediaId = media.mediaId,
                        status = status,
                        progress = progress,
                        score = media.score,
                        notes = media.notes,
                        isPrivate = media.isPrivate,
                        token = account.token,
                        scoreFormat = account.scoreFormat
                    )
                }
            }.onSuccess { synced ->
                onProgressUpdated(synced)
                DesktopToastBus.emit("Synced Ep $progress to AniList")
            }.onFailure {
                onProgressUpdated(updated)
            }
        }
    }
}
