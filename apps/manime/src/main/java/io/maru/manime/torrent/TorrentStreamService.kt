package io.maru.manime.torrent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.maru.manime.AnimeMedia
import io.maru.manime.MAnimePrefs
import io.maru.manime.NanamiDiagnostics
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.extensions.CrunchyrollStreamEngine
import io.maru.manime.extensions.StreamLink
import io.maru.manime.extensions.StremioAddonClient
import io.maru.manime.extensions.SubtitleTrack
import io.maru.manime.isExplicitAdultAnime
import io.maru.manime.readResponse
import io.maru.manime.tv.computeTvStreamCacheLimitBytes
import io.maru.manime.tv.enforceStreamCacheBudget
import io.maru.manime.tv.isAndroidTv
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Semaphore
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.libtorrent4j.Priority
import org.libtorrent4j.AddTorrentParams
import org.libtorrent4j.ErrorCode
import org.libtorrent4j.SessionHandle
import org.libtorrent4j.SessionManager
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.error_code
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.net.ServerSocket
import java.net.Socket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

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
        arr.put(JSONObject().apply {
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
        })
    }
    return arr.toString()
}

internal fun decodeOfflineCandidates(rawJson: String?): List<OfflineDownloadCandidate> {
    if (rawJson.isNullOrBlank()) return emptyList()
    return try {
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
    } catch (_: Exception) {
        emptyList()
    }
}

internal enum class DownloadNetworkPolicyResult {
    ALLOWED,
    NO_NETWORK,
    CELLULAR_BLOCKED
}

private class OfflineDownloadException(message: String) : Exception(message)
private class OfflineStorageException(message: String) : Exception(message)
private class OfflineWaitException(val waitState: OfflineDownloadState, val statusMessage: String) : Exception(statusMessage)

class TorrentStreamService : Service() {

    companion object {
        const val ACTION_START_STREAM = "io.maru.manime.action.START_STREAM"
        const val ACTION_DOWNLOAD_OFFLINE = "io.maru.manime.action.DOWNLOAD_OFFLINE"
        const val ACTION_DOWNLOAD_OFFLINE_BATCH = "io.maru.manime.action.DOWNLOAD_OFFLINE_BATCH"
        const val ACTION_SERVE_OFFLINE_CAST = "io.maru.manime.action.SERVE_OFFLINE_CAST"
        private const val ACTION_GENERATE_DIAGNOSTICS = "io.maru.manime.action.GENERATE_DIAGNOSTICS"
        private const val ACTION_CANCEL_DIAGNOSTICS = "io.maru.manime.action.CANCEL_DIAGNOSTICS"
        const val EXTRA_OFFLINE_FILE_PATH = "extra_offline_file_path"

        const val EXTRA_MAGNET = "extra_magnet"
        private const val EXTRA_REQUEST_ID = "extra_request_id"
        const val EXTRA_FILE_IDX = "extra_file_idx"
        const val EXTRA_MEDIA_ID = "extra_media_id"
        const val EXTRA_ANIME_TITLE = "extra_anime_title"
        const val EXTRA_EPISODE_NUM = "extra_episode_num"
        const val EXTRA_EPISODE_TITLE = "extra_episode_title"
        const val EXTRA_COVER_URL = "extra_cover_url"
        const val EXTRA_THUMB_URL = "extra_thumb_url"
        const val EXTRA_AUDIO_TYPE = "extra_audio_type"
        const val EXTRA_QUALITY = "extra_quality"
        const val EXTRA_CANDIDATES_JSON = "extra_candidates_json"
        private const val EXTRA_IS_ADULT_CONTENT = "extra_is_adult_content"

        const val NOTIFICATION_ID = 9002
        const val CHANNEL_ID = "nanami_anime_stream_channel"

        private val _streamStatus = MutableStateFlow(ActiveStreamStatus())
        val streamStatus: StateFlow<ActiveStreamStatus> = _streamStatus.asStateFlow()

        private val _diagnosticState = MutableStateFlow(NanamiDiagnostics.State())
        internal val diagnosticState = _diagnosticState.asStateFlow()

        internal fun generateLogDump(context: Context) {
            val previous = _diagnosticState.value
            if (previous.isRunning) return
            val started = previous.copy(isRunning = true, progress = null, status = null)
            if (!_diagnosticState.compareAndSet(previous, started)) return
            val intent = Intent(context, TorrentStreamService::class.java).setAction(ACTION_GENERATE_DIAGNOSTICS)
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (e: Exception) {
                Log.w("TorrentStreamService", "Could not start log generation", e)
                _diagnosticState.compareAndSet(
                    started, previous.copy(status = "Couldn't start the diagnostic checks. Try again.")
                )
            }
        }

        internal fun cancelLogDump(context: Context) {
            if (_diagnosticState.value.isRunning) {
                val intent = Intent(context, TorrentStreamService::class.java).setAction(ACTION_CANCEL_DIAGNOSTICS)
                try {
                    context.startService(intent)
                } catch (e: IllegalStateException) {
                    Log.w("TorrentStreamService", "Could not cancel log generation", e)
                }
            }
        }

        private val _offlineCastUrl = MutableStateFlow<String?>(null)
        val offlineCastUrl: StateFlow<String?> = _offlineCastUrl.asStateFlow()

        fun findLanIpv4Address(): String? {
            return try {
                val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
                interfaces
                    .filter { it.isUp && !it.isLoopback && !it.name.startsWith("tun") && !it.name.startsWith("rmnet") }
                    .flatMap { it.inetAddresses.toList() }
                    .filterIsInstance<Inet4Address>()
                    .firstOrNull { it.isSiteLocalAddress }
                    ?.hostAddress
            } catch (_: Exception) {
                null
            }
        }

        fun startOfflineCastServer(context: Context, file: File) {
            _offlineCastUrl.value = null
            val intent = Intent(context, TorrentStreamService::class.java).apply {
                action = ACTION_SERVE_OFFLINE_CAST
                putExtra(EXTRA_OFFLINE_FILE_PATH, file.absolutePath)
            }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            }
        }

        val offlineEpisodes = OfflineVault.episodes
        private val offlineJobs = ConcurrentHashMap<Pair<Int, Int>, Job>()
        private val seedingJobs = ConcurrentHashMap<Pair<Int, Int>, Job>()
        private val userPausedKeys = ConcurrentHashMap.newKeySet<Pair<Int, Int>>()
        private val pendingCandidatesByKey = ConcurrentHashMap<Pair<Int, Int>, String>()
        private val savedBatchRequestsByKey = ConcurrentHashMap<Pair<Int, Int>, OfflineBatchRequest>()
        // Accessed under OfflineVault.lock to preserve request order across service jobs.
        private var offlineDownloadTail = CompletableDeferred(Unit)
        private val wifiSeedSemaphore = Semaphore(2)
        @Volatile
        private var networkWatcherRegistered = false
        private val networkResumeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        @Volatile
        private var resumeDebounceJob: Job? = null

