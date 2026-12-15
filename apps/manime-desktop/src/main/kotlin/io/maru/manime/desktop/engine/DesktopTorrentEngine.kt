package io.maru.manime.desktop.engine

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.maru.manime.AnimeMedia
import io.maru.manime.extensions.CrunchyrollStreamEngine
import io.maru.manime.extensions.StreamLink
import io.maru.manime.extensions.StremioAddonClient
import io.maru.manime.extensions.SubtitleTrack
import io.maru.manime.isExplicitAdultAnime
import io.maru.manime.torrent.PieceDemand
import io.maru.manime.torrent.bytesInCurrentPiece
import io.maru.manime.torrent.copyVerifiedRange
import io.maru.manime.torrent.parseByteRange
import io.maru.manime.torrent.torrentEpisodeNumber
import io.maru.manime.torrent.verifiedFileRange
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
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
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.roundToInt

data class DesktopStreamStatus(
    val requestId: String? = null,
    val isReady: Boolean = false,
    val isBuffering: Boolean = false,
    val statusMessage: String = "Preparing episode...",
    val progressPercent: Int = 0,
    val downloadSpeedKbps: Int = 0,
    val connectedPeers: Int = 0,
    val streamUrl: String? = null,
    val error: String? = null
)

enum class DesktopDownloadState {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    WAITING_FOR_NETWORK,
    COMPLETED,
    FAILED
}

data class DesktopOfflineEpisode(
    val mediaId: Int,
    val animeTitle: String,
    val coverUrl: String?,
    val episodeNumber: Int,
    val episodeTitle: String,
    val thumbnailUrl: String?,
    val audioType: String,
    val quality: String,
    val isAdult: Boolean,
    val state: DesktopDownloadState,
    val progressPercent: Int,
    val downloadSpeedKbps: Int = 0,
    val connectedPeers: Int = 0,
    val totalBytes: Long = 0L,
    val downloadedBytes: Long = 0L,
    val localFilePath: String = "",
    val subtitleFilePath: String? = null,
    val statusText: String = "",
    val sourceUrl: String = "",
    val isTorrent: Boolean = true,
    val fileIdx: Int? = null,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<SubtitleTrack> = emptyList(),
    val updatedAtMs: Long = System.currentTimeMillis()
) {
    val key: Pair<Int, Int> get() = mediaId to episodeNumber
    val isCompleted: Boolean get() = state == DesktopDownloadState.COMPLETED && localFilePath.isNotBlank() && File(localFilePath).isFile
}

