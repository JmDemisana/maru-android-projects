package io.maru.manime.extensions

import io.maru.manime.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLDecoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

internal object HstreamResolver {
    const val SOURCE_NAME = "Hstream"
    private val site = "https://hstream.moe/".toHttpUrl()
    private val playbackEndpoint = site.resolve("player/api")!!
    private val videoHeaders = mapOf(
        "Referer" to site.toString(),
        "Origin" to "https://hstream.moe",
        "User-Agent" to StremioAddonClient.BROWSER_UA
    )
    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private val knownMediaHosts = setOf(
        "imoto-str.ane-h.xyz", "chibi-str.imoto-h.xyz", "koneko-str.musume-h.xyz",
        "shinobu-str.rorikon-h.xyz", "oppai-str.shoujo-h.org", "komako-b-str.musume-h.xyz"
    )
    private val trustedCdnHostRegex = Regex(
        "^[a-z0-9-]+\\.(?:[a-z0-9-]+-h\\.(?:xyz|org|com|net)|hstream\\.moe)$",
        RegexOption.IGNORE_CASE
    )
    private val assetSegment = Regex("[A-Za-z0-9_-][A-Za-z0-9_.-]*")
    private val slugEpisodeRegex = Regex("^/hentai/([a-z0-9]+(?:-[a-z0-9]+)*)-0*(\\d{1,3})/?$", RegexOption.IGNORE_CASE)
    private val videoEpisodeSuffixRegex = Regex("^(.*?)\\s+Episode\\s+0*(\\d{1,3})$", RegexOption.IGNORE_CASE)
    private val cardEpisodeSuffix = Regex("\\s*(?:-|Episode)\\s*0*\\d{1,3}$", RegexOption.IGNORE_CASE)

    private data class Series(val slug: String, val title: String, val episodes: Int)
    private data class SlugMatch(val slug: String, val matchedTitle: String, val score: Int)

    private val verifiedByAniListId = mapOf(
        10851 to Series("euphoria", "Euphoria", 6),
        6893 to Series("oni-chichi", "Oni Chichi", 2),
        9308 to Series("oni-chichi-s2", "Oni Chichi 2", 2)
    )
    private val discoveredSlugByAniListId = ConcurrentHashMap<Int, String>()
    private val resolvedSubtitlesCache = ConcurrentHashMap<Pair<Int, Int>, List<ExternalSubtitleItem>>()

    fun supports(anilistId: Int, episode: Int, candidateTitles: List<String> = emptyList()): Boolean {
        if (episode <= 0) return false
        verifiedByAniListId[anilistId]?.let { return episode in 1..it.episodes }
        return discoveredSlugByAniListId.containsKey(anilistId) || candidateTitles.any { it.isNotBlank() }
    }

    suspend fun resolveSubtitles(
        anilistId: Int,
        episode: Int,
        candidateTitles: List<String> = emptyList()
    ): List<ExternalSubtitleItem> {
        if (episode <= 0) return emptyList()
        resolvedSubtitlesCache[anilistId to episode]?.let { return it }
        val streams = resolve(anilistId, episode, candidateTitles)
        resolvedSubtitlesCache[anilistId to episode]?.let { return it }
        val extracted = streams.firstOrNull { it.subtitles.isNotEmpty() }?.subtitles.orEmpty()
            .mapIndexed { idx, sub -> subtitleTrackToExternal(sub, idx) }
            .distinctBy { it.url }
        if (extracted.isNotEmpty()) {
            resolvedSubtitlesCache[anilistId to episode] = extracted
        }
        return extracted
    }

