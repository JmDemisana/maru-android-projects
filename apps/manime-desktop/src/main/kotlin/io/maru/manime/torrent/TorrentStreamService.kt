package io.maru.manime.torrent

import android.content.Context
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.maru.manime.AnimeMedia
import io.maru.manime.MAnimePrefs
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.extensions.CrunchyrollStreamEngine
import io.maru.manime.extensions.StreamLink
import io.maru.manime.extensions.StremioAddonClient
import io.maru.manime.extensions.SubtitleTrack
import io.maru.manime.isExplicitAdultAnime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.ErrorCode
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.error_code
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

data class ActiveStreamStatus(
    val requestId: String? = null,
    val isReady: Boolean = false,
    val isBuffering: Boolean = false,
    val statusMessage: String = "Preparing episode...",
    val progressPercent: Int = 0,
    val downloadSpeedKbps: Int = 0,
    val connectedPeers: Int = 0,
    val streamUrl: String? = null,
    val error: String? = null,
    val phase: String = "starting"
)

data class OfflineDownloadCandidate(
    val url: String,
    val isTorrent: Boolean,
    val fileIdx: Int? = null,
    val audioType: String = "SUB",
    val quality: String = "1080p",
    val headers: Map<String, String> = emptyMap(),
    val verifiedAdultEpisode: Boolean = false,
    val subtitles: List<SubtitleTrack> = emptyList()
)

data class OfflineBatchRequest(
    val anime: AnimeMedia,
    val episodeNum: Int,
    val episodeTitle: String,
    val thumbnailUrl: String?,
    val preferredAudio: String,
    val preferredQuality: String
)

internal enum class DownloadNetworkPolicyResult {
    ALLOWED,
    NO_NETWORK,
    CELLULAR_BLOCKED
}

internal fun selectDownloadCandidates(
    streams: List<StreamLink>,
    preferredAudio: String,
    maxCandidates: Int = 5,
    requireVerifiedAdultEpisode: Boolean = false
): List<OfflineDownloadCandidate> {
    fun isDownloadableHttp(url: String): Boolean {
        val clean = url.substringBefore('?').substringBefore('#').lowercase()
        return (url.startsWith("http://", true) || url.startsWith("https://", true)) &&
            !clean.endsWith(".m3u8") && !clean.endsWith(".mpd")
    }
    val eligibleStreams = if (requireVerifiedAdultEpisode) {
        val verifiedDirect = streams.filter { it.verifiedAdultEpisode && !it.isTorrent }
        val verifiedTorrent = streams.filter { it.verifiedAdultEpisode && it.isTorrent }
        verifiedDirect + verifiedTorrent
    } else streams
    val matchingAudio = eligibleStreams.filter {
        it.audioType == preferredAudio || it.audioType == "DUAL_AUDIO"
    }
    val orderedPool = (matchingAudio + eligibleStreams).distinctBy { (it.infoHash ?: it.url) to it.fileIdx }

    return orderedPool.mapNotNull { s ->
        when {
            !s.isTorrent && isDownloadableHttp(s.url) -> OfflineDownloadCandidate(
                url = s.url,
                isTorrent = false,
                fileIdx = null,
                audioType = s.audioType,
                quality = s.quality,
                headers = s.headers,
                verifiedAdultEpisode = s.verifiedAdultEpisode,
                subtitles = s.subtitles
            )
            s.isTorrent && s.url.startsWith("magnet:", ignoreCase = true) && (s.seeders == null || s.seeders > 0) ->
                OfflineDownloadCandidate(
                    url = s.url,
                    isTorrent = true,
                    fileIdx = s.fileIdx,
                    audioType = s.audioType,
                    quality = s.quality,
                    verifiedAdultEpisode = s.verifiedAdultEpisode,
                    subtitles = s.subtitles
                )
            else -> null
        }
    }.take(maxCandidates)
}

internal fun encodeOfflineCandidates(candidates: List<OfflineDownloadCandidate>): String {
    val arr = JSONArray()
    for (c in candidates) {
        val headersObj = JSONObject()
        for ((k, v) in c.headers) headersObj.put(k, v)
        arr.put(
            JSONObject().apply {
                put("url", c.url)
                put("isTorrent", c.isTorrent)
                if (c.fileIdx != null) put("fileIdx", c.fileIdx)
                put("audioType", c.audioType)
                put("quality", c.quality)
                put("headers", headersObj)
                if (c.verifiedAdultEpisode) put("verifiedAdultEpisode", true)
                if (c.subtitles.isNotEmpty()) {
                    val subsArr = JSONArray()
                    for (sub in c.subtitles) {
                        subsArr.put(
                            JSONObject()
                                .put("url", sub.url)
                                .put("language", sub.language)
                                .put("isDefault", sub.isDefault)
                        )
                    }
                    put("subtitles", subsArr)
                }
            }
        )
    }
    return arr.toString()
}

