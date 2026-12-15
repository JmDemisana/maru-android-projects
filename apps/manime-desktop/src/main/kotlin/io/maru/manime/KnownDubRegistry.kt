package io.maru.manime

import io.maru.manime.extensions.CrunchyrollStreamEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/**
 * Desktop counterpart of Android's KnownDubRegistry so shared AniListClient and
 * CrunchyrollStreamEngine compile unmodified while persisting confirmed English Dub IDs
 * cleanly in %APPDATA%\NanamiAnime\known_dub_registry.json.
 */
object KnownDubRegistry {
    private val ioLock = Any()
    private val probeSemaphore = Semaphore(2)
    private val probedSessionMap = ConcurrentHashMap<Int, Boolean>()
    private val persistedTimestampMap = ConcurrentHashMap<Int, Long>()

    private val _dubbedIds = MutableStateFlow<Set<Int>>(emptySet())
    val dubbedIds: StateFlow<Set<Int>> = _dubbedIds.asStateFlow()

    @Volatile
    private var initialized = false

    private const val NEGATIVE_TTL_MS = 6L * 3600L * 1000L
    private const val POSITIVE_TTL_MS = 30L * 24L * 3600L * 1000L

    private fun dataDir(): File {
        val appData = System.getenv("APPDATA")?.takeIf { it.isNotBlank() }
            ?: System.getProperty("user.home")
        return File(appData, "NanamiAnime").also { it.mkdirs() }
    }

    private fun cacheFile(): File = File(dataDir(), "known_dub_registry.json")

    suspend fun ensureLoaded() = withContext(Dispatchers.IO) {
        synchronized(ioLock) {
            if (initialized) return@withContext
            readFromDisk(cacheFile())
            initialized = true
        }
    }

    fun recordKnownDub(mediaId: Int) {
        if (mediaId <= 0) return
        probedSessionMap[mediaId] = true
        persistedTimestampMap[mediaId] = System.currentTimeMillis()
        val current = _dubbedIds.value
        if (mediaId !in current) {
            _dubbedIds.value = current + mediaId
            synchronized(ioLock) {
                runCatching { writeToDisk(cacheFile()) }
            }
        }
    }

    fun isKnownDub(mediaId: Int): Boolean = mediaId in _dubbedIds.value

    suspend fun verifyCandidatesInBackground(
        candidates: List<AnimeMedia>,
        maxProbes: Int = 10
    ) = withContext(Dispatchers.IO) {
        ensureLoaded()
        val now = System.currentTimeMillis()
        for (media in candidates) {
            if (media.hasEnglishDub || media.mediaId in _dubbedIds.value) {
                recordKnownDub(media.mediaId)
            }
        }

        val toProbe = candidates
            .filter { media ->
                media.mediaId > 0 &&
                    !isExplicitAdultAnime(media.isAdult, media.genres) &&
                    !media.hasEnglishDub &&
                    media.mediaId !in _dubbedIds.value &&
                    !media.status.equals("NOT_YET_RELEASED", ignoreCase = true) &&
                    (media.latestAiredEpisode == null || media.latestAiredEpisode!! > 0) &&
                    shouldProbe(media.mediaId, now)
            }
            .sortedByDescending { it.isReleasing }
            .take(maxProbes)

        for (media in toProbe) {
            probeSemaphore.withPermit {
                try {
                    val status = CrunchyrollStreamEngine.checkStreamDubAvailability(
                        anilistId = media.mediaId,
                        animeTitle = media.title,
                        episodeNum = 1,
                        isMovie = media.format.equals("MOVIE", ignoreCase = true),
                        altTitles = media.candidateTitlesForStream
                    )
                    probedSessionMap[media.mediaId] = status.hasStreamDubOrDual
                    persistedTimestampMap[media.mediaId] = System.currentTimeMillis()
                    if (status.hasStreamDubOrDual) {
                        recordKnownDub(media.mediaId)
                    } else {
                        synchronized(ioLock) {
                            runCatching { writeToDisk(cacheFile()) }
                        }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun shouldProbe(mediaId: Int, nowMs: Long): Boolean {
        val prevResult = probedSessionMap[mediaId] ?: return true
        val ts = persistedTimestampMap[mediaId] ?: 0L
        val ttl = if (prevResult) POSITIVE_TTL_MS else NEGATIVE_TTL_MS
        return (nowMs - ts) >= ttl
    }

    private fun readFromDisk(file: File) {
        if (!file.isFile) return
        try {
            val raw = file.readText(Charsets.UTF_8)
            val arr = JSONArray(raw)
            val now = System.currentTimeMillis()
            val positives = LinkedHashSet<Int>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val id = o.optInt("id")
                if (id <= 0) continue
                val hasDub = o.optBoolean("dub", false)
                val ts = o.optLong("ts", 0L)
                val ttl = if (hasDub) POSITIVE_TTL_MS else NEGATIVE_TTL_MS
                if (now - ts < ttl) {
                    probedSessionMap[id] = hasDub
                    persistedTimestampMap[id] = ts
                    if (hasDub) positives += id
                }
            }
            if (positives.isNotEmpty()) {
                _dubbedIds.value = _dubbedIds.value + positives
            }
        } catch (_: Exception) {
        }
    }

    private fun writeToDisk(file: File) {
        val arr = JSONArray()
        for ((id, hasDub) in probedSessionMap) {
            val ts = persistedTimestampMap[id] ?: System.currentTimeMillis()
            arr.put(
                JSONObject().apply {
                    put("id", id)
                    put("dub", hasDub)
                    put("ts", ts)
                }
            )
        }
        val tmp = File(file.parentFile, "${file.name}.tmp")
        tmp.writeText(arr.toString(), Charsets.UTF_8)
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }
}
