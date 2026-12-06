package io.maru.manime.torrent

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import io.maru.manime.AnimeMedia
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.extensions.CrunchyEpisodeMeta
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException
import java.util.concurrent.ConcurrentHashMap

internal data class OfflineSeriesSnapshot(
    val media: AnimeMedia,
    val episodes: List<CrunchyEpisodeMeta> = emptyList()
)

data class OfflineEpisodeEntry(
    val mediaId: Int,
    val animeTitle: String,
    val episodeNumber: Int,
    val episodeTitle: String,
    val coverUrl: String?,
    val thumbnailUrl: String?,
    val audioType: String,
    val quality: String,
    val vaultFilePath: String,
    val sizeBytes: Long,
    val downloadedBytes: Long,
    val progressPercent: Int,
    val isCompleted: Boolean,
    val addedAt: Long,
    val failure: String? = null,
    val downloadSpeedKbps: Int = 0,
    val connectedPeers: Int = 0,
    val statusText: String? = null,
    val retryCandidatesJson: String? = null,
    val isAdultContent: Boolean? = null,
    val verifiedAdultEpisode: Boolean = false
)

internal fun OfflineEpisodeEntry.canPlayWithRating(isAdult: Boolean, hasKnownAdultRating: Boolean): Boolean =
    verifiedAdultEpisode || (!isAdult && isAdultContent != true && (hasKnownAdultRating || isAdultContent == false))

internal object OfflineVault {
    val lock = Any()
    private val entries = MutableStateFlow<List<OfflineEpisodeEntry>>(emptyList())
    val episodes = entries.asStateFlow()
    private var loaded = false
    private val metadataCache = ConcurrentHashMap<Int, OfflineSeriesSnapshot>()
    private var metadataLoaded = false

    private fun directory(context: Context) = File(context.filesDir, "offline_vault")

    fun preparedDirectory(context: Context): File = directory(context).also { dir ->
        check(dir.isDirectory || dir.mkdirs() || dir.isDirectory) { "Cannot create offline vault" }
        val marker = File(dir, ".nomedia")
        if (!marker.exists()) runCatching { marker.createNewFile() }
    }

    fun episodeFile(context: Context, mediaId: Int, episodeNumber: Int): File =
        offlineEpisodeFile(directory(context), mediaId, episodeNumber)

    private fun index(context: Context) = AtomicFile(File(directory(context), "vault_index.json"))
    private fun metadataIndex(context: Context) = AtomicFile(File(directory(context), "vault_meta.json"))

    private fun ensureMetadataLoadedLocked(context: Context) {
        if (metadataLoaded) return
        try {
            val raw = metadataIndex(context).readFully().toString(Charsets.UTF_8)
            readOfflineMetadataIndex(raw).forEach { metadataCache[it.media.mediaId] = it }
        } catch (_: FileNotFoundException) {
        } catch (e: Exception) {
            Log.w("OfflineVault", "Could not read offline series metadata", e)
        }
        metadataLoaded = true
    }

    fun getSeriesMetadata(context: Context, mediaId: Int): OfflineSeriesSnapshot? = synchronized(lock) {
        ensureMetadataLoadedLocked(context)
        metadataCache[mediaId]
    }

    fun saveSeriesMetadata(context: Context, media: AnimeMedia, episodes: List<CrunchyEpisodeMeta> = emptyList()) {
        synchronized(lock) {
            ensureMetadataLoadedLocked(context)
            val existing = metadataCache[media.mediaId]
            val mergedMedia = if (existing != null) {
                media.copy(
                    titleEnglish = media.titleEnglish ?: existing.media.titleEnglish,
                    titleRomaji = media.titleRomaji ?: existing.media.titleRomaji,
                    titleNative = media.titleNative ?: existing.media.titleNative,
                    coverUrl = media.coverUrl ?: existing.media.coverUrl,
                    bannerUrl = media.bannerUrl ?: existing.media.bannerUrl,
                    accentColor = media.accentColor ?: existing.media.accentColor,
                    episodes = media.episodes ?: existing.media.episodes,
                    format = media.format ?: existing.media.format,
                    status = media.status ?: existing.media.status,
                    season = media.season ?: existing.media.season,
                    seasonYear = media.seasonYear ?: existing.media.seasonYear,
                    averageScore = media.averageScore ?: existing.media.averageScore,
                    genres = media.genres.ifEmpty { existing.media.genres },
                    description = media.description?.takeIf { it.isNotBlank() } ?: existing.media.description,
                    hasEnglishDubCast = media.hasEnglishDubCast || existing.media.hasEnglishDubCast,
                    startDateYear = media.startDateYear ?: existing.media.startDateYear
                )
            } else media
            val mergedEpisodes = if (episodes.isNotEmpty()) episodes else existing?.episodes.orEmpty()
            metadataCache[media.mediaId] = OfflineSeriesSnapshot(mergedMedia, mergedEpisodes)
            runCatching {
                preparedDirectory(context)
                persistMetadataLocked(context)
            }.onFailure { Log.w("OfflineVault", "Could not persist offline series metadata", it) }
        }
    }