internal fun decodeOfflineCandidates(rawJson: String?): List<OfflineDownloadCandidate> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return runCatching {
        val arr = JSONArray(rawJson)
        buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val url = obj.optString("url", "").trim()
                if (url.isEmpty()) continue
                val headersObj = obj.optJSONObject("headers")
                val headers = buildMap {
                    if (headersObj != null) {
                        for (k in headersObj.keys()) {
                            val v = headersObj.optString(k, "").trim()
                            if (v.isNotEmpty()) put(k, v)
                        }
                    }
                }
                val subsArr = obj.optJSONArray("subtitles")
                val subs = buildList {
                    if (subsArr != null) {
                        for (j in 0 until subsArr.length()) {
                            val sObj = subsArr.optJSONObject(j) ?: continue
                            val sUrl = sObj.optString("url", "").trim()
                            if (sUrl.isEmpty()) continue
                            add(
                                SubtitleTrack(
                                    url = sUrl,
                                    language = sObj.optString("language", "en"),
                                    isDefault = sObj.optBoolean("isDefault", false)
                                )
                            )
                        }
                    }
                }
                add(
                    OfflineDownloadCandidate(
                        url = url,
                        isTorrent = obj.optBoolean("isTorrent", url.startsWith("magnet:", true)),
                        fileIdx = if (obj.has("fileIdx") && !obj.isNull("fileIdx")) obj.optInt("fileIdx", -1).takeIf { it >= 0 } else null,
                        audioType = obj.optString("audioType", "SUB"),
                        quality = obj.optString("quality", "1080p"),
                        headers = headers,
                        verifiedAdultEpisode = obj.optBoolean("verifiedAdultEpisode"),
                        subtitles = subs
                    )
                )
            }
        }
    }.getOrDefault(emptyList())
}

private data class DesktopLiveSession(
    val id: String,
    val file: File,
    val size: Long,
    val handle: TorrentHandle,
    val fileOffset: Long,
    val pieceLength: Int,
    val pieceCount: Int,
    val demand: PieceDemand = PieceDemand()
)

/**
 * Desktop counterpart of Android's TorrentStreamService using the exact same libtorrent4j:2.1.0-38,
 * OfflineVault, and StreamSafety verified-range logic so all real Android UI screens work 1:1.
 */
object TorrentStreamService {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _streamStatus = MutableStateFlow(ActiveStreamStatus())
    val streamStatus: StateFlow<ActiveStreamStatus> = _streamStatus.asStateFlow()
    val offlineEpisodes: StateFlow<List<OfflineEpisodeEntry>> get() = OfflineVault.episodes

    private val activeSession = AtomicReference<DesktopLiveSession?>(null)
    private var streamJob: Job? = null
    private var localServer: HttpServer? = null
    private var localServerPort: Int = 0

    private val offlineJobs = ConcurrentHashMap<Pair<Int, Int>, Job>()
    private val userPausedKeys = ConcurrentHashMap.newKeySet<Pair<Int, Int>>()
    private val savedBatchRequests = ConcurrentHashMap<Pair<Int, Int>, OfflineBatchRequest>()
    private var reconnectJob: Job? = null
    private val nativeInitLock = Any()
    @Volatile
    private var nativeLibReady = false

    /**
     * Extracts lib/x86_64/libtorrent4j.dll from libtorrent4j-windows jar into app data and points
     * libtorrent4j.jni.path to it before libtorrent_jni's static initializer runs.
     */
    private fun ensureLibTorrentLoaded(context: Context) {
        if (nativeLibReady) return
        synchronized(nativeInitLock) {
            if (nativeLibReady) return
            val existingProp = System.getProperty("libtorrent4j.jni.path").orEmpty()
            if (existingProp.isNotBlank() && File(existingProp).isFile) {
                nativeLibReady = true
                return
            }
            val os = System.getProperty("os.name").orEmpty().lowercase()
            if (os.contains("win")) {
                val arch = System.getProperty("os.arch").orEmpty().lowercase()
                val resPath = if (arch.contains("arm") || arch.contains("aarch64")) {
                    "lib/arm64/libtorrent4j.dll"
                } else {
                    "lib/x86_64/libtorrent4j.dll"
                }
                val nativeDir = File(context.applicationContext.filesDir, "native").also { it.mkdirs() }
                val targetDll = File(nativeDir, "libtorrent4j-2.1.0-38.dll")
                val stream = TorrentStreamService::class.java.classLoader?.getResourceAsStream(resPath)
                    ?: TorrentStreamService::class.java.classLoader?.getResourceAsStream("lib/x86_64/libtorrent4j.dll")
                if (stream != null) {
                    stream.use { input ->
                        val bytes = input.readBytes()
                        if (!targetDll.isFile || targetDll.length() != bytes.size.toLong()) {
                            val tmp = File(nativeDir, "libtorrent4j-2.1.0-38.dll.tmp")
                            tmp.writeBytes(bytes)
                            runCatching {
                                Files.move(tmp.toPath(), targetDll.toPath(), StandardCopyOption.REPLACE_EXISTING)
                            }.onFailure {
                                if (!targetDll.isFile) targetDll.writeBytes(bytes)
                                runCatching { tmp.delete() }
                            }
                        }
                    }
                }
                if (targetDll.isFile) {
                    System.setProperty("libtorrent4j.jni.path", targetDll.absolutePath)
                }
            }
            nativeLibReady = true
        }
    }

    fun shutdown() {
        stopStream()
        offlineJobs.values.forEach { it.cancel() }
        offlineJobs.clear()
        reconnectJob?.cancel()
        runCatching { localServer?.stop(0) }
        localServer = null
    }

