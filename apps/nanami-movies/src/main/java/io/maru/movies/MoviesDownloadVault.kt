package io.maru.movies

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.util.AtomicFile
import android.util.Log
import androidx.core.content.ContextCompat
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.tv.isAndroidTv
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
internal class DownloadStorageException : MovieDownloadException("There isn't enough room for this download.")
internal class DownloadNetworkException(message: String) : MovieDownloadException(message)
internal class DownloadWaitException(val wifiOnly: Boolean, message: String) : MovieDownloadException(message)

internal object MoviesDownloadVault {
    private val lock = Any()
    private val entries = MutableStateFlow<List<MovieDownload>>(emptyList())
    val items = entries.asStateFlow()
    private var loaded = false
    private val vaultScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val networkMonitorRegistered = AtomicBoolean(false)
    private val episodeContextCache = ConcurrentHashMap<String, List<MovieEpisode>>()

    fun ensureNetworkMonitor(context: Context) {
        if (!networkMonitorRegistered.compareAndSet(false, true)) return
        val appCtx = context.applicationContext
        runCatching {
            val cm = appCtx.getSystemService(ConnectivityManager::class.java) ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    val hasNet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                        caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                    if (hasNet) {
                        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        vaultScope.launch {
                            onNetworkRestored(appCtx, isWifi)
                        }
                    }
                }

                override fun onAvailable(network: Network) {
                    val caps = cm.getNetworkCapabilities(network) ?: return
                    val hasNet = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    if (hasNet) {
                        val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                        vaultScope.launch {
                            onNetworkRestored(appCtx, isWifi)
                        }
                    }
                }
            })
        }.onFailure {
            networkMonitorRegistered.set(false)
            Log.w("MoviesDownloads", "Could not register network monitor", it)
        }
    }

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        ensureNetworkMonitor(appCtx)
        val pending = synchronized(lock) {
            if (loaded) return@synchronized emptyList()
            loadLocked(appCtx)
            entries.value.filter { it.state == MovieDownloadState.QUEUED }.map(MovieDownload::key)
        }
        startQueue(appCtx, pending)
        // Also check if any persisted WAITING_* items can immediately resume on current network!
        runCatching {
            val cm = appCtx.getSystemService(ConnectivityManager::class.java)
            val caps = cm?.getNetworkCapabilities(cm.activeNetwork)
            if (caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
                val isWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
                onNetworkRestored(appCtx, isWifi)
            }
        }
    }

    suspend fun enqueue(context: Context, title: MovieTitle, episodes: List<MovieEpisode?>): Int = withContext(Dispatchers.IO) {
        if (isAndroidTv(context)) return@withContext 0
        val appCtx = context.applicationContext
        ensureNetworkMonitor(appCtx)
        require(title.imdbId.matches(imdbIdPattern)) { "Invalid IMDb title ID." }
        require(episodes.all { episode ->
            if (title.kind == MovieKind.MOVIE) episode == null else
                episode != null && episode.season >= 0 && episode.episode > 0 &&
                    episode.id == "${title.imdbId}:${episode.season}:${episode.episode}"
        }) { "Invalid episode for this title." }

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
                        prev.copy(state = MovieDownloadState.QUEUED, message = "Queued to resume…", attempt = null)
                    } else fresh
                }
                publishLocked(appCtx, entries.value.filterNot { it.key in keys } + preserved)
            }
            requested
        }
        startQueue(appCtx, selected.map(MovieDownload::key))
        selected.size
    }

    fun knownEpisodesFor(imdbId: String): List<MovieEpisode> =
        episodeContextCache[imdbId].orEmpty().ifEmpty { cachedTitle(imdbId)?.episodes.orEmpty() }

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
        // Fallback for 2-in-1/3-in-1 covered episodes in the same season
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

    fun downloadCoverage(title: MovieTitle, episode: MovieEpisode?): MultiEpisodeCoverage? {
        if (episode == null) return null
        val row = items.value.firstOrNull { it.key == downloadKey(title.imdbId, episode) }
            ?: items.value.firstOrNull {
                it.title.imdbId == title.imdbId &&
                    it.episode?.season == episode.season &&
                    episode.episode in it.coveredEpisodes
            }
            ?: return null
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

    fun findCompletedBySourceKey(imdbId: String, season: Int, sourceKey: String): MovieDownload? =
        items.value.firstOrNull { row ->
            row.state == MovieDownloadState.COMPLETE &&
                row.title.imdbId == imdbId &&
                row.episode?.season == season &&
                row.sourceKey == sourceKey
        }

    suspend fun linkCoveredEpisode(
        context: Context,
        existingKey: String,
        redundantItem: MovieDownload,
        extraEpisode: Int,
        segmentLabel: String? = null,
    ): Boolean = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            if (!isCurrent(redundantItem)) return@synchronized false
            val existing = entries.value.firstOrNull { it.key == existingKey && it.state == MovieDownloadState.COMPLETE }
                ?: return@synchronized false
            val mergedEpisodes = buildSet {
                existing.episode?.episode?.let(::add)
                addAll(existing.coveredEpisodes)
                add(extraEpisode)
            }.sorted()
            val updatedExisting = existing.copy(
                coveredEpisodes = mergedEpisodes,
                segmentLabel = existing.segmentLabel ?: segmentLabel,
            )
            val updated = entries.value
                .filterNot { it.key == redundantItem.key }
                .map { if (it.key == existingKey) updatedExisting else it }
            publishLocked(context, updated)
            itemStagingDir(context, redundantItem.key).deleteRecursively()
            true
        }
    }

    fun completedFile(context: Context, item: MovieDownload): File? {
        if (item.state != MovieDownloadState.COMPLETE) return null
        val size = item.progress?.total?.takeIf { it > 0 } ?: return null
        return destination(context, item)?.takeIf { it.isFile && it.length() == size }
    }

    suspend fun markMissing(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            val current = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized
            if (current.state != MovieDownloadState.COMPLETE || completedFile(context, current) != null) return@synchronized
            replaceLocked(
                context,
                current.copy(
                    state = MovieDownloadState.FAILED,
                    progress = null,
                    message = "The saved file is missing or incomplete.",
                ),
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
                ),
            )
        }
    }

    suspend fun resume(context: Context, key: String) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val resumed = synchronized(lock) {
            loadLocked(appCtx)
            val current = entries.value.firstOrNull { it.key == key } ?: return@synchronized false
            if (current.isActive || completedFile(appCtx, current) != null) return@synchronized false
            val next = current.copy(
                state = MovieDownloadState.QUEUED,
                message = if (current.progress != null && current.progress.bytes > 0L) "Queued to resume…" else "Queued for download…",
                progress = current.progress?.copy(speed = 0, peers = 0),
                attempt = null,
            )
            replaceLocked(appCtx, next)
            true
        }
        if (resumed) startQueue(appCtx, listOf(key))
    }

    suspend fun retry(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val queued = synchronized(lock) {
            loadLocked(appCtx)
            val current = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized false
            if (current.isActive || completedFile(appCtx, current) != null) return@synchronized false
            // Keep staging dir on WAITING/PAUSED so partial progress resumes! Wipe only on FAILED/CANCELLED.
            if (!current.isPaused && !current.isWaiting) {
                destination(appCtx, current)?.let { file ->
                    NanamiCastSubtitleHelper.deleteSidecarForVideo(file)
                    file.delete()
                }
                itemStagingDir(appCtx, current.key).deleteRecursively()
                val pending = MovieDownload(current.title, current.episode)
                publishLocked(appCtx, entries.value.filterNot { it.key == item.key } + pending)
            } else {
                replaceLocked(
                    appCtx,
                    current.copy(
                        state = MovieDownloadState.QUEUED,
                        message = "Queued to resume…",
                        progress = current.progress?.copy(speed = 0, peers = 0),
                        attempt = null,
                    ),
                )
            }
            true
        }
        if (queued) startQueue(appCtx, listOf(item.key))
    }

    suspend fun resumeAll(context: Context) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val keys = synchronized(lock) {
            loadLocked(appCtx)
            val targets = entries.value.filter {
                it.isPaused || it.isWaiting || it.state == MovieDownloadState.FAILED || it.state == MovieDownloadState.CANCELLED
            }
            if (targets.isEmpty()) return@synchronized emptyList()
            val targetKeys = targets.map(MovieDownload::key).toSet()
            val updated = entries.value.map { entry ->
                if (entry.key in targetKeys) {
                    if (entry.state == MovieDownloadState.FAILED || entry.state == MovieDownloadState.CANCELLED) {
                        itemStagingDir(appCtx, entry.key).deleteRecursively()
                        entry.copy(state = MovieDownloadState.QUEUED, progress = null, message = "Queued for download…", attempt = null)
                    } else {
                        entry.copy(
                            state = MovieDownloadState.QUEUED,
                            progress = entry.progress?.copy(speed = 0, peers = 0),
                            message = "Queued to resume…",
                            attempt = null,
                        )
                    }
                } else entry
            }
            publishLocked(appCtx, updated)
            targetKeys.toList()
        }
        startQueue(appCtx, keys)
    }

    suspend fun onNetworkRestored(context: Context, isWifiOrEthernet: Boolean) = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        val allowCell = allowCellular(appCtx)
        val keys = synchronized(lock) {
            if (!loaded) loadLocked(appCtx)
            val eligible = entries.value.filter {
                it.state == MovieDownloadState.WAITING_FOR_NETWORK ||
                    (it.state == MovieDownloadState.WAITING_FOR_WIFI && (isWifiOrEthernet || allowCell))
            }
            if (eligible.isEmpty()) return@synchronized emptyList()
            val targetKeys = eligible.map(MovieDownload::key).toSet()
            val updated = entries.value.map { entry ->
                if (entry.key in targetKeys) {
                    entry.copy(
                        state = MovieDownloadState.QUEUED,
                        message = "Reconnected · Resuming…",
                        progress = entry.progress?.copy(speed = 0, peers = 0),
                        attempt = null,
                    )
                } else entry
            }
            publishLocked(appCtx, updated)
            targetKeys.toList()
        }
        startQueue(appCtx, keys)
    }

    suspend fun onCellularPolicyChanged(context: Context, allowed: Boolean) = withContext(Dispatchers.IO) {
        if (!allowed) return@withContext
        val appCtx = context.applicationContext
        val keys = synchronized(lock) {
            if (!loaded) loadLocked(appCtx)
            val waitingWifi = entries.value.filter { it.state == MovieDownloadState.WAITING_FOR_WIFI }
            if (waitingWifi.isEmpty()) return@synchronized emptyList()
            val targetKeys = waitingWifi.map(MovieDownload::key).toSet()
            val updated = entries.value.map { entry ->
                if (entry.key in targetKeys) {
                    entry.copy(
                        state = MovieDownloadState.QUEUED,
                        message = "Cellular allowed · Resuming…",
                        progress = entry.progress?.copy(speed = 0, peers = 0),
                        attempt = null,
                    )
                } else entry
            }
            publishLocked(appCtx, updated)
            targetKeys.toList()
        }
        startQueue(appCtx, keys)
    }

    suspend fun markWaiting(context: Context, item: MovieDownload, wifiOnly: Boolean, reason: String) = withContext(Dispatchers.IO) {
        val targetState = if (wifiOnly) MovieDownloadState.WAITING_FOR_WIFI else MovieDownloadState.WAITING_FOR_NETWORK
        synchronized(lock) {
            val current = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized
            if (current.state == MovieDownloadState.COMPLETE || current.state == MovieDownloadState.CANCELLED || current.state == MovieDownloadState.PAUSED) {
                return@synchronized
            }
            val pct = current.progress?.fraction?.times(100)?.toInt()?.takeIf { it > 0 }
            val msg = if (pct != null) "$reason ($pct% saved)" else reason
            replaceLocked(
                context,
                current.copy(
                    state = targetState,
                    message = msg,
                    progress = current.progress?.copy(speed = 0, peers = 0),
                    attempt = null,
                ),
            )
        }
    }

    suspend fun markQueuedAsWaiting(context: Context, wifiOnly: Boolean, reason: String) = withContext(Dispatchers.IO) {
        val targetState = if (wifiOnly) MovieDownloadState.WAITING_FOR_WIFI else MovieDownloadState.WAITING_FOR_NETWORK
        synchronized(lock) {
            val queued = entries.value.filter { it.state == MovieDownloadState.QUEUED }
            if (queued.isEmpty()) return@synchronized
            val updated = entries.value.map { entry ->
                if (entry.state == MovieDownloadState.QUEUED) {
                    entry.copy(state = targetState, message = reason, attempt = null)
                } else entry
            }
            publishLocked(context, updated)
        }
    }

    suspend fun cancel(context: Context, key: String) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val item = entries.value.firstOrNull { it.key == key && it.isInProgressOrWaiting } ?: return@synchronized
            itemStagingDir(context, item.key).deleteRecursively()
            replaceLocked(
                context,
                item.copy(
                    state = MovieDownloadState.CANCELLED,
                    progress = null,
                    message = "Download canceled.",
                    attempt = null,
                ),
            )
        }
    }

    suspend fun delete(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val entry = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized
            val file = destination(context, entry)
            file?.let { NanamiCastSubtitleHelper.deleteSidecarForVideo(it) }
            if (file != null && file.exists() && !file.delete()) throw MovieDownloadException("Couldn't delete the saved file.")
            itemStagingDir(context, entry.key).deleteRecursively()
            publishLocked(context, entries.value.filterNot { it.key == item.key })
        }
    }

    suspend fun deleteAllForTitle(context: Context, imdbId: String): Int = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val matching = entries.value.filter { it.title.imdbId == imdbId }
            if (matching.isEmpty()) return@synchronized 0
            val failedDeletes = mutableSetOf<String>()
            for (entry in matching) {
                val file = destination(context, entry)
                file?.let { NanamiCastSubtitleHelper.deleteSidecarForVideo(it) }
                if (file != null && file.exists() && !file.delete()) {
                    failedDeletes.add(entry.key)
                } else {
                    itemStagingDir(context, entry.key).deleteRecursively()
                }
            }
            publishLocked(context, entries.value.filterNot { it.title.imdbId == imdbId && it.key !in failedDeletes })
            matching.size - failedDeletes.size
        }
    }

    fun allowCellular(context: Context): Boolean = settings(context).getBoolean("allow_cellular", false)

    fun setAllowCellular(context: Context, allowed: Boolean) {
        settings(context).edit().putBoolean("allow_cellular", allowed).apply()
        if (allowed) {
            val appCtx = context.applicationContext
            vaultScope.launch { onCellularPolicyChanged(appCtx, true) }
        }
    }

    fun seedOnWifi(context: Context): Boolean = settings(context).getBoolean("seed_wifi", false)

    fun setSeedOnWifi(context: Context, enabled: Boolean) {
        settings(context).edit().putBoolean("seed_wifi", enabled).apply()
    }

    fun torrentSpeedKib(context: Context): Int = settings(context).getInt("torrent_speed_kib", 0).coerceIn(0, 102_400)

    fun setTorrentSpeedKib(context: Context, value: Int) {
        settings(context).edit().putInt("torrent_speed_kib", value.coerceIn(0, 102_400)).apply()
    }

    suspend fun takeNext(context: Context): MovieDownload? = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val next = entries.value.firstOrNull { it.state == MovieDownloadState.QUEUED } ?: return@synchronized null
            val active = next.copy(
                state = MovieDownloadState.DOWNLOADING,
                message = if ((next.progress?.bytes ?: 0L) > 0L) "Resuming source…" else "Finding sources…",
                attempt = UUID.randomUUID().toString(),
            )
            replaceLocked(context, active)
            active
        }
    }

    fun isCurrent(item: MovieDownload): Boolean = item.attempt != null && items.value.any { current ->
        current.key == item.key && current.attempt == item.attempt && current.state == MovieDownloadState.DOWNLOADING
    }

    fun progress(item: MovieDownload, message: String, progress: MovieDownloadProgress?) {
        synchronized(lock) {
            if (!isCurrent(item)) return
            entries.value = entries.value.map { if (it.key == item.key) it.copy(message = message, progress = progress) else it }
        }
    }

    suspend fun fail(context: Context, item: MovieDownload, message: String) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            if (isCurrent(item)) {
                itemStagingDir(context, item.key).deleteRecursively()
                replaceLocked(
                    context,
                    item.copy(state = MovieDownloadState.FAILED, progress = null, message = message, attempt = null),
                )
            }
        }
    }

    fun finish(
        context: Context,
        item: MovieDownload,
        source: File,
        preserveForSeed: Boolean = false,
        coverage: MultiEpisodeCoverage? = null,
        segmentThumbnail: String? = null,
        sourceKey: String? = null,
    ): File =
        synchronized(lock) {
            if (!isCurrent(item)) throw kotlinx.coroutines.CancellationException("Download was stopped.")
            val cleanExt = source.name.removeSuffix(".part").substringAfterLast('.', "").lowercase()
            val extension = cleanExt.takeIf { it in extensions }
                ?: throw MovieDownloadException("This download uses an unsupported video format.")
            val size = source.length()
            if (!source.isFile || size <= 0) throw MovieDownloadException("The downloaded file is incomplete.")
            val coveredList = coverage?.takeIf { it.isRemapped }?.episodes?.distinct().orEmpty()
            val resolvedLabel = coverage?.takeIf { it.isRemapped }?.let { cov ->
                val named = cov.parts.mapNotNull { part ->
                    part.title?.takeIf { it.isNotBlank() && !it.equals("Episode ${part.episodeNumber}", true) }
                }
                if (named.size == cov.parts.size && named.isNotEmpty()) named.joinToString(" & ")
                else cov.segmentLabel
            } ?: coverage?.segmentLabel
            val complete = item.copy(
                state = MovieDownloadState.COMPLETE,
                message = null,
                fileExtension = extension,
                progress = MovieDownloadProgress(size, size),
                attempt = null,
                coveredEpisodes = coveredList,
                segmentLabel = resolvedLabel,
                segmentThumbnail = segmentThumbnail ?: item.segmentThumbnail,
                sourceKey = sourceKey,
            )
            val destination = requireNotNull(destination(context, complete))
            val linked = preserveForSeed && runCatching {
                Files.deleteIfExists(destination.toPath())
                Files.createLink(destination.toPath(), source.toPath())
            }.isSuccess
            if (!linked) {
                Files.move(
                    source.toPath(),
                    destination.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            }
            try {
                val coveredFileSlots = coverage?.takeIf { it.isMultiEpisode }?.fileEpisodes.orEmpty()
                val redundantQueuedKeys = if (coveredFileSlots.size >= 2 && item.episode != null) {
                    entries.value.filter { sibling ->
                        sibling.key != item.key &&
                            (sibling.state == MovieDownloadState.QUEUED || sibling.isWaiting) &&
                            sibling.title.imdbId == item.title.imdbId &&
                            sibling.episode?.season == item.episode.season &&
                            sibling.episode.episode in coveredFileSlots
                    }.mapTo(mutableSetOf()) { it.key }
                } else emptySet()
                val updated = entries.value
                    .filterNot { it.key in redundantQueuedKeys }
                    .map { if (it.key == complete.key) complete else it }
                publishLocked(context, updated)
            } catch (failure: Exception) {
                destination.delete()
                throw failure
            }
            destination
        }

    /** Deterministic staging directory per download key so disconnect/pause resumes seamlessly! */
    fun itemStagingDir(context: Context, key: String): File {
        val root = staging(context)
        if (!root.isDirectory && !root.mkdirs()) throw MovieDownloadException("Couldn't prepare download storage.")
        val safeName = key.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val dir = File(root, safeName)
        if (!dir.isDirectory && !dir.mkdirs()) throw MovieDownloadException("Couldn't prepare download directory.")
        return dir
    }

    private fun startQueue(context: Context, keys: List<String>) {
        if (keys.isEmpty()) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, MoviesDownloadService::class.java))
        } catch (failure: RuntimeException) {
            synchronized(lock) {
                val updated = entries.value.map { entry ->
                    if (entry.key in keys && entry.state == MovieDownloadState.QUEUED) {
                        entry.copy(state = MovieDownloadState.PAUSED, message = "Paused in background. Tap Resume to continue.")
                    } else entry
                }
                publishLocked(context, updated)
            }
            Log.w("MoviesDownloads", "Could not start download service", failure)
        }
    }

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
                // Re-queue interrupted active downloads automatically instead of forcing permanent FAILED!
                item.state == MovieDownloadState.DOWNLOADING -> item.copy(
                    state = MovieDownloadState.QUEUED,
                    message = "Resuming download…",
                    progress = item.progress?.copy(speed = 0, peers = 0),
                    attempt = null,
                )
                item.state == MovieDownloadState.COMPLETE && completedFile(context, item) == null ->
                    item.copy(state = MovieDownloadState.FAILED, progress = null, message = "The saved file is missing or incomplete.")
                else -> item
            }
        }
        entries.value = restored
        // Keep staging folders for resumable items; prune only orphaned/completed/canceled temp dirs!
        val keepSafeDirs = restored
            .filter { it.isInProgressOrWaiting }
            .mapTo(mutableSetOf()) { it.key.replace(Regex("[^A-Za-z0-9._-]"), "_") }
        staging(context).listFiles()?.forEach { child ->
            if (child.name !in keepSafeDirs) {
                child.deleteRecursively()
            }
        }
        loaded = true
    }

    private fun publishLocked(context: Context, updated: List<MovieDownload>) {
        val directory = directory(context)
        if (!directory.isDirectory && !directory.mkdirs()) throw MovieDownloadException("Couldn't create the private vault.")
        val marker = File(directory, ".nomedia")
        if (!marker.exists()) runCatching { marker.createNewFile() }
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

    private fun settings(context: Context) = context.getSharedPreferences("movies_downloads", Context.MODE_PRIVATE)
    private fun directory(context: Context) = File(context.filesDir, "movies_offline_vault")
    private fun staging(context: Context) = File(directory(context), ".staging")
    private fun index(context: Context) = AtomicFile(File(directory(context), "index.json"))
    private fun destination(context: Context, item: MovieDownload): File? {
        val extension = item.fileExtension?.takeIf { it in extensions } ?: return null
        return File(directory(context), "${item.key}.$extension")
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
                thumbnail = stored.text("thumbnail"),
                overview = stored.text("overview"),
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
        MovieDownload(
            MovieTitle(
                kind = kind,
                imdbId = id,
                title = row.optString("title", id),
                poster = row.text("poster"),
                backdrop = row.text("backdrop"),
                year = row.text("year"),
                runtime = row.text("runtime"),
                overview = row.text("overview"),
                genres = row.stringList("genres"),
                logo = row.text("logo"),
                rating = row.optDouble("rating", Double.NaN).takeIf { !it.isNaN() && it > 0.0 },
                certification = row.text("certification"),
                explicitlyAdult = row.optBoolean("adult"),
                cast = row.stringList("cast"),
                directors = row.stringList("directors"),
                writers = row.stringList("writers"),
                status = row.text("status"),
            ),
            episode, state, row.optLong("requested"), row.text("message"), row.text("extension"),
            restoredProgress,
            coveredEpisodes = coveredEpisodes,
            segmentLabel = row.text("segment_label"),
            segmentThumbnail = row.text("segment_thumb"),
            sourceKey = row.text("source_key"),
        )
    }.distinctBy(MovieDownload::key)
}

private fun JSONObject.text(key: String): String? = optString(key).takeIf { !isNull(key) && it.isNotBlank() }

private fun JSONObject.stringList(key: String): List<String> {
    val arr = optJSONArray(key) ?: return emptyList()
    return (0 until arr.length()).mapNotNull { i -> arr.optString(i).takeIf { it.isNotBlank() } }
}