    private fun persistMetadataLocked(context: Context) {
        val data = JSONArray()
        for (snap in metadataCache.values) {
            val m = snap.media
            data.put(JSONObject().apply {
                put("mediaId", m.mediaId)
                put("title", m.title)
                put("titleEnglish", m.titleEnglish ?: "")
                put("titleRomaji", m.titleRomaji ?: "")
                put("titleNative", m.titleNative ?: "")
                put("coverUrl", m.coverUrl ?: "")
                put("bannerUrl", m.bannerUrl ?: "")
                put("accentColor", m.accentColor ?: "")
                m.episodes?.let { put("episodes", it) }
                put("format", m.format ?: "")
                put("status", m.status ?: "")
                put("season", m.season ?: "")
                m.seasonYear?.let { put("seasonYear", it) }
                m.startDateYear?.let { put("startDateYear", it) }
                m.averageScore?.let { put("averageScore", it) }
                put("genres", JSONArray(m.genres))
                put("description", m.description ?: "")
                put("isAdult", m.isAdult)
                put("hasKnownAdultRating", m.hasKnownAdultRating)
                put("hasEnglishDubCast", m.hasEnglishDubCast)
                put("episodeList", JSONArray().apply {
                    snap.episodes.forEach { ep ->
                        put(JSONObject().apply {
                            put("episodeNumber", ep.episodeNumber)
                            put("seasonNumber", ep.seasonNumber)
                            put("title", ep.title)
                            put("overview", ep.overview ?: "")
                            put("thumbnail", ep.thumbnail ?: "")
                            put("airDate", ep.airDate ?: "")
                            ep.durationMinutes?.let { put("durationMinutes", it) }
                        })
                    }
                })
            })
        }
        val atomic = metadataIndex(context)
        val output = atomic.startWrite()
        try {
            output.write(data.toString().toByteArray(Charsets.UTF_8))
            atomic.finishWrite(output)
        } catch (e: Exception) {
            atomic.failWrite(output)
            throw e
        }
    }

    fun load(context: Context): List<OfflineEpisodeEntry> = synchronized(lock) {
        if (!loaded) {
            entries.value = try {
                readOfflineIndex(directory(context), index(context).readFully().toString(Charsets.UTF_8))
            } catch (_: FileNotFoundException) {
                emptyList()
            } catch (e: Exception) {
                Log.w("OfflineVault", "Could not read the offline index", e)
                emptyList()
            }
            loaded = true
        }
        entries.value
    }

    fun getCompleted(context: Context, mediaId: Int, episodeNumber: Int): OfflineEpisodeEntry? = synchronized(lock) {
        val entry = load(context).firstOrNull {
            it.mediaId == mediaId && it.episodeNumber == episodeNumber && it.isCompleted
        } ?: return@synchronized null
        val file = episodeFile(context, mediaId, episodeNumber)
        if (file.isFile && file.length() == entry.sizeBytes) return@synchronized entry
        update(context, entry.copy(
            isCompleted = false,
            failure = "The saved file is missing or incomplete. Download this episode again."
        ))
        null
    }

    fun update(context: Context, entry: OfflineEpisodeEntry) {
        synchronized(lock) {
            val next = load(context).toMutableList()
            val position = next.indexOfFirst { it.mediaId == entry.mediaId && it.episodeNumber == entry.episodeNumber }
            if (position >= 0) next[position] = entry else next.add(0, entry)
            if (entry.isCompleted) persist(context, next)
            entries.value = next
        }
    }

    fun applyAdultRatings(context: Context, ratings: Map<Int, Boolean>) = synchronized(lock) {
        val current = load(context)
        val updated = current.map { entry ->
            val rating = ratings[entry.mediaId]
            if (entry.isCompleted && entry.isAdultContent == null && rating != null) {
                entry.copy(isAdultContent = rating)
            } else entry
        }
        if (updated != current) {
            persist(context, updated)
            entries.value = updated
        }
    }