    suspend fun loadOfflineVault(context: Context) = withContext(Dispatchers.IO) {
        OfflineVault.load(context)
        ensureReconnectWatcher(context.applicationContext)
    }

    internal fun checkNetworkPolicy(context: Context, allowCellular: Boolean): DownloadNetworkPolicyResult =
        DownloadNetworkPolicyResult.ALLOWED

    fun onNetworkPolicyChanged(context: Context) {
        ensureReconnectWatcher(context.applicationContext)
        retryWaitingDownloads(context.applicationContext)
    }

    fun startStream(
        context: Context,
        magnetUri: String,
        preferredFileIdx: Int?,
        episodeNum: Int
    ): String {
        stopStream()
        val requestId = UUID.randomUUID().toString()
        _streamStatus.value = ActiveStreamStatus(
            requestId = requestId,
            isReady = false,
            isBuffering = true,
            statusMessage = "Connecting to Episode $episodeNum stream...",
            progressPercent = 4,
            phase = "metadata"
        )
        val appCtx = context.applicationContext
        streamJob = scope.launch {
            var nativeSession: SessionManager? = null
            val saveDir = File(appCtx.cacheDir, "live_stream_cache/$requestId").also { it.mkdirs() }
            try {
                ensureActive()
                ensureLibTorrentLoaded(appCtx)
                val session = SessionManager().also { nativeSession = it; it.start() }
                val limitKbps = runCatching { MAnimePrefs(appCtx).torrentMaxSpeed.first() }.getOrDefault(0)
                if (limitKbps > 0) {
                    session.downloadRateLimit((limitKbps.toLong() * 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                }
                val handle = addLiveTorrent(session, magnetUri, saveDir)
                val tInfo = awaitMetadata(handle)
                ensureActive()

                val targetIdx = pickVideoFileIndex(tInfo, preferredFileIdx, episodeNum)
                val files = tInfo.files()
                val relPath = files.filePath(targetIdx)
                val expectedBytes = files.fileSize(targetIdx)
                val videoFile = File(saveDir, relPath)
                require(videoFile.canonicalPath.startsWith(saveDir.canonicalPath + File.separator))

                selectLiveFile(handle, tInfo.numFiles(), targetIdx)
                val serving = DesktopLiveSession(
                    id = requestId,
                    file = videoFile,
                    size = expectedBytes,
                    handle = handle,
                    fileOffset = files.fileOffset(targetIdx),
                    pieceLength = tInfo.pieceLength(),
                    pieceCount = tInfo.numPieces()
                )
                requestPieces(serving, offset = 0L, lookAhead = 4)
                handle.unsetFlags(TorrentFlags.UPLOAD_MODE)

                val minPrebuffer = bytesInCurrentPiece(0L, expectedBytes, serving.fileOffset, serving.pieceLength)
                withTimeout(40_000L) {
                    while (isActive) {
                        val st = handle.status()
                        check(!st.errorCode().isError) { "Stream connection error" }
                        if (hasVerifiedRange(0L, minPrebuffer, serving) && videoFile.isFile && videoFile.length() >= minPrebuffer) {
                            break
                        }
                        val kbps = (st.downloadPayloadRate() / 1024).coerceAtLeast(0)
                        val peers = st.numPeers()
                        val pct = ((st.totalWantedDone().toDouble() / minPrebuffer.coerceAtLeast(1L)) * 100.0)
                            .toInt().coerceIn(5, 99)
                        updateStreamStatus(requestId) {
                            it.copy(
                                phase = "prebuffer",
                                progressPercent = pct,
                                downloadSpeedKbps = kbps,
                                connectedPeers = peers,
                                statusMessage = if (peers > 0) "Buffering Episode $episodeNum ($pct%)"
                                else "Connecting to Episode $episodeNum stream..."
                            )
                        }
                        delay(100)
                    }
                }

                ensureActive()
                val port = ensureHttpServer()
                val ext = relPath.substringAfterLast('.', "mkv").lowercase()
                    .takeIf { it in setOf("mp4", "mkv", "webm", "m4v", "avi") } ?: "mkv"
                val url = "http://127.0.0.1:$port/stream/$requestId/video.$ext"
                activeSession.set(serving)
                updateStreamStatus(requestId) {
                    it.copy(
                        phase = "serving",
                        isReady = true,
                        isBuffering = false,
                        progressPercent = 100,
                        statusMessage = "Ready",
                        streamUrl = url
                    )
                }

                while (isActive) {
                    val st = handle.status()
                    updateStreamStatus(requestId) {
                        it.copy(
                            progressPercent = (st.progress() * 100f).roundToInt().coerceIn(0, 100),
                            downloadSpeedKbps = (st.downloadPayloadRate() / 1024).coerceAtLeast(0),
                            connectedPeers = st.numPeers()
                        )
                    }
                    delay(1200)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: TimeoutCancellationException) {
                updateStreamStatus(requestId) {
                    it.copy(
                        isReady = false,
                        isBuffering = false,
                        error = "Timed out connecting to this video source. Try switching sources or downloading instead."
                    )
                }
            } catch (t: Throwable) {
                System.err.println("[TorrentStreamService] stream failed: ${t.javaClass.name}: ${t.message}")
                val raw = t.message.orEmpty()
                val looksInternal = raw.isBlank() ||
                    raw.contains("libtorrent", true) ||
                    raw.contains("jni", true) ||
                    raw.contains("java.", true) ||
                    raw.contains("org.", true) ||
                    raw.contains("Exception", false) ||
                    raw.contains("Error", false)
                val friendly = if (looksInternal) {
                    "Could not play this source. Try switching sources."
                } else raw
                updateStreamStatus(requestId) {
                    it.copy(
                        isReady = false,
                        isBuffering = false,
                        error = friendly
                    )
                }
            } finally {
                if (activeSession.get()?.id == requestId) activeSession.set(null)
                runCatching { nativeSession?.stop() }
                runCatching { saveDir.deleteRecursively() }
            }
        }
        return requestId
    }

    fun stopStream() {
        streamJob?.cancel()
        streamJob = null
        activeSession.set(null)
        _streamStatus.value = ActiveStreamStatus()
    }

    fun startOfflineDownload(
        context: Context,
        magnetUri: String,
        fileIdx: Int? = null,
        mediaId: Int,
        animeTitle: String,
        episodeNum: Int,
        episodeTitle: String,
        coverUrl: String?,
        thumbnailUrl: String?,
        audioType: String,
        quality: String,
        candidates: List<OfflineDownloadCandidate> = emptyList(),
        isAdultContent: Boolean? = null
    ) {
        val appCtx = context.applicationContext
        ensureReconnectWatcher(appCtx)
        val key = mediaId to episodeNum
        userPausedKeys.remove(key)
        val effectiveCandidates = candidates.ifEmpty {
            listOf(
                OfflineDownloadCandidate(
                    url = magnetUri,
                    isTorrent = magnetUri.startsWith("magnet:", ignoreCase = true),
                    fileIdx = fileIdx,
                    audioType = audioType,
                    quality = quality
                )
            )
        }
        val existing = OfflineVault.load(appCtx).firstOrNull { it.mediaId == mediaId && it.episodeNumber == episodeNum }
        if (existing?.isCompleted == true) return

        val entry = OfflineEpisodeEntry(
            mediaId = mediaId,
            animeTitle = animeTitle,
            episodeNumber = episodeNum,
            episodeTitle = episodeTitle,
            coverUrl = coverUrl,
            thumbnailUrl = thumbnailUrl,
            audioType = audioType,
            quality = quality,
            vaultFilePath = OfflineVault.episodeFile(appCtx, mediaId, episodeNum).absolutePath,
            sizeBytes = existing?.sizeBytes ?: 0L,
            downloadedBytes = existing?.downloadedBytes ?: 0L,
            progressPercent = existing?.progressPercent ?: 0,
            isCompleted = false,
            addedAt = existing?.addedAt ?: System.currentTimeMillis(),
            failure = null,
            statusText = "Queued...",
            retryCandidatesJson = encodeOfflineCandidates(effectiveCandidates),
            isAdultContent = isAdultContent ?: existing?.isAdultContent,
            verifiedAdultEpisode = effectiveCandidates.any { it.verifiedAdultEpisode },
            state = OfflineDownloadState.QUEUED
        )
        OfflineVault.update(appCtx, entry, forcePersistQueue = true)
        launchOfflineJob(appCtx, entry, effectiveCandidates)
    }

    fun enqueueOfflineBatch(context: Context, requests: List<OfflineBatchRequest>): Int {
        val appCtx = context.applicationContext
        ensureReconnectWatcher(appCtx)
        val existing = OfflineVault.load(appCtx)
        var queued = 0
        for (req in requests) {
            val key = req.anime.mediaId to req.episodeNum
            val already = existing.firstOrNull { it.mediaId == req.anime.mediaId && it.episodeNumber == req.episodeNum }
            if (already?.isCompleted == true || offlineJobs[key]?.isActive == true) continue
            userPausedKeys.remove(key)
            savedBatchRequests[key] = req
            val entry = OfflineEpisodeEntry(
                mediaId = req.anime.mediaId,
                animeTitle = req.anime.title,
                episodeNumber = req.episodeNum,
                episodeTitle = req.episodeTitle,
                coverUrl = req.anime.coverUrl,
                thumbnailUrl = req.thumbnailUrl,
                audioType = req.preferredAudio,
                quality = req.preferredQuality,
                vaultFilePath = OfflineVault.episodeFile(appCtx, req.anime.mediaId, req.episodeNum).absolutePath,
                sizeBytes = 0L,
                downloadedBytes = 0L,
                progressPercent = 0,
                isCompleted = false,
                addedAt = System.currentTimeMillis(),
                statusText = "Finding sources...",
                isAdultContent = isExplicitAdultAnime(req.anime.isAdult, req.anime.genres),
                state = OfflineDownloadState.QUEUED
            )
            OfflineVault.update(appCtx, entry, forcePersistQueue = true)
            launchBatchResolveAndDownload(appCtx, req, entry)
            queued++
        }
        return queued
    }

    fun pauseOfflineDownload(context: Context, mediaId: Int, episodeNum: Int) {
        val appCtx = context.applicationContext
        val key = mediaId to episodeNum
        userPausedKeys.add(key)
        offlineJobs.remove(key)?.cancel()
        val existing = OfflineVault.load(appCtx).firstOrNull {
            it.mediaId == mediaId && it.episodeNumber == episodeNum && !it.isCompleted
        } ?: return
        OfflineVault.update(
            appCtx,
            existing.copy(
                state = OfflineDownloadState.PAUSED,
                failure = null,
                downloadSpeedKbps = 0,
                connectedPeers = 0,
                statusText = "Paused"
            ),
            forcePersistQueue = true
        )
    }

    fun resumeOfflineDownload(context: Context, entry: OfflineEpisodeEntry): Boolean {
        if (entry.isCompleted) return false
        val appCtx = context.applicationContext
        val key = entry.mediaId to entry.episodeNumber
        userPausedKeys.remove(key)
        val candidates = decodeOfflineCandidates(entry.retryCandidatesJson)
        if (candidates.isNotEmpty()) {
            val first = candidates.first()
            startOfflineDownload(
                context = appCtx,
                magnetUri = first.url,
                fileIdx = first.fileIdx,
                mediaId = entry.mediaId,
                animeTitle = entry.animeTitle,
                episodeNum = entry.episodeNumber,
                episodeTitle = entry.episodeTitle,
                coverUrl = entry.coverUrl,
                thumbnailUrl = entry.thumbnailUrl,
                audioType = entry.audioType,
                quality = entry.quality,
                candidates = candidates,
                isAdultContent = entry.isAdultContent
            )
            return true
        }
        val savedReq = savedBatchRequests[key]
        if (savedReq != null) return enqueueOfflineBatch(appCtx, listOf(savedReq)) > 0
        val snap = OfflineVault.getSeriesMetadata(appCtx, entry.mediaId) ?: return false
        val rebuilt = OfflineBatchRequest(
            anime = snap.media,
            episodeNum = entry.episodeNumber,
            episodeTitle = entry.episodeTitle,
            thumbnailUrl = entry.thumbnailUrl,
            preferredAudio = entry.audioType.ifBlank { "SUB" },
            preferredQuality = entry.quality.ifBlank { "1080p" }
        )
        return enqueueOfflineBatch(appCtx, listOf(rebuilt)) > 0
    }

    fun retryAllFailedDownloads(context: Context): Int {
        val appCtx = context.applicationContext
        val targets = OfflineVault.load(appCtx).filter {
            !it.isCompleted && (it.state == OfflineDownloadState.FAILED || it.state.isWaitingOrPaused)
        }
        var count = 0
        for (item in targets) {
            if (resumeOfflineDownload(appCtx, item)) count++
        }
        return count
    }

    fun deleteOfflineEpisode(context: Context, mediaId: Int, episodeNum: Int): Boolean {
        val key = mediaId to episodeNum
        userPausedKeys.add(key)
        offlineJobs.remove(key)?.cancel()
        savedBatchRequests.remove(key)
        return OfflineVault.delete(context.applicationContext, mediaId, episodeNum)
    }

    fun deleteOfflineSeries(context: Context, mediaId: Int): Int {
        val keys = offlineJobs.keys.filter { it.first == mediaId }
        for (k in keys) {
            userPausedKeys.add(k)
            offlineJobs.remove(k)?.cancel()
            savedBatchRequests.remove(k)
        }
        return OfflineVault.deleteSeries(context.applicationContext, mediaId)
    }

    private fun launchBatchResolveAndDownload(context: Context, req: OfflineBatchRequest, initial: OfflineEpisodeEntry) {
        val key = initial.mediaId to initial.episodeNumber
        offlineJobs[key]?.cancel()
        offlineJobs[key] = scope.launch {
            try {
                val isAdult = isExplicitAdultAnime(req.anime.isAdult, req.anime.genres)
                val ranked = CrunchyrollStreamEngine.resolveRankedStreams(
                    anilistId = req.anime.mediaId,
                    animeTitle = req.anime.title,
                    episodeNum = req.episodeNum,
                    preferredAudio = req.preferredAudio,
                    preferredQuality = req.preferredQuality,
                    isMovie = req.anime.format.equals("MOVIE", true),
                    altTitles = req.anime.candidateTitlesForStream,
                    isStandalone = req.anime.format.equals("MOVIE", true) || req.anime.episodes == 1,
                    isAdult = req.anime.isAdult,
                    genres = req.anime.genres
                )
                val candidates = selectDownloadCandidates(ranked, req.preferredAudio, requireVerifiedAdultEpisode = isAdult)
                if (candidates.isEmpty()) error("No downloadable source found for Episode ${req.episodeNum}")
                val updated = initial.copy(
                    retryCandidatesJson = encodeOfflineCandidates(candidates),
                    audioType = candidates.first().audioType,
                    quality = candidates.first().quality,
                    verifiedAdultEpisode = candidates.first().verifiedAdultEpisode
                )
                OfflineVault.update(context, updated, forcePersistQueue = true)
                executeCandidates(context, updated, candidates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                markWaitingForNetwork(context, initial)
            } catch (t: Throwable) {
                markFailed(context, initial, t.message ?: "Download failed")
            } finally {
                offlineJobs.remove(key)
            }
        }
    }

    private fun launchOfflineJob(context: Context, initial: OfflineEpisodeEntry, candidates: List<OfflineDownloadCandidate>) {
        val key = initial.mediaId to initial.episodeNumber
        offlineJobs[key]?.cancel()
        offlineJobs[key] = scope.launch {
            try {
                executeCandidates(context, initial, candidates)
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                markWaitingForNetwork(context, initial)
            } catch (t: Throwable) {
                markFailed(context, initial, t.message ?: "Download failed")
            } finally {
                offlineJobs.remove(key)
            }
        }
    }

    private suspend fun executeCandidates(
        context: Context,
        initial: OfflineEpisodeEntry,
        candidates: List<OfflineDownloadCandidate>
    ) {
        var lastErr: Throwable? = null
        for (cand in candidates) {
            currentCoroutineContext().ensureActive()
            try {
                val targetFile = OfflineVault.episodeFile(context, initial.mediaId, initial.episodeNumber)
                targetFile.parentFile?.mkdirs()
                if (cand.isTorrent) {
                    downloadTorrentToVault(context, initial, cand, targetFile)
                } else {
                    downloadDirectHttpToVault(context, initial, cand, targetFile)
                }
                if (cand.subtitles.isNotEmpty()) {
                    NanamiCastSubtitleHelper.saveDownloadedSubtitles(targetFile, cand.subtitles)
                }
                OfflineVault.update(
                    context,
                    initial.copy(
                        vaultFilePath = targetFile.absolutePath,
                        sizeBytes = targetFile.length(),
                        downloadedBytes = targetFile.length(),
                        progressPercent = 100,
                        isCompleted = true,
                        downloadSpeedKbps = 0,
                        connectedPeers = 0,
                        failure = null,
                        statusText = "Downloaded",
                        audioType = cand.audioType,
                        quality = cand.quality,
                        state = OfflineDownloadState.COMPLETE
                    ),
                    forcePersistQueue = true
                )
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                if (!hasBasicInternet()) throw e
                lastErr = e
            } catch (t: Throwable) {
                lastErr = t
            }
        }
        throw (lastErr ?: IOException("All download sources failed"))
    }

    private suspend fun downloadDirectHttpToVault(
        context: Context,
        entry: OfflineEpisodeEntry,
        cand: OfflineDownloadCandidate,
        targetFile: File
    ) {
        val stagingDir = OfflineVault.stagingDirectory(context, entry.mediaId, entry.episodeNumber)
        val partFile = File(stagingDir, "direct.part")
        val existing = if (partFile.isFile) partFile.length() else 0L

        val req = Request.Builder()
            .url(cand.url)
            .header("User-Agent", StremioAddonClient.BROWSER_UA)
            .apply {
                cand.headers.forEach { (k, v) -> header(k, v) }
                if (existing > 0L) header("Range", "bytes=$existing-")
            }
            .build()

        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) throw IOException("HTTP ${resp.code}")
            val body = resp.body ?: throw IOException("Empty download response")
            val isResume = resp.code == 206 && existing > 0L
            val contentLen = body.contentLength()
            val total = if (contentLen > 0L) (if (isResume) existing + contentLen else contentLen) else 0L
            var written = if (isResume) existing else 0L
            var bytesTick = 0L
            var tickAt = System.currentTimeMillis()
            var lastUi = 0L

            FileOutputStream(partFile, isResume).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        written += read
                        bytesTick += read
                        val now = System.currentTimeMillis()
                        if (now - lastUi >= 450L) {
                            val sec = ((now - tickAt).coerceAtLeast(100L)) / 1000.0
                            val kbps = ((bytesTick / 1024.0) / sec).roundToInt()
                            bytesTick = 0L
                            tickAt = now
                            lastUi = now
                            val pct = if (total > 0L) ((written * 100L) / total).toInt().coerceIn(1, 99) else 50
                            OfflineVault.update(
                                context,
                                entry.copy(
                                    sizeBytes = total,
                                    downloadedBytes = written,
                                    progressPercent = pct,
                                    downloadSpeedKbps = kbps,
                                    statusText = "Downloading ($pct%)",
                                    state = OfflineDownloadState.DOWNLOADING
                                )
                            )
                        }
                    }
                }
            }
        }
        Files.move(partFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        OfflineVault.deleteStagingDirectory(context, entry.mediaId, entry.episodeNumber)
    }

