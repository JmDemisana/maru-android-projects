package io.maru.movies

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import android.util.Log
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.extensions.StremioStreamResult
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
import java.io.FileNotFoundException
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

private val desktopTorrentHash = Regex("[A-Fa-f0-9]{40}")
private val desktopPeerDiscoveryTrackers = listOf(
    "udp://tracker.opentrackr.org:1337/announce",
    "udp://open.stealth.si:80/announce",
    "udp://exodus.desync.com:6969/announce",
    "udp://tracker.torrent.eu.org:451/announce"
)

internal fun StremioStreamResult.magnetUri(): String? {
    val hash = infoHash?.takeIf(desktopTorrentHash::matches) ?: return null
    val providerTrackers = sources.filter {
        it.startsWith("udp://") || it.startsWith("https://") || it.startsWith("http://")
    }
    return buildString {
        append("magnet:?xt=urn:btih:")
        append(hash.lowercase())
        (providerTrackers + desktopPeerDiscoveryTrackers).distinct()
            .forEach { tracker -> append("&tr=").append(java.net.URLEncoder.encode(tracker, "UTF-8")) }
    }
}

internal enum class MovieDownloadState {
    QUEUED,
    DOWNLOADING,
    PAUSED,
    WAITING_FOR_NETWORK,
    WAITING_FOR_WIFI,
    COMPLETE,
    FAILED,
    CANCELLED,
}

internal data class MovieDownloadProgress(val bytes: Long, val total: Long, val speed: Long = 0, val peers: Int = 0) {
    val fraction: Float? get() = total.takeIf { it > 0 }?.let { (bytes.toDouble() / it).toFloat().coerceIn(0f, 1f) }
}

internal data class MovieDownload(
    val title: MovieTitle,
    val episode: MovieEpisode?,
    val state: MovieDownloadState = MovieDownloadState.QUEUED,
    val requestedAt: Long = System.currentTimeMillis(),
    val message: String? = null,
    val fileExtension: String? = null,
    val progress: MovieDownloadProgress? = null,
    val attempt: String? = null,
    val coveredEpisodes: List<Int> = emptyList(),
    val segmentLabel: String? = null,
    val segmentThumbnail: String? = null,
    val sourceKey: String? = null,
) {
    val key: String get() = downloadKey(title.imdbId, episode)
    val label: String get() = episode?.let { ep ->
        val setNumber = MoviesSeasonPairingResolver.setNumberForAnchor(title.imdbId, ep.season, ep.episode)
        val cachedCov = MoviesSeasonPairingResolver.cachedCoverageForAnchor(title.imdbId, ep.season, ep.episode)
        val cleanTitle = segmentLabel?.takeIf(String::isNotBlank)
            ?: cachedCov?.takeIf { it.isRemapped }?.let { cov ->
                cov.parts.mapNotNull { part ->
                    part.title?.takeIf { it.isNotBlank() && !it.equals("Episode ${part.episodeNumber}", true) }
                }.takeIf { it.isNotEmpty() }?.joinToString(" & ") ?: cov.segmentLabel
            }
            ?: ep.title
        when {
            setNumber != null -> "Set $setNumber · $cleanTitle"
            coveredEpisodes.size >= 2 ->
                "S${ep.season} (${coveredEpisodes.joinToString(", ") { "E$it" }}) · $cleanTitle"
            coveredEpisodes.size == 1 && coveredEpisodes.first() != ep.episode ->
                "S${ep.season} (E${coveredEpisodes.first()}) · $cleanTitle"
            else -> "S${ep.season}:E${ep.episode} · $cleanTitle"
        }
    } ?: "Movie"

    val isActive: Boolean
        get() = state == MovieDownloadState.DOWNLOADING || state == MovieDownloadState.QUEUED

    val isWaiting: Boolean
        get() = state == MovieDownloadState.WAITING_FOR_NETWORK || state == MovieDownloadState.WAITING_FOR_WIFI

    val isPaused: Boolean
        get() = state == MovieDownloadState.PAUSED

    val isInProgressOrWaiting: Boolean
        get() = isActive || isWaiting || isPaused
}

internal open class MovieDownloadException(message: String) : IOException(message)

internal data class MoviesActiveStreamStatus(
    val requestId: String? = null,
    val isReady: Boolean = false,
    val isBuffering: Boolean = false,
    val statusMessage: String = "Preparing video...",
    val progressPercent: Int = 0,
    val downloadSpeedKbps: Int = 0,
    val connectedPeers: Int = 0,
    val streamUrl: String? = null,
    val error: String? = null,
    val phase: String = "starting"
)

private data class MoviesLiveSession(
    val id: String,
    val file: File,
    val size: Long,
    val handle: TorrentHandle,
    val fileOffset: Long,
    val pieceLength: Int,
    val pieceCount: Int,
    val demand: PieceDemand = PieceDemand()
)