    suspend fun resolve(
        anilistId: Int,
        episode: Int,
        candidateTitles: List<String> = emptyList(),
        lookupHealth: StreamLookupHealth? = null
    ): List<StreamLink> = withContext(Dispatchers.IO) {
        if (episode <= 0) return@withContext emptyList()

        val pinned = verifiedByAniListId[anilistId]
        if (pinned != null) {
            if (episode !in 1..pinned.episodes) return@withContext emptyList()
            return@withContext resolveEpisodeSlug(anilistId, pinned.slug, episode, listOf(pinned.title), lookupHealth)
        }

        if (candidateTitles.none { it.isNotBlank() }) return@withContext emptyList()

        discoveredSlugByAniListId[anilistId]?.let { cachedSlug ->
            val fromCached = resolveEpisodeSlug(anilistId, cachedSlug, episode, candidateTitles, lookupHealth)
            if (fromCached.isNotEmpty()) return@withContext fromCached
            discoveredSlugByAniListId.remove(anilistId, cachedSlug)
        }

        val attemptedSlugs = mutableSetOf<String>()

        // 1. Search Hstream pages (with page-2 fallback when page 1 misses older episodes of multi-entry franchises)
        for (queries in buildSearchQueries(candidateTitles).take(18).chunked(6)) {
            val matches = coroutineScope {
                queries.map { query -> async { searchEpisodeSlugs(query, candidateTitles, episode, lookupHealth) } }
                    .awaitAll().flatten()
            }
            val rankedSlugs = matches
                .groupBy { it.slug }
                .mapValues { (_, group) -> group.maxOf { it.score } }
                .entries
                .sortedByDescending { it.value }
                .map { it.key }

            for (slug in rankedSlugs.take(3)) {
                if (!attemptedSlugs.add(slug)) continue
                val streams = resolveEpisodeSlug(anilistId, slug, episode, candidateTitles, lookupHealth)
                if (streams.isNotEmpty()) {
                    discoveredSlugByAniListId[anilistId] = slug
                    return@withContext streams
                }
            }
        }

        // 2. Direct slug probe fallback (handles franchises where episode 1 was pushed off search page 1-2)
        val directCandidates = candidateTitles
            .mapNotNull(::toSlugCandidate)
            .distinct()
            .filter { it !in attemptedSlugs }
            .take(4)
        for (slug in directCandidates) {
            attemptedSlugs.add(slug)
            val streams = resolveEpisodeSlug(anilistId, slug, episode, candidateTitles, lookupHealth)
            if (streams.isNotEmpty()) {
                discoveredSlugByAniListId[anilistId] = slug
                return@withContext streams
            }
        }

        emptyList()
    }

    private fun toSlugCandidate(title: String): String? {
        val slug = title.lowercase(Locale.ROOT)
            .replace(Regex("[^a-z0-9]+"), "-")
            .trim('-')
        return slug.takeIf { it.length in 3..80 }
    }

    private suspend fun searchEpisodeSlugs(
        query: String,
        aliases: List<String>,
        episode: Int,
        lookupHealth: StreamLookupHealth?
    ): List<SlugMatch> {
        val page1 = fetchSearchPageMatches(query, page = 1, aliases = aliases, episode = episode, lookupHealth = lookupHealth)
        if (page1.first.isNotEmpty() || !page1.second) return page1.first
        // Page 1 had cards (and pagination link) but missed this episode (e.g. older Episode 1 pushed to page 2)
        return fetchSearchPageMatches(query, page = 2, aliases = aliases, episode = episode, lookupHealth = lookupHealth).first
    }

