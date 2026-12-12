package io.maru.manime.extensions

import io.maru.manime.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * English dub airing schedule and released-dub episode tracker for ongoing anime,
 * backed by the zero-auth community AniSchedule JSON feed (updated every 15 minutes).
 */
data class DubScheduleInfo(
    val anilistId: Int,
    val malId: Int? = null,
    val nextDubEpisode: Int? = null,
    val nextDubAtEpochSec: Long? = null,
    val delayedFromEpochSec: Long? = null,
    val delayedUntilEpochSec: Long? = null,
    val unaired: Boolean = false,
    val dubbedUpToEpisode: Int? = null,
    val totalEpisodes: Int? = null
) {
    fun isEpisodeKnownUndubbed(episodeNumber: Int): Boolean {
        val upTo = dubbedUpToEpisode ?: return false
        return episodeNumber > upTo
    }

    fun activeDelayUntilSec(nowSec: Long = System.currentTimeMillis() / 1000L): Long? {
        val until = delayedUntilEpochSec ?: return null
        return until.takeIf { it > nowSec }
    }

    fun upcomingDubCountdownLabel(nowSec: Long = System.currentTimeMillis() / 1000L): String? {
        val delayUntil = activeDelayUntilSec(nowSec)
        val ep = nextDubEpisode
        if (delayUntil != null) {
            val formatted = formatReleaseCountdown(delayUntil, nowSec) ?: return null
            return if (ep != null) "Dub Ep $ep delayed • $formatted" else "Dub delayed • $formatted"
        }
        val at = nextDubAtEpochSec ?: return null
        if (at <= nowSec) return null
        val formatted = formatReleaseCountdown(at, nowSec) ?: return null
        return when {
            unaired && ep != null -> "Dub premieres Ep $ep • $formatted"
            unaired -> "Dub premieres • $formatted"
            ep != null -> "Dub Ep $ep • $formatted"
            else -> "Next Dub • $formatted"
        }
    }
}

fun formatReleaseCountdown(targetEpochSec: Long, nowSec: Long = System.currentTimeMillis() / 1000L): String? {
    val diff = targetEpochSec - nowSec
    if (diff <= 0L) return null
    val days = diff / 86_400L
    val hours = (diff % 86_400L) / 3_600L
    val mins = (diff % 3_600L) / 60L
    return when {
        days > 0L && hours > 0L -> "in ${days}d ${hours}h"
        days > 0L -> "in ${days}d"
        hours > 0L && mins > 0L -> "in ${hours}h ${mins}m"
        hours > 0L -> "in ${hours}h"
        else -> "in ${mins.coerceAtLeast(1L)}m"
    }
}

internal object AniScheduleRepository {
    private const val DUB_SCHEDULE_URL =
        "https://raw.githubusercontent.com/RockinChaos/AniSchedule/master/raw/dub-schedule.json"
    private const val DUB_FEED_URL =
        "https://raw.githubusercontent.com/RockinChaos/AniSchedule/master/raw/dub-episode-feed.json"
    private const val CACHE_TTL_MS = 20L * 60L * 1_000L

    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build()

    private val mutex = Mutex()
    @Volatile
    private var cachedByAniListId: Map<Int, DubScheduleInfo> = emptyMap()
    @Volatile
    private var cachedByMalId: Map<Int, DubScheduleInfo> = emptyMap()
    @Volatile
    private var lastLoadedAtMs: Long = 0L

    suspend fun getDubSchedule(anilistId: Int, malId: Int? = null): DubScheduleInfo? {
        ensureLoaded()
        return cachedByAniListId[anilistId]
            ?: malId?.let { cachedByMalId[it] }
    }

    private suspend fun ensureLoaded() {
        val now = System.currentTimeMillis()
        if (cachedByAniListId.isNotEmpty() && now - lastLoadedAtMs < CACHE_TTL_MS) return
        mutex.withLock {
            val checkNow = System.currentTimeMillis()
            if (cachedByAniListId.isNotEmpty() && checkNow - lastLoadedAtMs < CACHE_TTL_MS) return
            withContext(Dispatchers.IO) {
                try {
                    val scheduleRaw = fetchJson(DUB_SCHEDULE_URL) ?: return@withContext
                    val feedRaw = runCatching { fetchJson(DUB_FEED_URL) }.getOrNull()
                    val parsed = parseDubSchedules(scheduleRaw, feedRaw, checkNow / 1000L)
                    if (parsed.isNotEmpty()) {
                        cachedByAniListId = parsed.associateBy { it.anilistId }
                        cachedByMalId = parsed.mapNotNull { info -> info.malId?.let { it to info } }.toMap()
                        lastLoadedAtMs = System.currentTimeMillis()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Fail silently offline or on transient CDN errors
                }
            }
        }
    }

    private suspend fun fetchJson(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "NanamiAnime-Android")
            .build()
        return client.newCall(req).readResponse { resp ->
            if (!resp.isSuccessful) return@readResponse null
            resp.body?.string()
        }
    }