private data class LiveTorrentSession(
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
 * Pure-Kotlin Desktop torrent streaming + resilient offline download engine sharing
 * Android's libtorrent4j:2.1.0-38 and StreamSafety verified-range logic.
 */
object DesktopTorrentEngine {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _streamStatus = MutableStateFlow(DesktopStreamStatus())
    val streamStatus: StateFlow<DesktopStreamStatus> = _streamStatus.asStateFlow()

    private val _downloads = MutableStateFlow<List<DesktopOfflineEpisode>>(emptyList())
    val downloads: StateFlow<List<DesktopOfflineEpisode>> = _downloads.asStateFlow()

    private val vaultLock = Any()
    private val activeStream = AtomicReference<LiveTorrentSession?>(null)
    private var streamJob: Job? = null
    private var localServer: HttpServer? = null
    private var localServerPort: Int = 0

    private val downloadJobs = ConcurrentHashMap<Pair<Int, Int>, Job>()
    private val userPaused = ConcurrentHashMap.newKeySet<Pair<Int, Int>>()
    private var reconnectWatcherJob: Job? = null

    fun start() {
        loadVaultFromDisk()
        ensureReconnectWatcher()
    }

    fun shutdown() {
        stopLiveStream()
        downloadJobs.values.forEach { it.cancel() }
        downloadJobs.clear()
        reconnectWatcherJob?.cancel()
        runCatching { localServer?.stop(0) }
        localServer = null
    }

    fun findCompletedEpisode(mediaId: Int, episodeNum: Int): DesktopOfflineEpisode? =
        _downloads.value.firstOrNull { it.mediaId == mediaId && it.episodeNumber == episodeNum && it.isCompleted }

    fun startTorrentStream(
        magnetUri: String,
        preferredFileIdx: Int?,
        episodeNum: Int,
        speedLimitKbps: Int = 0
    ): String {
        stopLiveStream()
        val requestId = UUID.randomUUID().toString()
        _streamStatus.value = DesktopStreamStatus(
            requestId = requestId,
            isReady = false,
            isBuffering = true,
            statusMessage = "Connecting to Episode $episodeNum stream...",
            progressPercent = 4
        )

        streamJob = scope.launch {
            var nativeSession: SessionManager? = null
            val cacheDir = File(DesktopStore.appDataDir(), "stream_cache/$requestId").also { it.mkdirs() }
            try {
                ensureActive()
                val session = SessionManager().also { nativeSession = it; it.start() }
                if (speedLimitKbps > 0) {
                    session.downloadRateLimit((speedLimitKbps.toLong() * 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
                }
                val handle = addLiveTorrent(session, magnetUri, cacheDir)
                val tInfo = awaitMetadata(handle)
                ensureActive()

                val targetIdx = pickVideoFileIndex(tInfo, preferredFileIdx, episodeNum)
                val files = tInfo.files()
                val relPath = files.filePath(targetIdx)
                val expectedBytes = files.fileSize(targetIdx)
                val videoFile = File(cacheDir, relPath)
                require(videoFile.canonicalPath.startsWith(cacheDir.canonicalPath + File.separator))

                selectLiveFile(handle, tInfo.numFiles(), targetIdx)
                val serving = LiveTorrentSession(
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
                        check(!st.errorCode().isError) { "Torrent error" }
                        if (hasVerifiedRange(0L, minPrebuffer, serving) && videoFile.isFile && videoFile.length() >= minPrebuffer) {
                            break
                        }
                        val kbps = (st.downloadPayloadRate() / 1024).coerceAtLeast(0)
                        val peers = st.numPeers()
                        val pct = ((st.totalWantedDone().toDouble() / minPrebuffer.coerceAtLeast(1L)) * 100.0)
                            .toInt().coerceIn(5, 99)
                        updateStatus(requestId) {
                            it.copy(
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
                val ext = relPath.substringAfterLast('.', "mkv").lowercase().takeIf { it in setOf("mp4", "mkv", "webm", "m4v", "avi") } ?: "mkv"
                val url = "http://127.0.0.1:$port/stream/$requestId/video.$ext"
                activeStream.set(serving)
                updateStatus(requestId) {
                    it.copy(
                        isReady = true,
                        isBuffering = false,
                        progressPercent = 100,
                        statusMessage = "Ready",
                        streamUrl = url
                    )
                }

                while (isActive) {
                    val st = handle.status()
                    updateStatus(requestId) {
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
                updateStatus(requestId) {
                    it.copy(
                        isReady = false,
                        isBuffering = false,
                        error = "Timed out waiting for peers on this torrent. Try another source or download instead."
                    )
                }
            } catch (t: Throwable) {
                updateStatus(requestId) {
                    it.copy(
                        isReady = false,
                        isBuffering = false,
                        error = t.message?.takeIf { m -> m.isNotBlank() } ?: "Torrent stream could not start."
                    )
                }
            } finally {
                if (activeStream.get()?.id == requestId) activeStream.set(null)
                runCatching { nativeSession?.stop() }
                runCatching { cacheDir.deleteRecursively() }
            }
        }
        return requestId
    }

    fun stopLiveStream() {
        streamJob?.cancel()
        streamJob = null
        activeStream.set(null)
        _streamStatus.value = DesktopStreamStatus()
    }

    fun enqueueDownload(
        media: AnimeMedia,
        episodeNum: Int,
        episodeTitle: String,
        thumbnailUrl: String?,
        stream: StreamLink? = null,
        preferredAudio: String = DesktopStore.prefs.value.preferredAudio,
        preferredQuality: String = DesktopStore.prefs.value.preferredQuality
    ) {
        val key = media.mediaId to episodeNum
        userPaused.remove(key)
        val existing = _downloads.value.firstOrNull { it.key == key }
        if (existing?.isCompleted == true) return

        val entry = DesktopOfflineEpisode(
            mediaId = media.mediaId,
            animeTitle = media.title,
            coverUrl = media.coverUrl,
            episodeNumber = episodeNum,
            episodeTitle = episodeTitle,
            thumbnailUrl = thumbnailUrl,
            audioType = stream?.audioType ?: preferredAudio,
            quality = stream?.quality ?: preferredQuality,
            isAdult = isExplicitAdultAnime(media.isAdult, media.genres),
            state = DesktopDownloadState.QUEUED,
            progressPercent = existing?.progressPercent ?: 0,
            statusText = "Queued...",
            sourceUrl = stream?.url ?: existing?.sourceUrl.orEmpty(),
            isTorrent = stream?.isTorrent ?: existing?.isTorrent ?: true,
            fileIdx = stream?.fileIdx ?: existing?.fileIdx,
            headers = stream?.headers ?: existing?.headers.orEmpty(),
            subtitles = stream?.subtitles ?: existing?.subtitles.orEmpty()
        )
        upsertDownload(entry)
        launchDownloadJob(media, entry, preferredAudio, preferredQuality)
    }

    fun pauseDownload(mediaId: Int, episodeNum: Int) {
        val key = mediaId to episodeNum
        userPaused.add(key)
        downloadJobs.remove(key)?.cancel()
        val cur = _downloads.value.firstOrNull { it.key == key } ?: return
        if (cur.isCompleted) return
        upsertDownload(
            cur.copy(
                state = DesktopDownloadState.PAUSED,
                downloadSpeedKbps = 0,
                connectedPeers = 0,
                statusText = "Paused"
            )
        )
    }

    fun resumeDownload(entry: DesktopOfflineEpisode) {
        if (entry.isCompleted) return
        userPaused.remove(entry.key)
        val placeholderMedia = AnimeMedia(
            mediaId = entry.mediaId,
            title = entry.animeTitle,
            titleEnglish = entry.animeTitle,
            titleRomaji = entry.animeTitle,
            coverUrl = entry.coverUrl,
            bannerUrl = null,
            accentColor = null,
            episodes = null,
            format = null,
            status = null,
            season = null,
            seasonYear = null,
            averageScore = null,
            genres = if (entry.isAdult) listOf("Hentai") else emptyList(),
            description = null,
            siteUrl = null,
            isAdult = entry.isAdult,
            nextEpisode = null,
            nextEpisodeAt = null,
            externalLinks = emptyList(),
            listEntryId = null,
            listStatus = null,
            progress = 0,
            score = null,
            notes = null,
            isPrivate = false,
            updatedAt = null
        )
        upsertDownload(entry.copy(state = DesktopDownloadState.QUEUED, statusText = "Resuming..."))
        launchDownloadJob(placeholderMedia, entry, entry.audioType, entry.quality)
    }

    fun pauseAllDownloads() {
        _downloads.value.filter { !it.isCompleted && it.state != DesktopDownloadState.PAUSED }.forEach {
            pauseDownload(it.mediaId, it.episodeNumber)
        }
    }

    fun resumeAllDownloads() {
        _downloads.value.filter { !it.isCompleted && it.state != DesktopDownloadState.DOWNLOADING }.forEach {
            resumeDownload(it)
        }
    }

    fun removeDownload(mediaId: Int, episodeNum: Int) {
        val key = mediaId to episodeNum
        userPaused.remove(key)
        downloadJobs.remove(key)?.cancel()
        val existing = _downloads.value.firstOrNull { it.key == key }
        if (existing != null) {
            if (existing.localFilePath.isNotBlank()) runCatching { File(existing.localFilePath).delete() }
            if (!existing.subtitleFilePath.isNullOrBlank()) runCatching { File(existing.subtitleFilePath).delete() }
            runCatching { partFileFor(mediaId, episodeNum).delete() }
        }
        synchronized(vaultLock) {
            _downloads.value = _downloads.value.filterNot { it.key == key }
            saveVaultToDiskLocked()
        }
    }

    fun removeSeriesDownloads(mediaId: Int) {
        val matching = _downloads.value.filter { it.mediaId == mediaId }
        matching.forEach { removeDownload(it.mediaId, it.episodeNumber) }
    }

    private fun launchDownloadJob(
        media: AnimeMedia,
        initialEntry: DesktopOfflineEpisode,
        preferredAudio: String,
        preferredQuality: String
    ) {
        val key = initialEntry.key
        downloadJobs[key]?.cancel()
        downloadJobs[key] = scope.launch {
            try {
                var entry = initialEntry
                var sourceUrl = entry.sourceUrl
                var isTorrent = entry.isTorrent
                var fileIdx = entry.fileIdx
                var headers = entry.headers
                var subtitles = entry.subtitles

                if (sourceUrl.isBlank()) {
                    upsertDownload(entry.copy(state = DesktopDownloadState.DOWNLOADING, statusText = "Finding best source..."))
                    val ranked = CrunchyrollStreamEngine.resolveRankedStreams(
                        anilistId = media.mediaId,
                        animeTitle = media.title,
                        episodeNum = entry.episodeNumber,
                        preferredAudio = preferredAudio,
                        preferredQuality = preferredQuality,
                        isMovie = media.format.equals("MOVIE", ignoreCase = true),
                        altTitles = media.candidateTitlesForStream,
                        isStandalone = media.format.equals("MOVIE", ignoreCase = true) || media.episodes == 1,
                        isAdult = media.isAdult,
                        genres = media.genres
                    )
                    val chosen = ranked.firstOrNull { s ->
                        (!s.isTorrent && !s.url.substringBefore('?').endsWith(".m3u8", true)) ||
                            (s.isTorrent && s.url.startsWith("magnet:", true))
                    } ?: error("No downloadable source found for Episode ${entry.episodeNumber}")
                    sourceUrl = chosen.url
                    isTorrent = chosen.isTorrent
                    fileIdx = chosen.fileIdx
                    headers = chosen.headers
                    subtitles = chosen.subtitles
                    entry = entry.copy(
                        sourceUrl = sourceUrl,
                        isTorrent = isTorrent,
                        fileIdx = fileIdx,
                        headers = headers,
                        subtitles = subtitles,
                        audioType = chosen.audioType,
                        quality = chosen.quality
                    )
                    upsertDownload(entry)
                }

                val outFile = if (isTorrent) {
                    downloadTorrentEpisode(entry)
                } else {
                    downloadDirectHttpEpisode(entry)
                }

                // Save best sidecar subtitle if provided (e.g., Hstream adult ASS/VTT)
                val savedSub = saveSidecarSubtitle(outFile, subtitles)

                upsertDownload(
                    entry.copy(
                        state = DesktopDownloadState.COMPLETED,
                        progressPercent = 100,
                        downloadSpeedKbps = 0,
                        connectedPeers = 0,
                        totalBytes = outFile.length(),
                        downloadedBytes = outFile.length(),
                        localFilePath = outFile.absolutePath,
                        subtitleFilePath = savedSub?.absolutePath,
                        statusText = "Downloaded"
                    )
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // Resilient disconnect handling: pause cleanly into WAITING_FOR_NETWORK and auto-resume!
                if (key !in userPaused) {
                    val cur = _downloads.value.firstOrNull { it.key == key } ?: initialEntry
                    upsertDownload(
                        cur.copy(
                            state = DesktopDownloadState.WAITING_FOR_NETWORK,
                            downloadSpeedKbps = 0,
                            connectedPeers = 0,
                            statusText = "Waiting for network (progress saved)"
                        )
                    )
                }
            } catch (t: Throwable) {
                if (key !in userPaused) {
                    val cur = _downloads.value.firstOrNull { it.key == key } ?: initialEntry
                    upsertDownload(
                        cur.copy(
                            state = DesktopDownloadState.FAILED,
                            downloadSpeedKbps = 0,
                            connectedPeers = 0,
                            statusText = t.message?.takeIf { it.isNotBlank() } ?: "Download failed"
                        )
                    )
                }
            } finally {
                downloadJobs.remove(key)
            }
        }
    }

    private suspend fun downloadDirectHttpEpisode(entry: DesktopOfflineEpisode): File {
        val partFile = partFileFor(entry.mediaId, entry.episodeNumber)
        partFile.parentFile?.mkdirs()
        val existingBytes = if (partFile.isFile) partFile.length() else 0L

        val reqBuilder = Request.Builder()
            .url(entry.sourceUrl)
            .header("User-Agent", StremioAddonClient.BROWSER_UA)
        entry.headers.forEach { (k, v) -> reqBuilder.header(k, v) }
        if (existingBytes > 0L) {
            reqBuilder.header("Range", "bytes=$existingBytes-")
        }

        val resp = httpClient.newCall(reqBuilder.build()).execute()
        resp.use { r ->
            if (!r.isSuccessful && r.code != 206) {
                throw IOException("HTTP ${r.code} while downloading episode")
            }
            val body = r.body ?: throw IOException("Empty download response")
            val isResume = r.code == 206 && existingBytes > 0L
            val contentLen = body.contentLength()
            val totalBytes = if (contentLen > 0L) (if (isResume) existingBytes + contentLen else contentLen) else 0L
            var written = if (isResume) existingBytes else 0L
            var lastUiUpdate = 0L
            var bytesSinceTick = 0L
            var tickAt = System.currentTimeMillis()

            FileOutputStream(partFile, isResume).use { out ->
                body.byteStream().use { input ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buf)
                        if (read <= 0) break
                        out.write(buf, 0, read)
                        written += read
                        bytesSinceTick += read
                        val now = System.currentTimeMillis()
                        if (now - lastUiUpdate >= 450L) {
                            val elapsedSec = ((now - tickAt).coerceAtLeast(100L)) / 1000.0
                            val kbps = ((bytesSinceTick / 1024.0) / elapsedSec).roundToInt()
                            bytesSinceTick = 0L
                            tickAt = now
                            lastUiUpdate = now
                            val pct = if (totalBytes > 0L) ((written * 100L) / totalBytes).toInt().coerceIn(1, 99) else 50
                            upsertDownload(
                                entry.copy(
                                    state = DesktopDownloadState.DOWNLOADING,
                                    progressPercent = pct,
                                    downloadSpeedKbps = kbps,
                                    totalBytes = totalBytes,
                                    downloadedBytes = written,
                                    statusText = "Downloading ($pct%)"
                                )
                            )
                        }
                    }
                }
            }
        }

        val finalFile = finalVideoFileFor(entry.animeTitle, entry.mediaId, entry.episodeNumber, "mp4")
        finalFile.parentFile?.mkdirs()
        Files.move(partFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        return finalFile
    }

    private suspend fun downloadTorrentEpisode(entry: DesktopOfflineEpisode): File {
        val workDir = File(DesktopStore.defaultDownloadsDir(), ".staging/${entry.mediaId}_ep${entry.episodeNumber}").also {
            it.mkdirs()
        }
        val session = SessionManager()
        session.start()
        try {
            val limit = DesktopStore.prefs.value.torrentSpeedLimitKbps
            if (limit > 0) {
                session.downloadRateLimit((limit.toLong() * 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            }
            val handle = addLiveTorrent(session, entry.sourceUrl, workDir)
            val tInfo = awaitMetadata(handle, timeoutMs = 40_000L)
            val targetIdx = pickVideoFileIndex(tInfo, entry.fileIdx, entry.episodeNumber)
            val files = tInfo.files()
            val relPath = files.filePath(targetIdx)
            val expectedBytes = files.fileSize(targetIdx)
            val stagedFile = File(workDir, relPath)
            selectLiveFile(handle, tInfo.numFiles(), targetIdx)
            handle.unsetFlags(TorrentFlags.UPLOAD_MODE)

            var zeroSpeedStreak = 0
            while (true) {
                currentCoroutineContext().ensureActive()
                val st = handle.status()
                if (st.errorCode().isError) throw IOException("Torrent error: ${st.errorCode().message()}")
                val doneBytes = st.totalWantedDone()
                val pct = if (expectedBytes > 0L) ((doneBytes * 100L) / expectedBytes).toInt().coerceIn(0, 100)
                else (st.progress() * 100f).roundToInt().coerceIn(0, 100)
                val kbps = (st.downloadPayloadRate() / 1024).coerceAtLeast(0)
                val peers = st.numPeers()

                if (st.isFinished || (expectedBytes > 0L && doneBytes >= expectedBytes && stagedFile.isFile)) {
                    break
                }
                if (kbps == 0 && peers == 0) {
                    zeroSpeedStreak++
                    if (zeroSpeedStreak > 45 && !hasBasicInternet()) {
                        throw IOException("Network disconnected")
                    }
                } else {
                    zeroSpeedStreak = 0
                }
                upsertDownload(
                    entry.copy(
                        state = DesktopDownloadState.DOWNLOADING,
                        progressPercent = pct.coerceAtMost(99),
                        downloadSpeedKbps = kbps,
                        connectedPeers = peers,
                        totalBytes = expectedBytes,
                        downloadedBytes = doneBytes,
                        statusText = if (peers > 0) "Downloading ($pct%)" else "Finding peers..."
                    )
                )
                delay(650)
            }

            val ext = relPath.substringAfterLast('.', "mkv").lowercase()
            val finalFile = finalVideoFileFor(entry.animeTitle, entry.mediaId, entry.episodeNumber, ext)
            finalFile.parentFile?.mkdirs()
            Files.move(stagedFile.toPath(), finalFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
            runCatching { workDir.deleteRecursively() }
            return finalFile
        } finally {
            runCatching { session.stop() }
        }
    }

    private fun saveSidecarSubtitle(videoFile: File, tracks: List<SubtitleTrack>): File? {
        val chosen = tracks.firstOrNull { it.isDefault } ?: tracks.firstOrNull() ?: return null
        return runCatching {
            val req = Request.Builder()
                .url(chosen.url)
                .header("User-Agent", StremioAddonClient.BROWSER_UA)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val raw = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return null
                val cleanUrl = chosen.url.substringBefore('?').lowercase()
                val ext = when {
                    cleanUrl.endsWith(".ass") -> "ass"
                    cleanUrl.endsWith(".vtt") -> "vtt"
                    else -> "srt"
                }
                val subFile = File(videoFile.parentFile, "${videoFile.nameWithoutExtension}.$ext")
                subFile.writeText(raw, Charsets.UTF_8)
                subFile
            }
        }.getOrNull()
    }

    private fun ensureReconnectWatcher() {
        if (reconnectWatcherJob?.isActive == true) return
        reconnectWatcherJob = scope.launch {
            while (isActive) {
                delay(7_000L)
                val waiting = _downloads.value.filter { it.state == DesktopDownloadState.WAITING_FOR_NETWORK && it.key !in userPaused }
                if (waiting.isNotEmpty() && hasBasicInternet()) {
                    waiting.forEach { resumeDownload(it) }
                }
            }
        }
    }

    private fun hasBasicInternet(): Boolean = runCatching {
        java.net.InetSocketAddress("1.1.1.1", 443).let { addr ->
            java.net.Socket().use { sock -> sock.connect(addr, 2_500); true }
        }
    }.getOrDefault(false)

    private fun ensureHttpServer(): Int {
        synchronized(this) {
            localServer?.let { return localServerPort }
            val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 8)
            srv.executor = Executors.newCachedThreadPool { r -> Thread(r, "NanamiStreamHttp").apply { isDaemon = true } }
            srv.createContext("/stream") { ex -> handleStreamRequest(ex) }
            srv.start()
            localServer = srv
            localServerPort = srv.address.port
            return localServerPort
        }
    }

    private fun handleStreamRequest(ex: HttpExchange) {
        try {
            val session = activeStream.get()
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
                            isCurrent = { activeStream.get()?.id == session.id },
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
            while (!handle.filePriorities().contentEquals(priorities)) {
                delay(50)
            }
        }
    }

    private fun requestPieces(stream: LiveTorrentSession, offset: Long, lookAhead: Int) {
        val first = ((stream.fileOffset + offset) / stream.pieceLength).toInt()
        val last = ((stream.fileOffset + stream.size - 1L) / stream.pieceLength).toInt()
        for (p in first..minOf(last, first + lookAhead)) {
            if (stream.handle.havePiece(p)) continue
            val delayMs = (p - first) * 250
            stream.demand.request(p, delayMs) {
                stream.handle.setPieceDeadline(p, delayMs)
            }
        }
    }

    private fun hasVerifiedRange(offset: Long, length: Long, stream: LiveTorrentSession): Boolean =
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

        // Prefer exact episode number match via Android's StreamSafety.torrentEpisodeNumber
        val epMatches = candidates.filter { idx -> torrentEpisodeNumber(files.filePath(idx)) == episodeNum }
        if (epMatches.isNotEmpty()) {
            return epMatches.maxByOrNull { files.fileSize(it) } ?: epMatches.first()
        }
        return candidates.maxByOrNull { files.fileSize(it) } ?: candidates.first()
    }

    private fun updateStatus(requestId: String, transform: (DesktopStreamStatus) -> DesktopStreamStatus) {
        _streamStatus.update { cur -> if (cur.requestId == requestId) transform(cur) else cur }
    }

    private fun partFileFor(mediaId: Int, episodeNum: Int): File =
        File(DesktopStore.defaultDownloadsDir(), ".parts/${mediaId}_ep$episodeNum.part")

    private fun finalVideoFileFor(title: String, mediaId: Int, episodeNum: Int, ext: String): File {
        val safeTitle = title.replace(Regex("[^a-zA-Z0-9._\\- ]"), "_").trim().take(64).ifBlank { "Anime_$mediaId" }
        val epPad = episodeNum.toString().padStart(2, '0')
        return File(DesktopStore.defaultDownloadsDir(), "$safeTitle/${safeTitle}_E$epPad.$ext")
    }

    private fun vaultFile(): File = File(DesktopStore.appDataDir(), "offline_vault.json")

    private fun upsertDownload(entry: DesktopOfflineEpisode) {
        synchronized(vaultLock) {
            val list = _downloads.value.filterNot { it.key == entry.key } + entry.copy(updatedAtMs = System.currentTimeMillis())
            _downloads.value = list.sortedByDescending { it.updatedAtMs }
            saveVaultToDiskLocked()
        }
    }

    private fun loadVaultFromDisk() {
        synchronized(vaultLock) {
            val file = vaultFile()
            if (!file.isFile) return
            runCatching {
                val arr = JSONArray(file.readText(Charsets.UTF_8))
                val items = buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val stateStr = o.optString("state", "PAUSED")
                        val rawState = runCatching { DesktopDownloadState.valueOf(stateStr) }.getOrDefault(DesktopDownloadState.PAUSED)
                        val localPath = o.optString("localFilePath", "")
                        val resolvedState = when {
                            rawState == DesktopDownloadState.COMPLETED && localPath.isNotBlank() && File(localPath).isFile -> DesktopDownloadState.COMPLETED
                            rawState == DesktopDownloadState.DOWNLOADING || rawState == DesktopDownloadState.QUEUED -> DesktopDownloadState.WAITING_FOR_NETWORK
                            else -> rawState
                        }
                        add(
                            DesktopOfflineEpisode(
                                mediaId = o.optInt("mediaId"),
                                animeTitle = o.optString("animeTitle", "Anime"),
                                coverUrl = o.optString("coverUrl", "").takeIf { it.isNotBlank() && it != "null" },
                                episodeNumber = o.optInt("episodeNumber", 1),
                                episodeTitle = o.optString("episodeTitle", ""),
                                thumbnailUrl = o.optString("thumbnailUrl", "").takeIf { it.isNotBlank() && it != "null" },
                                audioType = o.optString("audioType", "SUB"),
                                quality = o.optString("quality", "1080p"),
                                isAdult = o.optBoolean("isAdult", false),
                                state = resolvedState,
                                progressPercent = o.optInt("progressPercent", 0),
                                totalBytes = o.optLong("totalBytes", 0L),
                                downloadedBytes = o.optLong("downloadedBytes", 0L),
                                localFilePath = localPath,
                                subtitleFilePath = o.optString("subtitleFilePath", "").takeIf { it.isNotBlank() && it != "null" },
                                statusText = if (resolvedState == DesktopDownloadState.COMPLETED) "Downloaded" else o.optString("statusText", "Paused"),
                                sourceUrl = o.optString("sourceUrl", ""),
                                isTorrent = o.optBoolean("isTorrent", true),
                                fileIdx = if (o.has("fileIdx") && !o.isNull("fileIdx")) o.optInt("fileIdx") else null,
                                updatedAtMs = o.optLong("updatedAtMs", System.currentTimeMillis())
                            )
                        )
                    }
                }
                _downloads.value = items
            }
        }
    }

    private fun saveVaultToDiskLocked() {
        runCatching {
            val arr = JSONArray()
            for (d in _downloads.value) {
                arr.put(
                    JSONObject().apply {
                        put("mediaId", d.mediaId)
                        put("animeTitle", d.animeTitle)
                        if (d.coverUrl != null) put("coverUrl", d.coverUrl)
                        put("episodeNumber", d.episodeNumber)
                        put("episodeTitle", d.episodeTitle)
                        if (d.thumbnailUrl != null) put("thumbnailUrl", d.thumbnailUrl)
                        put("audioType", d.audioType)
                        put("quality", d.quality)
                        put("isAdult", d.isAdult)
                        put("state", d.state.name)
                        put("progressPercent", d.progressPercent)
                        put("totalBytes", d.totalBytes)
                        put("downloadedBytes", d.downloadedBytes)
                        put("localFilePath", d.localFilePath)
                        if (d.subtitleFilePath != null) put("subtitleFilePath", d.subtitleFilePath)
                        put("statusText", d.statusText)
                        put("sourceUrl", d.sourceUrl)
                        put("isTorrent", d.isTorrent)
                        if (d.fileIdx != null) put("fileIdx", d.fileIdx)
                        put("updatedAtMs", d.updatedAtMs)
                    }
                )
            }
            val target = vaultFile()
            val tmp = File(target.parentFile, "${target.name}.tmp")
            tmp.writeText(arr.toString(2), Charsets.UTF_8)
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        }
    }
}