    private suspend fun fetchSearchPageMatches(
        query: String,
        page: Int,
        aliases: List<String>,
        episode: Int,
        lookupHealth: StreamLookupHealth?
    ): Pair<List<SlugMatch>, Boolean> {
        val urlBuilder = site.newBuilder().addPathSegment("search").addQueryParameter("search", query)
        if (page > 1) urlBuilder.addQueryParameter("page", page.toString())
        val request = Request.Builder().url(urlBuilder.build()).header("User-Agent", StremioAddonClient.BROWSER_UA).build()
        val html = try {
            client.fetch(request, lookupHealth)
        } catch (_: IOException) {
            lookupHealth?.recordFailure()
            null
        } ?: return emptyList<SlugMatch>() to false

        val doc = Jsoup.parse(html, site.toString())
        val hasNextPage = doc.selectFirst("a[href*='page=${page + 1}']") != null
        val normalizedAliases = aliases.map { it.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim() }.toSet()

        val found = doc.select("a[href*='/hentai/']").mapNotNull { anchor ->
            val episodeUrl = site.resolve(anchor.attr("href")) ?: return@mapNotNull null
            if (episodeUrl.host != site.host || !episodeUrl.isHttps) return@mapNotNull null
            val match = slugEpisodeRegex.matchEntire(episodeUrl.encodedPath) ?: return@mapNotNull null
            if (match.groupValues[2].toIntOrNull() != episode) return@mapNotNull null
            val slug = match.groupValues[1].lowercase(Locale.ROOT)
            val imageLabel = anchor.selectFirst("img[alt]")?.attr("alt").orEmpty()
            val title = cardEpisodeSuffix.replace(imageLabel, "").trim()
            val titleMatched = matchesHstreamSeriesTitle(title, aliases)
            val slugMatched = matchesHstreamSeriesTitle(slug, aliases)
            if (titleMatched || slugMatched) {
                val normTitle = title.lowercase(Locale.ROOT).replace(Regex("[^a-z0-9]+"), " ").trim()
                val normSlug = slug.replace('-', ' ').trim()
                val exactBonus = if (normTitle in normalizedAliases || normSlug in normalizedAliases) 100 else 0
                val score = exactBonus + (if (titleMatched) 40 else 0) + (if (slugMatched) 20 else 0) - slug.length.coerceAtMost(40)
                SlugMatch(slug, title, score)
            } else {
                lookupHealth?.recordUnverifiedMatch()
                null
            }
        }
        return found to hasNextPage
    }

    internal fun buildSearchQueries(candidateTitles: List<String>): List<String> = sourceTitleQueries(candidateTitles)

    internal fun matchesHstreamSeriesTitle(hstreamSeriesTitle: String, candidateTitles: List<String>): Boolean =
        matchesSourceSeriesTitle(hstreamSeriesTitle, candidateTitles)

    internal fun validatedAssetPath(raw: String): String? =
        raw.trim('/').takeIf { path -> path.split('/').all(assetSegment::matches) }

    internal fun isTrustedMediaHost(host: HttpUrl): Boolean {
        if (!host.isHttps || host.port != 443 || host.encodedPath != "/" ||
            host.username.isNotEmpty() || host.password.isNotEmpty() || host.query != null || host.fragment != null
        ) return false
        val h = host.host.lowercase(Locale.ROOT)
        return h in knownMediaHosts || trustedCdnHostRegex.matches(h)
    }

    internal fun parseExtraSubtitles(extraArray: JSONArray?, baseUrl: HttpUrl): List<SubtitleTrack> {
        if (extraArray == null || extraArray.length() == 0) return emptyList()
        val out = mutableListOf<SubtitleTrack>()
        for (i in 0 until extraArray.length()) {
            val rawItem = extraArray.opt(i) ?: continue
            var rawPath = ""
            var langHint = ""
            when (rawItem) {
                is String -> rawPath = rawItem.trim()
                is JSONObject -> {
                    rawPath = rawItem.optString("url").ifBlank { rawItem.optString("file") }.trim()
                    langHint = rawItem.optString("lang").ifBlank { rawItem.optString("label") }.trim()
                }
            }
            if (rawPath.isBlank()) continue
            val resolvedUrl = if (rawPath.startsWith("https://", ignoreCase = true)) {
                val parsed = rawPath.toHttpUrlOrNull() ?: continue
                val origin = parsed.newBuilder().encodedPath("/").query(null).fragment(null).build()
                if (!isTrustedMediaHost(origin)) continue
                parsed
            } else {
                val cleanPath = validatedAssetPath(rawPath) ?: continue
                baseUrl.newBuilder().addPathSegments(cleanPath).build()
            }
            val lowerPath = resolvedUrl.encodedPath.lowercase(Locale.ROOT)
            if (!lowerPath.endsWith(".ass") && !lowerPath.endsWith(".ssa") &&
                !lowerPath.endsWith(".vtt") && !lowerPath.endsWith(".srt")
            ) continue
            val stem = resolvedUrl.pathSegments.lastOrNull()?.substringBeforeLast('.')?.lowercase(Locale.ROOT).orEmpty()
            val langCode = normalizeHstreamLang(langHint.ifBlank { stem })
            out += SubtitleTrack(url = resolvedUrl.toString(), language = langCode, isDefault = false)
        }
        return out.distinctBy { it.url }
    }