    fun delete(context: Context, mediaId: Int, episodeNumber: Int): Boolean = synchronized(lock) {
        val current = load(context)
        val entry = current.firstOrNull {
            it.mediaId == mediaId && it.episodeNumber == episodeNumber
        } ?: return@synchronized true
        val file = episodeFile(context, mediaId, episodeNumber)
        if (file.exists() && !file.delete()) return@synchronized false
        NanamiCastSubtitleHelper.deleteSidecarForVideo(file)

        val next = current - entry
        entries.value = next
        if (next.none { it.mediaId == mediaId }) {
            ensureMetadataLoadedLocked(context)
            if (metadataCache.remove(mediaId) != null) {
                runCatching { persistMetadataLocked(context) }
            }
        }
        if (entry.isCompleted) {
            // The loader skips missing files even if index refresh fails.
            runCatching { persist(context, next) }
                .onFailure { Log.w("OfflineVault", "Could not refresh the index after deleting an episode", it) }
        }
        true
    }

    fun deleteSeries(context: Context, mediaId: Int): Int = synchronized(lock) {
        val current = load(context)
        val matching = current.filter { it.mediaId == mediaId }
        if (matching.isEmpty()) return@synchronized 0
        var hadCompleted = false
        for (entry in matching) {
            if (entry.isCompleted) hadCompleted = true
            val file = episodeFile(context, mediaId, entry.episodeNumber)
            if (file.exists()) file.delete()
            NanamiCastSubtitleHelper.deleteSidecarForVideo(file)
        }
        val next = current.filterNot { it.mediaId == mediaId }
        entries.value = next
        ensureMetadataLoadedLocked(context)
        if (metadataCache.remove(mediaId) != null) {
            runCatching { persistMetadataLocked(context) }
        }
        if (hadCompleted) {
            runCatching { persist(context, next) }
                .onFailure { Log.w("OfflineVault", "Could not refresh the index after deleting a series", it) }
        }
        matching.size
    }

    private fun persist(context: Context, allEntries: List<OfflineEpisodeEntry>) {
        val data = JSONArray()
        for (entry in allEntries) {
            if (!entry.isCompleted) continue
            data.put(JSONObject().apply {
                put("mediaId", entry.mediaId)
                put("animeTitle", entry.animeTitle)
                put("episodeNumber", entry.episodeNumber)
                put("episodeTitle", entry.episodeTitle)
                put("coverUrl", entry.coverUrl ?: "")
                put("thumbnailUrl", entry.thumbnailUrl ?: "")
                put("audioType", entry.audioType)
                put("quality", entry.quality)
                put("vaultFilePath", entry.vaultFilePath)
                put("sizeBytes", entry.sizeBytes)
                put("downloadedBytes", entry.downloadedBytes)
                put("progressPercent", entry.progressPercent)
                put("isCompleted", entry.isCompleted)
                put("addedAt", entry.addedAt)
                entry.isAdultContent?.let { put("isAdultContent", it) }
                if (entry.verifiedAdultEpisode) put("verifiedAdultEpisode", true)
            })
        }
        val index = index(context)
        val output = index.startWrite()
        try {
            output.write(data.toString().toByteArray(Charsets.UTF_8))
            index.finishWrite(output)
        } catch (e: Exception) {
            index.failWrite(output)
            throw e
        }
    }
}

private fun offlineEpisodeFile(vaultDir: File, mediaId: Int, episodeNumber: Int): File =
    File(vaultDir, "ep_${mediaId}_${episodeNumber}.nanami")

