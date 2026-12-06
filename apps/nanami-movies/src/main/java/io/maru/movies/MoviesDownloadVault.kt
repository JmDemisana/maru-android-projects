package io.maru.movies

import android.content.Context
import android.content.Intent
import android.util.AtomicFile
import android.util.Log
import androidx.core.content.ContextCompat
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.tv.isAndroidTv
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

internal enum class MovieDownloadState { QUEUED, DOWNLOADING, COMPLETE, FAILED, CANCELLED }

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
    val isActive: Boolean get() = state == MovieDownloadState.DOWNLOADING || state == MovieDownloadState.QUEUED
}

internal open class MovieDownloadException(message: String) : IOException(message)
internal class DownloadStorageException : MovieDownloadException("There isn't enough room for this download.")
internal class DownloadNetworkException(message: String) : MovieDownloadException(message)

internal object MoviesDownloadVault {
    private val lock = Any()
    private val entries = MutableStateFlow<List<MovieDownload>>(emptyList())
    val items = entries.asStateFlow()
    private var loaded = false

    suspend fun load(context: Context) = withContext(Dispatchers.IO) {
        val pending = synchronized(lock) {
            if (loaded) return@synchronized emptyList()
            loadLocked(context)
            entries.value.filter { it.state == MovieDownloadState.QUEUED }.map(MovieDownload::key)
        }
        startQueue(context, pending)
    }

    suspend fun enqueue(context: Context, title: MovieTitle, episodes: List<MovieEpisode?>): Int = withContext(Dispatchers.IO) {
        if (isAndroidTv(context)) return@withContext 0
        require(title.imdbId.matches(imdbIdPattern)) { "Invalid IMDb title ID." }
        require(episodes.all { episode ->
            if (title.kind == MovieKind.MOVIE) episode == null else
                episode != null && episode.season >= 0 && episode.episode > 0 &&
                    episode.id == "${title.imdbId}:${episode.season}:${episode.episode}"
        }) { "Invalid episode for this title." }

        val selected = synchronized(lock) {
            loadLocked(context)
            val existing = entries.value.associateBy(MovieDownload::key)
            val requested = episodes.map { MovieDownload(title.copy(episodes = emptyList()), it) }
                .distinctBy(MovieDownload::key).filter { existing[it.key]?.let { row ->
                    row.state == MovieDownloadState.FAILED || row.state == MovieDownloadState.CANCELLED
                } ?: true }
            if (requested.isNotEmpty()) {
                val keys = requested.map(MovieDownload::key).toSet()
                publishLocked(context, entries.value.filterNot { it.key in keys } + requested)
            }
            requested
        }
        startQueue(context, selected.map(MovieDownload::key))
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
        val savedEps = matching.mapNotNull(MovieDownload::episode)
            .distinctBy(MovieEpisode::id)
            .sortedWith(compareBy(MovieEpisode::season, MovieEpisode::episode))
        return if (best.kind == MovieKind.SERIES) best.copy(episodes = savedEps) else best
    }

    suspend fun refreshMetadata(context: Context, full: MovieTitle) = withContext(Dispatchers.IO) {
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

    fun completedFile(context: Context, title: MovieTitle, episode: MovieEpisode?): File? =
        items.value.firstOrNull { it.key == downloadKey(title.imdbId, episode) }
            ?.let { completedFile(context, it) }

    fun downloadCoverage(title: MovieTitle, episode: MovieEpisode?): MultiEpisodeCoverage? {
        if (episode == null) return null
        val row = items.value.firstOrNull { it.key == downloadKey(title.imdbId, episode) }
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
            replaceLocked(context, current.copy(state = MovieDownloadState.FAILED, progress = null,
                message = "The saved file is missing or incomplete."))
        }
    }

    suspend fun retry(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        val queued = synchronized(lock) {
            loadLocked(context)
            val current = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized false
            if (current.isActive || completedFile(context, current) != null) return@synchronized false
            destination(context, current)?.delete()
            val pending = MovieDownload(current.title, current.episode)
            publishLocked(context, entries.value.filterNot { it.key == item.key } + pending)
            true
        }
        if (queued) startQueue(context, listOf(item.key))
    }