    private fun normalizeHstreamLang(raw: String): String {
        val lower = raw.lowercase(Locale.ROOT).trim()
        return when {
            lower.startsWith("en") -> "en"
            lower.startsWith("es") || lower.startsWith("spa") -> "es"
            lower.startsWith("pt") || lower.startsWith("por") -> "pt"
            lower.startsWith("fr") || lower.startsWith("fre") || lower.startsWith("fra") -> "fr"
            lower.startsWith("de") || lower.startsWith("ger") || lower.startsWith("deu") -> "de"
            lower.startsWith("it") || lower.startsWith("ita") -> "it"
            lower.startsWith("id") || lower.startsWith("ind") -> "id"
            lower.startsWith("ar") || lower.startsWith("ara") -> "ar"
            lower.startsWith("ru") || lower.startsWith("rus") -> "ru"
            lower.startsWith("ja") || lower.startsWith("jp") -> "ja"
            lower.length in 2..3 && lower.all { it.isLetter() } -> lower
            else -> "en"
        }
    }

    private fun subtitleTrackToExternal(sub: SubtitleTrack, index: Int): ExternalSubtitleItem {
        val cleanPath = sub.url.substringBefore('?').substringBefore('#').lowercase(Locale.ROOT)
        val fmt = when {
            cleanPath.endsWith(".ass") || cleanPath.endsWith(".ssa") -> "ASS"
            cleanPath.endsWith(".vtt") -> "VTT"
            else -> "SRT"
        }
        val lang = normalizeHstreamLang(sub.language)
        val readable = when (lang) {
            "en" -> "English (Hstream)"
            "es" -> "Español (Hstream)"
            "pt" -> "Português (Hstream)"
            "fr" -> "Français (Hstream)"
            "de" -> "Deutsch (Hstream)"
            "it" -> "Italiano (Hstream)"
            "id" -> "Indonesia (Hstream)"
            "ar" -> "العربية (Hstream)"
            "ru" -> "Русский (Hstream)"
            "ja" -> "Japanese (Hstream)"
            else -> "${lang.uppercase(Locale.ROOT)} (Hstream)"
        }
        return ExternalSubtitleItem(
            id = "hstream_${lang}_$index",
            url = sub.url,
            langCode = lang,
            langName = readable,
            format = fmt
        )
    }