    private fun parseIsoEpochSec(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        return runCatching { Instant.parse(raw.trim()).epochSecond }.getOrNull()
    }

    internal fun parseDubSchedules(
        scheduleJson: String,
        feedJson: String? = null,
        nowSec: Long = System.currentTimeMillis() / 1000L
    ): List<DubScheduleInfo> {
        val airedFromFeed = HashMap<Int, Int>()
        if (!feedJson.isNullOrBlank()) {
            runCatching {
                val arr = JSONArray(feedJson)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optInt("id", 0)
                    val epObj = o.optJSONObject("episode") ?: continue
                    val airedEp = epObj.optInt("aired", 0)
                    val airedAt = parseIsoEpochSec(epObj.optString("airedAt"))
                    if (id > 0 && airedEp > 0 && (airedAt == null || airedAt <= nowSec)) {
                        val prev = airedFromFeed[id] ?: 0
                        if (airedEp > prev) airedFromFeed[id] = airedEp
                    }
                }
            }
        }

        val arr = JSONArray(scheduleJson)
        val results = LinkedHashMap<Int, DubScheduleInfo>()
        for (i in 0 until arr.length()) {
            val item = arr.optJSONObject(i) ?: continue
            val mediaObj = item.optJSONObject("media")?.optJSONObject("media") ?: continue
            val anilistId = mediaObj.optInt("id", 0)
            if (anilistId <= 0) continue
            val malId = mediaObj.optInt("idMal", 0).takeIf { it > 0 }
            val epNum = item.optInt("episodeNumber", 0).takeIf { it > 0 }
            val epDateSec = parseIsoEpochSec(item.optString("episodeDate"))
            val delayedFromSec = parseIsoEpochSec(item.optString("delayedFrom"))
            val delayedUntilSec = parseIsoEpochSec(item.optString("delayedUntil"))
            val unaired = item.optBoolean("unaired", false)
            val totalEps = item.optInt("episodes", 0).takeIf { it > 0 }
                ?: mediaObj.optInt("episodes", 0).takeIf { it > 0 }

            // Derive highest already-dubbed episode cleanly from feed + schedule timestamp
            val feedMax = airedFromFeed[anilistId]
            val inferredFromSchedule = when {
                unaired -> 0
                epNum != null && epDateSec != null -> {
                    if (epDateSec <= nowSec) epNum else (epNum - 1).coerceAtLeast(0)
                }
                else -> null
            }
            val dubbedUpTo = listOfNotNull(feedMax, inferredFromSchedule).maxOrNull()

            // Determine next upcoming dub episode & timestamp
            var nextEp = epNum
            var nextAt = epDateSec
            if (nextAt != null && nextAt <= nowSec) {
                // Current episodeDate already passed; check if AniSchedule listed a future node in airingSchedule
                val nodes = mediaObj.optJSONObject("airingSchedule")?.optJSONArray("nodes")
                var foundFuture: Pair<Int, Long>? = null
                if (nodes != null) {
                    for (j in 0 until nodes.length()) {
                        val n = nodes.optJSONObject(j) ?: continue
                        val nEp = n.optInt("episode", 0)
                        val nAt = parseIsoEpochSec(n.optString("airingAt"))
                            ?: n.optLong("airingAt", 0L).takeIf { it > 0L }
                        if (nEp > 0 && nAt != null && nAt > nowSec) {
                            // Only advance if this is the next dub episode (weekly cadence ~7d after previous dub)
                            if (epNum == null || nEp == epNum + 1) {
                                foundFuture = nEp to nAt
                                break
                            }
                        }
                    }
                }
                if (foundFuture != null) {
                    nextEp = foundFuture.first
                    nextAt = foundFuture.second
                } else if (epNum != null && (totalEps == null || epNum < totalEps)) {
                    // Weekly dub cadence estimate (+7 days from last aired dub) only if series isn't finished
                    nextEp = epNum + 1
                    nextAt = epDateSec + 7L * 86_400L
                } else {
                    nextEp = null
                    nextAt = null
                }
            }

            results[anilistId] = DubScheduleInfo(
                anilistId = anilistId,
                malId = malId,
                nextDubEpisode = nextEp,
                nextDubAtEpochSec = nextAt,
                delayedFromEpochSec = delayedFromSec,
                delayedUntilEpochSec = delayedUntilSec,
                unaired = unaired,
                dubbedUpToEpisode = dubbedUpTo,
                totalEpisodes = totalEps
            )
        }
        return results.values.toList()
    }
}
