package io.maru.manime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

internal fun aniListVariables(variables: Map<String, Any?>): JSONObject = JSONObject().apply {
    for ((key, value) in variables) if (value != null) put(key, JSONObject.wrap(value))
}

data class AniListContentOptions(
    val displayAdultContent: Boolean,
    val includeAdultContentInSearch: Boolean,
    val displayAdultActivities: Boolean
)

internal fun parseAniListContentOptions(json: JSONObject) = AniListContentOptions(
    displayAdultContent = json.optBoolean("displayAdultContent"),
    includeAdultContentInSearch = json.optBoolean("includeAdultContentInSearch"),
    displayAdultActivities = json.optBoolean("displayAdultActivities")
)

data class AniListUser(
    val id: Int,
    val name: String,
    val avatarUrl: String?,
    val scoreFormat: String = "POINT_100", // POINT_100 | POINT_10_DECIMAL | POINT_10 | POINT_5 | POINT_3
    val contentOptions: AniListContentOptions? = null
)

data class AniListProfile(
    val id: Int,
    val name: String,
    val avatar: String?,
    val banner: String?,
    val about: String?,
    val animeCount: Int,
    val minutesWatched: Int,
    val meanScore: Double,
    val isFollowing: Boolean = false,
    val isFollower: Boolean = false
)

internal enum class AniListPeopleList(val field: String) {
    FOLLOWING("following"),
    FOLLOWERS("followers")
}

internal data class AniListPeoplePage(val users: List<AniListProfile>, val hasNextPage: Boolean)

class AniListRequestException(
    val status: Int,
    message: String,
    val retryAfterSeconds: Int? = null
) : IllegalStateException(message)

internal fun parseAniListRetryAfterSeconds(
    retryAfterHeader: String?,
    resetEpochHeader: String?,
    nowSec: Long = System.currentTimeMillis() / 1000L,
    defaultSeconds: Int = 90
): Int {
    retryAfterHeader?.trim()?.toIntOrNull()?.let { sec ->
        if (sec > 0) return sec.coerceIn(1, 180)
    }
    resetEpochHeader?.trim()?.toLongOrNull()?.let { resetEpoch ->
        val delta = (resetEpoch - nowSec).toInt()
        if (delta > 0) return delta.coerceIn(1, 180)
    }
    return defaultSeconds
}

internal const val ANILIST_RATE_LIMIT_MESSAGE =
    "Results cannot be loaded at the moment. That's not your internet, that is AniList hitting rate limits. There's probably a lot of people currently using the app. This doesn't happen often."

internal fun isAniListRateLimitError(error: Throwable?): Boolean =
    (error as? AniListRequestException)?.status == 429

internal fun describeAniListFailure(
    error: Throwable?,
    fallback: String,
    countdownSeconds: Int? = null
): String {
    if (isAniListRateLimitError(error) || (error == null && AniListClient.isRateLimited)) {
        return if (countdownSeconds != null && countdownSeconds > 0) {
            "$ANILIST_RATE_LIMIT_MESSAGE\nTrying again in ${countdownSeconds}s…"
        } else {
            ANILIST_RATE_LIMIT_MESSAGE
        }
    }
    if (error is AniListRequestException && error.status in 500..599) {
        return "AniList servers are temporarily unavailable (HTTP ${error.status})."
    }
    return when (error) {
        is java.net.SocketTimeoutException,
        is java.io.InterruptedIOException -> "Your network might be too slow. Couldn't reach AniList in time."
        is java.net.UnknownHostException,
        is java.net.ConnectException,
        is java.net.NoRouteToHostException -> "Couldn't connect to AniList. Check your internet connection."
        else -> fallback
    }
}

internal fun describeAniListSearchFailure(
    error: Throwable?,
    countdownSeconds: Int? = null
): String {
    if (error == null && !AniListClient.isRateLimited) return "Couldn't load search results."
    return describeAniListFailure(
        error = error,
        fallback = "Couldn't load search results. Your network might be too slow.",
        countdownSeconds = countdownSeconds
    )
}

data class AnimeMedia(
    val mediaId: Int,
    val title: String,
    val titleEnglish: String?,
    val titleRomaji: String?,
    val coverUrl: String?,
    val bannerUrl: String?,
    val accentColor: String?,
    val episodes: Int?,
    val format: String?,
    val status: String?,
    val season: String?,
    val seasonYear: Int?,
    val averageScore: Int?,
    val genres: List<String>,
    val description: String?,
    val siteUrl: String?,
    val isAdult: Boolean,
    val nextEpisode: Int?,
    val nextEpisodeAt: Long?,
    val externalLinks: List<ExternalLink>,
    val listEntryId: Int?,
    val listStatus: String?,
    val progress: Int,
    val score: Double?,
    val notes: String?,
    val isPrivate: Boolean,
    val updatedAt: Long?,
    val hasEnglishDubCast: Boolean = false,
    val relationType: String? = null,
    val tags: List<MediaTag> = emptyList(),
    val trailerYoutubeId: String? = null,
    val titleNative: String? = null,
    val startDateYear: Int? = null,
    val startDateMonth: Int? = null,
    val startDateDay: Int? = null,
    val createdAt: Long? = null,
    val hasKnownAdultRating: Boolean = true,
    val synonyms: List<String> = emptyList()
) {
    val releaseSortKey: Long
        get() {
            val y = startDateYear ?: seasonYear ?: 0
            val m = startDateMonth ?: when (season?.uppercase()) {
                "WINTER" -> 1
                "SPRING" -> 4
                "SUMMER" -> 7
                "FALL" -> 10
                else -> 0
            }
            val d = startDateDay ?: 1
            return if (y > 0) y.toLong() * 10000L + m * 100L + d else 0L
        }

    val addedToListSortKey: Long
        get() = createdAt?.takeIf { it > 0 } ?: updatedAt?.takeIf { it > 0 } ?: listEntryId?.toLong() ?: 0L

    /** Romaji leads provider searches. Explicit adult titles retain their full catalog aliases. */
    val candidateTitlesForStream: List<String>
        get() = if (isExplicitAdultAnime(isAdult, genres)) {
            (listOfNotNull(titleRomaji, titleEnglish, titleNative, title) + synonyms)
                .map(String::trim)
                .filter(String::isNotEmpty)
                .distinctBy { it.lowercase(java.util.Locale.ROOT) }
        } else {
            buildProviderCandidateTitles(titleRomaji, titleNative, titleEnglish, title, synonyms)
        }

    val isReleasing: Boolean get() = status.equals("RELEASING", ignoreCase = true)

    val hasUncertainReleaseCount: Boolean get() = !status.equals("FINISHED", ignoreCase = true)

    val hasEnglishDub: Boolean get() = hasEnglishDubCast || KnownDubRegistry.isKnownDub(mediaId) || externalLinks.any { it.isEnglishDub }

    internal val isVisibleWithNsfwHidden: Boolean
        get() = hasKnownAdultRating && !isExplicitAdultAnime(isAdult, genres)

    val contentAdvisory: ContentAdvisory get() = deriveContentAdvisory(isAdult, genres, tags)

    val isMusicOrConcert: Boolean
        get() = format.equals("MUSIC", ignoreCase = true) ||
            tags.any {
                it.name.contains("concert", true) ||
                    it.name.contains("band", true) ||
                    (it.name.contains("idol", true) && format.equals("SPECIAL", true))
            } ||
            title.contains(" Live ", ignoreCase = true) ||
            title.contains("Concert", ignoreCase = true) ||
            title.endsWith(" Live", ignoreCase = true)

    val isStandaloneFeature: Boolean
        get() {
            val fmt = format?.uppercase().orEmpty()
            return fmt == "MOVIE" || fmt == "MUSIC" ||
                (fmt in setOf("SPECIAL", "OVA", "ONA") && (episodes ?: 1) <= 1)
        }

    val latestAiredEpisode: Int? get() {
        return latestReleasedEpisode(status, episodes, nextEpisode)
    }
}

internal fun List<AnimeMedia>.filterNsfw(hideNsfwContent: Boolean): List<AnimeMedia> =
    if (hideNsfwContent) filter { it.isVisibleWithNsfwHidden } else this

data class ExternalLink(
    val id: Int,
    val url: String,
    val site: String,
    val type: String,
    val language: String?
) {
    /**
     * Note: AniList sets `language = "English"` on English-region streaming sites (e.g. Crunchyroll, HIDIVE)
     * even for sub-only simulcasts. Never treat `language == "English"` alone as proof of an English dub!
     */
    val isEnglishDub: Boolean get() {
        if (!type.equals("STREAMING", ignoreCase = true)) return false
        val isExplicitEnglishSite = site.contains("English", ignoreCase = true) && site.contains("Dub", ignoreCase = true)
        val isExplicitEnglishUrl = (url.contains("english", ignoreCase = true) && url.contains("dub", ignoreCase = true)) ||
                                   url.contains("/en-dub", ignoreCase = true) ||
                                   url.contains("en_dub", ignoreCase = true)
        return isExplicitEnglishSite || isExplicitEnglishUrl
    }
}

internal fun cleanAnimeTitle(raw: String): String {
    var s = raw.trim()
    s = s.replace('×', 'x').replace('✕', 'x').replace('✖', 'x')
    s = s.replace(Regex("[♥♡★☆♪♫♦♠♣]"), "")
    s = s.replace(Regex("(?i)\\s*\\((?:tv|ova|oad|ona|movie|special|specials|bd|preview|raw)\\)"), "")
    s = s.replace(Regex("(?i)\\s*:\\s*seasons?\\s*\\d+(?:-\\d+)?"), "")
    s = s.replace(Regex("(?i)\\s+seasons?\\s*(?:[ivx]+|\\d+(?:-\\d+)?)"), "")
    s = s.replace(Regex("(?i)\\s+\\d+(?:st|nd|rd|th)\\s+season"), "")
    s = s.replace(Regex("\\s+"), " ")
    s = s.replace(Regex("[\\s!?.:~-]+$"), "")
    return s.trim()
}