    private suspend fun resolveEpisodeSlug(
        anilistId: Int,
        seriesSlug: String,
        episode: Int,
        candidateTitles: List<String>,
        lookupHealth: StreamLookupHealth?
    ): List<StreamLink> {
        val episodeUrl = site.resolve("hentai/$seriesSlug-$episode") ?: return emptyList()
        val cookieJar = EpisodeCookies()
        val session = client.newBuilder().cookieJar(cookieJar).build()
        return try {
            val pageRequest = Request.Builder().url(episodeUrl).header("User-Agent", StremioAddonClient.BROWSER_UA).build()
            val fetched = session.fetchWithFinalUrl(pageRequest, lookupHealth) ?: return emptyList()
            val finalUrl = fetched.first
            if (!finalUrl.isHttps || finalUrl.host != site.host) return emptyList()
            val html = fetched.second
            val document = Jsoup.parse(html, finalUrl.toString())
            val expectedPath = finalUrl.encodedPath.trimEnd('/')
            val exactEpisode = document.select("script[type='application/ld+json']").any { node ->
                val metadata = runCatching { JSONObject(node.data()) }.getOrNull() ?: return@any false
                if (metadata.optString("@type") != "VideoObject") return@any false
                val metaUrl = metadata.optString("url").toHttpUrlOrNull() ?: return@any false
                if (!metaUrl.isHttps || metaUrl.host != site.host || metaUrl.encodedPath.trimEnd('/') != expectedPath) {
                    return@any false
                }
                val videoName = metadata.optString("name").trim()
                val match = videoEpisodeSuffixRegex.matchEntire(videoName) ?: return@any false
                val seriesName = match.groupValues[1].trim()
                val epNum = match.groupValues[2].toIntOrNull() ?: return@any false
                epNum == episode && matchesHstreamSeriesTitle(seriesName, candidateTitles)
            }
            if (!exactEpisode) {
                lookupHealth?.recordUnverifiedMatch()
                return emptyList()
            }
            val episodeId = document.selectFirst("input#e_id")?.attr("value")?.toLongOrNull()
                ?: return emptyList()
            val csrf = cookieJar.loadForRequest(playbackEndpoint).firstOrNull { it.name == "XSRF-TOKEN" }
                ?: return emptyList()
            val request = Request.Builder().url(playbackEndpoint)
                .header("User-Agent", StremioAddonClient.BROWSER_UA)
                .header("Origin", "https://hstream.moe")
                .header("Referer", finalUrl.toString())
                .header("Accept", "application/json")
                .header("X-Requested-With", "XMLHttpRequest")
                .header("X-XSRF-TOKEN", URLDecoder.decode(csrf.value, "UTF-8"))
                .post(JSONObject().put("episode_id", episodeId.toString()).toString().toRequestBody("application/json".toMediaType()))
                .build()
            val payload = session.fetch(request, lookupHealth)?.let(::JSONObject) ?: return emptyList()
            val path = validatedAssetPath(payload.optString("stream_url")) ?: return emptyList()

            // Prefer Asia CDN mirrors first (significantly faster in SEA/Asia), then standard stream_domains
            val orderedDomains = buildList {
                fun appendDomains(arr: JSONArray?) {
                    if (arr == null) return
                    for (i in 0 until arr.length()) {
                        val host = arr.optString(i).toHttpUrlOrNull() ?: continue
                        if (isTrustedMediaHost(host)) add(host)
                    }
                }
                appendDomains(payload.optJSONArray("asia_stream_domains"))
                appendDomains(payload.optJSONArray("stream_domains"))
            }.distinctBy { it.host.lowercase(Locale.ROOT) }
            if (orderedDomains.isEmpty()) return emptyList()

            // Probe subtitle availability once on the primary mirror so missing ASS files do not cause 404 errors
            val primaryBase = orderedDomains.first().newBuilder().addPathSegments(path).build()
            val hasAss = session.headOk(primaryBase.newBuilder().addPathSegment("eng.ass").build())
            val hasVtt = session.headOk(primaryBase.newBuilder().addPathSegment("eng.vtt").build())
            val has1080Dash = session.headOk(primaryBase.newBuilder().addPathSegments("1080/manifest.mpd").build())
            val hasDirectMp4 = session.headOk(primaryBase.newBuilder().addPathSegment("x264.720p.mp4").build())
            val extraSubsPrimary = parseExtraSubtitles(payload.optJSONArray("extra_subtitles"), primaryBase)

            // Cache standalone Hstream subtitles so ANY source (including raw Sukebei torrents) can use them!
            val sharedSubs = buildList {
                if (hasAss) add(SubtitleTrack(primaryBase.newBuilder().addPathSegment("eng.ass").build().toString(), "en", isDefault = true))
                if (hasVtt) add(SubtitleTrack(primaryBase.newBuilder().addPathSegment("eng.vtt").build().toString(), "en", isDefault = !hasAss))
                addAll(extraSubsPrimary)
            }.distinctBy { it.url }
            if (sharedSubs.isNotEmpty() && anilistId > 0) {
                resolvedSubtitlesCache[anilistId to episode] = sharedSubs.mapIndexed { idx, s -> subtitleTrackToExternal(s, idx) }
            }

            val links = mutableListOf<StreamLink>()
            orderedDomains.forEachIndexed { domainIndex, host ->
                val base = host.newBuilder().addPathSegments(path).build()
                val mirrorPenalty = domainIndex * 8
                val extraSubsForMirror = parseExtraSubtitles(payload.optJSONArray("extra_subtitles"), base)
                val subs = buildList {
                    if (hasAss) add(SubtitleTrack(base.newBuilder().addPathSegment("eng.ass").build().toString(), "en", isDefault = true))
                    else if (hasVtt) add(SubtitleTrack(base.newBuilder().addPathSegment("eng.vtt").build().toString(), "en", isDefault = true))
                    addAll(extraSubsForMirror)
                }.distinctBy { it.url }
                if (has1080Dash) {
                    links += StreamLink(
                        url = base.newBuilder().addPathSegments("1080/manifest.mpd").build().toString(),
                        quality = "1080p",
                        sourceName = SOURCE_NAME,
                        methodType = "DIRECT",
                        headers = videoHeaders,
                        subtitles = subs,
                        score = 840 - mirrorPenalty,
                        verifiedAdultEpisode = true
                    )
                }
                // Direct progressive MP4 works for BOTH streaming AND offline downloads (live-verified HTTP 200!)
                if (hasDirectMp4 || payload.optInt("legacy") != 0) {
                    links += StreamLink(
                        url = base.newBuilder().addPathSegment("x264.720p.mp4").build().toString(),
                        quality = "720p",
                        sourceName = SOURCE_NAME,
                        methodType = "DIRECT",
                        headers = videoHeaders,
                        subtitles = subs,
                        score = 815 - mirrorPenalty,
                        verifiedAdultEpisode = true
                    )
                }
                links += StreamLink(
                    url = base.newBuilder().addPathSegments("720/manifest.mpd").build().toString(),
                    quality = "720p",
                    sourceName = SOURCE_NAME,
                    methodType = "DIRECT",
                    headers = videoHeaders,
                    subtitles = subs,
                    score = 790 - mirrorPenalty,
                    verifiedAdultEpisode = true
                )
            }
            links.distinctBy { it.url }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            lookupHealth?.recordFailure()
            emptyList()
        } catch (_: org.json.JSONException) {
            lookupHealth?.recordFailure()
            emptyList()
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }

    private suspend fun OkHttpClient.headOk(url: HttpUrl): Boolean {
        val req = Request.Builder()
            .url(url)
            .head()
            .header("User-Agent", StremioAddonClient.BROWSER_UA)
            .header("Referer", site.toString())
            .build()
        return runCatching {
            newCall(req).readResponse { resp -> resp.isSuccessful }
        }.getOrDefault(false)
    }

    private suspend fun OkHttpClient.fetchWithFinalUrl(request: Request, lookupHealth: StreamLookupHealth?): Pair<HttpUrl, String>? =
        newCall(request).readResponse { response ->
            if (response.isSuccessful) {
                val body = response.body?.string() ?: return@readResponse null
                response.request.url to body
            } else {
                if (response.code != 404) lookupHealth?.recordFailure()
                null
            }
        }

    private suspend fun OkHttpClient.fetch(request: Request, lookupHealth: StreamLookupHealth?): String? =
        newCall(request).readResponse { response ->
            if (response.isSuccessful) {
                response.body?.string()
            } else {
                if (response.code != 404) lookupHealth?.recordFailure()
                null
            }
        }

    private class EpisodeCookies : CookieJar {
        private val cookies = linkedMapOf<String, Cookie>()

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            cookies.forEach { this.cookies[it.name] = it }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            cookies.values.filter { it.expiresAt > System.currentTimeMillis() && it.matches(url) }
    }
}