    suspend fun cancel(context: Context, key: String) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val item = entries.value.firstOrNull { it.key == key && it.isActive } ?: return@synchronized
            replaceLocked(context, item.copy(state = MovieDownloadState.CANCELLED, progress = null,
                message = "Download canceled.", attempt = null))
        }
    }

    suspend fun delete(context: Context, item: MovieDownload) = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val entry = entries.value.firstOrNull { it.key == item.key } ?: return@synchronized
            val file = destination(context, entry)
            file?.let { NanamiCastSubtitleHelper.deleteSidecarForVideo(it) }
            if (file != null && file.exists() && !file.delete()) throw MovieDownloadException("Couldn't delete the saved file.")
            publishLocked(context, entries.value.filterNot { it.key == item.key })
        }
    }

    suspend fun deleteAllForTitle(context: Context, imdbId: String): Int = withContext(Dispatchers.IO) {
        synchronized(lock) {
            loadLocked(context)
            val matching = entries.value.filter { it.title.imdbId == imdbId }
            if (matching.isEmpty()) return@synchronized 0
            for (entry in matching) {
                val file = destination(context, entry)
                file?.let { NanamiCastSubtitleHelper.deleteSidecarForVideo(it) }
                if (file != null && file.exists()) {
                    file.delete()
                }
            }
            publishLocked(context, entries.value.filterNot { it.title.imdbId == imdbId })
            matching.size
        }
    }

    fun allowCellular(context: Context): Boolean = settings(context).getBoolean("allow_cellular", false)

    fun setAllowCellular(context: Context, allowed: Boolean) {
        settings(context).edit().putBoolean("allow_cellular", allowed).apply()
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
            val active = next.copy(state = MovieDownloadState.DOWNLOADING, message = "Finding sources…",
                attempt = UUID.randomUUID().toString())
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
            if (isCurrent(item)) replaceLocked(context,
                item.copy(state = MovieDownloadState.FAILED, progress = null, message = message, attempt = null))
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
            val extension = source.extension.lowercase().takeIf { it in extensions }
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
            if (!linked) Files.move(source.toPath(), destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            try {
                val coveredFileSlots = coverage?.takeIf { it.isMultiEpisode }?.fileEpisodes.orEmpty()
                val redundantQueuedKeys = if (coveredFileSlots.size >= 2 && item.episode != null) {
                    entries.value.filter { sibling ->
                        sibling.key != item.key &&
                            sibling.state == MovieDownloadState.QUEUED &&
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

    fun workDirectory(context: Context): File {
        val staging = staging(context)
        if (!staging.isDirectory && !staging.mkdirs()) throw MovieDownloadException("Couldn't prepare download storage.")
        return Files.createTempDirectory(staging.toPath(), "transfer-").toFile()
    }

    private fun startQueue(context: Context, keys: List<String>) {
        if (keys.isEmpty()) return
        try {
            ContextCompat.startForegroundService(context, Intent(context, MoviesDownloadService::class.java))
        } catch (failure: RuntimeException) {
            synchronized(lock) {
                val updated = entries.value.map { entry ->
                    if (entry.key in keys && entry.state == MovieDownloadState.QUEUED) {
                        entry.copy(state = MovieDownloadState.FAILED, message = "Open Downloads and tap Retry to start.")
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
        entries.value = pending.map { item ->
            when {
                item.state == MovieDownloadState.DOWNLOADING -> item.copy(state = MovieDownloadState.FAILED,
                    message = "Download interrupted. Tap Retry to start again.")
                item.state == MovieDownloadState.COMPLETE && completedFile(context, item) == null ->
                    item.copy(state = MovieDownloadState.FAILED, message = "The saved file is missing or incomplete.")
                else -> item
            }
        }
        staging(context).deleteRecursively()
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
    if (item.state == MovieDownloadState.COMPLETE) put("size", item.progress?.total)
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
            size.takeIf { it > 0 }?.let { MovieDownloadProgress(it, it) },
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