internal fun readOfflineIndex(vaultDir: File, json: String): List<OfflineEpisodeEntry> {
    val array = JSONArray(json)
    return (0 until array.length()).mapNotNull { position ->
        val saved = array.optJSONObject(position) ?: return@mapNotNull null
        val mediaId = saved.optInt("mediaId")
        val episodeNumber = saved.optInt("episodeNumber")
        if (!saved.optBoolean("isCompleted") || mediaId <= 0 || episodeNumber <= 0) {
            return@mapNotNull null
        }
        val file = offlineEpisodeFile(vaultDir, mediaId, episodeNumber)
        val size = saved.optLong("sizeBytes", file.length())
        if (size <= 0 || !file.isFile || file.length() != size) return@mapNotNull null

        OfflineEpisodeEntry(
            mediaId = mediaId,
            animeTitle = saved.optString("animeTitle", "Anime"),
            episodeNumber = episodeNumber,
            episodeTitle = saved.optString("episodeTitle", "Episode $episodeNumber"),
            coverUrl = saved.optString("coverUrl").takeIf { it.isNotBlank() },
            thumbnailUrl = saved.optString("thumbnailUrl").takeIf { it.isNotBlank() },
            audioType = saved.optString("audioType", "SUB"),
            quality = saved.optString("quality", "1080p"),
            vaultFilePath = file.absolutePath,
            sizeBytes = size,
            downloadedBytes = size,
            progressPercent = 100,
            isCompleted = true,
            addedAt = saved.optLong("addedAt", file.lastModified()),
            isAdultContent = saved.opt("isAdultContent") as? Boolean,
            verifiedAdultEpisode = saved.optBoolean("verifiedAdultEpisode")
        )
    }.distinctBy { it.mediaId to it.episodeNumber }
}

private fun readOfflineMetadataIndex(json: String): List<OfflineSeriesSnapshot> {
    val array = JSONArray(json)
    return (0 until array.length()).mapNotNull { i ->
        val obj = array.optJSONObject(i) ?: return@mapNotNull null
        val mediaId = obj.optInt("mediaId")
        if (mediaId <= 0) return@mapNotNull null
        val genresArr = obj.optJSONArray("genres")
        val genres = if (genresArr != null) {
            (0 until genresArr.length()).mapNotNull { g -> genresArr.optString(g).takeIf { it.isNotBlank() } }
        } else emptyList()
        val media = AnimeMedia(
            mediaId = mediaId,
            title = obj.optString("title", "Anime"),
            titleEnglish = obj.optString("titleEnglish").takeIf { it.isNotBlank() },
            titleRomaji = obj.optString("titleRomaji").takeIf { it.isNotBlank() },
            coverUrl = obj.optString("coverUrl").takeIf { it.isNotBlank() },
            bannerUrl = obj.optString("bannerUrl").takeIf { it.isNotBlank() },
            accentColor = obj.optString("accentColor").takeIf { it.isNotBlank() },
            episodes = obj.optInt("episodes").takeIf { it > 0 },
            format = obj.optString("format").takeIf { it.isNotBlank() },
            status = obj.optString("status").takeIf { it.isNotBlank() },
            season = obj.optString("season").takeIf { it.isNotBlank() },
            seasonYear = obj.optInt("seasonYear").takeIf { it > 0 },
            averageScore = obj.optInt("averageScore").takeIf { it > 0 },
            genres = genres,
            description = obj.optString("description").takeIf { it.isNotBlank() },
            siteUrl = null,
            isAdult = obj.optBoolean("isAdult", false),
            nextEpisode = null,
            nextEpisodeAt = null,
            externalLinks = emptyList(),
            listEntryId = null,
            listStatus = null,
            progress = 0,
            score = null,
            notes = null,
            isPrivate = false,
            updatedAt = null,
            hasEnglishDubCast = obj.optBoolean("hasEnglishDubCast", false),
            titleNative = obj.optString("titleNative").takeIf { it.isNotBlank() },
            startDateYear = obj.optInt("startDateYear").takeIf { it > 0 },
            hasKnownAdultRating = obj.optBoolean("hasKnownAdultRating", true)
        )
        val epArr = obj.optJSONArray("episodeList")
        val eps = if (epArr != null) {
            (0 until epArr.length()).mapNotNull { e ->
                val epObj = epArr.optJSONObject(e) ?: return@mapNotNull null
                val epNum = epObj.optInt("episodeNumber")
                if (epNum <= 0) return@mapNotNull null
                CrunchyEpisodeMeta(
                    episodeNumber = epNum,
                    seasonNumber = epObj.optInt("seasonNumber", 1).coerceAtLeast(1),
                    title = epObj.optString("title", "Episode $epNum"),
                    overview = epObj.optString("overview").takeIf { it.isNotBlank() },
                    thumbnail = epObj.optString("thumbnail").takeIf { it.isNotBlank() },
                    airDate = epObj.optString("airDate").takeIf { it.isNotBlank() },
                    durationMinutes = epObj.optInt("durationMinutes").takeIf { it > 0 }
                )
            }
        } else emptyList()
        OfflineSeriesSnapshot(media = media, episodes = eps)
    }
}