    private suspend fun downloadTorrentToVault(
        context: Context,
        entry: OfflineEpisodeEntry,
        cand: OfflineDownloadCandidate,
        targetFile: File
    ) {
        val workDir = OfflineVault.stagingDirectory(context, entry.mediaId, entry.episodeNumber)
        ensureLibTorrentLoaded(context)
        val session = SessionManager()
        session.start()
        try {
            val limit = runCatching { MAnimePrefs(context).torrentMaxSpeed.first() }.getOrDefault(0)
            if (limit > 0) {
                session.downloadRateLimit((limit.toLong() * 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            val handle = addLiveTorrent(session, cand.url, workDir)
            val tInfo = awaitMetadata(handle, timeoutMs = 40_000L)
            val targetIdx = pickVideoFileIndex(tInfo, cand.fileIdx, entry.episodeNumber)
            val files = tInfo.files()
            val relPath = files.filePath(targetIdx)
            val expectedBytes = files.fileSize(targetIdx)
            val staged = File(workDir, relPath)
            selectLiveFile(handle, tInfo.numFiles(), targetIdx)
            handle.unsetFlags(TorrentFlags.UPLOAD_MODE)

            var zeroStreak = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val st = handle.status()
                if (st.errorCode().isError) throw IOException("Torrent download error (${st.errorCode()})")
                val done = st.totalWantedDone()
                val pct = if (expectedBytes > 0L) ((done * 100L) / expectedBytes).toInt().coerceIn(0, 100)
                else (st.progress() * 100f).roundToInt().coerceIn(0, 100)
                val kbps = (st.downloadPayloadRate() / 1024).coerceAtLeast(0)
                val peers = st.numPeers()

                if (st.isFinished || (expectedBytes > 0L && done >= expectedBytes && staged.isFile)) break
                if (kbps == 0 && peers == 0) {
                    zeroStreak++
                    if (zeroStreak > 45 && !hasBasicInternet()) throw IOException("Network disconnected")
                } else {
                    zeroStreak = 0
                }
                OfflineVault.update(
                    context,
                    entry.copy(
                        sizeBytes = expectedBytes,
                        downloadedBytes = done,
                        progressPercent = pct.coerceAtMost(99),
                        downloadSpeedKbps = kbps,
                        connectedPeers = peers,
                        statusText = if (peers > 0) "Downloading ($pct%)" else "Finding peers...",
                        state = OfflineDownloadState.DOWNLOADING
                    )
                )
                delay(650)
            }
            Files.move(staged.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            OfflineVault.deleteStagingDirectory(context, entry.mediaId, entry.episodeNumber)
        } finally {
            runCatching { session.stop() }
        }
    }

    private fun markWaitingForNetwork(context: Context, entry: OfflineEpisodeEntry) {
        if ((entry.mediaId to entry.episodeNumber) in userPausedKeys) return
        val cur = OfflineVault.load(context).firstOrNull {
            it.mediaId == entry.mediaId && it.episodeNumber == entry.episodeNumber
        } ?: entry
        OfflineVault.update(
            context,
            cur.copy(
                state = OfflineDownloadState.WAITING_FOR_NETWORK,
                downloadSpeedKbps = 0,
                connectedPeers = 0,
                failure = null,
                statusText = "Waiting for network (progress saved)"
            ),
            forcePersistQueue = true
        )
    }

    private fun markFailed(context: Context, entry: OfflineEpisodeEntry, msg: String) {
        if ((entry.mediaId to entry.episodeNumber) in userPausedKeys) return
        val cur = OfflineVault.load(context).firstOrNull {
            it.mediaId == entry.mediaId && it.episodeNumber == entry.episodeNumber
        } ?: entry
        OfflineVault.update(
            context,
            cur.copy(
                state = OfflineDownloadState.FAILED,
                downloadSpeedKbps = 0,
                connectedPeers = 0,
                failure = msg,
                statusText = msg
            ),
            forcePersistQueue = true
        )
    }

    private fun ensureReconnectWatcher(appCtx: Context) {
        if (reconnectJob?.isActive == true) return
        reconnectJob = scope.launch {
            while (isActive) {
                delay(7_000L)
                retryWaitingDownloads(appCtx)
            }
        }
    }

    private fun retryWaitingDownloads(appCtx: Context) {
        val waiting = OfflineVault.load(appCtx).filter {
            !it.isCompleted &&
                (it.state == OfflineDownloadState.WAITING_FOR_NETWORK || it.state == OfflineDownloadState.WAITING_FOR_WIFI) &&
                (it.mediaId to it.episodeNumber) !in userPausedKeys &&
                offlineJobs[it.mediaId to it.episodeNumber]?.isActive != true
        }
        if (waiting.isNotEmpty() && hasBasicInternet()) {
            waiting.forEach { resumeOfflineDownload(appCtx, it) }
        }
    }

    private fun hasBasicInternet(): Boolean = runCatching {
        Socket().use { sock -> sock.connect(InetSocketAddress("1.1.1.1", 443), 2_500); true }
    }.getOrDefault(false)

    private fun ensureHttpServer(): Int = synchronized(this) {
        localServer?.let { return localServerPort }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 8)
        srv.executor = Executors.newCachedThreadPool { r -> Thread(r, "NanamiStreamHttp").apply { isDaemon = true } }
        srv.createContext("/stream") { ex -> handleStreamRequest(ex) }
        srv.start()
        localServer = srv
        localServerPort = srv.address.port
        localServerPort
    }

    private fun handleStreamRequest(ex: HttpExchange) {
        try {
            val session = activeSession.get()
            if (session == null || !ex.requestURI.path.contains(session.id)) {
                ex.sendResponseHeaders(404, -1)
                return
            }
            val totalSize = session.size
            val rawRangeHeader = ex.requestHeaders.getFirst("Range")
            val range = parseByteRange(rawRangeHeader, totalSize)
            if (range == null) {
                ex.responseHeaders.set("Content-Range", "bytes */$totalSize")
                ex.sendResponseHeaders(416, -1)
                return
            }
            val ext = session.file.extension.lowercase()
            val contentType = when (ext) {
                "mp4", "m4v" -> "video/mp4"
                "webm" -> "video/webm"
                else -> "video/x-matroska"
            }
            ex.responseHeaders.set("Content-Type", contentType)
            ex.responseHeaders.set("Accept-Ranges", "bytes")
            if (rawRangeHeader != null) {
                ex.responseHeaders.set("Content-Range", "bytes ${range.start}-${range.end}/$totalSize")
                ex.sendResponseHeaders(206, range.length)
            } else {
                ex.sendResponseHeaders(200, range.length)
            }
            if (ex.requestMethod.equals("HEAD", ignoreCase = true)) return

            runBlocking {
                RandomAccessFile(session.file, "r").use { raf ->
                    ex.responseBody.use { out ->
                        copyVerifiedRange(
                            file = raf,
                            output = out,
                            range = range,
                            isCurrent = { activeSession.get()?.id == session.id },
                            isVerified = { off, len -> hasVerifiedRange(off, len, session) },
                            verificationLength = { off, left ->
                                bytesInCurrentPiece(off, left, session.fileOffset, session.pieceLength)
                            },
                            requestPieces = { off -> requestPieces(session, off, lookAhead = 8) }
                        )
                    }
                }
            }
        } catch (_: Throwable) {
        } finally {
            runCatching { ex.close() }
        }
    }

    private fun addLiveTorrent(session: SessionManager, magnetUri: String, saveDir: File): TorrentHandle {
        val params = AddTorrentParams.parseMagnetUri(magnetUri).apply {
            setSavePath(saveDir.absolutePath)
            setFlags(
                getFlags()
                    .and_(TorrentFlags.PAUSED.inv())
                    .and_(TorrentFlags.AUTO_MANAGED.inv())
                    .and_(TorrentFlags.STOP_WHEN_READY.inv())
                    .or_(TorrentFlags.UPLOAD_MODE)
                    .or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
            )
        }
        val err = ErrorCode(error_code())
        val handle = SessionHandle(session.swig()).addTorrent(params, err)
        check(!err.isError && handle.isValid) { "Could not add torrent" }
        handle.resume()
        return handle
    }

    private suspend fun awaitMetadata(handle: TorrentHandle, timeoutMs: Long = 28_000L): TorrentInfo =
        withTimeout(timeoutMs) {
            var info: TorrentInfo? = null
            while (info == null) {
                check(!handle.status().errorCode().isError) { "Failed to fetch torrent metadata" }
                info = handle.torrentFile()?.takeIf { it.isValid && it.numFiles() > 0 }
                if (info == null) delay(100)
            }
            info
        }

    private suspend fun selectLiveFile(handle: TorrentHandle, fileCount: Int, targetIdx: Int) {
        if (fileCount <= 1) return
        val priorities = Array(fileCount) { if (it == targetIdx) Priority.DEFAULT else Priority.IGNORE }
        handle.prioritizeFiles(priorities)
        withTimeout(5_000L) {
            while (!handle.filePriorities().contentEquals(priorities)) delay(50)
        }
    }

    private fun requestPieces(stream: DesktopLiveSession, offset: Long, lookAhead: Int) {
        val first = ((stream.fileOffset + offset) / stream.pieceLength).toInt()
        val last = ((stream.fileOffset + stream.size - 1L) / stream.pieceLength).toInt()
        for (p in first..minOf(last, first + lookAhead)) {
            if (stream.handle.havePiece(p)) continue
            val delayMs = (p - first) * 250
            stream.demand.request(p, delayMs) { stream.handle.setPieceDeadline(p, delayMs) }
        }
    }

    private fun hasVerifiedRange(offset: Long, length: Long, stream: DesktopLiveSession): Boolean =
        verifiedFileRange(offset, length, stream.size, stream.fileOffset, stream.pieceLength, stream.pieceCount, stream.handle::havePiece)

    private fun pickVideoFileIndex(tInfo: TorrentInfo, preferredIdx: Int?, episodeNum: Int): Int {
        val files = tInfo.files()
        val videoExts = setOf("mkv", "mp4", "webm", "m4v", "avi", "mov", "ts")
        if (preferredIdx != null && preferredIdx in 0 until tInfo.numFiles()) {
            val ext = files.filePath(preferredIdx).substringAfterLast('.', "").lowercase()
            if (ext in videoExts) return preferredIdx
        }
        val candidates = (0 until tInfo.numFiles()).filter { idx ->
            val path = files.filePath(idx)
            val ext = path.substringAfterLast('.', "").lowercase()
            ext in videoExts && files.fileSize(idx) > 2L * 1024L * 1024L
        }
        if (candidates.isEmpty()) error("No playable video file found in torrent")
        if (candidates.size == 1) return candidates.first()
        val epMatches = candidates.filter { idx -> torrentEpisodeNumber(files.filePath(idx)) == episodeNum }
        if (epMatches.isNotEmpty()) return epMatches.maxByOrNull { files.fileSize(it) } ?: epMatches.first()
        return candidates.maxByOrNull { files.fileSize(it) } ?: candidates.first()
    }

    private fun updateStreamStatus(requestId: String, transform: (ActiveStreamStatus) -> ActiveStreamStatus) {
        _streamStatus.update { cur -> if (cur.requestId == requestId) transform(cur) else cur }
    }
}