        fun isWifiOrEthernetActive(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
                val network = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            } catch (_: Exception) {
                false
            }
        }

        fun isCellularNetworkActive(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
                val network = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                val onWifiOrEthernet = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                !onWifiOrEthernet && caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            } catch (_: Exception) {
                false
            }
        }

        fun hasActiveInternetConnection(context: Context): Boolean {
            return try {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
                val network = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(network) ?: return false
                val hasInternet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                if (!hasInternet) return false
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                } else true
            } catch (_: Exception) {
                false
            }
        }

        internal fun checkNetworkPolicy(context: Context, allowCellular: Boolean): DownloadNetworkPolicyResult {
            if (!hasActiveInternetConnection(context)) return DownloadNetworkPolicyResult.NO_NETWORK
            if (!allowCellular && isCellularNetworkActive(context)) return DownloadNetworkPolicyResult.CELLULAR_BLOCKED
            return DownloadNetworkPolicyResult.ALLOWED
        }

        fun canDownloadWithNetworkPolicy(context: Context, allowCellular: Boolean): Boolean =
            checkNetworkPolicy(context, allowCellular) == DownloadNetworkPolicyResult.ALLOWED

        /**
         * Registers a lightweight app-level NetworkCallback so queued/waiting downloads
         * automatically resume the moment Wi-Fi or valid internet connectivity returns.
         */
        fun ensureNetworkWatcher(context: Context) {
            if (networkWatcherRegistered || isAndroidTv(context)) return
            val appCtx = context.applicationContext
            val cm = appCtx.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            synchronized(this) {
                if (networkWatcherRegistered) return
                val request = NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build()
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onAvailable(network: Network) {
                        scheduleResumeWaitingDownloads(appCtx)
                    }

                    override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                        if (networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                            scheduleResumeWaitingDownloads(appCtx)
                        }
                    }
                }
                runCatching {
                    cm.registerNetworkCallback(request, callback)
                    networkWatcherRegistered = true
                }.onFailure { err ->
                    Log.w("TorrentStreamService", "Could not register download network watcher", err)
                }
            }
        }

        private fun scheduleResumeWaitingDownloads(appCtx: Context) {
            resumeDebounceJob?.cancel()
            resumeDebounceJob = networkResumeScope.launch {
                delay(1_200L)
                resumeWaitingDownloads(appCtx)
            }
        }

        fun onNetworkPolicyChanged(context: Context) {
            val appCtx = context.applicationContext
            ensureNetworkWatcher(appCtx)
            networkResumeScope.launch {
                resumeWaitingDownloads(appCtx)
            }
        }

        fun resumeWaitingDownloads(context: Context) {
            if (isAndroidTv(context)) return
            val appCtx = context.applicationContext
            networkResumeScope.launch {
                val allowCellular = runCatching { MAnimePrefs(appCtx).allowCellularDownload.first() }.getOrDefault(false)
                if (checkNetworkPolicy(appCtx, allowCellular) != DownloadNetworkPolicyResult.ALLOWED) return@launch
                val waiting = synchronized(OfflineVault.lock) {
                    OfflineVault.load(appCtx).filter { entry ->
                        !entry.isCompleted &&
                            (entry.state == OfflineDownloadState.WAITING_FOR_NETWORK ||
                                entry.state == OfflineDownloadState.WAITING_FOR_WIFI) &&
                            offlineJobs[entry.mediaId to entry.episodeNumber]?.isActive != true
                    }
                }
                for (entry in waiting) {
                    resumeOfflineDownload(appCtx, entry)
                }
            }
        }

        fun pauseOfflineDownload(context: Context, mediaId: Int, episodeNum: Int) {
            val appCtx = context.applicationContext
            val key = mediaId to episodeNum
            synchronized(OfflineVault.lock) {
                userPausedKeys.add(key)
                pendingBatchQueue.removeIf { it.anime.mediaId == mediaId && it.episodeNum == episodeNum }
                offlineJobs[key]?.cancel()
                val existing = OfflineVault.load(appCtx).firstOrNull {
                    it.mediaId == mediaId && it.episodeNumber == episodeNum && !it.isCompleted
                }
                if (existing != null) {
                    OfflineVault.update(
                        appCtx,
                        existing.copy(
                            state = OfflineDownloadState.PAUSED,
                            failure = null,
                            downloadSpeedKbps = 0,
                            connectedPeers = 0,
                            statusText = "Paused • Tap Resume"
                        ),
                        forcePersistQueue = true
                    )
                }
            }
        }

        fun resumeOfflineDownload(context: Context, entry: OfflineEpisodeEntry): Boolean {
            if (isAndroidTv(context) || entry.isCompleted) return false
            val appCtx = context.applicationContext
            val key = entry.mediaId to entry.episodeNumber
            userPausedKeys.remove(key)
            ensureNetworkWatcher(appCtx)

            val savedBatch = savedBatchRequestsByKey[key]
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
            if (savedBatch != null) {
                return enqueueOfflineBatch(appCtx, listOf(savedBatch)) > 0
            }
            // Fallback: reconstruct a batch request from saved OfflineVault series metadata so process-restarted items still resume!
            val snap = OfflineVault.getSeriesMetadata(appCtx, entry.mediaId)
            if (snap != null) {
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
            return false
        }

        fun retryAllFailedDownloads(context: Context): Int {
            val appCtx = context.applicationContext
            val targets = synchronized(OfflineVault.lock) {
                OfflineVault.load(appCtx).filter {
                    !it.isCompleted && (it.state == OfflineDownloadState.FAILED || it.state.isWaitingOrPaused)
                }
            }
            var resumed = 0
            for (entry in targets) {
                if (resumeOfflineDownload(appCtx, entry)) resumed++
            }
            return resumed
        }

        suspend fun loadOfflineVault(context: Context) = withContext(Dispatchers.IO) {
            val appCtx = context.applicationContext
            ensureNetworkWatcher(appCtx)
            val loaded = OfflineVault.load(appCtx)
            if (loaded.any { !it.isCompleted && (it.state == OfflineDownloadState.WAITING_FOR_NETWORK || it.state == OfflineDownloadState.WAITING_FOR_WIFI) }) {
                scheduleResumeWaitingDownloads(appCtx)
            }
            loaded
        }

        internal suspend fun applyOfflineAdultRatings(context: Context, ratings: Map<Int, Boolean>) =
            withContext(Dispatchers.IO) { OfflineVault.applyAdultRatings(context, ratings) }

        suspend fun getCompletedOfflineEpisode(context: Context, mediaId: Int, episodeNum: Int) =
            withContext(Dispatchers.IO) { OfflineVault.getCompleted(context, mediaId, episodeNum) }

        suspend fun deleteOfflineEpisode(context: Context, mediaId: Int, episodeNum: Int): Boolean =
            withContext(Dispatchers.IO) {
                synchronized(OfflineVault.lock) {
                    val key = mediaId to episodeNum
                    userPausedKeys.remove(key)
                    pendingCandidatesByKey.remove(key)
                    savedBatchRequestsByKey.remove(key)
                    pendingBatchQueue.removeIf { it.anime.mediaId == mediaId && it.episodeNum == episodeNum }
                    offlineJobs[key]?.cancel()
                    seedingJobs.remove(key)?.cancel()
                    OfflineVault.delete(context, mediaId, episodeNum)
                }
            }

        suspend fun deleteOfflineSeries(context: Context, mediaId: Int): Int =
            withContext(Dispatchers.IO) {
                synchronized(OfflineVault.lock) {
                    userPausedKeys.removeIf { it.first == mediaId }
                    pendingCandidatesByKey.keys.removeIf { it.first == mediaId }
                    savedBatchRequestsByKey.keys.removeIf { it.first == mediaId }
                    pendingBatchQueue.removeIf { it.anime.mediaId == mediaId }
                    offlineJobs.keys.filter { it.first == mediaId }.forEach { key ->
                        offlineJobs[key]?.cancel()
                    }
                    seedingJobs.keys.filter { it.first == mediaId }.forEach { key ->
                        seedingJobs.remove(key)?.cancel()
                    }
                    OfflineVault.deleteSeries(context, mediaId)
                }
            }

        fun startStream(
            context: Context,
            magnetUri: String,
            fileIdx: Int? = null,
            animeTitle: String = "Anime",
            episodeNum: Int = 1
        ): String {
            val requestId = UUID.randomUUID().toString()
            _streamStatus.value = ActiveStreamStatus(
                requestId = requestId,
                isReady = false,
                isBuffering = true,
                statusMessage = "Connecting to Episode $episodeNum...",
                progressPercent = 0
            )
            val intent = Intent(context, TorrentStreamService::class.java).apply {
                action = ACTION_START_STREAM
                putExtra(EXTRA_REQUEST_ID, requestId)
                putExtra(EXTRA_MAGNET, magnetUri)
                putExtra(EXTRA_FILE_IDX, fileIdx ?: -1)
                putExtra(EXTRA_ANIME_TITLE, animeTitle)
                putExtra(EXTRA_EPISODE_NUM, episodeNum)
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.startForegroundService(intent)
                } else {
                    context.startService(intent)
                }
            } catch (e: Exception) {
                Log.w("TorrentStreamService", "Could not start playback service", e)
                _streamStatus.update { current ->
                    if (current.requestId != requestId) current else ActiveStreamStatus(
                        requestId = requestId, phase = "service_start",
                        error = "Couldn't start the torrent engine. Try reopening the player.",
                        statusMessage = "Playback failed"
                    )
                }
            }
            return requestId
        }

        private val pendingBatchQueue = ConcurrentLinkedQueue<OfflineBatchRequest>()

        fun enqueueOfflineBatch(
            context: Context,
            requests: List<OfflineBatchRequest>
        ): Int {
            if (isAndroidTv(context) || requests.isEmpty()) return 0
            val appCtx = context.applicationContext
            ensureNetworkWatcher(appCtx)
            val queued = mutableListOf<OfflineBatchRequest>()
            synchronized(OfflineVault.lock) {
                OfflineVault.load(appCtx)
                for (req in requests) {
                    val key = req.anime.mediaId to req.episodeNum
                    userPausedKeys.remove(key)
                    savedBatchRequestsByKey[key] = req
                    if (offlineJobs[key]?.isActive == true) continue
                    if (OfflineVault.getCompleted(appCtx, req.anime.mediaId, req.episodeNum) != null) continue
                    val alreadyQueued = pendingBatchQueue.any {
                        it.anime.mediaId == req.anime.mediaId && it.episodeNum == req.episodeNum
                    }
                    if (alreadyQueued) continue
                    val prev = OfflineVault.episodes.value.firstOrNull {
                        it.mediaId == req.anime.mediaId && it.episodeNumber == req.episodeNum && !it.isCompleted
                    }
                    val finalFile = OfflineVault.episodeFile(appCtx, req.anime.mediaId, req.episodeNum)
                    val isExplicitAdult = isExplicitAdultAnime(req.anime.isAdult, req.anime.genres)
                    OfflineVault.update(
                        appCtx,
                        OfflineEpisodeEntry(
                            mediaId = req.anime.mediaId,
                            animeTitle = req.anime.title,
                            episodeNumber = req.episodeNum,
                            episodeTitle = req.episodeTitle,
                            coverUrl = req.anime.coverUrl,
                            thumbnailUrl = req.thumbnailUrl ?: req.anime.bannerUrl ?: req.anime.coverUrl,
                            audioType = req.preferredAudio,
                            quality = req.preferredQuality,
                            vaultFilePath = finalFile.absolutePath,
                            sizeBytes = prev?.sizeBytes ?: 0L,
                            downloadedBytes = prev?.downloadedBytes ?: 0L,
                            progressPercent = prev?.progressPercent ?: 0,
                            isCompleted = false,
                            addedAt = prev?.addedAt ?: System.currentTimeMillis(),
                            statusText = "Queued for download…",
                            retryCandidatesJson = prev?.retryCandidatesJson,
                            isAdultContent = isExplicitAdult.takeIf { req.anime.hasKnownAdultRating },
                            state = OfflineDownloadState.QUEUED
                        ),
                        forcePersistQueue = true
                    )
                    pendingBatchQueue.add(req)
                    queued.add(req)
                }
            }
            if (queued.isEmpty()) return 0

            val intent = Intent(appCtx, TorrentStreamService::class.java).apply {
                action = ACTION_DOWNLOAD_OFFLINE_BATCH
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (e: Exception) {
                Log.w("TorrentStreamService", "Could not start batch offline download service", e)
                synchronized(OfflineVault.lock) {
                    queued.forEach { req ->
                        pendingBatchQueue.remove(req)
                        val existing = OfflineVault.episodes.value.firstOrNull {
                            it.mediaId == req.anime.mediaId && it.episodeNumber == req.episodeNum && !it.isCompleted
                        }
                        if (existing != null) {
                            OfflineVault.update(
                                appCtx,
                                existing.copy(
                                    failure = "Background download service was blocked. Open the app and tap Retry.",
                                    statusText = null
                                )
                            )
                        }
                    }
                }
                return 0
            }
            return queued.size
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
            if (isAndroidTv(context)) return
            val appCtx = context.applicationContext
            ensureNetworkWatcher(appCtx)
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
            val encodedCandidates = encodeOfflineCandidates(effectiveCandidates)
            val primary = effectiveCandidates.first()
            pendingCandidatesByKey[key] = encodedCandidates

            // Immediately publish QUEUED entry so UI responds on the very first frame (no flash back to "Download")
            synchronized(OfflineVault.lock) {
                OfflineVault.load(appCtx)
                val prev = OfflineVault.episodes.value.firstOrNull {
                    it.mediaId == mediaId && it.episodeNumber == episodeNum && !it.isCompleted
                }
                val finalFile = OfflineVault.episodeFile(appCtx, mediaId, episodeNum)
                OfflineVault.update(
                    appCtx,
                    OfflineEpisodeEntry(
                        mediaId = mediaId,
                        animeTitle = animeTitle,
                        episodeNumber = episodeNum,
                        episodeTitle = episodeTitle,
                        coverUrl = coverUrl,
                        thumbnailUrl = thumbnailUrl,
                        audioType = primary.audioType,
                        quality = primary.quality,
                        vaultFilePath = finalFile.absolutePath,
                        sizeBytes = prev?.sizeBytes ?: 0L,
                        downloadedBytes = prev?.downloadedBytes ?: 0L,
                        progressPercent = prev?.progressPercent ?: 0,
                        isCompleted = false,
                        addedAt = prev?.addedAt ?: System.currentTimeMillis(),
                        failure = null,
                        statusText = "Queued for download…",
                        retryCandidatesJson = encodedCandidates,
                        isAdultContent = isAdultContent,
                        state = OfflineDownloadState.QUEUED
                    ),
                    forcePersistQueue = true
                )
            }

            val intent = Intent(appCtx, TorrentStreamService::class.java).apply {
                action = ACTION_DOWNLOAD_OFFLINE
                putExtra(EXTRA_MAGNET, primary.url)
                putExtra(EXTRA_FILE_IDX, primary.fileIdx ?: -1)
                putExtra(EXTRA_MEDIA_ID, mediaId)
                putExtra(EXTRA_ANIME_TITLE, animeTitle)
                putExtra(EXTRA_EPISODE_NUM, episodeNum)
                putExtra(EXTRA_EPISODE_TITLE, episodeTitle)
                putExtra(EXTRA_COVER_URL, coverUrl ?: "")
                putExtra(EXTRA_THUMB_URL, thumbnailUrl ?: "")
                putExtra(EXTRA_AUDIO_TYPE, primary.audioType)
                putExtra(EXTRA_QUALITY, primary.quality)
                isAdultContent?.let { putExtra(EXTRA_IS_ADULT_CONTENT, it) }
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
            } catch (e: Exception) {
                Log.w("TorrentStreamService", "Could not start offline download service", e)
                val finalFile = OfflineVault.episodeFile(appCtx, mediaId, episodeNum)
                OfflineVault.update(
                    appCtx,
                    OfflineEpisodeEntry(
                        mediaId = mediaId,
                        animeTitle = animeTitle,
                        episodeNumber = episodeNum,
                        episodeTitle = episodeTitle,
                        coverUrl = coverUrl,
                        thumbnailUrl = thumbnailUrl,
                        audioType = primary.audioType,
                        quality = primary.quality,
                        vaultFilePath = finalFile.absolutePath,
                        sizeBytes = 0,
                        downloadedBytes = 0,
                        progressPercent = 0,
                        isCompleted = false,
                        addedAt = System.currentTimeMillis(),
                        failure = "Background download service was blocked. Open the app and tap Retry.",
                        retryCandidatesJson = encodedCandidates,
                        isAdultContent = isAdultContent,
                        state = OfflineDownloadState.FAILED
                    ),
                    forcePersistQueue = true
                )
            }
        }

        fun retryOfflineDownload(context: Context, entry: OfflineEpisodeEntry): Boolean =
            resumeOfflineDownload(context, entry)

        fun stopStream(requestId: String) {
            _streamStatus.update { current ->
                if (current.requestId == requestId) ActiveStreamStatus() else current
            }
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private val downloadHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
    private val socketLock = Any()
    private var serverSocket: ServerSocket? = null
    private val clientSockets = ConcurrentHashMap.newKeySet<Socket>()
    private var streamJob: Job? = null
    private var streamRequestId: String? = null
    private var diagnosticJob: Job? = null
    private var latestStartId = 0
    private data class StreamSession(
        val id: String, val file: File, val size: Long, val handle: TorrentHandle,
        val fileOffset: Long, val pieceLength: Int, val pieceCount: Int,
        val demand: PieceDemand = PieceDemand()
    )
    private val activeSession = AtomicReference<StreamSession?>()
    private val activeOfflineCast = AtomicReference<Pair<String, File>?>()

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        startForeground(NOTIFICATION_ID, buildNotification("Nanami Anime Playback Engine"))
        ensureNetworkWatcher(applicationContext)
        serviceScope.launch {
            OfflineVault.load(applicationContext)
            OfflineVault.sweepOrphanedTempDirs(applicationContext, offlineJobs.keys.toSet())
        }
        serviceScope.launch(Dispatchers.Main.immediate) {
            streamStatus.collect { status ->
                if (streamRequestId != null && streamRequestId != status.requestId) {
                    streamRequestId = null
                    streamJob?.cancel()
                    activeSession.set(null)
                    closeClientSockets()
                    stopIfIdle()
                }
            }
        }
    }

    private fun stopIfIdle() {
        val status = _streamStatus.value
        val noDownloads = offlineJobs.values.none { !it.isCompleted } && pendingBatchQueue.isEmpty()
        val noSeeds = seedingJobs.values.none { !it.isCompleted }
        val noCast = activeOfflineCast.get() == null
        if ((status.requestId == null || status.error != null) && noDownloads && noSeeds && noCast &&
            !_diagnosticState.value.isRunning
        ) {
            stopSelfResult(latestStartId)
        }
    }

    private fun closeClientSockets() {
        clientSockets.forEach { socket -> runCatching { socket.close() } }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        when (intent?.action) {
            ACTION_GENERATE_DIAGNOSTICS -> launchDiagnostics()
            ACTION_CANCEL_DIAGNOSTICS -> {
                diagnosticJob?.cancel()
                if (activeOfflineCast.get() == null) stopIfIdle()
            }
            ACTION_START_STREAM -> {
                val magnet = intent.getStringExtra(EXTRA_MAGNET)
                val fileIdx = intent.getIntExtra(EXTRA_FILE_IDX, -1).takeIf { it >= 0 }
                val epNum = intent.getIntExtra(EXTRA_EPISODE_NUM, 1)
                val title = intent.getStringExtra(EXTRA_ANIME_TITLE) ?: "Anime"
                val requestId = intent.getStringExtra(EXTRA_REQUEST_ID)
                if (!magnet.isNullOrEmpty() && requestId != null && requestId == _streamStatus.value.requestId) {
                    // A queued intent must not revive a stream already replaced/stopped by the UI.
                    streamRequestId = requestId
                    launchLiveStream(magnet, fileIdx, title, epNum, requestId)
                } else {
                    stopIfIdle()
                }
            }
            ACTION_DOWNLOAD_OFFLINE -> {
                if (isAndroidTv(applicationContext)) {
                    stopIfIdle()
                    return START_NOT_STICKY
                }
                val magnet = intent.getStringExtra(EXTRA_MAGNET) ?: return START_NOT_STICKY
                val fileIdx = intent.getIntExtra(EXTRA_FILE_IDX, -1).takeIf { it >= 0 }
                val mediaId = intent.getIntExtra(EXTRA_MEDIA_ID, 0)
                val animeTitle = intent.getStringExtra(EXTRA_ANIME_TITLE) ?: "Anime"
                val epNum = intent.getIntExtra(EXTRA_EPISODE_NUM, 1)
                val epTitle = intent.getStringExtra(EXTRA_EPISODE_TITLE) ?: "Episode $epNum"
                val coverUrl = intent.getStringExtra(EXTRA_COVER_URL)?.takeIf { it.isNotBlank() }
                val thumbUrl = intent.getStringExtra(EXTRA_THUMB_URL)?.takeIf { it.isNotBlank() }
                val audioType = intent.getStringExtra(EXTRA_AUDIO_TYPE) ?: "SUB"
                val quality = intent.getStringExtra(EXTRA_QUALITY) ?: "1080p"
                val candidatesJson = pendingCandidatesByKey.remove(mediaId to epNum)
                    ?: intent.getStringExtra(EXTRA_CANDIDATES_JSON)
                val isAdultContent = if (intent.hasExtra(EXTRA_IS_ADULT_CONTENT)) {
                    intent.getBooleanExtra(EXTRA_IS_ADULT_CONTENT, false)
                } else null

                launchOfflineDownload(
                    magnetUri = magnet,
                    preferredFileIdx = fileIdx,
                    mediaId = mediaId,
                    animeTitle = animeTitle,
                    episodeNum = epNum,
                    episodeTitle = epTitle,
                    coverUrl = coverUrl,
                    thumbnailUrl = thumbUrl,
                    audioType = audioType,
                    quality = quality,
                    candidatesJson = candidatesJson,
                    isAdultContent = isAdultContent
                )
            }
            ACTION_DOWNLOAD_OFFLINE_BATCH -> {
                if (isAndroidTv(applicationContext)) {
                    pendingBatchQueue.clear()
                    stopIfIdle()
                    return START_NOT_STICKY
                }
                var startedAny = false
                while (true) {
                    val req = pendingBatchQueue.poll() ?: break
                    launchBatchOfflineDownload(req)
                    startedAny = true
                }
                if (!startedAny) stopIfIdle()
            }
            ACTION_SERVE_OFFLINE_CAST -> {
                val rawPath = intent.getStringExtra(EXTRA_OFFLINE_FILE_PATH)
                val file = rawPath?.let(::File)
                val vaultDir = OfflineVault.preparedDirectory(applicationContext)
                if (file != null && file.isFile && file.canonicalPath.startsWith(vaultDir.canonicalPath + File.separator)) {
                    serviceScope.launch {
                        runCatching {
                            val token = UUID.randomUUID().toString()
                            val port = localHttpServerPort()
                            activeOfflineCast.set(token to file)
                            val lanIp = findLanIpv4Address()
                            if (lanIp != null) {
                                _offlineCastUrl.value = "http://$lanIp:$port/$token/offline.mp4"
                            }
                        }
                    }
                } else {
                    stopIfIdle()
                }
            }
            else -> stopIfIdle()
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun launchDiagnostics() {
        if (diagnosticJob != null) return
        updateDiagnosticNotification(null)
        diagnosticJob = serviceScope.launch(Dispatchers.Main) {
            try {
                val report = NanamiDiagnostics.collect(applicationContext) { progress ->
                    _diagnosticState.update { it.copy(progress = progress) }
                    updateDiagnosticNotification(progress)
                }
                if (diagnosticJob != null) {
                    _diagnosticState.value = NanamiDiagnostics.State(report = report, status = "Log dump is ready.")
                }
            } catch (e: CancellationException) {
                if (diagnosticJob != null) finishDiagnostics("Diagnostic checks canceled.")
                throw e
            } catch (e: Exception) {
                Log.w("TorrentStreamService", "Could not generate diagnostics", e)
                if (diagnosticJob != null) finishDiagnostics("Couldn't generate the log dump. Try again.")
            } finally {
                if (diagnosticJob != null) {
                    diagnosticJob = null
                    if (activeOfflineCast.get() == null) stopIfIdle()
                }
            }
        }
    }

    private fun finishDiagnostics(status: String) {
        _diagnosticState.update { it.copy(isRunning = false, progress = null, status = status) }
    }

    private fun updateDiagnosticNotification(progress: NanamiDiagnostics.Progress?) {
        if (_streamStatus.value.requestId != null || activeOfflineCast.get() != null ||
            offlineJobs.values.any { !it.isCompleted }
        ) return
        if (progress == null) {
            updateNotification("Generating log dump", progressPercent = 0)
        } else {
            updateNotification(
                "Generating log dump • ${progress.completed}/${progress.total} checks",
                progressPercent = 100 * progress.completed / progress.total
            )
        }
    }

    private fun pickVideoFileIndex(tInfo: TorrentInfo, preferredIdx: Int?, episodeNum: Int): Int {
        val files = tInfo.files()
        val videos = (0 until files.numFiles()).filter { index ->
            videoExtension(files.fileName(index)) != null && files.fileSize(index) > 0
        }
        require(videos.isNotEmpty()) { "Torrent has no supported video files" }
        if (preferredIdx != null && preferredIdx in videos) return preferredIdx
        if (videos.size == 1) return videos.single()

        val namedEpisodes = videos.mapNotNull { index ->
            torrentEpisodeNumber(files.fileName(index))?.let { index to it }
        }
        return if (namedEpisodes.isEmpty()) {
            videos.maxBy { files.fileSize(it) }
        } else {
            requireNotNull(namedEpisodes.filter { it.second == episodeNum }.maxByOrNull { files.fileSize(it.first) }) {
                "Episode $episodeNum is missing from the torrent"
            }.first
        }
    }

    private fun videoExtension(fileName: String): String? =
        fileName.substringAfterLast('.', "").lowercase().takeIf { it in setOf("mkv", "mp4", "webm") }

    private fun applyDownloadLimit(session: SessionManager, limitKbps: Int) {
        session.downloadRateLimit((limitKbps.toLong().coerceAtLeast(0) * 1024L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
    }

    private fun addVideoDownload(session: SessionManager, tInfo: TorrentInfo, saveDir: File,
        magnetUri: String, targetIdx: Int): TorrentHandle {
        // download() queues async_add_torrent. Use the synchronous API on Dispatchers.IO,
        // with initial priorities so no asynchronous file-priority change can reset deadlines.
        val params = AddTorrentParams.parseMagnetUri(magnetUri).apply {
            setTorrentInfo(tInfo)
            setSavePath(saveDir.absolutePath)
            filePriorities(Array(tInfo.numFiles()) { if (it == targetIdx) Priority.DEFAULT else Priority.IGNORE })
            setFlags(getFlags().and_(TorrentFlags.PAUSED.inv()).and_(TorrentFlags.AUTO_MANAGED.inv())
                .and_(TorrentFlags.UPLOAD_MODE.inv()).and_(TorrentFlags.STOP_WHEN_READY.inv())
                .or_(TorrentFlags.SEQUENTIAL_DOWNLOAD))
        }
        val handle = addTorrent(session, params)
        handle.unsetFlags(TorrentFlags.AUTO_MANAGED.or_(TorrentFlags.UPLOAD_MODE).or_(TorrentFlags.STOP_WHEN_READY))
        handle.resume()
        return handle
    }

    private fun addTorrent(session: SessionManager, params: AddTorrentParams): TorrentHandle {
        check(session.isRunning) { "Session not running" }
        val error = ErrorCode(error_code())
        val handle = SessionHandle(session.swig()).addTorrent(params, error)
        check(!error.isError && handle.isValid) { "Native torrent add failed" }
        return handle
    }

    private fun addLiveTorrent(session: SessionManager, magnetUri: String, saveDir: File): TorrentHandle {
        val params = AddTorrentParams.parseMagnetUri(magnetUri).apply {
            setSavePath(saveDir.absolutePath)
            // Fetch metadata on this handle, and keep its peers when video download starts.
            setFlags(getFlags().and_(TorrentFlags.PAUSED.inv()).and_(TorrentFlags.AUTO_MANAGED.inv())
                .and_(TorrentFlags.STOP_WHEN_READY.inv())
                .or_(TorrentFlags.UPLOAD_MODE).or_(TorrentFlags.SEQUENTIAL_DOWNLOAD))
        }
        return addTorrent(session, params).also { it.resume() }
    }

    private suspend fun awaitMetadata(handle: TorrentHandle, timeoutMs: Long = 25_000L): TorrentInfo = withTimeout(timeoutMs) {
        var info: TorrentInfo? = null
        while (info == null) {
            check(!handle.status().errorCode().isError) { "Could not fetch torrent metadata" }
            info = handle.torrentFile()?.takeIf { it.isValid && it.numFiles() > 0 }
            if (info == null) delay(100)
        }
        info
    }

    private suspend fun selectLiveFile(handle: TorrentHandle, fileCount: Int, targetIdx: Int) {
        if (fileCount == 1) return
        val priorities = Array(fileCount) { if (it == targetIdx) Priority.DEFAULT else Priority.IGNORE }
        handle.prioritizeFiles(priorities)
        // File updates can reset piece priorities after returning. Wait before assigning deadlines.
        withTimeout(5_000L) {
            while (!handle.filePriorities().contentEquals(priorities)) {
                check(!handle.status().errorCode().isError) { "Could not set torrent file priorities" }
                delay(50)
            }
        }
    }

    private fun requestPieces(stream: StreamSession, offset: Long, lookAhead: Int) {
        val firstPiece = ((stream.fileOffset + offset) / stream.pieceLength).toInt()
        val lastPiece = ((stream.fileOffset + stream.size - 1) / stream.pieceLength).toInt()
        for (piece in firstPiece..minOf(lastPiece, firstPiece + lookAhead)) {
            if (stream.handle.havePiece(piece)) continue
            val delayMs = (piece - firstPiece) * 250
            stream.demand.request(piece, delayMs) {
                stream.handle.setPieceDeadline(piece, delayMs)
            }
        }
    }

    private fun hasFileRangeDownloaded(offset: Long, length: Long, stream: StreamSession): Boolean =
        verifiedFileRange(offset, length, stream.size, stream.fileOffset, stream.pieceLength, stream.pieceCount,
            stream.handle::havePiece)

    private fun updateStreamStatus(requestId: String, transform: (ActiveStreamStatus) -> ActiveStreamStatus) {
        _streamStatus.update { current ->
            if (current.requestId == requestId) transform(current) else current
        }
    }

    private fun launchLiveStream(
        magnetUri: String,
        preferredFileIdx: Int?,
        animeTitle: String,
        episodeNum: Int,
        requestId: String
    ) {
        // Each request owns its own native session and cache. Teardown of the old session can finish in parallel.
        streamJob?.cancel()
        activeSession.set(null)
        closeClientSockets()
        streamJob = serviceScope.launch {
            var nativeSession: SessionManager? = null
            var stream: StreamSession? = null
            var phase = "session_start"
            val playbackRoot = File(cacheDir, "live_stream_cache")
            if (isAndroidTv(applicationContext)) {
                enforceStreamCacheBudget(playbackRoot, computeTvStreamCacheLimitBytes(cacheDir) / 2L)
            }
            val saveDir = File(playbackRoot, requestId)
            val startedAt = SystemClock.elapsedRealtime()
            try {
                ensureActive()
                val session = SessionManager().also { nativeSession = it; it.start() }
                val prefs = MAnimePrefs(applicationContext)
                check(saveDir.mkdirs() || saveDir.isDirectory) { "Could not create streaming cache" }
                runCatching { File(saveDir, ".nomedia").createNewFile() }

                phase = "metadata"
                updateStreamStatus(requestId) { status ->
                    status.copy(phase = phase, statusMessage = "Loading Episode $episodeNum stream...", progressPercent = 5)
                }
                updateNotification("Playing $animeTitle • Ep $episodeNum")
                val handle = addLiveTorrent(session, magnetUri, saveDir)
                val tInfo = awaitMetadata(handle)
                val metadataAt = SystemClock.elapsedRealtime()
                ensureActive()

                phase = "episode_file"
                val targetIdx = pickVideoFileIndex(tInfo, preferredFileIdx, episodeNum)
                val files = tInfo.files()
                val targetRelPath = files.filePath(targetIdx)
                val expectedBytes = files.fileSize(targetIdx)
                val videoFile = File(saveDir, targetRelPath)
                require(videoFile.canonicalPath.startsWith(saveDir.canonicalPath + File.separator))
                require(tInfo.pieceLength() > 0 && tInfo.numPieces() > 0) { "Torrent has no valid pieces" }

                phase = "file_priorities"
                selectLiveFile(handle, tInfo.numFiles(), targetIdx)
                val serving = StreamSession(requestId, videoFile, expectedBytes, handle,
                    files.fileOffset(targetIdx), tInfo.pieceLength(), tInfo.numPieces())
                stream = serving
                requestPieces(serving, offset = 0, lookAhead = 0)
                applyDownloadLimit(session, prefs.torrentMaxSpeed.first())
                handle.unsetFlags(TorrentFlags.UPLOAD_MODE)

                phase = "prebuffer"
                val minPrebufferBytes = bytesInCurrentPiece(0, expectedBytes, serving.fileOffset, serving.pieceLength)
                withTimeout(35_000L) {
                    while (true) {
                        val status = handle.status()
                        check(!status.errorCode().isError) { "Native download error" }
                        if (hasFileRangeDownloaded(0L, minPrebufferBytes, serving) && videoFile.isFile &&
                            videoFile.length() >= minPrebufferBytes) break
                        val speedKbps = (status.downloadPayloadRate() / 1024).coerceAtLeast(0)
                        val peers = status.numPeers()
                        val pct = ((status.totalWantedDone().toDouble() / minPrebufferBytes) * 100).toInt().coerceIn(5, 99)
                        val speedLabel = if (speedKbps >= 1024) String.format("%.1f MB/s", speedKbps / 1024.0) else "$speedKbps KB/s"
                        updateStreamStatus(requestId) {
                            it.copy(phase = phase, progressPercent = pct, downloadSpeedKbps = speedKbps, connectedPeers = peers,
                                statusMessage = if (peers > 0) "Buffering Episode $episodeNum ($pct% • $speedLabel)"
                                    else "Connecting to Episode $episodeNum stream...")
                        }
                        delay(75)
                    }
                }

                ensureActive()
                phase = "http_start"
                val port = localHttpServerPort()
                phase = "serving"
                val ext = videoExtension(targetRelPath)
                val url = "http://127.0.0.1:$port/$requestId/stream.$ext"
                activeSession.updateAndGet { current ->
                    if (_streamStatus.value.requestId == requestId) serving else current
                }
                updateStreamStatus(requestId) {
                    it.copy(phase = phase, isReady = true, isBuffering = false,
                        statusMessage = "Ready", progressPercent = 100, streamUrl = url)
                }
                Log.d("TorrentStreamService", "Startup: metadata ${metadataAt - startedAt} ms, verified stream ${SystemClock.elapsedRealtime() - startedAt} ms")

                val rateJob = launch {
                    prefs.torrentMaxSpeed.collect { applyDownloadLimit(session, it) }
                }
                try {
                    while (isActive) {
                        val status = handle.status()
                        check(!status.errorCode().isError) { "Native download error" }
                        updateStreamStatus(requestId) {
                            it.copy(progressPercent = (status.progress() * 100).toInt().coerceIn(0, 100),
                                downloadSpeedKbps = (status.downloadPayloadRate() / 1024).coerceAtLeast(0),
                                connectedPeers = status.numPeers())
                        }
                        delay(1200)
                    }
                } finally {
                    withContext(NonCancellable) { rateJob.cancelAndJoin() }
                }
            } catch (e: TimeoutCancellationException) {
                ensureActive()
                updateStreamStatus(requestId) {
                    val reason = when (phase) {
                        "metadata" -> "Timed out waiting for torrent details from peers."
                        "file_priorities" -> "Timed out selecting the episode in this torrent."
                        else -> "Timed out waiting for enough data from this torrent to start playback."
                    }
                    it.copy(isReady = false, isBuffering = false, phase = phase, statusMessage = "Stream timed out",
                        error = reason)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (e !is Exception && e !is LinkageError) throw e
                ensureActive()
                Log.w("TorrentStreamService", "Playback engine failed in $phase", e)
                val reason = when {
                    e is LinkageError -> "The torrent engine couldn't load on this device."
                    phase == "episode_file" -> "Couldn't identify a playable episode file in this torrent."
                    else -> "Couldn't play this torrent."
                }
                updateStreamStatus(requestId) {
                    it.copy(isReady = false, isBuffering = false, streamUrl = null, phase = phase,
                        statusMessage = "Playback failed",
                        error = reason)
                }
            } finally {
                stream?.let { activeSession.compareAndSet(it, null) }
                runCatching { nativeSession?.pause() }
                runCatching { nativeSession?.stop() }
                saveDir.deleteRecursively()
                serviceScope.launch(Dispatchers.Main.immediate) { stopIfIdle() }
            }
        }
    }

    private fun launchBatchOfflineDownload(req: OfflineBatchRequest) {
        val isExplicitAdult = isExplicitAdultAnime(req.anime.isAdult, req.anime.genres)
        launchOfflineDownload(
            magnetUri = "",
            preferredFileIdx = null,
            mediaId = req.anime.mediaId,
            animeTitle = req.anime.title,
            episodeNum = req.episodeNum,
            episodeTitle = req.episodeTitle,
            coverUrl = req.anime.coverUrl,
            thumbnailUrl = req.thumbnailUrl ?: req.anime.bannerUrl ?: req.anime.coverUrl,
            audioType = req.preferredAudio,
            quality = req.preferredQuality,
            candidatesJson = null,
            isAdultContent = isExplicitAdult.takeIf { req.anime.hasKnownAdultRating },
            batchRequest = req
        )
    }

    private fun launchOfflineDownload(
        magnetUri: String,
        preferredFileIdx: Int?,
        mediaId: Int,
        animeTitle: String,
        episodeNum: Int,
        episodeTitle: String,
        coverUrl: String?,
        thumbnailUrl: String?,
        audioType: String,
        quality: String,
        candidatesJson: String? = null,
        isAdultContent: Boolean? = null,
        batchRequest: OfflineBatchRequest? = null
    ) {
        val key = mediaId to episodeNum
        val context = applicationContext
        val decoded = decodeOfflineCandidates(candidatesJson)
        val initialCandidates = decoded.ifEmpty {
            if (magnetUri.isBlank()) {
                emptyList()
            } else {
                listOf(
                    OfflineDownloadCandidate(
                        url = magnetUri,
                        isTorrent = magnetUri.startsWith("magnet:", ignoreCase = true),
                        fileIdx = preferredFileIdx,
                        audioType = audioType,
                        quality = quality
                    )
                )
            }
        }
        val persistedCandidatesJson = if (initialCandidates.isNotEmpty()) {
            encodeOfflineCandidates(initialCandidates)
        } else null

        synchronized(OfflineVault.lock) {
            if (offlineJobs[key]?.isActive == true) return
            val previousDownload = offlineDownloadTail
            val downloadFinished = CompletableDeferred<Unit>()
            offlineDownloadTail = downloadFinished
            val job = serviceScope.launch(start = CoroutineStart.LAZY) {
                if (OfflineVault.getCompleted(context, mediaId, episodeNum) != null) return@launch

                var session: SessionManager? = null
                val finalFile = OfflineVault.episodeFile(context, mediaId, episodeNum)
                val prevEntry = OfflineVault.episodes.value.firstOrNull {
                    it.mediaId == mediaId && it.episodeNumber == episodeNum && !it.isCompleted
                }
                var entry = OfflineEpisodeEntry(
                    mediaId = mediaId,
                    animeTitle = animeTitle,
                    episodeNumber = episodeNum,
                    episodeTitle = episodeTitle,
                    coverUrl = coverUrl,
                    thumbnailUrl = thumbnailUrl,
                    audioType = audioType,
                    quality = quality,
                    vaultFilePath = finalFile.absolutePath,
                    sizeBytes = prevEntry?.sizeBytes ?: 0L,
                    downloadedBytes = prevEntry?.downloadedBytes ?: 0L,
                    progressPercent = prevEntry?.progressPercent ?: 0,
                    isCompleted = false,
                    addedAt = prevEntry?.addedAt ?: System.currentTimeMillis(),
                    statusText = "Queued for download…",
                    retryCandidatesJson = persistedCandidatesJson ?: prevEntry?.retryCandidatesJson,
                    isAdultContent = isAdultContent,
                    state = OfflineDownloadState.QUEUED
                )

                fun publishEntry(next: OfflineEpisodeEntry, forcePersist: Boolean = false) {
                    synchronized(OfflineVault.lock) {
                        ensureActive()
                        OfflineVault.update(context, next, forcePersistQueue = forcePersist)
                        entry = next
                    }
                }

                suspend fun requireNetworkOrThrowWait(prefsStore: MAnimePrefs) {
                    when (checkNetworkPolicy(context, prefsStore.allowCellularDownload.first())) {
                        DownloadNetworkPolicyResult.ALLOWED -> Unit
                        DownloadNetworkPolicyResult.NO_NETWORK -> throw OfflineWaitException(
                            OfflineDownloadState.WAITING_FOR_NETWORK,
                            "Waiting for internet connection… (will resume automatically)"
                        )
                        DownloadNetworkPolicyResult.CELLULAR_BLOCKED -> throw OfflineWaitException(
                            OfflineDownloadState.WAITING_FOR_WIFI,
                            "Waiting for Wi-Fi… (or enable cellular downloads)"
                        )
                    }
                }

                fun commitFile(source: File, totalBytes: Long, candidate: OfflineDownloadCandidate): Boolean =
                    synchronized(OfflineVault.lock) {
                        ensureActive()
                        if (finalFile.exists() && !finalFile.delete()) return@synchronized false
                        if (!source.renameTo(finalFile)) return@synchronized false
                        try {
                            publishEntry(
                                entry.copy(
                                    audioType = candidate.audioType,
                                    quality = candidate.quality,
                                    verifiedAdultEpisode = candidate.verifiedAdultEpisode,
                                    sizeBytes = totalBytes,
                                    downloadedBytes = totalBytes,
                                    progressPercent = 100,
                                    isCompleted = true,
                                    failure = null,
                                    downloadSpeedKbps = 0,
                                    connectedPeers = 0,
                                    statusText = null,
                                    state = OfflineDownloadState.COMPLETE
                                ),
                                forcePersist = true
                            )
                        } catch (e: Exception) {
                            finalFile.delete()
                            throw e
                        }
                        true
                    }

                suspend fun finalizeStagingFile(stagingFile: File, totalBytes: Long, candidate: OfflineDownloadCandidate) {
                    if (!commitFile(stagingFile, totalBytes, candidate)) {
                        val destParent = finalFile.parentFile
                        if (destParent != null && destParent.usableSpace < totalBytes) {
                            throw OfflineStorageException("There is not enough storage to save this episode.")
                        }
                        val copy = File.createTempFile("episode_", ".tmp", destParent)
                        try {
                            stagingFile.copyTo(copy, overwrite = true)
                            check(copy.length() == totalBytes && commitFile(copy, totalBytes, candidate)) {
                                "Could not save the offline file"
                            }
                        } finally {
                            copy.delete()
                        }
                    }
                    OfflineVault.deleteStagingDirectory(context, mediaId, episodeNum)
                    val subsToSave = if (candidate.subtitles.isNotEmpty()) {
                        candidate.subtitles
                    } else {
                        runCatching {
                            CrunchyrollStreamEngine.fetchOpenSubtitles(
                                anilistId = mediaId,
                                animeTitle = animeTitle,
                                episodeNum = episodeNum
                            ).map { SubtitleTrack(url = it.url, language = it.langCode) }
                        }.getOrDefault(emptyList())
                    }
                    if (subsToSave.isNotEmpty()) {
                        runCatching { NanamiCastSubtitleHelper.saveDownloadedSubtitles(finalFile, subsToSave) }
                    }
                }

                try {
                    publishEntry(entry.copy(state = OfflineDownloadState.QUEUED, statusText = "Queued for download…"))
                    previousDownload.await()
                    ensureActive()
                    OfflineVault.preparedDirectory(context)
                    val prefsStore = MAnimePrefs(context)
                    requireNetworkOrThrowWait(prefsStore)

                    val candidates = if (initialCandidates.isNotEmpty()) {
                        initialCandidates
                    } else if (batchRequest != null) {
                        publishEntry(entry.copy(state = OfflineDownloadState.DOWNLOADING, statusText = "Finding download sources…"))
                        updateNotification("Finding sources: $animeTitle • Ep $episodeNum", progressPercent = 0)
                        val anime = batchRequest.anime
                        val isExplicitAdult = isExplicitAdultAnime(anime.isAdult, anime.genres)
                        val streams = try {
                            CrunchyrollStreamEngine.resolveRankedStreams(
                                anilistId = anime.mediaId,
                                animeTitle = anime.title,
                                episodeNum = episodeNum,
                                preferredAudio = batchRequest.preferredAudio,
                                preferredQuality = batchRequest.preferredQuality,
                                isMovie = anime.format == "MOVIE",
                                altTitles = anime.candidateTitlesForStream,
                                isStandalone = anime.isStandaloneFeature,
                                isAdult = anime.isAdult,
                                genres = anime.genres,
                                isMusicOrConcert = anime.isMusicOrConcert,
                                trailerYoutubeId = anime.trailerYoutubeId,
                                externalLinks = anime.externalLinks
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            requireNetworkOrThrowWait(prefsStore)
                            throw OfflineDownloadException("Couldn't find sources right now. Tap Retry.")
                        }
                        val resolved = selectDownloadCandidates(
                            streams = streams,
                            preferredAudio = batchRequest.preferredAudio,
                            requireVerifiedAdultEpisode = isExplicitAdult
                        )
                        if (resolved.isEmpty()) {
                            requireNetworkOrThrowWait(prefsStore)
                            val audioLabel = if (batchRequest.preferredAudio == "DUB") "English dub" else "playable"
                            throw OfflineDownloadException("No $audioLabel download source found right now. Tap Retry.")
                        }
                        val encoded = encodeOfflineCandidates(resolved)
                        val primary = resolved.first()
                        publishEntry(
                            entry.copy(
                                audioType = primary.audioType,
                                quality = primary.quality,
                                retryCandidatesJson = encoded,
                                state = OfflineDownloadState.DOWNLOADING,
                                statusText = "Connecting to source…"
                            ),
                            forcePersist = true
                        )
                        resolved
                    } else {
                        throw OfflineDownloadException("No downloadable source found right now. Tap Retry.")
                    }
                    publishEntry(entry.copy(state = OfflineDownloadState.DOWNLOADING, statusText = "Connecting to source…"))
                    updateNotification("Preparing download: $animeTitle • Ep $episodeNum", progressPercent = 0)
                    val speedLimitKbps = prefsStore.torrentMaxSpeed.first()

                    var lastFailureMessage = "Could not connect to any download source. Try again."
                    var succeeded = false
                    val stagingDir = OfflineVault.stagingDirectory(context, mediaId, episodeNum)

                    for ((index, candidate) in candidates.withIndex()) {
                        ensureActive()
                        requireNetworkOrThrowWait(prefsStore)
                        val hasMoreCandidates = index < candidates.lastIndex
                        val sourceTag = if (candidates.size > 1) " (source ${index + 1}/${candidates.size})" else ""
                        var wipeStagingOnCandidateFailure = false

                        try {
                            publishEntry(
                                entry.copy(
                                    audioType = candidate.audioType,
                                    quality = candidate.quality,
                                    downloadSpeedKbps = 0,
                                    connectedPeers = 0,
                                    failure = null,
                                    state = OfflineDownloadState.DOWNLOADING,
                                    statusText = if (entry.downloadedBytes > 0L) "Resuming$sourceTag…" else "Connecting$sourceTag…"
                                )
                            )

                            if (!candidate.isTorrent) {
                                val stagingFile = File(stagingDir, "direct_ep_${episodeNum}_src_${index}.nanami.part")
                                val existingLen = if (stagingFile.isFile) stagingFile.length().coerceAtLeast(0L) else 0L
                                val reqBuilder = Request.Builder()
                                    .url(candidate.url)
                                    .header("User-Agent", StremioAddonClient.BROWSER_UA)
                                if (existingLen > 0L) {
                                    reqBuilder.header("Range", "bytes=$existingLen-")
                                }
                                for ((hk, hv) in candidate.headers) reqBuilder.header(hk, hv)

                                val call = downloadHttpClient.newCall(reqBuilder.build())
                                val cancelHandle = coroutineContext.job.invokeOnCompletion {
                                    if (it is CancellationException) call.cancel()
                                }
                                try {
                                    call.execute().use { response ->
                                        if (response.code == 416 && existingLen > 0L) {
                                            // Partial file already past server range -> reset and retry cleanly next pass
                                            stagingFile.delete()
                                            throw OfflineDownloadException("Restarting partial transfer…")
                                        }
                                        if (!response.isSuccessful) {
                                            throw OfflineDownloadException("Direct source returned HTTP ${response.code}.")
                                        }
                                        val contentType = response.header("Content-Type").orEmpty().lowercase()
                                        if (contentType.contains("text/html") || contentType.contains("application/json")) {
                                            throw OfflineDownloadException("Direct source did not return a video file.")
                                        }
                                        val body = response.body ?: throw OfflineDownloadException("Direct source was empty.")
                                        val isResumed = response.code == 206 && existingLen > 0L
                                        val bodyLen = body.contentLength().takeIf { it > 0L } ?: 0L
                                        val contentRangeTotal = response.header("Content-Range")
                                            ?.substringAfter('/', "")
                                            ?.trim()
                                            ?.toLongOrNull()
                                            ?.takeIf { it > 0L }
                                        val expectedTotal = when {
                                            contentRangeTotal != null -> contentRangeTotal
                                            isResumed && bodyLen > 0L -> existingLen + bodyLen
                                            bodyLen > 0L -> bodyLen
                                            else -> 0L
                                        }
                                        val remainingNeeded = if (expectedTotal > 0L) {
                                            (expectedTotal - (if (isResumed) existingLen else 0L)).coerceAtLeast(0L)
                                        } else 0L
                                        if (remainingNeeded > 0L && stagingDir.usableSpace < remainingNeeded) {
                                            throw OfflineStorageException("There is not enough storage for this episode.")
                                        }

                                        val buffer = ByteArray(64 * 1024)
                                        var downloaded = if (isResumed) existingLen else 0L
                                        var windowStartMs = SystemClock.elapsedRealtime()
                                        var windowStartBytes = downloaded
                                        var lastUiUpdateMs = 0L

                                        body.byteStream().use { input ->
                                            FileOutputStream(stagingFile, isResumed).use { out ->
                                                while (true) {
                                                    ensureActive()
                                                    val read = input.read(buffer)
                                                    if (read == -1) break
                                                    out.write(buffer, 0, read)
                                                    downloaded += read

                                                    val now = SystemClock.elapsedRealtime()
                                                    if (now - lastUiUpdateMs >= 800L) {
                                                        requireNetworkOrThrowWait(prefsStore)
                                                        val elapsedSec = ((now - windowStartMs) / 1000.0).coerceAtLeast(0.25)
                                                        val speedKbps = (((downloaded - windowStartBytes) / 1024.0) / elapsedSec).toInt().coerceAtLeast(0)
                                                        windowStartMs = now
                                                        windowStartBytes = downloaded
                                                        lastUiUpdateMs = now

                                                        val pct = if (expectedTotal > 0L) {
                                                            ((downloaded.toDouble() / expectedTotal) * 100).toInt().coerceIn(1, 99)
                                                        } else 0
                                                        val speedLabel = formatSpeed(speedKbps)
                                                        val dlMb = String.format(java.util.Locale.US, "%.1f MB", downloaded / (1024.0 * 1024.0))
                                                        publishEntry(
                                                            entry.copy(
                                                                sizeBytes = expectedTotal.coerceAtLeast(downloaded),
                                                                downloadedBytes = downloaded,
                                                                progressPercent = pct,
                                                                downloadSpeedKbps = speedKbps,
                                                                state = OfflineDownloadState.DOWNLOADING,
                                                                statusText = if (expectedTotal > 0L) {
                                                                    "Downloading $pct% • $speedLabel"
                                                                } else {
                                                                    "Downloading $dlMb • $speedLabel"
                                                                }
                                                            )
                                                        )
                                                        updateNotification(
                                                            if (pct > 0) "Downloading $animeTitle Ep $episodeNum ($pct%)" else "Downloading $animeTitle Ep $episodeNum ($dlMb)",
                                                            progressPercent = pct
                                                        )
                                                    }
                                                }
                                                out.fd.sync()
                                            }
                                        }

                                        if (downloaded < 512 * 1024L || (expectedTotal > 0L && downloaded != expectedTotal)) {
                                            requireNetworkOrThrowWait(prefsStore)
                                            throw OfflineDownloadException("Direct download ended early.")
                                        }
                                        finalizeStagingFile(stagingFile, downloaded, candidate)
                                        succeeded = true
                                    }
                                } finally {
                                    cancelHandle.dispose()
                                }
                            } else {
                                val torrentSession = session ?: SessionManager().also {
                                    session = it
                                    it.start()
                                    applyDownloadLimit(it, speedLimitKbps)
                                }

                                val handle = addLiveTorrent(torrentSession, candidate.url, stagingDir)
                                try {
                                    publishEntry(entry.copy(state = OfflineDownloadState.DOWNLOADING, statusText = "Fetching episode metadata$sourceTag…"))
                                    val info = try {
                                        awaitMetadata(handle, timeoutMs = if (hasMoreCandidates) 30_000L else 50_000L)
                                    } catch (_: TimeoutCancellationException) {
                                        requireNetworkOrThrowWait(prefsStore)
                                        throw OfflineDownloadException("Timed out connecting to peers.")
                                    }

                                    val targetIdx = pickVideoFileIndex(info, candidate.fileIdx, episodeNum)
                                    val files = info.files()
                                    val totalBytes = files.fileSize(targetIdx)
                                    val stagingFile = File(stagingDir, files.filePath(targetIdx)).canonicalFile
                                    check(totalBytes > 0 && stagingFile.path.startsWith(stagingDir.canonicalPath + File.separator))
                                    val existingPartial = if (stagingFile.isFile) stagingFile.length().coerceAtMost(totalBytes) else 0L
                                    if (stagingDir.usableSpace < (totalBytes - existingPartial).coerceAtLeast(0L)) {
                                        throw OfflineStorageException("There is not enough storage for this episode.")
                                    }

                                    selectLiveFile(handle, info.numFiles(), targetIdx)
                                    handle.unsetFlags(
                                        TorrentFlags.AUTO_MANAGED
                                            .or_(TorrentFlags.UPLOAD_MODE)
                                            .or_(TorrentFlags.STOP_WHEN_READY)
                                            .or_(TorrentFlags.SEQUENTIAL_DOWNLOAD)
                                    )
                                    handle.resume()

                                    val fileOffset = files.fileOffset(targetIdx)
                                    val pieceLength = info.pieceLength()
                                    val pieceCount = info.numPieces()
                                    val startedTransferAt = SystemClock.elapsedRealtime()
                                    var lastProgress = startedTransferAt
                                    var mostDownloaded = 0L

                                    while (isActive) {
                                        check(handle.isValid) { "Download handle expired" }
                                        requireNetworkOrThrowWait(prefsStore)
                                        val status = handle.status()
                                        check(!status.errorCode().isError) { "Torrent download failed" }
                                        val done = status.totalWantedDone().coerceIn(0L, totalBytes)
                                        val speedKbps = (status.downloadPayloadRate() / 1024).coerceAtLeast(0)
                                        val peers = status.numPeers()

                                        if (done >= totalBytes &&
                                            verifiedFileRange(0, totalBytes, totalBytes, fileOffset, pieceLength, pieceCount, handle::havePiece) &&
                                            stagingFile.isFile && stagingFile.length() == totalBytes
                                        ) {
                                            break
                                        }

                                        val now = SystemClock.elapsedRealtime()
                                        // Count live payload transfer as progress too so slow links downloading 8-16MB pieces aren't falsely killed!
                                        if (done > mostDownloaded || speedKbps >= 5) {
                                            if (done > mostDownloaded) mostDownloaded = done
                                            lastProgress = now
                                        }

                                        val zeroByteTimeoutMs = if (hasMoreCandidates) 35_000L else 75_000L
                                        val stallTimeoutMs = if (hasMoreCandidates) 75_000L else 150_000L
                                        if (mostDownloaded == 0L && speedKbps < 5 && now - startedTransferAt > zeroByteTimeoutMs) {
                                            requireNetworkOrThrowWait(prefsStore)
                                            throw OfflineDownloadException("No active peers responded for this source.")
                                        }
                                        if (now - lastProgress > stallTimeoutMs) {
                                            requireNetworkOrThrowWait(prefsStore)
                                            throw OfflineDownloadException("The download stalled. Try again when more peers are online.")
                                        }

                                        val percent = if (done > 0L) {
                                            (done.toDouble() / totalBytes * 100).toInt().coerceIn(1, 99)
                                        } else 0
                                        val statusMsg = when {
                                            percent == 0 && peers > 0 -> "Connected ($peers peers)$sourceTag…"
                                            percent == 0 -> "Finding peers$sourceTag…"
                                            speedKbps > 0 -> "Downloading $percent% • ${formatSpeed(speedKbps)}"
                                            else -> "Downloading $percent% ($peers peers)"
                                        }
                                        publishEntry(
                                            entry.copy(
                                                sizeBytes = totalBytes,
                                                downloadedBytes = done,
                                                progressPercent = percent,
                                                downloadSpeedKbps = speedKbps,
                                                connectedPeers = peers,
                                                state = OfflineDownloadState.DOWNLOADING,
                                                statusText = statusMsg
                                            )
                                        )
                                        updateNotification("Downloading $animeTitle Ep $episodeNum ($percent%)", progressPercent = percent)
                                        delay(1_000)
                                    }

                                    ensureActive()
                                    runCatching { handle.pause() }
                                    finalizeStagingFile(stagingFile, totalBytes, candidate)
                                    succeeded = true
                                    startWifiSeedingIfEnabled(
                                        key = key,
                                        magnetUri = candidate.url,
                                        tInfo = info,
                                        targetIdx = targetIdx,
                                        finalFile = finalFile,
                                        totalBytes = totalBytes
                                    )
                                } finally {
                                    runCatching {
                                        if (handle.isValid) SessionHandle(torrentSession.swig()).removeTorrent(handle)
                                    }
                                }
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: OfflineWaitException) {
                            throw e
                        } catch (e: OfflineStorageException) {
                            throw e
                        } catch (e: Throwable) {
                            if (e !is Exception && e !is LinkageError) throw e
                            // If connectivity dropped mid-transfer, pause & preserve partial bytes instead of failing!
                            if (checkNetworkPolicy(context, prefsStore.allowCellularDownload.first()) != DownloadNetworkPolicyResult.ALLOWED) {
                                requireNetworkOrThrowWait(prefsStore)
                            }
                            Log.w("TorrentStreamService", "Candidate ${index + 1}/${candidates.size} failed", e)
                            wipeStagingOnCandidateFailure = !candidate.isTorrent && hasMoreCandidates
                            lastFailureMessage = (e as? OfflineDownloadException)?.message
                                ?: if (hasMoreCandidates) "Trying backup source…" else "The episode could not be downloaded from available sources."
                        } finally {
                            // Never wipe staging on network wait or final failure so partial bytes remain resumable!
                            if (wipeStagingOnCandidateFailure) {
                                runCatching {
                                    File(stagingDir, "direct_ep_${episodeNum}_src_${index}.nanami.part").delete()
                                }
                            }
                        }

                        if (succeeded) break
                    }

                    if (!succeeded) {
                        throw OfflineDownloadException(lastFailureMessage)
                    }
                    savedBatchRequestsByKey.remove(key)
                    updateNotification("Download complete: $animeTitle • Ep $episodeNum")
                } catch (e: OfflineWaitException) {
                    ensureNetworkWatcher(context)
                    publishEntry(
                        entry.copy(
                            state = e.waitState,
                            failure = null,
                            downloadSpeedKbps = 0,
                            connectedPeers = 0,
                            statusText = e.statusMessage
                        ),
                        forcePersist = true
                    )
                    updateNotification(
                        if (e.waitState == OfflineDownloadState.WAITING_FOR_WIFI) "Waiting for Wi-Fi: $animeTitle • Ep $episodeNum"
                        else "Waiting for internet: $animeTitle • Ep $episodeNum"
                    )
                } catch (e: OfflineStorageException) {
                    publishEntry(
                        entry.copy(
                            state = OfflineDownloadState.FAILED,
                            failure = e.message ?: "Not enough storage for this episode.",
                            downloadSpeedKbps = 0,
                            connectedPeers = 0,
                            statusText = null
                        ),
                        forcePersist = true
                    )
                    updateNotification("Download paused (storage full): $animeTitle • Ep $episodeNum")
                } catch (e: CancellationException) {
                    synchronized(OfflineVault.lock) {
                        val wasUserPaused = userPausedKeys.contains(key)
                        if (offlineJobs[key] === coroutineContext.job && OfflineVault.episodes.value.any { it.mediaId == mediaId && it.episodeNumber == episodeNum && !it.isCompleted }) {
                            OfflineVault.update(
                                context,
                                entry.copy(
                                    state = if (wasUserPaused) OfflineDownloadState.PAUSED else OfflineDownloadState.WAITING_FOR_NETWORK,
                                    failure = null,
                                    downloadSpeedKbps = 0,
                                    connectedPeers = 0,
                                    statusText = if (wasUserPaused) "Paused • Tap Resume" else "Waiting for connection to resume…"
                                ),
                                forcePersistQueue = true
                            )
                        }
                    }
                    throw e
                } catch (e: Throwable) {
                    if (e !is Exception && e !is LinkageError) throw e
                    Log.w("TorrentStreamService", "Episode download failed", e)
                    if (entry.isCompleted) return@launch
                    val message = (e as? OfflineDownloadException)?.message
                        ?: "The episode could not be saved. Tap Retry to try again."
                    publishEntry(
                        entry.copy(
                            state = OfflineDownloadState.FAILED,
                            failure = message,
                            downloadSpeedKbps = 0,
                            connectedPeers = 0,
                            statusText = null
                        ),
                        forcePersist = true
                    )
                    updateNotification("Download failed: $animeTitle • Ep $episodeNum")
                } finally {
                    runCatching { session?.stop() }
                }
            }
            offlineJobs[key] = job
            job.invokeOnCompletion {
                // A canceled queue entry must still wait its turn before releasing the next one.
                previousDownload.invokeOnCompletion { downloadFinished.complete(Unit) }
                offlineJobs.remove(key, job)
                serviceScope.launch(Dispatchers.Main.immediate) { stopIfIdle() }
            }
            job.start()
        }
    }

    private fun startWifiSeedingIfEnabled(
        key: Pair<Int, Int>,
        magnetUri: String,
        tInfo: TorrentInfo,
        targetIdx: Int,
        finalFile: File,
        totalBytes: Long
    ) {
        val context = applicationContext
        seedingJobs.remove(key)?.cancel()
        val job = serviceScope.launch {
            val prefsStore = MAnimePrefs(context)
            if (!prefsStore.seedDownloadOnWifi.first() || !isWifiOrEthernetActive(context) || !finalFile.isFile) {
                return@launch
            }
            if (!wifiSeedSemaphore.tryAcquire()) return@launch
            var seedSession: SessionManager? = null
            var seedDir: File? = null
            try {
                if (!tInfo.isValid || targetIdx !in 0 until tInfo.numFiles()) return@launch
                val dir = Files.createTempDirectory(cacheDir.toPath(), "wifi_seed_").toFile()
                seedDir = dir
                runCatching { File(dir, ".nomedia").createNewFile() }
                val relPath = tInfo.files().filePath(targetIdx)
                val targetSeedFile = File(dir, relPath).canonicalFile
                if (!targetSeedFile.path.startsWith(dir.canonicalPath + File.separator)) return@launch
                targetSeedFile.parentFile?.mkdirs()
                // Zero-copy POSIX hardlink on app storage so seeding consumes 0 extra disk space!
                val linked = runCatching {
                    Files.createLink(targetSeedFile.toPath(), finalFile.toPath())
                    true
                }.getOrDefault(false)
                if (!linked) return@launch

                val session = SessionManager().also {
                    seedSession = it
                    it.start()
                }
                val params = AddTorrentParams.parseMagnetUri(magnetUri).apply {
                    setTorrentInfo(tInfo)
                    setSavePath(dir.absolutePath)
                    filePriorities(Array(tInfo.numFiles()) { if (it == targetIdx) Priority.DEFAULT else Priority.IGNORE })
                    setFlags(
                        getFlags()
                            .and_(TorrentFlags.PAUSED.inv())
                            .and_(TorrentFlags.AUTO_MANAGED.inv())
                            .and_(TorrentFlags.STOP_WHEN_READY.inv())
                    )
                }
                val handle = addTorrent(session, params)
                handle.resume()

                val startedAt = SystemClock.elapsedRealtime()
                val maxSeedWindowMs = 30L * 60L * 1_000L // Polite 30-minute Wi-Fi seed window or 1.0x share ratio
                while (isActive) {
                    if (!finalFile.isFile || !isWifiOrEthernetActive(context) || !prefsStore.seedDownloadOnWifi.first()) {
                        break
                    }
                    if (!handle.isValid || handle.status().errorCode().isError) break
                    val uploaded = handle.status().totalPayloadUpload()
                    if (totalBytes > 0L && uploaded >= totalBytes) break
                    if (SystemClock.elapsedRealtime() - startedAt >= maxSeedWindowMs) break
                    delay(2_500)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            } finally {
                runCatching { seedSession?.pause() }
                runCatching { seedSession?.stop() }
                runCatching { seedDir?.deleteRecursively() }
                wifiSeedSemaphore.release()
            }
        }
        seedingJobs[key] = job
        job.invokeOnCompletion {
            seedingJobs.remove(key, job)
            serviceScope.launch(Dispatchers.Main.immediate) { stopIfIdle() }
        }
    }

    private fun formatSpeed(speedKbps: Int): String =
        if (speedKbps >= 1024) String.format("%.1f MB/s", speedKbps / 1024.0) else "$speedKbps KB/s"

    /**
     * Local HTTP server with full HTTP 206 Partial Content (Byte-Range) support so ExoPlayer
     * can seek smoothly through MKV & MP4 streams.
     */
    private fun localHttpServerPort(): Int = synchronized(socketLock) {
        serverSocket?.let { if (!it.isClosed) return@synchronized it.localPort }
        check(serviceScope.isActive) { "Playback service is stopping" }
        val server = ServerSocket(0, 16)
        serverSocket = server
        serviceScope.launch {
            try {
                while (isActive && !server.isClosed) {
                    val socket = server.accept()
                    val remoteAddr = socket.inetAddress
                    val allowedPeer = remoteAddr != null && (remoteAddr.isLoopbackAddress || remoteAddr.isSiteLocalAddress)
                    clientSockets.add(socket)
                    if (isActive && allowedPeer) handleClientSocket(socket) else closeClientSocket(socket)
                }
            } catch (e: java.io.IOException) {
                if (!server.isClosed) Log.w("TorrentStreamService", "Loopback HTTP server failed", e)
            } finally {
                runCatching { server.close() }
            }
        }
        server.localPort
    }

    private fun closeClientSocket(socket: Socket) {
        runCatching { socket.close() }
        clientSockets.remove(socket)
    }

    private fun handleClientSocket(socket: Socket) {
        serviceScope.launch {
            try {
                socket.soTimeout = 15_000
                socket.tcpNoDelay = true
                val input = socket.getInputStream()
                val output = socket.getOutputStream()
                val reader = input.bufferedReader()

                val requestLine = reader.readLine() ?: return@launch
                val request = requestLine.split(' ')
                if (request.size != 3 || request[0] !in listOf("GET", "HEAD", "OPTIONS")) {
                    output.write("HTTP/1.1 405 Method Not Allowed\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return@launch
                }
                var rangeHeader: String? = null
                var headerBytes = 0
                while (true) {
                    val line = reader.readLine()
                    if (line.isNullOrEmpty()) break
                    headerBytes += line.length
                    check(headerBytes <= 16384) { "Request headers too large" }
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(":").trim()
                    }
                }
                if (request[0] == "OPTIONS") {
                    output.write(
                        ("HTTP/1.1 204 No Content\r\n" +
                            "Access-Control-Allow-Origin: *\r\n" +
                            "Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n" +
                            "Access-Control-Allow-Headers: Range, Content-Type\r\n" +
                            "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray()
                    )
                    output.flush()
                    return@launch
                }

                val offlinePair = activeOfflineCast.get()
                val isOfflineMatch = offlinePair != null &&
                    offlinePair.second.isFile &&
                    request[1] == "/${offlinePair.first}/offline.mp4"

                val stream = if (isOfflineMatch) null else activeSession.get()
                val isLiveMatch = stream != null &&
                    _streamStatus.value.requestId == stream.id &&
                    stream.file.isFile &&
                    request[1] == "/${stream.id}/stream.${videoExtension(stream.file.name)}"

                if (!isOfflineMatch && !isLiveMatch) {
                    output.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                    return@launch
                }

                val file = if (isOfflineMatch) offlinePair!!.second else stream!!.file
                val totalLen = if (isOfflineMatch) file.length() else stream!!.size
                val mimeType = if (isOfflineMatch) {
                    detectOfflineContainerMime(file)
                } else {
                    when (file.extension.lowercase()) {
                        "mp4" -> "video/mp4"
                        "webm" -> "video/webm"
                        else -> "video/x-matroska"
                    }
                }

                val range = parseByteRange(rangeHeader, totalLen)
                if (range == null) {
                    output.write(("HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */$totalLen\r\n" +
                        "Access-Control-Allow-Origin: *\r\n" +
                        "Content-Length: 0\r\nConnection: close\r\n\r\n").toByteArray())
                    return@launch
                }
                val startByte = range.start
                val endByte = range.end
                val isPartial = rangeHeader != null
                val contentLength = range.length
                val corsHeaders = "Access-Control-Allow-Origin: *\r\n" +
                    "Access-Control-Expose-Headers: Content-Range, Content-Length, Accept-Ranges\r\n"
                val headers = if (isPartial) {
                    "HTTP/1.1 206 Partial Content\r\n" +
                            "Content-Type: $mimeType\r\n" +
                            "Content-Length: $contentLength\r\n" +
                            "Content-Range: bytes $startByte-$endByte/$totalLen\r\n" +
                            "Accept-Ranges: bytes\r\n" +
                            corsHeaders +
                            "Connection: close\r\n\r\n"
                } else {
                    "HTTP/1.1 200 OK\r\n" +
                            "Content-Type: $mimeType\r\n" +
                            "Content-Length: $totalLen\r\n" +
                            "Accept-Ranges: bytes\r\n" +
                            corsHeaders +
                            "Connection: close\r\n\r\n"
                }

                output.write(headers.toByteArray())
                if (request[0] == "HEAD") return@launch

                RandomAccessFile(file, "r").use { raf ->
                    if (isOfflineMatch) {
                        raf.seek(range.start)
                        val buf = ByteArray(64 * 1024)
                        var left = range.length
                        while (left > 0 && activeOfflineCast.get()?.first == offlinePair?.first) {
                            val toRead = minOf(buf.size.toLong(), left).toInt()
                            val n = raf.read(buf, 0, toRead)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            left -= n
                        }
                    } else {
                        val live = stream!!
                        try {
                            copyVerifiedRange(raf, output, range,
                                isCurrent = { activeSession.get() === live && _streamStatus.value.requestId == live.id },
                                isVerified = { offset, count -> hasFileRangeDownloaded(offset, count, live) },
                                verificationLength = { offset, remaining ->
                                    bytesInCurrentPiece(offset, remaining, live.fileOffset, live.pieceLength)
                                },
                                requestPieces = { offset -> requestPieces(live, offset, lookAhead = 6) })
                        } catch (e: TimeoutCancellationException) {
                            // A seek may have already abandoned this connection. Let Media3 retry the range.
                            updateStreamStatus(live.id) { it.copy(phase = "range_wait") }
                        }
                    }
                }
                output.flush()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Closing a truncated response makes the player retry. Never send unverified bytes.
            } finally {
                closeClientSocket(socket)
            }
        }
    }

    private fun detectOfflineContainerMime(file: File): String {
        return try {
            val header = ByteArray(12)
            RandomAccessFile(file, "r").use { raf -> raf.read(header) }
            // EBML magic 0x1A 0x45 0xDF 0xA3 -> Matroska / WebM; "ftyp" at bytes 4..7 -> MP4
            if (header[0] == 0x1A.toByte() && header[1] == 0x45.toByte() &&
                header[2] == 0xDF.toByte() && header[3] == 0xA3.toByte()
            ) {
                "video/x-matroska"
            } else if (header[4] == 'f'.code.toByte() && header[5] == 't'.code.toByte() &&
                header[6] == 'y'.code.toByte() && header[7] == 'p'.code.toByte()
            ) {
                "video/mp4"
            } else {
                "video/mp4"
            }
        } catch (_: Exception) {
            "video/mp4"
        }
    }

    override fun onDestroy() {
        if (diagnosticJob != null) {
            diagnosticJob = null
            finishDiagnostics("Diagnostic checks stopped.")
        }
        serviceScope.cancel()
        activeSession.set(null)
        activeOfflineCast.set(null)
        synchronized(socketLock) { runCatching { serverSocket?.close() } }
        closeClientSockets()
        streamRequestId?.let { requestId ->
            updateStreamStatus(requestId) {
                if (it.error != null) it else it.copy(isReady = false, isBuffering = false,
                    streamUrl = null, phase = "service_stopped", error = "Playback engine stopped [service_stopped].")
            }
        }
        super.onDestroy()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Nanami Anime Playback & Offline Sync",
                NotificationManager.IMPORTANCE_LOW
            )
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String, progressPercent: Int? = null): Notification {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)?.apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentIntent = launchIntent?.let {
            android.app.PendingIntent.getActivity(
                this,
                0,
                it,
                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
            )
        }
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Nanami Anime")
            .setContentText(text)
            .setSmallIcon(if (progressPercent != null) android.R.drawable.stat_sys_download else android.R.drawable.ic_media_play)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
        if (contentIntent != null) {
            builder.setContentIntent(contentIntent)
        }
        if (progressPercent != null) {
            builder.setProgress(100, progressPercent.coerceIn(0, 100), progressPercent <= 0)
        }
        return builder.build()
    }

    private fun updateNotification(text: String, progressPercent: Int? = null) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text, progressPercent))
    }
}