internal object MoviesDownloadVault {
    private val lock = Any()
    private val entries = MutableStateFlow<List<MovieDownload>>(emptyList())
    val items: StateFlow<List<MovieDownload>> = entries.asStateFlow()

    private val _streamStatus = MutableStateFlow(MoviesActiveStreamStatus())
    val streamStatus: StateFlow<MoviesActiveStreamStatus> = _streamStatus.asStateFlow()

    private var loaded = false
    private val vaultScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val episodeContextCache = ConcurrentHashMap<String, List<MovieEpisode>>()
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(14, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val activeLiveSession = AtomicReference<MoviesLiveSession?>(null)
    private var liveStreamJob: Job? = null
    private var localServer: HttpServer? = null
    private var localServerPort: Int = 0
    private var queueWorkerJob: Job? = null

    private val nativeInitLock = Any()
    @Volatile private var nativeLibReady = false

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
                val stream = MoviesDownloadVault::class.java.classLoader?.getResourceAsStream(resPath)
                    ?: MoviesDownloadVault::class.java.classLoader?.getResourceAsStream("lib/x86_64/libtorrent4j.dll")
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
        stopLiveStream()
        queueWorkerJob?.cancel()
        queueWorkerJob = null
        runCatching { localServer?.stop(0) }
        localServer = null
    }

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val hasPending = synchronized(lock) {
            if (loaded) return@synchronized false
            loadLocked(appCtx)
            entries.value.any { it.state == MovieDownloadState.QUEUED }
        }
        if (hasPending) kickQueueWorker(appCtx)
    }

    suspend fun enqueue(context: Context, title: MovieTitle, episodes: List<MovieEpisode?>): Int = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        require(title.imdbId.matches(imdbIdPattern)) { "Invalid IMDb title ID." }
        if (title.episodes.isNotEmpty()) {
            episodeContextCache[title.imdbId] = title.episodes
        }
        val selected = synchronized(lock) {
            loadLocked(appCtx)
            val existing = entries.value.associateBy(MovieDownload::key)
            val requested = episodes.map { MovieDownload(title.copy(episodes = emptyList()), it) }
                .distinctBy(MovieDownload::key).filter {
                    val row = existing[it.key]
                    row == null ||
                        row.state == MovieDownloadState.FAILED ||
                        row.state == MovieDownloadState.CANCELLED ||
                        row.state == MovieDownloadState.PAUSED ||
                        row.isWaiting
                }
            if (requested.isNotEmpty()) {
                val keys = requested.map(MovieDownload::key).toSet()
                val preserved = requested.map { fresh ->
                    val prev = existing[fresh.key]
                    if (prev != null && (prev.isPaused || prev.isWaiting)) {
                        prev.copy(state = MovieDownloadState.QUEUED, message = "Queued to resume...", attempt = null)
                    } else fresh
                }
                publishLocked(appCtx, entries.value.filterNot { it.key in keys } + preserved)
            }
            requested
        }
        if (selected.isNotEmpty()) kickQueueWorker(appCtx)
        selected.size
    }

    fun cachedTitle(imdbId: String): MovieTitle? {
        val matching = items.value.filter { it.title.imdbId == imdbId }
        if (matching.isEmpty()) return null
        val best = matching.maxByOrNull {
            (if (!it.title.overview.isNullOrBlank()) 4 else 0) +
                it.title.genres.size + it.title.cast.size +
                (if (it.title.rating != null) 2 else 0)
        }?.title ?: return null
        val savedEps = (episodeContextCache[imdbId].orEmpty() + matching.mapNotNull(MovieDownload::episode))
            .distinctBy(MovieEpisode::id)
            .sortedWith(compareBy(MovieEpisode::season, MovieEpisode::episode))
        return if (best.kind == MovieKind.SERIES) best.copy(episodes = savedEps) else best
    }

    suspend fun refreshMetadata(context: Context, full: MovieTitle) = withContext(Dispatchers.IO) {
        if (full.episodes.isNotEmpty()) {
            episodeContextCache[full.imdbId] = full.episodes
        }
        synchronized(lock) {
            loadLocked(context)
            val epById = full.episodes.associateBy(MovieEpisode::id)
            var changed = false
            val updated = entries.value.map { entry ->
                if (entry.title.imdbId != full.imdbId) entry
                else {
                    val nextTitle = full.copy(episodes = emptyList())
                    val nextEp = entry.episode?.let { ep -> epById[ep.id] ?: ep }
                    if (entry.title != nextTitle || entry.episode != nextEp) {
                        changed = true
                        entry.copy(title = nextTitle, episode = nextEp)
                    } else entry
                }
            }
            if (changed) publishLocked(context, updated)
        }
    }

    fun completedFile(context: Context, title: MovieTitle, episode: MovieEpisode?): File? {
        val exactKey = downloadKey(title.imdbId, episode)
        items.value.firstOrNull { it.key == exactKey }?.let { row ->
            return completedFile(context, row)
        }
        if (episode != null) {
            val covering = items.value.firstOrNull { row ->
                row.state == MovieDownloadState.COMPLETE &&
                    row.title.imdbId == title.imdbId &&
                    row.episode?.season == episode.season &&
                    episode.episode in row.coveredEpisodes
            }
            if (covering != null) return completedFile(context, covering)
        }
        return null
    }

    fun completedFile(context: Context, item: MovieDownload): File? {
        if (item.state != MovieDownloadState.COMPLETE) return null
        val size = item.progress?.total?.takeIf { it > 0 } ?: return null
        return destination(context, item)?.takeIf { it.isFile && it.length() == size }
    }

    fun downloadCoverage(title: MovieTitle, episode: MovieEpisode?): MultiEpisodeCoverage? {
        if (episode == null) return null
        val row = items.value.firstOrNull { it.key == downloadKey(title.imdbId, episode) }
            ?: items.value.firstOrNull {
                it.title.imdbId == title.imdbId &&
                    it.episode?.season == episode.season &&
                    episode.episode in it.coveredEpisodes
            } ?: return null
        val covered = row.coveredEpisodes.distinct()
        val isRemappedSingle = covered.size == 1 &&
            (covered.first() != episode.episode || !row.segmentLabel.isNullOrBlank())
        if (covered.size < 2 && !isRemappedSingle) return null
        val sameSeason = title.episodes.filter { it.season == episode.season }
        val byNum = sameSeason.associateBy { it.episode }
        val parts = covered.mapIndexed { idx, epNum ->
            MultiEpisodePart(
                partNumber = idx + 1,
                episodeNumber = epNum,
                title = byNum[epNum]?.title?.takeIf { it.isNotBlank() && !it.equals("Episode $epNum", true) }
                    ?: if (covered.size == 1) row.segmentLabel else null,
            )
        }
        val anchorStart = row.episode?.episode ?: covered.min()
        val fileEps = (anchorStart until anchorStart + covered.size).toList()
        return MultiEpisodeCoverage(
            season = episode.season,
            fileEpisodes = fileEps,
            parts = parts,
            segmentLabel = row.segmentLabel,
        )
    }

    suspend fun markMissing(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val current = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized
            if (current.state != MovieDownloadState.COMPLETE || completedFile(context, current) != null) return@synchronized
            replaceLocked(
                context,
                current.copy(state = MovieDownloadState.FAILED, progress = null, message = "The saved file is missing or incomplete.")
            )
        }
    }

    suspend fun pause(context: Context, key: String) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val item = entries.value.firstOrNull { it.key == key && (it.isActive || it.isWaiting) } ?: return@synchronized
            val pct = item.progress?.fraction?.times(100)?.toInt()?.takeIf { it > 0 }
            replaceLocked(
                context,
                item.copy(
                    state = MovieDownloadState.PAUSED,
                    message = if (pct != null) "Paused at $pct%" else "Paused",
                    progress = item.progress?.copy(speed = 0, peers = 0),
                    attempt = null,
                )
            )
        }
    }

    suspend fun resume(context: Context, key: String) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val resumed = synchronized(lock) {
            loadLocked(appCtx)
            val current = entries.value.firstOrNull { it.key == key } ?: return@synchronized false
            if (current.isActive || completedFile(appCtx, current) != null) return@synchronized false
            replaceLocked(
                appCtx,
                current.copy(
                    state = MovieDownloadState.QUEUED,
                    message = if ((current.progress?.bytes ?: 0L) > 0L) "Queued to resume..." else "Queued for download...",
                    progress = current.progress?.copy(speed = 0, peers = 0),
                    attempt = null
                )
            )
            true
        }
        if (resumed) kickQueueWorker(appCtx)
    }

    suspend fun retry(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val queued = synchronized(lock) {
            loadLocked(appCtx)
            val current = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized false
            if (current.isActive || completedFile(appCtx, current) != null) return@synchronized false
            if (!current.isPaused && !current.isWaiting) {
                destination(appCtx, current)?.let { f ->
                    NanamiCastSubtitleHelper.deleteSidecarForVideo(f)
                    f.delete()
                }
                itemStagingDir(appCtx, current.key).deleteRecursively()
                publishLocked(appCtx, entries.value.filterNot { it.key == item.key } + MovieDownload(current.title, current.episode))
            } else {
                replaceLocked(
                    appCtx,
                    current.copy(state = MovieDownloadState.QUEUED, message = "Queued to resume...", progress = current.progress?.copy(speed = 0, peers = 0), attempt = null)
                )
            }
            true
        }
        if (queued) kickQueueWorker(appCtx)
    }

    suspend fun resumeAll(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val any = synchronized(lock) {
            loadLocked(appCtx)
            val targets = entries.value.filter {
                it.isPaused || it.isWaiting || it.state == MovieDownloadState.FAILED || it.state == MovieDownloadState.CANCELLED
            }
            if (targets.isEmpty()) return@synchronized false
            val targetKeys = targets.map(MovieDownload::key).toSet()
            val updated = entries.value.map { entry ->
                if (entry.key in targetKeys) {
                    entry.copy(state = MovieDownloadState.QUEUED, message = "Queued to resume...", progress = entry.progress?.copy(speed = 0, peers = 0), attempt = null)
                } else entry
            }
            publishLocked(appCtx, updated)
            true
        }
        if (any) kickQueueWorker(appCtx)
    }

    suspend fun cancel(context: Context, key: String) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val item = entries.value.firstOrNull { it.key == key && it.isInProgressOrWaiting } ?: return@synchronized
            itemStagingDir(context, item.key).deleteRecursively()
            replaceLocked(context, item.copy(state = MovieDownloadState.CANCELLED, progress = null, message = "Download canceled.", attempt = null))
        }
    }

    suspend fun delete(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val entry = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized
            destination(context, entry)?.let { f ->
                NanamiCastSubtitleHelper.deleteSidecarForVideo(f)
                if (f.exists() && !f.delete()) throw MovieDownloadException("Couldn't delete the saved file.")
            }
            itemStagingDir(context, entry.key).deleteRecursively()
            publishLocked(context, entries.value.filterNot { it.key == item.key })
        }
    }

    suspend fun deleteAllForTitle(context: Context, imdbId: String): Int = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val matching = entries.value.filter { it.title.imdbId == imdbId }
            if (matching.isEmpty()) return@synchronized 0
            val failed = mutableSetOf<String>()
            for (entry in matching) {
                val file = destination(context, entry)
                file?.let { NanamiCastSubtitleHelper.deleteSidecarForVideo(it) }
                if (file != null && file.exists() && !file.delete()) failed.add(entry.key)
                else itemStagingDir(context, entry.key).deleteRecursively()
            }
            publishLocked(context, entries.value.filterNot { it.title.imdbId == imdbId && it.key !in failed })
            matching.size - failed.size
        }
    }

    fun allowCellular(context: Context): Boolean = settings(context).getBoolean("allow_cellular", true)
    fun setAllowCellular(context: Context, allowed: Boolean) {
        settings(context).edit().putBoolean("allow_cellular", allowed).apply()
    }
    fun seedOnWifi(context: Context): Boolean = settings(context).getBoolean("seed_wifi", false)
    fun setSeedOnWifi(context: Context, enabled: Boolean) {
        settings(context).edit().putBoolean("seed_wifi", enabled).apply()
    }

    // ---- Desktop Live Torrent Range Streamer ----

    fun startLiveStream(
        context: Context,
        magnetUri: String,
        preferredFileIdx: Int?,
        label: String
    ): String {
        stopLiveStream()
        val requestId = UUID.randomUUID().toString()
        _streamStatus.value = MoviesActiveStreamStatus(
            requestId = requestId,
            isReady = false,
            isBuffering = true,
            statusMessage = "Connecting to $label...",
            progressPercent = 4,
            phase = "metadata"
        )
        val appCtx = context.applicationContext
        liveStreamJob = vaultScope.launch {
            var nativeSession: SessionManager? = null
            val saveDir = File(appCtx.cacheDir, "live_movies_cache/$requestId").also { it.mkdirs() }
            try {
                ensureActive()
                ensureLibTorrentLoaded(appCtx)
                val session = SessionManager().also { nativeSession = it; it.start() }
                val handle = addLiveTorrent(session, magnetUri, saveDir)
                val tInfo = awaitMetadata(handle)
                ensureActive()

                val targetIdx = pickVideoFileIndex(tInfo, preferredFileIdx, null)
                val files = tInfo.files()
                val relPath = files.filePath(targetIdx)
                val expectedBytes = files.fileSize(targetIdx)
                val videoFile = File(saveDir, relPath)
                require(videoFile.canonicalPath.startsWith(saveDir.canonicalPath + File.separator))

                selectLiveFile(handle, tInfo.numFiles(), targetIdx)
                val serving = MoviesLiveSession(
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
                withTimeout(42_000L) {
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
                                statusMessage = if (peers > 0) "Buffering $label ($pct%)" else "Connecting to $label..."
                            )
                        }
                        delay(100)
                    }
                }

                ensureActive()
                val port = ensureHttpServer()
                val ext = relPath.substringAfterLast('.', "mkv").lowercase()
                    .takeIf { it in extensions } ?: "mkv"
                val url = "http://127.0.0.1:$port/stream/$requestId/video.$ext"
                activeLiveSession.set(serving)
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
                    delay(1_200)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: TimeoutCancellationException) {
                updateStreamStatus(requestId) {
                    it.copy(isReady = false, isBuffering = false, error = "Timed out connecting to this source. Try switching sources or downloading instead.")
                }
            } catch (t: Throwable) {
                val raw = t.message.orEmpty()
                val looksInternal = raw.isBlank() || raw.contains("libtorrent", true) || raw.contains("jni", true) ||
                    raw.contains("java.", true) || raw.contains("org.", true) || raw.contains("Exception", false)
                updateStreamStatus(requestId) {
                    it.copy(isReady = false, isBuffering = false, error = if (looksInternal) "Could not play this source. Try switching sources." else raw)
                }
            } finally {
                if (activeLiveSession.get()?.id == requestId) activeLiveSession.set(null)
                runCatching { nativeSession?.stop() }
                runCatching { saveDir.deleteRecursively() }
            }
        }
        return requestId
    }

    fun stopLiveStream() {
        liveStreamJob?.cancel()
        liveStreamJob = null
        activeLiveSession.set(null)
        _streamStatus.value = MoviesActiveStreamStatus()
    }

    // ---- Background Desktop Offline Download Worker ----

    private fun kickQueueWorker(appCtx: Context) {
        synchronized(lock) {
            if (queueWorkerJob?.isActive == true) return
            queueWorkerJob = vaultScope.launch {
                while (isActive) {
                    val next = takeNext(appCtx) ?: break
                    processDownloadItem(appCtx, next)
                }
            }
        }
    }

    private fun takeNext(context: Context): MovieDownload? = synchronized(lock) {
        loadLocked(context)
        val next = entries.value.firstOrNull { it.state == MovieDownloadState.QUEUED } ?: return@synchronized null
        val active = next.copy(
            state = MovieDownloadState.DOWNLOADING,
            message = "Finding sources...",
            attempt = UUID.randomUUID().toString()
        )
        replaceLocked(context, active)
        active
    }

    private fun isCurrent(item: MovieDownload): Boolean = item.attempt != null && items.value.any { cur ->
        cur.key == item.key && cur.attempt == item.attempt && cur.state == MovieDownloadState.DOWNLOADING
    }

    private fun updateProgress(item: MovieDownload, message: String, progress: MovieDownloadProgress?) {
        synchronized(lock) {
            if (!isCurrent(item)) return
            entries.value = entries.value.map { if (it.key == item.key) it.copy(message = message, progress = progress) else it }
        }
    }

    private suspend fun processDownloadItem(appCtx: Context, item: MovieDownload) {
        try {
            val sources = findMovieSources(item.title, item.episode, context = appCtx)
            if (sources.isEmpty()) {
                failItem(appCtx, item, "No downloadable sources found.")
                return
            }
            val stagingDir = itemStagingDir(appCtx, item.key)
            for (src in sources.take(4)) {
                if (!isCurrent(item)) return
                val directUrl = src.httpUri()?.toString()
                val magnet = src.magnetUri()
                val downloadedFile = runCatching {
                    when {
                        !directUrl.isNullOrBlank() -> downloadDirectHttp(item, directUrl, stagingDir)
                        !magnet.isNullOrBlank() -> downloadTorrent(appCtx, item, magnet, src.fileIdx, stagingDir)
                        else -> null
                    }
                }.getOrNull()

                if (downloadedFile != null && downloadedFile.isFile && downloadedFile.length() > 1024L && isCurrent(item)) {
                    finishItem(appCtx, item, downloadedFile)
                    return
                }
            }
            if (isCurrent(item)) {
                failItem(appCtx, item, "Couldn't download this title right now. Tap Retry to try again.")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (isCurrent(item)) failItem(appCtx, item, e.message ?: "Download failed.")
        }
    }

    private fun downloadDirectHttp(item: MovieDownload, url: String, stagingDir: File): File? {
        val ext = url.substringBefore('?').substringAfterLast('.', "mp4").lowercase().takeIf { it in extensions } ?: "mp4"
        val partFile = File(stagingDir, "video.$ext.part")
        val existing = if (partFile.isFile) partFile.length() else 0L
        val reqBuilder = Request.Builder().url(url)
        if (existing > 0L) reqBuilder.header("Range", "bytes=$existing-")
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 206) return null
            val append = resp.code == 206 && existing > 0L
            val body = resp.body ?: return null
            val total = if (append) existing + body.contentLength().coerceAtLeast(0L) else body.contentLength().coerceAtLeast(0L)
            var written = if (append) existing else 0L
            var lastTick = System.currentTimeMillis()
            var bytesSinceTick = 0L
            body.byteStream().use { input ->
                FileOutputStream(partFile, append).use { output ->
                    val buf = ByteArray(64 * 1024)
                    while (isCurrent(item)) {
                        val read = input.read(buf)
                        if (read <= 0) break
                        output.write(buf, 0, read)
                        written += read
                        bytesSinceTick += read
                        val now = System.currentTimeMillis()
                        if (now - lastTick >= 700L) {
                            val speed = (bytesSinceTick * 1000L) / (now - lastTick).coerceAtLeast(1L)
                            updateProgress(item, "Downloading...", MovieDownloadProgress(written, total, speed, 0))
                            lastTick = now
                            bytesSinceTick = 0L
                        }
                    }
                }
            }
            if (!isCurrent(item)) return null
            return partFile
        }
    }

    private suspend fun downloadTorrent(
        appCtx: Context,
        item: MovieDownload,
        magnetUri: String,
        preferredFileIdx: Int?,
        stagingDir: File
    ): File? {
        ensureLibTorrentLoaded(appCtx)
        var nativeSession: SessionManager? = null
        return try {
            val session = SessionManager().also { nativeSession = it; it.start() }
            val handle = addLiveTorrent(session, magnetUri, stagingDir)
            val tInfo = awaitMetadata(handle, timeoutMs = 30_000L)
            val targetIdx = pickVideoFileIndex(tInfo, preferredFileIdx, item.episode?.episode)
            val files = tInfo.files()
            val relPath = files.filePath(targetIdx)
            val expectedBytes = files.fileSize(targetIdx)
            val videoFile = File(stagingDir, relPath)
            selectLiveFile(handle, tInfo.numFiles(), targetIdx)
            handle.unsetFlags(TorrentFlags.UPLOAD_MODE)

            while (isCurrent(item)) {
                val st = handle.status()
                if (st.errorCode().isError) return null
                val done = st.totalWantedDone()
                val wanted = st.totalWanted().coerceAtLeast(expectedBytes)
                val speed = st.downloadPayloadRate().toLong().coerceAtLeast(0L)
                val peers = st.numPeers()
                updateProgress(
                    item,
                    if (peers > 0) "Downloading..." else "Finding peers...",
                    MovieDownloadProgress(done, wanted, speed, peers)
                )
                if (wanted > 0L && done >= wanted && videoFile.isFile && videoFile.length() >= expectedBytes) {
                    return videoFile
                }
                delay(650L)
            }
            null
        } finally {
            runCatching { nativeSession?.stop() }
        }
    }

    private fun failItem(context: Context, item: MovieDownload, message: String) {
        synchronized(lock) {
            if (isCurrent(item)) {
                itemStagingDir(context, item.key).deleteRecursively()
                replaceLocked(context, item.copy(state = MovieDownloadState.FAILED, progress = null, message = message, attempt = null))
            }
        }
    }

    private fun finishItem(context: Context, item: MovieDownload, source: File) {
        synchronized(lock) {
            if (!isCurrent(item)) return
            val cleanExt = source.name.removeSuffix(".part").substringAfterLast('.', "").lowercase()
            val ext = cleanExt.takeIf { it in extensions } ?: "mp4"
            val size = source.length()
            if (!source.isFile || size <= 0L) return
            val complete = item.copy(
                state = MovieDownloadState.COMPLETE,
                message = null,
                fileExtension = ext,
                progress = MovieDownloadProgress(size, size),
                attempt = null
            )
            val dest = destination(context, complete) ?: return
            dest.parentFile?.mkdirs()
            runCatching {
                Files.move(source.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }.onFailure {
                Files.move(source.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            itemStagingDir(context, item.key).deleteRecursively()
            replaceLocked(context, complete)
        }
    }

    // ---- Shared libtorrent & HTTP range helpers ----

    private fun ensureHttpServer(): Int = synchronized(this) {
        localServer?.let { return localServerPort }
        val srv = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 8)
        srv.executor = Executors.newCachedThreadPool { r -> Thread(r, "NanamiMoviesStreamHttp").apply { isDaemon = true } }
        srv.createContext("/stream") { ex -> handleStreamRequest(ex) }
        srv.start()
        localServer = srv
        localServerPort = srv.address.port
        localServerPort
    }

    private fun handleStreamRequest(ex: HttpExchange) {
        try {
            val session = activeLiveSession.get()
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
                            isCurrent = { activeLiveSession.get()?.id == session.id },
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

    private fun requestPieces(stream: MoviesLiveSession, offset: Long, lookAhead: Int) {
        val first = ((stream.fileOffset + offset) / stream.pieceLength).toInt()
        val last = ((stream.fileOffset + stream.size - 1L) / stream.pieceLength).toInt()
        for (p in first..minOf(last, first + lookAhead)) {
            if (stream.handle.havePiece(p)) continue
            val delayMs = (p - first) * 250
            stream.demand.request(p, delayMs) { stream.handle.setPieceDeadline(p, delayMs) }
        }
    }

    private fun hasVerifiedRange(offset: Long, length: Long, stream: MoviesLiveSession): Boolean =
        verifiedFileRange(offset, length, stream.size, stream.fileOffset, stream.pieceLength, stream.pieceCount, stream.handle::havePiece)

    private fun pickVideoFileIndex(tInfo: TorrentInfo, preferredIdx: Int?, episodeNum: Int?): Int {
        val files = tInfo.files()
        if (preferredIdx != null && preferredIdx in 0 until tInfo.numFiles()) {
            val ext = files.filePath(preferredIdx).substringAfterLast('.', "").lowercase()
            if (ext in extensions) return preferredIdx
        }
        val candidates = (0 until tInfo.numFiles()).filter { idx ->
            val path = files.filePath(idx)
            val ext = path.substringAfterLast('.', "").lowercase()
            ext in extensions && files.fileSize(idx) > 2L * 1024L * 1024L
        }
        if (candidates.isEmpty()) error("No playable video file found")
        if (candidates.size == 1) return candidates.first()
        if (episodeNum != null) {
            val epMatches = candidates.filter { idx -> torrentEpisodeNumber(files.filePath(idx)) == episodeNum }
            if (epMatches.isNotEmpty()) return epMatches.maxByOrNull { files.fileSize(it) } ?: epMatches.first()
        }
        return candidates.maxByOrNull { files.fileSize(it) } ?: candidates.first()
    }

    private fun updateStreamStatus(requestId: String, transform: (MoviesActiveStreamStatus) -> MoviesActiveStreamStatus) {
        _streamStatus.update { cur -> if (cur.requestId == requestId) transform(cur) else cur }
    }

    // ---- Vault index persistence ----

    private fun loadLocked(context: Context) {
        if (loaded) return
        val pending = try {
            readIndex(index(context).readFully().toString(Charsets.UTF_8))
        } catch (_: FileNotFoundException) {
            emptyList()
        } catch (failure: Exception) {
            Log.w("MoviesDownloads", "Could not read downloads index", failure)
            emptyList()
        }
        val restored = pending.map { item ->
            when {
                item.state == MovieDownloadState.DOWNLOADING -> item.copy(
                    state = MovieDownloadState.QUEUED,
                    message = "Resuming download...",
                    progress = item.progress?.copy(speed = 0, peers = 0),
                    attempt = null,
                )
                item.state == MovieDownloadState.COMPLETE && completedFile(context, item) == null ->
                    item.copy(state = MovieDownloadState.FAILED, progress = null, message = "The saved file is missing or incomplete.")
                else -> item
            }
        }
        entries.value = restored
        loaded = true
    }

    private fun publishLocked(context: Context, updated: List<MovieDownload>) {
        val dir = directory(context)
        if (!dir.isDirectory && !dir.mkdirs()) throw MovieDownloadException("Couldn't create offline vault.")
        val json = JSONArray()
        updated.forEach { json.put(encode(it)) }
        val atomic = index(context)
        val output = atomic.startWrite()
        try {
            output.write(json.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (failure: Exception) {
            atomic.failWrite(output)
            throw failure
        }
        entries.value = updated
    }

    private fun replaceLocked(context: Context, row: MovieDownload) =
        publishLocked(context, entries.value.map { if (it.key == row.key) row else it })

    private fun itemStagingDir(context: Context, key: String): File {
        val root = File(directory(context), ".staging").also { it.mkdirs() }
        val safeName = key.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return File(root, safeName).also { it.mkdirs() }
    }

    private fun settings(context: Context) = context.getSharedPreferences("movies_downloads", Context.MODE_PRIVATE)
    private fun directory(context: Context) = File(context.filesDir, "movies_offline_vault")
    private fun index(context: Context) = AtomicFile(File(directory(context), "index.json"))
    private fun destination(context: Context, item: MovieDownload): File? {
        val ext = item.fileExtension?.takeIf { it in extensions } ?: return null
        return File(directory(context), "${item.key}.$ext")
    }
}

private val imdbIdPattern = Regex("tt[0-9]+")
private val extensions = setOf("mp4", "m4v", "mkv", "webm", "avi", "ts", "mov")

internal fun downloadKey(imdbId: String, episode: MovieEpisode?): String =
    if (episode == null) "${imdbId}_movie" else "${imdbId}_s${episode.season}_e${episode.episode}"

private fun encode(item: MovieDownload): JSONObject = JSONObject().apply {
    put("imdb", item.title.imdbId)
    put("kind", item.title.kind.name)
    put("title", item.title.title)
    put("poster", item.title.poster)
    put("backdrop", item.title.backdrop)
    put("year", item.title.year)
    put("runtime", item.title.runtime)
    put("overview", item.title.overview)
    put("genres", JSONArray(item.title.genres))
    put("logo", item.title.logo)
    item.title.rating?.let { put("rating", it) }
    put("certification", item.title.certification)
    put("adult", item.title.explicitlyAdult)
    put("cast", JSONArray(item.title.cast))
    put("directors", JSONArray(item.title.directors))
    put("writers", JSONArray(item.title.writers))
    put("status", item.title.status)
    put("state", item.state.name)
    put("requested", item.requestedAt)
    put("message", item.message)
    put("extension", item.fileExtension)
    if (item.coveredEpisodes.isNotEmpty()) put("covered_episodes", JSONArray(item.coveredEpisodes))
    item.segmentLabel?.let { put("segment_label", it) }
    item.segmentThumbnail?.let { put("segment_thumb", it) }
    item.sourceKey?.let { put("source_key", it) }
    if (item.state == MovieDownloadState.COMPLETE) {
        put("size", item.progress?.total)
    } else if (item.progress != null && item.progress.bytes > 0L) {
        put("partial_bytes", item.progress.bytes)
        put("partial_total", item.progress.total)
    }
    item.episode?.let { episode ->
        put("episode", JSONObject().apply {
            put("name", episode.title)
            put("season", episode.season)
            put("number", episode.episode)
            put("thumbnail", episode.thumbnail)
            put("overview", episode.overview)
            episode.rating?.let { put("rating", it) }
        })
    }
}

private fun readIndex(raw: String): List<MovieDownload> {
    val data = JSONArray(raw)
    return (0 until data.length()).mapNotNull { index ->
        val row = data.optJSONObject(index) ?: return@mapNotNull null
        val id = row.optString("imdb").takeIf(imdbIdPattern::matches) ?: return@mapNotNull null
        val kind = MovieKind.entries.firstOrNull { it.name == row.optString("kind") } ?: return@mapNotNull null
        val episode = row.optJSONObject("episode")?.let { stored ->
            val season = stored.optInt("season", -1)
            val number = stored.optInt("number", -1)
            if (season < 0 || number <= 0) return@mapNotNull null
            MovieEpisode(
                id = "$id:$season:$number",
                title = stored.optString("name", "Episode $number"),
                season = season,
                episode = number,
                thumbnail = stored.optString("thumbnail").takeIf { !stored.isNull("thumbnail") && it.isNotBlank() },
                overview = stored.optString("overview").takeIf { !stored.isNull("overview") && it.isNotBlank() },
                rating = stored.optDouble("rating", Double.NaN).takeIf { !it.isNaN() && it > 0.0 },
            )
        }
        if ((kind == MovieKind.SERIES) != (episode != null)) return@mapNotNull null
        val state = MovieDownloadState.entries.firstOrNull { it.name == row.optString("state") } ?: return@mapNotNull null
        val size = row.optLong("size")
        val partialBytes = row.optLong("partial_bytes")
        val partialTotal = row.optLong("partial_total")
        val restoredProgress = when {
            state == MovieDownloadState.COMPLETE && size > 0L -> MovieDownloadProgress(size, size)
            partialBytes > 0L -> MovieDownloadProgress(partialBytes, partialTotal)
            else -> null
        }
        val coveredEpisodes = row.optJSONArray("covered_episodes")?.let { arr ->
            (0 until arr.length()).mapNotNull { i -> arr.optInt(i, -1).takeIf { it > 0 } }.distinct()
        }.orEmpty()
        fun JSONObject.optText(k: String) = optString(k).takeIf { !isNull(k) && it.isNotBlank() }
        fun JSONObject.optStrList(k: String): List<String> {
            val arr = optJSONArray(k) ?: return emptyList()
            return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
        }
        MovieDownload(
            MovieTitle(
                kind = kind,
                imdbId = id,
                title = row.optString("title", id),
                poster = row.optText("poster"),
                backdrop = row.optText("backdrop"),
                year = row.optText("year"),
                runtime = row.optText("runtime"),
                overview = row.optText("overview"),
                genres = row.optStrList("genres"),
                logo = row.optText("logo"),
                rating = row.optDouble("rating", Double.NaN).takeIf { !it.isNaN() && it > 0.0 },
                certification = row.optText("certification"),
                explicitlyAdult = row.optBoolean("adult"),
                cast = row.optStrList("cast"),
                directors = row.optStrList("directors"),
                writers = row.optStrList("writers"),
                status = row.optText("status"),
            ),
            episode, state, row.optLong("requested"), row.optText("message"), row.optText("extension"),
            restoredProgress,
            coveredEpisodes = coveredEpisodes,
            segmentLabel = row.optText("segment_label"),
            segmentThumbnail = row.optText("segment_thumb"),
            sourceKey = row.optText("source_key"),
        )
    }.distinctBy(MovieDownload::key)
}