internal fun buildProviderCandidateTitles(
    titleRomaji: String?,
    titleNative: String?,
    titleEnglish: String?,
    displayTitle: String,
    synonyms: List<String> = emptyList()
): List<String> {
    val result = mutableListOf<String>()
    fun pushWithVariants(raw: String?) {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return
        result += trimmed
        val symbolNormalized = trimmed
            .replace('×', 'x').replace('✕', 'x')
            .replace(Regex("[♥♡★☆♪♫]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (symbolNormalized.isNotEmpty() && symbolNormalized != trimmed) {
            result += symbolNormalized
        }
        val cleaned = cleanAnimeTitle(trimmed)
        if (cleaned.isNotEmpty() && cleaned != trimmed) {
            result += cleaned
        }
        val withoutTheAnimation = cleaned.replace(Regex("(?i)\\s+the\\s+animation$"), "").trim()
        if (withoutTheAnimation.length >= 4 && withoutTheAnimation != cleaned) {
            result += withoutTheAnimation
        }
        // Main Romaji/title prefix before subtitle separator (e.g. "Eroge!: H mo Game mo..." -> "Eroge!")
        val prefix = symbolNormalized.split(':', '～', '~').firstOrNull()?.trim()
            ?.let(::cleanAnimeTitle)
        if (prefix != null && prefix.length >= 5 && !prefix.equals(cleaned, ignoreCase = true)) {
            result += prefix
        }
    }

    // Give each catalog spelling a chance before spending requests on variants.
    result += listOfNotNull(titleRomaji, titleEnglish, titleNative, displayTitle)
        .map(String::trim).filter(String::isNotEmpty)
    pushWithVariants(titleRomaji)
    // 2. Latin/Romanized synonyms next (skipping Hangul/Cyrillic/Spanish clutter if non-ASCII non-Japanese)
    val asciiSynonyms = synonyms.filter { syn -> syn.any { it in 'A'..'Z' || it in 'a'..'z' } }
    for (syn in asciiSynonyms.take(4)) {
        pushWithVariants(syn)
    }
    pushWithVariants(titleNative)
    pushWithVariants(titleEnglish)
    if (!displayTitle.equals(titleEnglish, ignoreCase = true) && !displayTitle.equals(titleRomaji, ignoreCase = true)) {
        pushWithVariants(displayTitle)
    }

    val seenLower = HashSet<String>()
    return result.filter { seenLower.add(it.lowercase()) }
}

internal data class AniListSeasonContext(
    val mediaId: Int,
    val inferredSeasonNumber: Int = 1,
    val seasonsSpanned: Int = 1,
    val prequelEpisodeOffset: Int = 0,
    val rootPrequelMediaId: Int? = null,
    val directPrequelMediaId: Int? = null,
    val directSequelMediaId: Int? = null,
    val totalEpisodes: Int? = null
)

internal fun inferSeasonsSpannedFromTitle(vararg titles: String?): Int {
    val rangeRegex = Regex("(?i)\\bseasons?\\s*(\\d+)\\s*[-~]\\s*(\\d+)\\b")
    for (t in titles) {
        if (t.isNullOrBlank()) continue
        val m = rangeRegex.find(t) ?: continue
        val start = m.groupValues[1].toIntOrNull() ?: continue
        val end = m.groupValues[2].toIntOrNull() ?: continue
        if (end >= start && end - start in 1..10) return end - start + 1
    }
    return 1
}

internal fun extractExplicitSeasonFromTitle(vararg titles: String?): Int? {
    val patterns = listOf(
        Regex("(?i)\\bseason\\s*(\\d{1,2})\\b(?!\\s*[-~]\\s*\\d)"),
        Regex("(?i)\\b(\\d{1,2})(?:st|nd|rd|th)\\s+season\\b"),
        Regex("(?i)\\bs(\\d{1,2})\\b(?!\\s*[-~]\\s*(?:s?\\d))"),
        Regex("(?i)\\bseason\\s*(ii|iii|iv|v|vi)\\b")
    )
    for (t in titles) {
        if (t.isNullOrBlank()) continue
        // Do not treat combined "Seasons 1-2" as single season 1
        if (Regex("(?i)\\bseasons?\\s*\\d+\\s*[-~]\\s*\\d+").containsMatchIn(t)) continue
        for (regex in patterns) {
            val match = regex.find(t) ?: continue
            val raw = match.groupValues[1].lowercase()
            val num = when (raw) {
                "ii" -> 2
                "iii" -> 3
                "iv" -> 4
                "v" -> 5
                "vi" -> 6
                else -> raw.toIntOrNull()
            }
            if (num != null && num in 2..20) return num
        }
    }
    return null
}

data class VoiceActor(
    val id: Int,
    val name: String,
    val image: String?,
    val language: String
)

data class CastMember(
    val characterId: Int,
    val characterName: String,
    val characterNameNative: String?,
    val characterImage: String?,
    val role: String?,
    val japaneseVa: VoiceActor?,
    val englishVa: VoiceActor?
)

data class StaffWorks(
    val staffId: Int,
    val name: String,
    val nameNative: String?,
    val image: String?,
    val language: String?,
    val works: List<AnimeMedia>
)

data class FriendAnimeStatus(
    val id: Int,
    val userId: Int,
    val userName: String,
    val userAvatar: String?,
    val status: String,
    val progress: String?,
    val createdAt: Long
)

data class AniListActivity(
    val id: Int,
    val userId: Int,
    val userName: String,
    val userAvatar: String?,
    val type: String,
    val status: String?,
    val progress: String?,
    val text: String?,
    val mediaTitle: String?,
    val mediaCover: String?,
    val rawMedia: AnimeMedia?,
    val replyCount: Int,
    val likeCount: Int,
    val isLiked: Boolean = false,
    val createdAt: Long
)

data class ActivityReply(
    val id: Int,
    val userId: Int,
    val userName: String,
    val userAvatar: String?,
    val text: String,
    val likeCount: Int,
    val isLiked: Boolean = false,
    val createdAt: Long
)

data class StreamingEpisode(
    val episodeNumber: Int,
    val title: String?,
    val thumbnail: String?,
    val site: String?,
    val url: String?
)

data class SearchPage(
    val results: List<AnimeMedia>,
    val hasNextPage: Boolean,
    val total: Int?
)

object AniListClient {
    private const val ENDPOINT = "https://graphql.anilist.co"
    const val MASTER_CLIENT_ID = "52524"
    const val REDIRECT_URI = "https://maruchan.pages.dev/anilist-integration"
    private const val TOKEN_EXCHANGE_URL = "https://maruchan.pages.dev/api/anilist-token"
    private const val TOKEN_EXCHANGE_FALLBACK_URL = "https://maru-api-wine.vercel.app/api/anilist-token"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    private val dubCastCache = ConcurrentHashMap<Int, Boolean>()

    // Rate-limit proofing: bounded LRU TTL cache + 6h stale-if-error + in-flight dedup + adaptive pacer.
    private data class CachedGraphQL(
        val dataJson: String,
        val storedAtMs: Long,
        val freshTtlMs: Long
    )

    private data class NetworkQueryResult(
        val dataJson: String,
        val fromStaleFallback: Boolean
    )

    private const val MAX_QUERY_CACHE_ENTRIES = 240
    private const val PUBLIC_CACHE_TTL_MS = 5 * 60_000L
    private const val AUTH_CACHE_TTL_MS = 90_000L
    private const val STALE_IF_ERROR_TTL_MS = 6 * 60 * 60_000L

    private val cacheLock = Any()
    private val queryCache = object : LinkedHashMap<String, CachedGraphQL>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedGraphQL>?): Boolean {
            return size > MAX_QUERY_CACHE_ENTRIES
        }
    }
    private val inFlightLock = Any()
    private val inFlightQueries = HashMap<String, CompletableDeferred<String>>()
    private val clientScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val requestSemaphore = Semaphore(2)
    private val pacerMutex = Mutex()
    private var lastRequestAtMs = 0L
    private val rateLimitRemaining = AtomicInteger(30)
    private val rateLimitResetEpochSec = AtomicLong(0L)
    private val rateLimitedUntilMs = AtomicLong(0L)

    val isRateLimited: Boolean
        get() = System.currentTimeMillis() < rateLimitedUntilMs.get()

    fun rateLimitCooldownRemainingSec(): Int {
        val leftMs = rateLimitedUntilMs.get() - System.currentTimeMillis()
        return if (leftMs <= 0L) 0 else ((leftMs + 999L) / 1000L).toInt().coerceAtLeast(1)
    }

    private fun buildQueryCacheKey(gql: String, varsJson: JSONObject, token: String?): String {
        val authScope = if (token.isNullOrBlank()) "anon" else "tok:${token.hashCode()}"
        val normalizedGql = gql.replace(Regex("\\s+"), " ").trim()
        return "$authScope|$normalizedGql|$varsJson"
    }

    private fun getCachedEntry(key: String): CachedGraphQL? = synchronized(cacheLock) {
        queryCache[key]
    }

    private fun putCachedEntry(key: String, entry: CachedGraphQL) = synchronized(cacheLock) {
        queryCache[key] = entry
    }

    private fun invalidateCacheAfterMutation() = synchronized(cacheLock) {
        val it = queryCache.entries.iterator()
        while (it.hasNext()) {
            val k = it.next().key
            if (k.startsWith("tok:") || k.contains("Activity") || k.contains("MediaList") || k.contains("Viewer")) {
                it.remove()
            }
        }
    }

    internal fun resetRateLimitAndCacheForTests() {
        synchronized(cacheLock) { queryCache.clear() }
        rateLimitRemaining.set(30)
        rateLimitResetEpochSec.set(0L)
        rateLimitedUntilMs.set(0L)
    }

    suspend fun exchangeAuthCode(code: String): String? {
        val payload = JSONObject().apply {
            put("code", code)
            put("clientId", MASTER_CLIENT_ID)
            put("redirectUri", REDIRECT_URI)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)

        for (endpoint in listOf(TOKEN_EXCHANGE_URL, TOKEN_EXCHANGE_FALLBACK_URL)) {
            try {
                val req = Request.Builder()
                    .url(endpoint)
                    .post(payload)
                    .header("Content-Type", "application/json")
                    .header("Accept", "application/json")
                    .build()
                val token = client.newCall(req).readResponse { response ->
                    if (response.isSuccessful) {
                        response.body?.string()?.let { JSONObject(it).optNullableString("access_token") }
                    } else null
                }
                if (token != null) return token
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
        return null
    }

    fun JSONObject?.optNullableString(name: String): String? {
        if (this == null || isNull(name)) return null
        val s = optString(name, "").trim()
        return if (s.isEmpty() || s.equals("null", ignoreCase = true)) null else s
    }

    private suspend fun paceNextRequest(isMutation: Boolean) {
        val now = System.currentTimeMillis()
        val cooldownLeftMs = rateLimitedUntilMs.get() - now
        if (cooldownLeftMs > 0L) {
            if (!isMutation && cooldownLeftMs > 8_000L) {
                val secs = ((cooldownLeftMs + 999L) / 1000L).toInt().coerceAtLeast(1)
                throw AniListRequestException(429, ANILIST_RATE_LIMIT_MESSAGE, secs)
            }
            delay(cooldownLeftMs + 250L)
        }

        val waitMs = pacerMutex.withLock {
            val current = System.currentTimeMillis()
            val remaining = rateLimitRemaining.get()
            val resetEpoch = rateLimitResetEpochSec.get()
            val nowSec = current / 1000L
            val targetGapMs = when {
                remaining <= 3 -> {
                    val secsToReset = (resetEpoch - nowSec).coerceIn(2L, 65L)
                    ((secsToReset * 1000L) / remaining.coerceAtLeast(1)).coerceIn(1_800L, 3_500L)
                }
                remaining <= 10 -> {
                    val secsToReset = (resetEpoch - nowSec).coerceIn(1L, 65L)
                    ((secsToReset * 1000L) / remaining.coerceAtLeast(1)).coerceIn(450L, 2_200L)
                }
                else -> 150L
            }
            val scheduledAt = maxOf(current, lastRequestAtMs + targetGapMs)
            lastRequestAtMs = scheduledAt
            (scheduledAt - current).coerceAtLeast(0L)
        }
        if (waitMs > 0L) delay(waitMs)
    }

    private suspend fun executeNetworkQuery(
        gql: String,
        varsJson: JSONObject,
        token: String?,
        isMutation: Boolean,
        staleFallback: String?
    ): NetworkQueryResult {
        val body = JSONObject().apply {
            put("query", gql)
            put("variables", varsJson)
        }.toString().toRequestBody(JSON_MEDIA_TYPE)

        val reqBuilder = Request.Builder()
            .url(ENDPOINT)
            .post(body)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
        if (!token.isNullOrBlank()) reqBuilder.header("Authorization", "Bearer $token")

        val request = reqBuilder.build()
        var lastException: Exception? = null
        for (attempt in 0..1) {
            try {
                paceNextRequest(isMutation = isMutation)
                val payload = requestSemaphore.withPermit {
                    client.newCall(request).readResponse { response ->
                        response.header("X-RateLimit-Remaining")?.trim()?.toIntOrNull()?.let { rem ->
                            rateLimitRemaining.set(rem.coerceAtLeast(0))
                        }
                        response.header("X-RateLimit-Reset")?.trim()?.toLongOrNull()?.let { reset ->
                            rateLimitResetEpochSec.set(reset)
                        }
                        val raw = response.body?.string()
                        if (!response.isSuccessful) {
                            val retryAfter = if (response.code == 429) {
                                parseAniListRetryAfterSeconds(
                                    retryAfterHeader = response.header("Retry-After"),
                                    resetEpochHeader = response.header("X-RateLimit-Reset")
                                )
                            } else null
                            if (response.code == 429 && retryAfter != null) {
                                rateLimitRemaining.set(0)
                                rateLimitedUntilMs.set(System.currentTimeMillis() + retryAfter * 1000L)
                            }
                            val error = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
                                ?.optJSONArray("errors")?.optJSONObject(0)?.optNullableString("message")
                            throw AniListRequestException(
                                status = response.code,
                                message = if (response.code == 429) ANILIST_RATE_LIMIT_MESSAGE else (error ?: "AniList HTTP ${response.code}"),
                                retryAfterSeconds = retryAfter
                            )
                        }
                        if (rateLimitedUntilMs.get() in 1L..System.currentTimeMillis()) {
                            rateLimitedUntilMs.set(0L)
                        }
                        raw ?: throw IllegalStateException("AniList returned an empty response")
                    }
                }
                val json = JSONObject(payload)
                val error = json.optJSONArray("errors")?.optJSONObject(0)
                if (error != null) {
                    val status = error.optInt("status")
                    if (status == 429) {
                        rateLimitRemaining.set(0)
                        rateLimitedUntilMs.set(System.currentTimeMillis() + 60_000L)
                    }
                    throw AniListRequestException(
                        status = status,
                        message = if (status == 429) ANILIST_RATE_LIMIT_MESSAGE else error.optString("message", "AniList request failed"),
                        retryAfterSeconds = if (status == 429) 60 else null
                    )
                }
                val dataObj = json.getJSONObject("data")
                return NetworkQueryResult(dataObj.toString(), fromStaleFallback = false)
            } catch (e: CancellationException) {
                throw e
            } catch (e: AniListRequestException) {
                lastException = e
                val shouldRetry = attempt == 0 && (
                    e.status in setOf(502, 503, 504) ||
                        (e.status == 429 && (e.retryAfterSeconds ?: 90) <= 10)
                    )
                if (shouldRetry) {
                    val waitMs = if (e.status == 429) ((e.retryAfterSeconds ?: 3) * 1000L + 300L) else 1_200L
                    delay(waitMs)
                    continue
                }
                if (staleFallback != null && (e.status == 429 || e.status in 500..599)) {
                    return NetworkQueryResult(staleFallback, fromStaleFallback = true)
                }
                throw e
            } catch (e: IOException) {
                lastException = e
                if (staleFallback != null) {
                    return NetworkQueryResult(staleFallback, fromStaleFallback = true)
                }
                throw e
            }
        }
        if (staleFallback != null) {
            return NetworkQueryResult(staleFallback, fromStaleFallback = true)
        }
        throw lastException ?: IllegalStateException("AniList request failed")
    }

    private suspend fun query(
        gql: String,
        variables: Map<String, Any?> = emptyMap(),
        token: String? = null
    ): JSONObject {
        val varsJson = aniListVariables(variables)
        val isMutation = gql.trimStart().startsWith("mutation", ignoreCase = true)
        if (isMutation) {
            val result = executeNetworkQuery(
                gql = gql,
                varsJson = varsJson,
                token = token,
                isMutation = true,
                staleFallback = null
            )
            invalidateCacheAfterMutation()
            return JSONObject(result.dataJson)
        }

        val now = System.currentTimeMillis()
        val cacheKey = buildQueryCacheKey(gql, varsJson, token)
        val cached = getCachedEntry(cacheKey)
        if (cached != null) {
            val ageMs = now - cached.storedAtMs
            if (ageMs in 0L..cached.freshTtlMs) {
                return JSONObject(cached.dataJson)
            }
            if (isRateLimited && ageMs in 0L..STALE_IF_ERROR_TTL_MS) {
                return JSONObject(cached.dataJson)
            }
        }

        val staleEntry = cached?.takeIf { (now - it.storedAtMs) in 0L..STALE_IF_ERROR_TTL_MS }
        val freshTtlMs = if (token.isNullOrBlank()) PUBLIC_CACHE_TTL_MS else AUTH_CACHE_TTL_MS

        var ownedDeferred: CompletableDeferred<String>? = null
        val sharedDeferred = synchronized(inFlightLock) {
            inFlightQueries[cacheKey] ?: CompletableDeferred<String>().also {
                inFlightQueries[cacheKey] = it
                ownedDeferred = it
            }
        }

        if (ownedDeferred != null) {
            val owned = ownedDeferred!!
            clientScope.launch {
                try {
                    val result = executeNetworkQuery(
                        gql = gql,
                        varsJson = varsJson,
                        token = token,
                        isMutation = false,
                        staleFallback = staleEntry?.dataJson
                    )
                    val completedAt = System.currentTimeMillis()
                    if (result.fromStaleFallback && staleEntry != null) {
                        val graceTtl = ((completedAt - staleEntry.storedAtMs) + 30_000L).coerceAtMost(STALE_IF_ERROR_TTL_MS)
                        putCachedEntry(cacheKey, staleEntry.copy(freshTtlMs = graceTtl))
                    } else {
                        putCachedEntry(cacheKey, CachedGraphQL(result.dataJson, completedAt, freshTtlMs))
                    }
                    owned.complete(result.dataJson)
                } catch (t: Throwable) {
                    owned.completeExceptionally(t)
                } finally {
                    synchronized(inFlightLock) {
                        if (inFlightQueries[cacheKey] === owned) {
                            inFlightQueries.remove(cacheKey)
                        }
                    }
                }
            }
        }

        return JSONObject(sharedDeferred.await())
    }

    fun isMangaOrNovel(obj: JSONObject): Boolean {
        val type = obj.optNullableString("type")
        val format = obj.optNullableString("format")
        return type.equals("MANGA", ignoreCase = true) ||
               format.equals("MANGA", ignoreCase = true) ||
               format.equals("NOVEL", ignoreCase = true) ||
               format.equals("ONE_SHOT", ignoreCase = true)
    }

    fun mapMedia(obj: JSONObject, listEntry: JSONObject? = null): AnimeMedia {
        val title = obj.optJSONObject("title")
        val cover = obj.optJSONObject("coverImage")
        val nextAir = obj.optJSONObject("nextAiringEpisode")
        val le = listEntry ?: obj.optJSONObject("mediaListEntry")

        val links = mutableListOf<ExternalLink>()
        val rawLinks = obj.optJSONArray("externalLinks")
        if (rawLinks != null) for (i in 0 until rawLinks.length()) {
            val l = rawLinks.optJSONObject(i) ?: continue
            links += ExternalLink(
                id = l.optInt("id"),
                url = l.optString("url", ""),
                site = l.optString("site", ""),
                type = l.optString("type", ""),
                language = l.optNullableString("language")
            )
        }

        val genres = mutableListOf<String>()
        val rawGenres = obj.optJSONArray("genres")
        if (rawGenres != null) for (i in 0 until rawGenres.length()) {
            val g = rawGenres.optString(i, "").trim()
            if (g.isNotEmpty() && !g.equals("null", ignoreCase = true)) genres += g
        }

        val synonyms = mutableListOf<String>()
        val rawSynonyms = obj.optJSONArray("synonyms")
        if (rawSynonyms != null) for (i in 0 until rawSynonyms.length()) {
            val syn = rawSynonyms.optString(i, "").trim()
            if (syn.isNotEmpty() && !syn.equals("null", ignoreCase = true)) synonyms += syn
        }

        val mediaTags = mutableListOf<MediaTag>()
        val rawTags = obj.optJSONArray("tags")
        if (rawTags != null) for (i in 0 until rawTags.length()) {
            val t = rawTags.optJSONObject(i) ?: continue
            val tName = t.optString("name", "").trim()
            if (tName.isNotEmpty() && !tName.equals("null", ignoreCase = true)) {
                mediaTags += MediaTag(
                    name = tName,
                    rank = t.optInt("rank", 0),
                    isAdult = t.optBoolean("isAdult", false),
                    isMediaSpoiler = t.optBoolean("isMediaSpoiler", false)
                )
            }
        }

        val titleEng = title?.optNullableString("english")
        val titleRom = title?.optNullableString("romaji")
        val titlePref = title?.optNullableString("userPreferred")
        val titleNative = title?.optNullableString("native")

        val displayTitle = titleEng ?: titleRom ?: titlePref ?: titleNative ?: "Untitled"

        val mediaId = obj.getInt("id")
        var hasEngVa = false
        val charactersObj = obj.optJSONObject("characters")
        val charEdges = charactersObj?.optJSONArray("edges")
        if (charEdges != null) {
            for (i in 0 until charEdges.length()) {
                val vas = charEdges.optJSONObject(i)?.optJSONArray("voiceActors")
                if (vas != null && vas.length() > 0) {
                    hasEngVa = true
                    break
                }
            }
            dubCastCache[mediaId] = hasEngVa
            if (hasEngVa) KnownDubRegistry.recordKnownDub(mediaId)
        } else {
            hasEngVa = dubCastCache[mediaId] ?: KnownDubRegistry.isKnownDub(mediaId)
        }

        val trailerObj = obj.optJSONObject("trailer")
        val trailerYtId = if (trailerObj?.optString("site", "")?.equals("youtube", ignoreCase = true) == true) {
            trailerObj.optNullableString("id")
        } else null

        val startDateObj = obj.optJSONObject("startDate")
        val startYear = startDateObj?.optInt("year")?.takeIf { it > 0 }
        val startMonth = startDateObj?.optInt("month")?.takeIf { it > 0 }
        val startDay = startDateObj?.optInt("day")?.takeIf { it > 0 }
        val entryCreatedAt = le?.optLong("createdAt")?.takeIf { it > 0L }

        return AnimeMedia(
            mediaId       = mediaId,
            title         = displayTitle,
            titleEnglish  = titleEng,
            titleRomaji   = titleRom,
            titleNative   = titleNative,
            coverUrl      = cover?.optNullableString("large") ?: cover?.optNullableString("medium"),
            bannerUrl     = obj.optNullableString("bannerImage"),
            accentColor   = cover?.optNullableString("color"),
            episodes      = obj.optInt("episodes").takeIf { it > 0 },
            format        = obj.optNullableString("format"),
            status        = obj.optNullableString("status"),
            season        = obj.optNullableString("season"),
            seasonYear    = obj.optInt("seasonYear").takeIf { it > 0 },
            averageScore  = obj.optInt("averageScore").takeIf { it > 0 },
            genres        = genres,
            description   = obj.optNullableString("description"),
            siteUrl       = obj.optNullableString("siteUrl"),
            isAdult       = obj.optBoolean("isAdult"),
            nextEpisode   = nextAir?.optInt("episode")?.takeIf { it > 0 },
            nextEpisodeAt = nextAir?.optLong("airingAt")?.takeIf { it > 0 },
            externalLinks = links,
            listEntryId   = le?.optInt("id")?.takeIf { it > 0 },
            listStatus    = le?.optNullableString("status"),
            progress      = le?.optInt("progress") ?: 0,
            score         = le?.optDouble("score")?.takeIf { it > 0 },
            notes         = le?.optNullableString("notes"),
            isPrivate     = le?.optBoolean("private") ?: false,
            updatedAt     = le?.optLong("updatedAt")?.takeIf { it > 0 },
            hasEnglishDubCast = hasEngVa,
            tags          = mediaTags,
            trailerYoutubeId = trailerYtId,
            startDateYear = startYear,
            startDateMonth = startMonth,
            startDateDay = startDay,
            createdAt     = entryCreatedAt,
            hasKnownAdultRating = obj.opt("isAdult") is Boolean,
            synonyms      = synonyms
        )
    }

    private fun mediaFields(includeDubCast: Boolean = true) = """
        id episodes format status season seasonYear meanScore averageScore isAdult siteUrl bannerImage
        startDate { year month day }
        title { userPreferred english romaji native }
        synonyms
        coverImage { large color }
        nextAiringEpisode { episode airingAt }
        externalLinks { id url site type language }
        trailer { id site }
        ${if (includeDubCast) "characters(perPage: 15, sort: [ROLE, RELEVANCE, ID]) { edges { voiceActors(language: ENGLISH) { id } } }" else ""}
        genres
        tags { name rank isAdult isMediaSpoiler }
        description(asHtml: false)
        mediaListEntry { id status score progress private notes updatedAt createdAt }
    """.trimIndent()

    private suspend fun hydrateDubCastMap(mediaIds: Collection<Int>): Map<Int, Boolean> {
        if (isRateLimited || rateLimitRemaining.get() <= 12) return dubCastCache
        val uncached = mediaIds
            .filter { it > 0 && !dubCastCache.containsKey(it) && !KnownDubRegistry.isKnownDub(it) }
            .distinct()
            .take(50)
        if (uncached.isNotEmpty()) {
            try {
                val data = query(
                    """
                    query (${'$'}ids: [Int]) {
                      Page(page: 1, perPage: 50) {
                        media(id_in: ${'$'}ids, type: ANIME) {
                          id
                          characters(perPage: 15, sort: [ROLE, RELEVANCE, ID]) {
                            edges { voiceActors(language: ENGLISH) { id } }
                          }
                        }
                      }
                    }
                    """.trimIndent(),
                    mapOf("ids" to uncached)
                )
                val arr = data.optJSONObject("Page")?.optJSONArray("media")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val m = arr.optJSONObject(i) ?: continue
                        val id = m.optInt("id")
                        if (id <= 0) continue
                        val edges = m.optJSONObject("characters")?.optJSONArray("edges")
                        var found = false
                        if (edges != null) {
                            for (j in 0 until edges.length()) {
                                val vas = edges.optJSONObject(j)?.optJSONArray("voiceActors")
                                if (vas != null && vas.length() > 0) {
                                    found = true
                                    break
                                }
                            }
                        }
                        dubCastCache[id] = found
                        if (found) KnownDubRegistry.recordKnownDub(id)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {}
        }
        return dubCastCache
    }

    private suspend fun hydrateDubCast(items: List<AnimeMedia>): List<AnimeMedia> {
        if (items.isEmpty()) return items
        val map = hydrateDubCastMap(items.map { it.mediaId })
        return items.map { item ->
            val cached = map[item.mediaId]
            if (cached != null && cached != item.hasEnglishDubCast) item.copy(hasEnglishDubCast = cached) else item
        }
    }

    suspend fun getViewer(token: String): AniListUser {
        val data = query("""
            query {
              Viewer {
                id name
                avatar { medium }
                mediaListOptions { scoreFormat }
                options { displayAdultContent includeAdultContentInSearch displayAdultActivities }
              }
            }
        """, token = token)
        val v = data.getJSONObject("Viewer")
        val scoreFmt = v.optJSONObject("mediaListOptions")?.optNullableString("scoreFormat") ?: "POINT_100"
        return AniListUser(
            id          = v.getInt("id"),
            name        = v.getString("name"),
            avatarUrl   = v.optJSONObject("avatar")?.optNullableString("medium"),
            scoreFormat = scoreFmt,
            contentOptions = v.optJSONObject("options")?.let(::parseAniListContentOptions)
        )
    }

    fun parseUserListJson(data: JSONObject): Map<String, List<AnimeMedia>> {
        val rawBuckets = linkedMapOf<String, MutableList<AnimeMedia>>()
        val customListNames = mutableSetOf<String>()
        val collection = data.optJSONObject("MediaListCollection") ?: return emptyMap()
        val lists = collection.optJSONArray("lists") ?: return emptyMap()
        val listOrder = mutableListOf<String>()

        for (i in 0 until lists.length()) {
            val list = lists.optJSONObject(i) ?: continue
            val status = list.optNullableString("status")?.uppercase()
            val rawName = list.optString("name", "List").trim().ifEmpty { "List" }
            val canonicalName = when {
                rawName.equals("Current", ignoreCase = true) || (status == "CURRENT" && rawName.equals("Watching", ignoreCase = true)) -> "Watching"
                rawName.equals("Repeating", ignoreCase = true) || (status == "REPEATING" && rawName.equals("Rewatching", ignoreCase = true)) -> "Rewatching"
                rawName.equals("Planning", ignoreCase = true) || (status == "PLANNING" && rawName.equals("Planning", ignoreCase = true)) -> "Planning"
                rawName.equals("Completed", ignoreCase = true) || (status == "COMPLETED" && rawName.equals("Completed", ignoreCase = true)) -> "Completed"
                rawName.equals("Paused", ignoreCase = true) || (status == "PAUSED" && rawName.equals("Paused", ignoreCase = true)) -> "Paused"
                rawName.equals("Dropped", ignoreCase = true) || (status == "DROPPED" && rawName.equals("Dropped", ignoreCase = true)) -> "Dropped"
                else -> {
                    // Split completed lists (e.g. "Completed TV", "Completed Movie") or custom lists
                    customListNames += rawName
                    rawName
                }
            }
            if (canonicalName !in listOrder) {
                listOrder += canonicalName
            }
            val entries = list.optJSONArray("entries") ?: continue
            val bucket = rawBuckets.getOrPut(canonicalName) { mutableListOf() }
            val seenInBucket = bucket.mapTo(mutableSetOf()) { it.mediaId }
            for (j in 0 until entries.length()) {
                val entry = entries.optJSONObject(j) ?: continue
                val media = entry.optJSONObject("media") ?: continue
                val mId = media.optInt("id")
                if (mId > 0 && !isMangaOrNovel(media) && seenInBucket.add(mId)) {
                    bucket += mapMedia(media, entry)
                }
            }
        }
        val ordered = linkedMapOf<String, List<AnimeMedia>>()
        if ("Watching" in listOrder && rawBuckets.containsKey("Watching")) {
            rawBuckets.remove("Watching")?.let { ordered["Watching"] = it }
        }
        for (name in listOrder) {
            val items = rawBuckets.remove(name) ?: continue
            if (items.isNotEmpty() || name in setOf("Planning", "Paused", "Dropped") || name in customListNames) {
                ordered[name] = items
            }
        }
        for ((name, items) in rawBuckets) {
            if (items.isNotEmpty() || name in customListNames) {
                ordered[name] = items
            }
        }
        return ordered
    }

    fun parseUserListJsonString(jsonStr: String): Map<String, List<AnimeMedia>> {
        return try {
            parseUserListJson(JSONObject(jsonStr))
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private suspend fun fetchUserList(username: String, token: String?): JSONObject =
        query("""
            query (${'$'}name: String) {
              MediaListCollection(userName: ${'$'}name, type: ANIME) {
                lists {
                  name status isCustomList
                  entries {
                    id status score progress private notes updatedAt createdAt
                    media { ${mediaFields(includeDubCast = false)} }
                  }
                }
              }
            }
        """, mapOf("name" to username), token)

    suspend fun getUserListRawJson(username: String, token: String? = null): Pair<String, Map<String, List<AnimeMedia>>> {
        val data = fetchUserList(username, token)
        val parsed = parseUserListJson(data)
        val allIds = parsed.values.asSequence().flatten().map { it.mediaId }.distinct().toList()
        val dubMap = hydrateDubCastMap(allIds)
        val hydrated = LinkedHashMap<String, List<AnimeMedia>>(parsed.size)
        for ((k, list) in parsed) {
            hydrated[k] = list.map { m ->
                val hasDub = dubMap[m.mediaId]
                if (hasDub != null && hasDub != m.hasEnglishDubCast) m.copy(hasEnglishDubCast = hasDub) else m
            }
        }
        return Pair(data.toString(), hydrated)
    }

    suspend fun getUserList(username: String, token: String? = null): Map<String, List<AnimeMedia>> =
        parseUserListJson(fetchUserList(username, token))

    suspend fun getUserProfile(username: String, token: String? = null): AniListProfile? {
        return try {
            val data = query("""
                query (${'$'}name: String) {
                  User(name: ${'$'}name) {
                    id name bannerImage about(asHtml: false)
                    avatar { large medium }
                    isFollowing
                    isFollower
                    statistics {
                      anime {
                        count
                        minutesWatched
                        meanScore
                      }
                    }
                  }
                }
            """, mapOf("name" to username), token)

            data.optJSONObject("User")?.let(::parsePublicProfile)
        } catch (e: AniListRequestException) {
            if (e.status == 404) null else throw e
        }
    }

    suspend fun searchUsers(queryStr: String, page: Int = 1, token: String? = null): List<AniListProfile> {
        val data = query("""
            query (${'$'}search: String, ${'$'}page: Int) {
              Page(page: ${'$'}page, perPage: 20) {
                users(search: ${'$'}search) {
                  id name bannerImage
                  avatar { large medium }
                  isFollowing
                  isFollower
                  statistics {
                    anime { count minutesWatched meanScore }
                  }
                }
              }
            }
        """, mapOf("search" to queryStr, "page" to page), token)

        return parsePublicProfiles(data.getJSONObject("Page").getJSONArray("users"))
    }

    internal suspend fun getUserPeople(
        userId: Int,
        list: AniListPeopleList,
        page: Int,
        token: String?
    ): AniListPeoplePage {
        val data = query("""
            query (${'$'}userId: Int!, ${'$'}page: Int) {
              Page(page: ${'$'}page, perPage: 50) {
                pageInfo { hasNextPage }
                ${list.field}(userId: ${'$'}userId) {
                  id name
                  avatar { large medium }
                  statistics { anime { count meanScore } }
                }
              }
            }
        """, mapOf("userId" to userId, "page" to page), token)

        val result = data.getJSONObject("Page")
        return AniListPeoplePage(
            users = parsePublicProfiles(result.getJSONArray(list.field)),
            hasNextPage = result.getJSONObject("pageInfo").getBoolean("hasNextPage")
        )
    }

    private fun parsePublicProfiles(array: org.json.JSONArray): List<AniListProfile> = buildList {
        for (i in 0 until array.length()) {
            array.optJSONObject(i)?.let(::parsePublicProfile)?.let { add(it) }
        }
    }

    private fun parsePublicProfile(user: JSONObject): AniListProfile {
        val stats = user.optJSONObject("statistics")?.optJSONObject("anime")
        val avatar = user.optJSONObject("avatar")
        return AniListProfile(
            id = user.getInt("id"),
            name = user.getString("name"),
            avatar = avatar.optNullableString("large") ?: avatar.optNullableString("medium"),
            banner = user.optNullableString("bannerImage"),
            about = user.optNullableString("about"),
            animeCount = stats?.optInt("count") ?: 0,
            minutesWatched = stats?.optInt("minutesWatched") ?: 0,
            meanScore = stats?.optDouble("meanScore", 0.0) ?: 0.0,
            isFollowing = user.optBoolean("isFollowing"),
            isFollower = user.optBoolean("isFollower")
        )
    }

    suspend fun toggleFollow(userId: Int, token: String): Boolean {
        val data = query("""
            mutation (${'$'}userId: Int!) {
              ToggleFollow(userId: ${'$'}userId) {
                isFollowing
              }
            }
        """, mapOf("userId" to userId), token)
        return data.getJSONObject("ToggleFollow").optBoolean("isFollowing")
    }

    suspend fun getTrending(perPage: Int = 18): List<AnimeMedia> {
        val data = query("""
            query {
              Page(page: 1, perPage: $perPage) {
                media(type: ANIME, sort: [TRENDING_DESC, POPULARITY_DESC]) { ${mediaFields(includeDubCast = true)} }
              }
            }
        """)
        return parsePageMedia(data)
    }

    suspend fun getMediaDetail(mediaId: Int, token: String? = null): AnimeMedia {
        val data = query("""
            query (${'$'}id: Int!) {
              Media(id: ${'$'}id, type: ANIME) { ${mediaFields(includeDubCast = true)} }
            }
        """, mapOf("id" to mediaId), token)
        return mapMedia(data.getJSONObject("Media"))
    }

    internal suspend fun getAdultContentRatings(mediaIds: List<Int>, token: String?): Map<Int, Boolean> = buildMap {
        for (ids in mediaIds.distinct().chunked(50)) {
            val data = query("""
                query (${'$'}ids: [Int!]!) {
                  Page(page: 1, perPage: 50) {
                    media(id_in: ${'$'}ids, type: ANIME) { id isAdult genres }
                  }
                }
            """, mapOf("ids" to ids), token)
            val media = data.optJSONObject("Page")?.optJSONArray("media") ?: continue
            for (index in 0 until media.length()) {
                val item = media.optJSONObject(index) ?: continue
                val rating = item.opt("isAdult") as? Boolean ?: continue
                val genres = item.optJSONArray("genres")
                val hasHentaiGenre = genres != null && (0 until genres.length()).any {
                    genres.optString(it).equals("Hentai", ignoreCase = true)
                }
                put(item.getInt("id"), rating || hasHentaiGenre)
            }
        }
    }

    suspend fun getSimulcastSchedule(perPage: Int = 20): List<AnimeMedia> {
        val data = query("""
            query {
              Page(page: 1, perPage: $perPage) {
                media(type: ANIME, status: RELEASING, sort: [POPULARITY_DESC, TRENDING_DESC]) { ${mediaFields(includeDubCast = true)} }
              }
            }
        """)
        return parsePageMedia(data).filter { it.nextEpisodeAt != null }
    }

    suspend fun search(
        queryStr: String,
        page: Int = 1,
        perPage: Int = 20,
        token: String? = null,
        hideNsfwContent: Boolean = false
    ): SearchPage {
        val adultFilter = if (hideNsfwContent) ", isAdult: false" else ""
        val data = query("""
            query (${'$'}search: String, ${'$'}page: Int, ${'$'}perPage: Int) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                pageInfo { total hasNextPage }
                media(search: ${'$'}search, type: ANIME$adultFilter, sort: [SEARCH_MATCH, POPULARITY_DESC]) { ${mediaFields()} }
              }
            }
        """, mapOf("search" to queryStr, "page" to page, "perPage" to perPage), token)

        val page0 = data.getJSONObject("Page")
        val info = page0.optJSONObject("pageInfo")
        return SearchPage(
            results     = parseMediaArray(page0.optJSONArray("media")).filterNsfw(hideNsfwContent),
            hasNextPage = info?.optBoolean("hasNextPage") ?: false,
            total       = info?.optInt("total")?.takeIf { it > 0 }
        )
    }

    private val seasonContextCache = ConcurrentHashMap<Int, AniListSeasonContext>()

    internal suspend fun getSeasonContext(mediaId: Int): AniListSeasonContext {
        if (mediaId <= 0) return AniListSeasonContext(mediaId)
        seasonContextCache[mediaId]?.let { return it }

        data class NodeInfo(
            val id: Int,
            val format: String?,
            val episodes: Int?,
            val romaji: String?,
            val english: String?,
            val prequelId: Int?,
            val sequelId: Int?
        )

        val seriesFormats = setOf("TV", "TV_SHORT", "ONA", "OVA")
        suspend fun fetchNode(id: Int): NodeInfo? = try {
            val data = query("""
                query (${'$'}id: Int!) {
                  Media(id: ${'$'}id, type: ANIME) {
                    id format episodes
                    title { romaji english }
                    relations {
                      edges {
                        relationType
                        node { id type format episodes title { romaji english } }
                      }
                    }
                  }
                }
            """.trimIndent(), mapOf("id" to id))
            val m = data.optJSONObject("Media") ?: return null
            val titleObj = m.optJSONObject("title")
            val edges = m.optJSONObject("relations")?.optJSONArray("edges")
            var prequelId: Int? = null
            var sequelId: Int? = null
            if (edges != null) {
                for (i in 0 until edges.length()) {
                    val edge = edges.optJSONObject(i) ?: continue
                    val rel = edge.optNullableString("relationType")?.uppercase() ?: continue
                    val node = edge.optJSONObject("node") ?: continue
                    if (!node.optNullableString("type").equals("ANIME", ignoreCase = true)) continue
                    val fmt = node.optNullableString("format")?.uppercase()
                    val nId = node.optInt("id")
                    if (nId <= 0) continue
                    if (rel == "PREQUEL" && fmt in seriesFormats && prequelId == null) prequelId = nId
                    if (rel == "SEQUEL" && fmt in seriesFormats && sequelId == null) sequelId = nId
                }
            }
            NodeInfo(
                id = id,
                format = m.optNullableString("format")?.uppercase(),
                episodes = m.optInt("episodes").takeIf { it > 0 },
                romaji = titleObj?.optNullableString("romaji"),
                english = titleObj?.optNullableString("english"),
                prequelId = prequelId,
                sequelId = sequelId
            )
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

        val start = fetchNode(mediaId) ?: return AniListSeasonContext(mediaId)
        val selfSpanned = inferSeasonsSpannedFromTitle(start.english, start.romaji)
        val explicitSelfSeason = extractExplicitSeasonFromTitle(start.english, start.romaji)
        if (start.format !in seriesFormats) {
            val ctx = AniListSeasonContext(
                mediaId = mediaId,
                inferredSeasonNumber = explicitSelfSeason ?: 1,
                seasonsSpanned = selfSpanned,
                totalEpisodes = start.episodes
            )
            seasonContextCache[mediaId] = ctx
            return ctx
        }

        val chain = mutableListOf<NodeInfo>()
        val visited = hashSetOf(mediaId)
        var cursorId = start.prequelId
        while (cursorId != null && visited.add(cursorId) && chain.size < 6) {
            val node = fetchNode(cursorId) ?: break
            if (node.format !in seriesFormats) break
            chain += node
            cursorId = node.prequelId
        }

        val orderedPrequels = chain.asReversed()
        val prequelSeasons = orderedPrequels.sumOf { inferSeasonsSpannedFromTitle(it.english, it.romaji) }
        val prequelEpisodes = if (orderedPrequels.isNotEmpty() && orderedPrequels.all { (it.episodes ?: 0) > 0 }) {
            orderedPrequels.sumOf { it.episodes ?: 0 }
        } else 0
        val inferredSeason = explicitSelfSeason ?: (1 + prequelSeasons).coerceAtLeast(1)

        val ctx = AniListSeasonContext(
            mediaId = mediaId,
            inferredSeasonNumber = inferredSeason,
            seasonsSpanned = selfSpanned,
            prequelEpisodeOffset = prequelEpisodes,
            rootPrequelMediaId = orderedPrequels.firstOrNull()?.id,
            directPrequelMediaId = start.prequelId,
            directSequelMediaId = start.sequelId,
            totalEpisodes = start.episodes
        )
        seasonContextCache[mediaId] = ctx
        return ctx
    }

    suspend fun browseCategory(genre: String? = null, tag: String? = null, perPage: Int = 40): List<AnimeMedia> {
        val data = query("""
            query (${'$'}genre: String, ${'$'}tag: String, ${'$'}perPage: Int) {
              Page(page: 1, perPage: ${'$'}perPage) {
                media(type: ANIME, genre: ${'$'}genre, tag: ${'$'}tag, sort: [TRENDING_DESC, POPULARITY_DESC]) { ${mediaFields()} }
              }
            }
        """, mapOf("genre" to genre, "tag" to tag, "perPage" to perPage))
        return parsePageMedia(data)
    }

    suspend fun browseHomeShelf(
        sort: List<String> = listOf("TRENDING_DESC", "POPULARITY_DESC"),
        genre: String? = null,
        tag: String? = null,
        format: String? = null,
        status: String? = null,
        page: Int = 1,
        perPage: Int = 28,
        hideNsfwContent: Boolean = false
    ): SearchPage {
        val allowedSorts = setOf(
            "TRENDING_DESC", "POPULARITY_DESC", "SCORE_DESC", "FAVOURITES_DESC", "START_DATE_DESC"
        )
        val safeSorts = sort.filter { it in allowedSorts }.ifEmpty { listOf("TRENDING_DESC", "POPULARITY_DESC") }
        val allowedFormats = setOf("TV", "TV_SHORT", "MOVIE", "SPECIAL", "OVA", "ONA", "MUSIC")
        val safeFormat = format?.takeIf { it in allowedFormats }
        val allowedStatuses = setOf("FINISHED", "RELEASING", "NOT_YET_RELEASED")
        val safeStatus = status?.takeIf { it in allowedStatuses }

        val args = buildList {
            add("type: ANIME")
            add("sort: [${safeSorts.joinToString(", ")}]")
            if (safeFormat != null) add("format: $safeFormat")
            if (safeStatus != null) add("status: $safeStatus")
            if (!genre.isNullOrBlank()) add("genre: \$genre")
            if (!tag.isNullOrBlank()) add("tag: \$tag")
            if (hideNsfwContent) add("isAdult: false")
        }.joinToString(", ")

        val varDecls = buildList {
            add("\$page: Int")
            add("\$perPage: Int")
            if (!genre.isNullOrBlank()) add("\$genre: String")
            if (!tag.isNullOrBlank()) add("\$tag: String")
        }.joinToString(", ")

        val vars = buildMap<String, Any?> {
            put("page", page.coerceAtLeast(1))
            put("perPage", perPage.coerceIn(1, 50))
            if (!genre.isNullOrBlank()) put("genre", genre)
            if (!tag.isNullOrBlank()) put("tag", tag)
        }

        val data = query("""
            query ($varDecls) {
              Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                pageInfo { total hasNextPage }
                media($args) { ${mediaFields(includeDubCast = false)} }
              }
            }
        """, vars)

        val page0 = data.getJSONObject("Page")
        val info = page0.optJSONObject("pageInfo")
        return SearchPage(
            results = parseMediaArray(page0.optJSONArray("media")).filterNsfw(hideNsfwContent).distinctBy(AnimeMedia::mediaId),
            hasNextPage = info?.optBoolean("hasNextPage") ?: false,
            total = info?.optInt("total")?.takeIf { it > 0 }
        )
    }

    internal data class HomeShelfQuerySpec(
        val id: String,
        val sort: List<String> = listOf("TRENDING_DESC", "POPULARITY_DESC"),
        val genre: String? = null,
        val tag: String? = null,
        val format: String? = null,
        val status: String? = null
    )

    internal suspend fun browseHomeShelvesBatch(
        specs: List<HomeShelfQuerySpec>,
        perPage: Int = 25,
        hideNsfwContent: Boolean = false
    ): Map<String, List<AnimeMedia>> {
        if (specs.isEmpty()) return emptyMap()
        val allowedSorts = setOf("TRENDING_DESC", "POPULARITY_DESC", "SCORE_DESC", "FAVOURITES_DESC", "START_DATE_DESC")
        val allowedFormats = setOf("TV", "TV_SHORT", "MOVIE", "SPECIAL", "OVA", "ONA", "MUSIC")
        val allowedStatuses = setOf("FINISHED", "RELEASING", "NOT_YET_RELEASED")
        val fields = mediaFields(includeDubCast = false)
        val safePerPage = perPage.coerceIn(1, 50)

        val out = LinkedHashMap<String, List<AnimeMedia>>(specs.size)
        for (chunk in specs.chunked(6)) {
            val varDecls = mutableListOf<String>()
            val vars = LinkedHashMap<String, Any?>()
            val bodyParts = mutableListOf<String>()

            chunk.forEachIndexed { idx, spec ->
                val alias = "s$idx"
                val safeSorts = spec.sort.filter { it in allowedSorts }.ifEmpty { listOf("TRENDING_DESC", "POPULARITY_DESC") }
                val safeFormat = spec.format?.takeIf { it in allowedFormats }
                val safeStatus = spec.status?.takeIf { it in allowedStatuses }
                val args = buildList {
                    add("type: ANIME")
                    add("sort: [${safeSorts.joinToString(", ")}]")
                    if (safeFormat != null) add("format: $safeFormat")
                    if (safeStatus != null) add("status: $safeStatus")
                    if (!spec.genre.isNullOrBlank()) {
                        varDecls += "\$g$idx: String"
                        vars["g$idx"] = spec.genre
                        add("genre: \$g$idx")
                    }
                    if (!spec.tag.isNullOrBlank()) {
                        varDecls += "\$t$idx: String"
                        vars["t$idx"] = spec.tag
                        add("tag: \$t$idx")
                    }
                    if (hideNsfwContent) add("isAdult: false")
                }.joinToString(", ")

                bodyParts += "$alias: Page(page: 1, perPage: $safePerPage) { media($args) { $fields } }"
            }

            val header = if (varDecls.isEmpty()) "query" else "query (${varDecls.joinToString(", ")})"
            val gql = "$header {\n${bodyParts.joinToString("\n")}\n}"
            val data = query(gql, vars)
            chunk.forEachIndexed { idx, spec ->
                val pageObj = data.optJSONObject("s$idx")
                val list = parseMediaArray(pageObj?.optJSONArray("media"))
                    .filterNsfw(hideNsfwContent)
                    .distinctBy(AnimeMedia::mediaId)
                if (list.isNotEmpty()) {
                    out[spec.id] = list
                }
            }
        }
        return out
    }

    suspend fun browseHentaiSuggestions(
        seedMediaIds: List<Int> = emptyList(),
        perPage: Int = 40,
        token: String? = null
    ): List<AnimeMedia> {
        val results = mutableListOf<AnimeMedia>()
        val seen = mutableSetOf<Int>()

        if (seedMediaIds.isNotEmpty()) {
            runCatching {
                val recs = getRecommendations(seedMediaIds.take(12))
                for (item in recs) {
                    if (isExplicitAdultAnime(item.isAdult, item.genres) && seen.add(item.mediaId)) {
                        results += item
                    }
                }
            }
        }

        val data = query("""
            query (${'$'}perPage: Int) {
              Page(page: 1, perPage: ${'$'}perPage) {
                media(type: ANIME, isAdult: true, genre: "Hentai", sort: [TRENDING_DESC, POPULARITY_DESC, SCORE_DESC]) {
                  ${mediaFields(includeDubCast = false)}
                }
              }
            }
        """.trimIndent(), mapOf("perPage" to perPage), token)

        for (item in parsePageMedia(data)) {
            if (seen.add(item.mediaId)) results += item
        }
        return results.take(perPage)
    }

    suspend fun getRecommendations(mediaIds: List<Int>): List<AnimeMedia> {
        if (mediaIds.isEmpty()) return emptyList()
        val ids = mediaIds.distinct().take(20)
        val data = query("""
            query (${'$'}ids: [Int]) {
              Page(page: 1, perPage: 50) {
                media(id_in: ${'$'}ids, type: ANIME) {
                  id
                  recommendations(perPage: 10, sort: [RATING_DESC]) {
                    nodes {
                      mediaRecommendation { ${mediaFields(includeDubCast = false)} }
                    }
                  }
                }
              }
            }
        """, mapOf("ids" to ids))
        val seen = mediaIds.toMutableSet()
        val results = mutableListOf<AnimeMedia>()
        val media = data.getJSONObject("Page").optJSONArray("media") ?: return emptyList()
        for (i in 0 until media.length()) {
            val recs = media.getJSONObject(i).optJSONObject("recommendations")?.optJSONArray("nodes") ?: continue
            for (j in 0 until recs.length()) {
                val rec = recs.getJSONObject(j).optJSONObject("mediaRecommendation") ?: continue
                val id = rec.optInt("id")
                if (!isMangaOrNovel(rec) && id > 0 && seen.add(id)) results += mapMedia(rec)
            }
        }
        return hydrateDubCast(results.take(60))
    }

    suspend fun getSimilarAnime(mediaId: Int): List<AnimeMedia> {
        val data = query("""
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                relations {
                  edges {
                    relationType
                    node {
                      type
                      ${mediaFields(includeDubCast = false)}
                    }
                  }
                }
                recommendations(sort: [RATING_DESC], perPage: 16) {
                  nodes {
                    mediaRecommendation {
                      type
                      ${mediaFields(includeDubCast = false)}
                    }
                  }
                }
              }
            }
        """, mapOf("id" to mediaId))

        val media = data.optJSONObject("Media") ?: return emptyList()
        val results = mutableListOf<AnimeMedia>()
        val seen = mutableSetOf<Int>()

        val relEdges = media.optJSONObject("relations")?.optJSONArray("edges")
        if (relEdges != null) {
            for (i in 0 until relEdges.length()) {
                val edgeObj = relEdges.getJSONObject(i)
                val relType = edgeObj.optNullableString("relationType")
                val node = edgeObj.optJSONObject("node") ?: continue
                val id = node.optInt("id")
                if (!isMangaOrNovel(node) && id > 0 && id != mediaId && seen.add(id)) {
                    results.add(mapMedia(node).copy(relationType = relType))
                }
            }
        }

        val recNodes = media.optJSONObject("recommendations")?.optJSONArray("nodes")
        if (recNodes != null) {
            for (i in 0 until recNodes.length()) {
                val rec = recNodes.getJSONObject(i).optJSONObject("mediaRecommendation") ?: continue
                val id = rec.optInt("id")
                if (!isMangaOrNovel(rec) && id > 0 && id != mediaId && seen.add(id)) {
                    results.add(mapMedia(rec))
                }
            }
        }

        return hydrateDubCast(results)
    }

    suspend fun getFriendsMediaStatus(mediaId: Int, token: String? = null): List<FriendAnimeStatus> {
        val followingFilter = if (!token.isNullOrBlank()) ", isFollowing: true" else ""
        val data = query("""
                query (${'$'}mediaId: Int!) {
                  Page(page: 1, perPage: 15) {
                    activities(mediaId: ${'$'}mediaId$followingFilter, type_in: [ANIME_LIST], sort: ID_DESC) {
                      ... on ListActivity {
                        id userId status progress createdAt
                        user { id name avatar { medium } }
                      }
                    }
                  }
                }
        """, mapOf("mediaId" to mediaId), token)

        val pageObj = data.optJSONObject("Page") ?: return emptyList()
        val arr = pageObj.optJSONArray("activities") ?: return emptyList()
        val list = mutableListOf<FriendAnimeStatus>()
        val seenUsers = mutableSetOf<Int>()

        for (i in 0 until arr.length()) {
            val act = arr.optJSONObject(i) ?: continue
            val userObj = act.optJSONObject("user") ?: continue
            val uId = userObj.optInt("id")
            val statusRaw = act.optNullableString("status") ?: "watched"
            val progressRaw = act.optNullableString("progress")

            if (uId > 0 && seenUsers.add(uId)) {
                list.add(
                    FriendAnimeStatus(
                        id = act.optInt("id"),
                        userId = uId,
                        userName = userObj.optNullableString("name") ?: "Friend",
                        userAvatar = userObj.optJSONObject("avatar")?.optNullableString("medium"),
                        status = statusRaw,
                        progress = progressRaw,
                        createdAt = act.optLong("createdAt", 0L)
                    )
                )
            }
        }
        return list
    }

    suspend fun saveEntry(
        mediaId: Int, status: String?, progress: Int?,
        score: Double?, notes: String?, isPrivate: Boolean?,
        token: String,
        scoreFormat: String? = null
    ): AnimeMedia {
        val vars = mutableMapOf<String, Any?>("mediaId" to mediaId)
        if (!status.isNullOrBlank()) vars["status"] = status.uppercase()
        if (progress != null) vars["progress"] = progress
        if (score != null) {
            if (scoreFormat == null) vars["score"] = score
            else vars["scoreRaw"] = nativeScoreToRaw(score, scoreFormat)
        }
        if (notes != null) vars["notes"] = notes
        if (isPrivate != null) vars["private"] = isPrivate

        val data = query("""
            mutation (${'$'}mediaId: Int!, ${'$'}status: MediaListStatus, ${'$'}score: Float, ${'$'}scoreRaw: Int,
                      ${'$'}progress: Int, ${'$'}private: Boolean, ${'$'}notes: String) {
              SaveMediaListEntry(mediaId: ${'$'}mediaId, status: ${'$'}status, score: ${'$'}score, scoreRaw: ${'$'}scoreRaw,
                                 progress: ${'$'}progress, private: ${'$'}private, notes: ${'$'}notes) {
                id status score progress private notes updatedAt
                media { ${mediaFields(includeDubCast = true)} }
              }
            }
        """, vars, token)
        val entry = data.getJSONObject("SaveMediaListEntry")
        return mapMedia(entry.getJSONObject("media"), entry)
    }

    suspend fun deleteEntry(entryId: Int, token: String): Boolean {
        val data = query("""
            mutation (${'$'}id: Int!) { DeleteMediaListEntry(id: ${'$'}id) { deleted } }
        """, mapOf("id" to entryId), token)
        return data.getJSONObject("DeleteMediaListEntry").optBoolean("deleted")
    }

    suspend fun getActivities(
        page: Int = 1,
        perPage: Int = 25,
        isFollowing: Boolean = false,
        token: String? = null,
        typeFilter: String = "ALL"
    ): List<AniListActivity> {
        val followingFilter = if (isFollowing && !token.isNullOrBlank()) "isFollowing: true, " else ""
        val typeInClause = when (typeFilter.uppercase()) {
            "TEXT" -> "[TEXT]"
            "ANIME_LIST" -> "[ANIME_LIST]"
            else -> "[TEXT, ANIME_LIST]"
        }
        val data = query("""
                query (${'$'}page: Int, ${'$'}perPage: Int) {
                  Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    activities(${followingFilter}type_in: $typeInClause, sort: ID_DESC) {
                      ... on TextActivity {
                        id userId text replyCount likeCount isLiked createdAt
                        user { name avatar { medium } }
                      }
                      ... on ListActivity {
                        id userId status progress replyCount likeCount isLiked createdAt
                        user { name avatar { medium } }
                        media {
                          type
                          ${mediaFields()}
                        }
                      }
                    }
                  }
                }
        """, mapOf("page" to page, "perPage" to perPage), token)

        val pageObj = data.optJSONObject("Page") ?: return emptyList()
        val activitiesArr = pageObj.optJSONArray("activities") ?: return emptyList()
        val list = mutableListOf<AniListActivity>()

        for (i in 0 until activitiesArr.length()) {
            val act = activitiesArr.optJSONObject(i) ?: continue
            val id = act.optInt("id")
            val userObj = act.optJSONObject("user")
            val userName = userObj?.optNullableString("name") ?: "User"
            val userAvatar = userObj?.optJSONObject("avatar")?.optNullableString("medium")
            val replyCount = act.optInt("replyCount", 0)
            val likeCount = act.optInt("likeCount", 0)
            val isLiked = act.optBoolean("isLiked", false)
            val createdAt = act.optLong("createdAt", 0L)

            if (act.has("text")) {
                list.add(
                    AniListActivity(
                        id = id,
                        userId = act.optInt("userId"),
                        userName = userName,
                        userAvatar = userAvatar,
                        type = "TEXT",
                        status = null,
                        progress = null,
                        text = act.optNullableString("text"),
                        mediaTitle = null,
                        mediaCover = null,
                        rawMedia = null,
                        replyCount = replyCount,
                        likeCount = likeCount,
                        isLiked = isLiked,
                        createdAt = createdAt
                    )
                )
            } else if (act.has("status")) {
                val mediaObj = act.optJSONObject("media")
                if (mediaObj != null && isMangaOrNovel(mediaObj)) continue

                val parsedMedia = if (mediaObj != null) runCatching { mapMedia(mediaObj) }.getOrNull() else null
                val titleObj = mediaObj?.optJSONObject("title")
                val mediaTitle = titleObj?.optNullableString("english")
                    ?: titleObj?.optNullableString("romaji")
                    ?: titleObj?.optNullableString("userPreferred")
                    ?: parsedMedia?.title
                val mediaCover = mediaObj?.optJSONObject("coverImage")?.optNullableString("medium")
                    ?: parsedMedia?.coverUrl

                list.add(
                    AniListActivity(
                        id = id,
                        userId = act.optInt("userId"),
                        userName = userName,
                        userAvatar = userAvatar,
                        type = "ANIME_LIST",
                        status = act.optNullableString("status"),
                        progress = act.optNullableString("progress"),
                        text = null,
                        mediaTitle = mediaTitle,
                        mediaCover = mediaCover,
                        rawMedia = parsedMedia,
                        replyCount = replyCount,
                        likeCount = likeCount,
                        isLiked = isLiked,
                        createdAt = createdAt
                    )
                )
            }
        }
        return list
    }

    suspend fun toggleActivityLike(activityId: Int, token: String): Pair<Boolean, Int> {
        val data = query("""
            mutation (${'$'}id: Int) {
              ToggleLikeV2(id: ${'$'}id, type: ACTIVITY) {
                ... on TextActivity { isLiked likeCount }
                ... on ListActivity { isLiked likeCount }
              }
            }
        """, mapOf("id" to activityId), token)
        val obj = data.getJSONObject("ToggleLikeV2")
        return Pair(obj.getBoolean("isLiked"), obj.getInt("likeCount"))
    }

    suspend fun toggleActivityReplyLike(replyId: Int, token: String): Pair<Boolean, Int> {
        val data = query("""
            mutation (${'$'}id: Int) {
              ToggleLikeV2(id: ${'$'}id, type: ACTIVITY_REPLY) {
                ... on ActivityReply { isLiked likeCount }
              }
            }
        """, mapOf("id" to replyId), token)
        val obj = data.getJSONObject("ToggleLikeV2")
        return Pair(obj.getBoolean("isLiked"), obj.getInt("likeCount"))
    }

    suspend fun deleteActivity(activityId: Int, token: String): Boolean {
        val data = query("""
            mutation (${'$'}id: Int) {
              DeleteActivity(id: ${'$'}id) {
                deleted
              }
            }
        """, mapOf("id" to activityId), token)
        return data.optJSONObject("DeleteActivity")?.optBoolean("deleted") == true
    }

    suspend fun getActivityReplies(activityId: Int, token: String? = null): List<ActivityReply> {
        val data = query("""
            query (${'$'}id: Int) {
              Page(page: 1, perPage: 30) {
                activityReplies(activityId: ${'$'}id) {
                  id userId text likeCount isLiked createdAt
                  user { name avatar { medium } }
                }
              }
            }
        """, mapOf("id" to activityId), token)
        val arr = data.optJSONObject("Page")?.optJSONArray("activityReplies") ?: return emptyList()
        val list = mutableListOf<ActivityReply>()
        for (i in 0 until arr.length()) {
            val r = arr.getJSONObject(i)
            val u = r.optJSONObject("user")
            list.add(
                ActivityReply(
                    id = r.optInt("id"),
                    userId = r.optInt("userId"),
                    userName = u?.optNullableString("name") ?: "User",
                    userAvatar = u?.optJSONObject("avatar")?.optNullableString("medium"),
                    text = r.optNullableString("text") ?: "",
                    likeCount = r.optInt("likeCount", 0),
                    isLiked = r.optBoolean("isLiked", false),
                    createdAt = r.optLong("createdAt", 0L)
                )
            )
        }
        return list
    }

    suspend fun postActivityReply(activityId: Int, text: String, token: String): ActivityReply {
        val data = query("""
            mutation (${'$'}activityId: Int, ${'$'}text: String) {
              SaveActivityReply(activityId: ${'$'}activityId, text: ${'$'}text) {
                id userId text likeCount isLiked createdAt
                user { name avatar { medium } }
              }
            }
        """, mapOf("activityId" to activityId, "text" to text), token)
        val r = data.getJSONObject("SaveActivityReply")
        val u = r.optJSONObject("user")
        return ActivityReply(
            id = r.optInt("id"),
            userId = r.optInt("userId"),
            userName = u?.optNullableString("name") ?: "You",
            userAvatar = u?.optJSONObject("avatar")?.optNullableString("medium"),
            text = r.optNullableString("text") ?: text,
            likeCount = r.optInt("likeCount", 0),
            isLiked = r.optBoolean("isLiked", false),
            createdAt = r.optLong("createdAt", System.currentTimeMillis() / 1000)
        )
    }

    suspend fun postTextActivity(text: String, token: String): AniListActivity {
        val data = query("""
            mutation (${'$'}text: String!) {
              SaveTextActivity(text: ${'$'}text) {
                id userId text replyCount likeCount createdAt
                user { name avatar { medium } }
              }
            }
        """, mapOf("text" to text), token)

        val act = data.getJSONObject("SaveTextActivity")
        val userObj = act.optJSONObject("user")
        return AniListActivity(
            id = act.getInt("id"),
            userId = act.optInt("userId"),
            userName = userObj?.optNullableString("name") ?: "You",
            userAvatar = userObj?.optJSONObject("avatar")?.optNullableString("medium"),
            type = "TEXT",
            status = null,
            progress = null,
            text = act.optNullableString("text"),
            mediaTitle = null,
            mediaCover = null,
            rawMedia = null,
            replyCount = 0,
            likeCount = 0,
            createdAt = act.optLong("createdAt", System.currentTimeMillis() / 1000)
        )
    }

    suspend fun getStreamingEpisodes(mediaId: Int): List<StreamingEpisode> {
        val data = query("""
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                streamingEpisodes {
                  title
                  thumbnail
                  url
                  site
                }
              }
            }
        """, mapOf("id" to mediaId))

        val eps = data.optJSONObject("Media")?.optJSONArray("streamingEpisodes")
            ?: return emptyList()

        val parsed = mutableListOf<StreamingEpisode>()
        val numRegex = Regex("Episode\\s*(\\d+)", RegexOption.IGNORE_CASE)

        for (i in 0 until eps.length()) {
            val ep = eps.optJSONObject(i) ?: continue
            val rawTitle = ep.optNullableString("title")
            val extractedNum = rawTitle?.let { numRegex.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
                ?: (i + 1)

            parsed.add(
                StreamingEpisode(
                    episodeNumber = extractedNum,
                    title = rawTitle,
                    thumbnail = ep.optNullableString("thumbnail"),
                    site = ep.optNullableString("site"),
                    url = ep.optNullableString("url")
                )
            )
        }
        return parsed.distinctBy { it.episodeNumber }.sortedBy { it.episodeNumber }
    }

    suspend fun getCast(mediaId: Int, token: String? = null): List<CastMember> {
        val data = query("""
            query (${'$'}id: Int) {
              Media(id: ${'$'}id, type: ANIME) {
                characters(sort: [ROLE, RELEVANCE], perPage: 25) {
                  edges {
                    role
                    node {
                      id
                      name { full native }
                      image { medium }
                    }
                    voiceActors {
                      id
                      name { full native }
                      image { medium }
                      languageV2
                    }
                  }
                }
              }
            }
        """, mapOf("id" to mediaId), token)

        val media = data.optJSONObject("Media") ?: return emptyList()
        val edges = media.optJSONObject("characters")?.optJSONArray("edges") ?: return emptyList()
        val castList = mutableListOf<CastMember>()

        for (i in 0 until edges.length()) {
            val edge = edges.optJSONObject(i) ?: continue
            val role = edge.optNullableString("role")
            val charNode = edge.optJSONObject("node") ?: continue
            val charId = charNode.optInt("id")
            if (charId <= 0) continue
            val nameObj = charNode.optJSONObject("name")
            val charName = nameObj?.optNullableString("full") ?: "Character"
            val charNameNative = nameObj?.optNullableString("native")
            val charImg = charNode.optJSONObject("image")?.optNullableString("medium")

            val vaArr = edge.optJSONArray("voiceActors")
            var jpVa: VoiceActor? = null
            var enVa: VoiceActor? = null

            if (vaArr != null) {
                for (j in 0 until vaArr.length()) {
                    val vaObj = vaArr.optJSONObject(j) ?: continue
                    val lang = vaObj.optString("languageV2", "")
                    val vaId = vaObj.optInt("id")
                    if (vaId <= 0) continue
                    val vaNameObj = vaObj.optJSONObject("name")
                    val vaName = vaNameObj?.optNullableString("full") ?: "Voice Actor"
                    val vaImg = vaObj.optJSONObject("image")?.optNullableString("medium")

                    if (lang.equals("Japanese", ignoreCase = true) && jpVa == null) {
                        jpVa = VoiceActor(vaId, vaName, vaImg, "Japanese")
                    } else if (lang.equals("English", ignoreCase = true) && enVa == null) {
                        enVa = VoiceActor(vaId, vaName, vaImg, "English")
                    }
                }
            }

            castList.add(
                CastMember(
                    characterId = charId,
                    characterName = charName,
                    characterNameNative = charNameNative,
                    characterImage = charImg,
                    role = role,
                    japaneseVa = jpVa,
                    englishVa = enVa
                )
            )
        }
        return castList.distinctBy { it.characterId }
    }

    suspend fun getStaffWorks(staffId: Int): StaffWorks? {
        val data = query("""
            query (${'$'}id: Int) {
              Staff(id: ${'$'}id) {
                id
                name { full native }
                image { large }
                languageV2
                characterMedia(type: ANIME, sort: [POPULARITY_DESC], perPage: 25) {
                  nodes {
                    ${mediaFields(includeDubCast = true)}
                  }
                }
              }
            }
        """, mapOf("id" to staffId))

        val staff = data.optJSONObject("Staff") ?: return null
        val nameObj = staff.optJSONObject("name")
        val name = nameObj?.optNullableString("full") ?: "Staff"
        val nameNative = nameObj?.optNullableString("native")
        val image = staff.optJSONObject("image")?.optNullableString("large")
        val lang = staff.optNullableString("languageV2")

        val mediaNodes = staff.optJSONObject("characterMedia")?.optJSONArray("nodes")
        val works = mutableListOf<AnimeMedia>()
        val seenIds = mutableSetOf<Int>()

        if (mediaNodes != null) {
            for (i in 0 until mediaNodes.length()) {
                val node = mediaNodes.optJSONObject(i) ?: continue
                val id = node.optInt("id")
                if (!isMangaOrNovel(node) && id > 0 && seenIds.add(id)) {
                    works.add(mapMedia(node))
                }
            }
        }

        return StaffWorks(
            staffId = staffId,
            name = name,
            nameNative = nameNative,
            image = image,
            language = lang,
            works = works
        )
    }

    private fun parsePageMedia(data: JSONObject): List<AnimeMedia> =
        parseMediaArray(data.getJSONObject("Page").optJSONArray("media"))

    private fun parseMediaArray(arr: org.json.JSONArray?): List<AnimeMedia> {
        if (arr == null) return emptyList()
        return (0 until arr.length()).mapNotNull { 
            val obj = arr.optJSONObject(it) ?: return@mapNotNull null
            if (!isMangaOrNovel(obj)) runCatching { mapMedia(obj) }.getOrNull() else null 
        }
    }
}
