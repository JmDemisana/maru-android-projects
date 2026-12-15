package io.maru.manime.extensions

import io.maru.manime.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONException
import org.jsoup.Jsoup
import java.io.IOException
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

internal object AdultStreamFallback {
    fun supports(anilistId: Int, episode: Int, aliases: List<String>): Boolean =
        if (anilistId == HentaiMamaResolver.OTOME_DOMAIN_ID) episode == 1
        else HstreamResolver.supports(anilistId, episode, aliases)

    suspend fun resolve(
        anilistId: Int,
        episode: Int,
        aliases: List<String>,
        lookupHealth: StreamLookupHealth? = null
    ): List<StreamLink> = coroutineScope {
        if (anilistId == HentaiMamaResolver.OTOME_DOMAIN_ID) {
            return@coroutineScope if (episode == 1) HentaiMamaResolver.resolveOtomeDomain(lookupHealth) else emptyList()
        }
        val hstreamJob = async {
            withTimeoutOrNull(11_000L) {
                HstreamResolver.resolve(anilistId, episode, aliases, lookupHealth)
            }.orEmpty()
        }
        val hentaiMamaJob = async {
            withTimeoutOrNull(9_000L) {
                HentaiMamaResolver.resolveBySearch(episode, aliases, lookupHealth)
            }.orEmpty()
        }
        val hentaiCityJob = async {
            withTimeoutOrNull(9_000L) {
                HentaiCityResolver.resolveBySearch(episode, aliases, lookupHealth)
            }.orEmpty()
        }
        val hentaiGasmJob = async {
            withTimeoutOrNull(9_000L) {
                HentaiGasmResolver.resolveBySearch(episode, aliases, lookupHealth)
            }.orEmpty()
        }

        listOf(hstreamJob, hentaiMamaJob, hentaiCityJob, hentaiGasmJob)
            .awaitAll()
            .flatten()
            .distinctBy { it.playbackIdentity }
            .sortedByDescending { it.score }
    }

    suspend fun resolveSubtitles(
        anilistId: Int,
        episode: Int,
        aliases: List<String>
    ): List<ExternalSubtitleItem> =
        withTimeoutOrNull(9_000L) {
            HstreamResolver.resolveSubtitles(anilistId, episode, aliases)
        }.orEmpty()

    fun containsSource(streams: List<StreamLink>): Boolean = streams.any {
        it.sourceName == HstreamResolver.SOURCE_NAME ||
            it.sourceName == HentaiMamaResolver.SOURCE_NAME ||
            it.sourceName == HentaiCityResolver.SOURCE_NAME ||
            it.sourceName == HentaiGasmResolver.SOURCE_NAME
    }
}

private object HentaiMamaResolver {
    const val OTOME_DOMAIN_ID = 99441
    const val SOURCE_NAME = "HentaiMama"
    private val site = "https://hentaimama.io/".toHttpUrl()
    private val otomeEpisodeUrl = site.resolve("episodes/otome-domain-animation-episode-1/")!!
    private val endpoint = site.resolve("wp-admin/admin-ajax.php")!!
    private val expectedOtomeTitle = Regex(
        "^Otome Domain The Animation Episode 1(?:$|\\s+[–—-])",
        RegexOption.IGNORE_CASE
    )
    private val episodeHeadingRegex = Regex("^(.*?)\\s+Episode\\s+0*(\\d{1,3})(?:$|\\s+[–—-])", RegexOption.IGNORE_CASE)
    private val episodeSlugRegex = Regex("/episodes/([a-z0-9-]+?)-episode-0*(\\d{1,3})/?$", RegexOption.IGNORE_CASE)
    private val sources = Regex("""\bsources\s*:\s*(\[[^\]]+])""")
    private val client = OkHttpClient.Builder()
        .callTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun resolveOtomeDomain(lookupHealth: StreamLookupHealth?): List<StreamLink> = withContext(Dispatchers.IO) {
        resolveEpisodePage(otomeEpisodeUrl, expectedEpisode = 1, aliases = listOf("Otome Domain The Animation"), isPinnedOtome = true, lookupHealth = lookupHealth)
    }

    suspend fun resolveBySearch(
        episode: Int,
        aliases: List<String>,
        lookupHealth: StreamLookupHealth?
    ): List<StreamLink> = withContext(Dispatchers.IO) {
        if (episode <= 0 || aliases.none { it.isNotBlank() }) return@withContext emptyList()
        val queries = sourceTitleQueries(aliases).take(4)
        for (query in queries) {
            try {
                val searchUrl = site.newBuilder().addQueryParameter("s", query).build()
                val html = fetch(browserRequest(searchUrl), lookupHealth) ?: continue
                val doc = Jsoup.parse(html, site.toString())

                // Direct episode links on search page
                val directEpisodeUrl = doc.select("a[href*='/episodes/']").firstNotNullOfOrNull { a ->
                    val url = site.resolve(a.attr("href")) ?: return@firstNotNullOfOrNull null
                    if (!url.isHttps || url.host != site.host) return@firstNotNullOfOrNull null
                    val m = episodeSlugRegex.find(url.encodedPath) ?: return@firstNotNullOfOrNull null
                    if (m.groupValues[2].toIntOrNull() != episode) return@firstNotNullOfOrNull null
                    val slugTitle = m.groupValues[1].replace('-', ' ')
                    val linkTitle = a.text().trim()
                    if (matchesSourceSeriesTitle(slugTitle, aliases) || matchesSourceSeriesTitle(linkTitle, aliases)) url else null
                }
                if (directEpisodeUrl != null) {
                    val found = resolveEpisodePage(directEpisodeUrl, episode, aliases, false, lookupHealth)
                    if (found.isNotEmpty()) return@withContext found
                }

                // Series links (/tvshows/...) -> locate episode link on series page
                val seriesUrl = doc.select("a[href*='/tvshows/']").firstNotNullOfOrNull { a ->
                    val url = site.resolve(a.attr("href")) ?: return@firstNotNullOfOrNull null
                    if (!url.isHttps || url.host != site.host) return@firstNotNullOfOrNull null
                    val title = a.attr("title").ifBlank { a.text() }.trim()
                    val slug = url.pathSegments.lastOrNull { it.isNotBlank() }?.replace('-', ' ').orEmpty()
                    if (matchesSourceSeriesTitle(title, aliases) || matchesSourceSeriesTitle(slug, aliases)) url else null
                } ?: continue

                val seriesHtml = fetch(browserRequest(seriesUrl), lookupHealth) ?: continue
                val seriesDoc = Jsoup.parse(seriesHtml, seriesUrl.toString())
                val epUrl = seriesDoc.select("a[href*='/episodes/']").firstNotNullOfOrNull { a ->
                    val url = site.resolve(a.attr("href")) ?: return@firstNotNullOfOrNull null
                    if (!url.isHttps || url.host != site.host) return@firstNotNullOfOrNull null
                    val m = episodeSlugRegex.find(url.encodedPath) ?: return@firstNotNullOfOrNull null
                    if (m.groupValues[2].toIntOrNull() == episode) url else null
                } ?: continue

                val found = resolveEpisodePage(epUrl, episode, aliases, false, lookupHealth)
                if (found.isNotEmpty()) return@withContext found
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                lookupHealth?.recordFailure()
            }
        }
        emptyList()
    }

    private suspend fun resolveEpisodePage(
        episodeUrl: HttpUrl,
        expectedEpisode: Int,
        aliases: List<String>,
        isPinnedOtome: Boolean,
        lookupHealth: StreamLookupHealth?
    ): List<StreamLink> {
        return try {
            val page = fetch(browserRequest(episodeUrl), lookupHealth) ?: return emptyList()
            val document = Jsoup.parse(page, episodeUrl.toString())
            val titleText = document.title().trim()
            val titleVerified = if (isPinnedOtome) {
                expectedOtomeTitle.containsMatchIn(titleText)
            } else {
                val m = episodeHeadingRegex.find(titleText)
                val parsedEp = m?.groupValues?.getOrNull(2)?.toIntOrNull()
                val parsedSeries = m?.groupValues?.getOrNull(1)?.trim().orEmpty()
                parsedEp == expectedEpisode && matchesSourceSeriesTitle(parsedSeries, aliases)
            }
            if (!titleVerified) {
                lookupHealth?.recordUnverifiedMatch()
                return emptyList()
            }
            val postId = document.selectFirst("#post_report input[name=idpost]")?.attr("value")?.toLongOrNull()
                ?: return emptyList()

            val body = FormBody.Builder()
                .add("action", "get_player_contents")
                .add("a", postId.toString())
                .add("i", "1")
                .build()
            val request = Request.Builder()
                .url(endpoint)
                .header("User-Agent", StremioAddonClient.BROWSER_UA)
                .header("Referer", episodeUrl.toString())
                .post(body)
                .build()
            val fragments = fetch(request, lookupHealth)?.let(::JSONArray) ?: return emptyList()
            val foundLinks = mutableListOf<StreamLink>()
            for (fragIdx in 0 until fragments.length().coerceAtMost(3)) {
                val frame = Jsoup.parseBodyFragment(fragments.optString(fragIdx), site.toString()).selectFirst("iframe")
                    ?: continue
                val playerUrl = frame.absUrl("src").toHttpUrlOrNull()?.takeIf {
                    it.isHttps && it.host == site.host && it.port == site.port && it.username.isEmpty() && it.password.isEmpty()
                } ?: continue
                val playerPage = fetch(browserRequest(playerUrl, referer = episodeUrl.toString()), lookupHealth) ?: continue
                val playerSources = sources.find(playerPage)?.groupValues?.get(1)?.let(::JSONArray) ?: continue
                for (index in 0 until playerSources.length()) {
                    val source = playerSources.optJSONObject(index) ?: continue
                    val url = source.optString("file").toHttpUrlOrNull()?.takeIf {
                        it.isHttps && it.port == 443 &&
                            it.username.isEmpty() && it.password.isEmpty() &&
                            it.encodedPath.lowercase(Locale.ROOT).endsWith(".mp4")
                    } ?: continue
                    foundLinks += StreamLink(
                        url = url.toString(),
                        quality = source.optString("label").ifBlank { "720p" },
                        sourceName = SOURCE_NAME,
                        methodType = "DIRECT",
                        headers = mapOf(
                            "Referer" to site.toString(),
                            "User-Agent" to StremioAddonClient.BROWSER_UA
                        ),
                        score = 770 - fragIdx * 10,
                        verifiedAdultEpisode = true
                    )
                }
            }
            foundLinks.distinctBy { it.url }
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            lookupHealth?.recordFailure()
            emptyList()
        } catch (_: JSONException) {
            lookupHealth?.recordFailure()
            emptyList()
        }
    }

    private fun browserRequest(url: HttpUrl, referer: String = site.toString()): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", StremioAddonClient.BROWSER_UA)
            .header("Referer", referer)
            .build()

    private suspend fun fetch(request: Request, lookupHealth: StreamLookupHealth?): String? =
        client.newCall(request).readResponse { response ->
            if (response.isSuccessful) {
                response.body?.string()
            } else {
                if (response.code != 404) lookupHealth?.recordFailure()
                null
            }
        }
}

internal object HentaiCityResolver {
    const val SOURCE_NAME = "HentaiCity"
    private val site = "https://www.hentaicity.com/".toHttpUrl()
    private val clickPrefixRegex = Regex("^/click/[^/]+(/video/.+\\.html)$", RegexOption.IGNORE_CASE)
    private val trailingEpisodeRegex = Regex("^(.*?)\\s+(?:Episode\\s+|Ep\\.?\\s*)?0*(\\d{1,3})$", RegexOption.IGNORE_CASE)
    private val hlsRegex = Regex("""https://hls\.hentaicity\.com/[^"'\s<>]+\.m3u8[^"'\s<>]*""", RegexOption.IGNORE_CASE)
    private val mp4Regex = Regex("""https://www\.hentaicity\.com/flv/[^"'\s<>]+\.mp4[^"'\s<>]*""", RegexOption.IGNORE_CASE)
    private val client = OkHttpClient.Builder()
        .callTimeout(9, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    internal fun normalizeEpisodeUrl(rawHref: String): HttpUrl? {
        val resolved = site.resolve(rawHref.trim()) ?: return null
        if (!resolved.isHttps || !resolved.host.equals(site.host, ignoreCase = true)) return null
        val path = resolved.encodedPath
        val cleanPath = clickPrefixRegex.matchEntire(path)?.groupValues?.getOrNull(1)
            ?: path.takeIf { it.startsWith("/video/", ignoreCase = true) && it.endsWith(".html", ignoreCase = true) }
            ?: return null
        return site.resolve(cleanPath.trimStart('/'))
    }

    internal fun parseTitleAndEpisode(rawTitle: String): Pair<String, Int?> {
        val head = rawTitle.trim().substringBefore(" - ").trim()
        if (head.isBlank()) return "" to null
        val match = trailingEpisodeRegex.matchEntire(head)
        return if (match != null) {
            match.groupValues[1].trim() to match.groupValues[2].toIntOrNull()
        } else {
            head to null
        }
    }

    suspend fun resolveBySearch(
        episode: Int,
        aliases: List<String>,
        lookupHealth: StreamLookupHealth? = null
    ): List<StreamLink> = withContext(Dispatchers.IO) {
        if (episode <= 0 || aliases.none { it.isNotBlank() }) return@withContext emptyList()
        val queries = sourceTitleQueries(aliases).take(4)
        val triedPages = mutableSetOf<String>()
        for (query in queries) {
            try {
                val encodedQuery = URLEncoder.encode(query, "UTF-8").replace("+", "%20")
                val searchUrl = "https://www.hentaicity.com/search/video/$encodedQuery".toHttpUrlOrNull() ?: continue
                val html = fetch(browserRequest(searchUrl), lookupHealth) ?: continue
                val doc = Jsoup.parse(html, site.toString())

                val candidates = doc.select("a[href*='/video/']").mapNotNull { anchor ->
                    val epUrl = normalizeEpisodeUrl(anchor.attr("href")) ?: return@mapNotNull null
                    val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
                    val (parsedSeries, parsedEp) = parseTitleAndEpisode(label)
                    val epMatches = parsedEp == episode || (parsedEp == null && episode == 1)
                    if (!epMatches || !matchesSourceSeriesTitle(parsedSeries, aliases)) return@mapNotNull null
                    val exactEpBonus = if (parsedEp == episode) 10 else 0
                    epUrl to exactEpBonus
                }.distinctBy { it.first.toString() }.sortedByDescending { it.second }

                for ((epUrl, _) in candidates.take(2)) {
                    if (!triedPages.add(epUrl.toString())) continue
                    val resolved = resolveEpisodePage(epUrl, lookupHealth)
                    if (resolved.isNotEmpty()) return@withContext resolved
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                lookupHealth?.recordFailure()
            }
        }
        emptyList()
    }

    private suspend fun resolveEpisodePage(
        episodeUrl: HttpUrl,
        lookupHealth: StreamLookupHealth?
    ): List<StreamLink> {
        val html = fetch(browserRequest(episodeUrl), lookupHealth) ?: return emptyList()
        val links = mutableListOf<StreamLink>()
        val headers = mapOf(
            "Referer" to site.toString(),
            "User-Agent" to StremioAddonClient.BROWSER_UA
        )

        hlsRegex.find(html)?.value?.replace("&amp;", "&")?.toHttpUrlOrNull()?.let { hlsUrl ->
            links += StreamLink(
                url = hlsUrl.toString(),
                quality = "1080p",
                sourceName = SOURCE_NAME,
                methodType = "DIRECT",
                headers = headers,
                formatBadge = "HLS HD",
                score = 755,
                verifiedAdultEpisode = true
            )
        }

        mp4Regex.find(html)?.value?.replace("&amp;", "&")?.toHttpUrlOrNull()?.let { mp4Url ->
            links += StreamLink(
                url = mp4Url.toString(),
                quality = "480p",
                sourceName = SOURCE_NAME,
                methodType = "DIRECT",
                headers = headers,
                formatBadge = "MP4",
                score = 705,
                verifiedAdultEpisode = true
            )
        }
        return links.distinctBy { it.url }
    }

    private fun browserRequest(url: HttpUrl): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", StremioAddonClient.BROWSER_UA)
            .header("Referer", site.toString())
            .build()

    private suspend fun fetch(request: Request, lookupHealth: StreamLookupHealth?): String? =
        client.newCall(request).readResponse { response ->
            if (response.isSuccessful) response.body?.string() else {
                if (response.code != 404) lookupHealth?.recordFailure()
                null
            }
        }
}

internal object HentaiGasmResolver {
    const val SOURCE_NAME = "HentaiGasm"
    private val site = "https://hentaigasm.com/".toHttpUrl()
    private val rawSuffixRegex = Regex("""\braw\b""", RegexOption.IGNORE_CASE)
    private val stripSubTagsRegex = Regex(
        """\s*(?:\b(?:subbed|eng(?:lish)?\s*sub(?:bed)?|uncensored|censored|raw)\b|\([^)]*\)|\[[^\]]*\])\s*""",
        RegexOption.IGNORE_CASE
    )
    private val trailingEpisodeRegex = Regex("^(.*?)\\s+(?:Episode\\s+|Ep\\.?\\s*)?0*(\\d{1,3})$", RegexOption.IGNORE_CASE)
    private val mp4Regex = Regex("""https://(?:[a-z0-9-]+\.)?hgasm\d*\.com/[^"'\r\n<>]+\.mp4(?:\?[^"'\r\n<>]*)?""", RegexOption.IGNORE_CASE)
    private val genericFileMp4Regex = Regex("""file\s*:\s*["'](https://[^"'\r\n<>]+\.mp4(?:\?[^"'\r\n<>]*)?)["']""", RegexOption.IGNORE_CASE)
    private val client = OkHttpClient.Builder()
        .callTimeout(9, TimeUnit.SECONDS)
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(7, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    internal data class ParsedGasmTitle(val seriesTitle: String, val episode: Int?, val isRaw: Boolean)

    internal fun parseTitleAndEpisode(rawTitle: String): ParsedGasmTitle {
        val trimmed = rawTitle.trim()
        val isRaw = rawSuffixRegex.containsMatchIn(trimmed) && !trimmed.contains("subbed", ignoreCase = true)
        val cleaned = trimmed.replace(stripSubTagsRegex, " ").replace(Regex("\\s+"), " ").trim()
        val match = trailingEpisodeRegex.matchEntire(cleaned)
        return if (match != null) {
            ParsedGasmTitle(match.groupValues[1].trim(), match.groupValues[2].toIntOrNull(), isRaw)
        } else {
            ParsedGasmTitle(cleaned, null, isRaw)
        }
    }

    internal fun sanitizeDirectMp4Url(rawUrl: String): String? {
        val encoded = rawUrl.trim().replace("&amp;", "&").replace(" ", "%20")
        val parsed = encoded.toHttpUrlOrNull() ?: return null
        if (!parsed.isHttps || parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return null
        if (!parsed.encodedPath.lowercase(Locale.ROOT).endsWith(".mp4")) return null
        return parsed.toString()
    }

    suspend fun resolveBySearch(
        episode: Int,
        aliases: List<String>,
        lookupHealth: StreamLookupHealth? = null
    ): List<StreamLink> = withContext(Dispatchers.IO) {
        if (episode <= 0 || aliases.none { it.isNotBlank() }) return@withContext emptyList()
        val queries = sourceTitleQueries(aliases).take(4)
        val triedPages = mutableSetOf<String>()
        for (query in queries) {
            try {
                val searchUrl = site.newBuilder().addQueryParameter("s", query).build()
                val html = fetch(browserRequest(searchUrl), lookupHealth) ?: continue
                val doc = Jsoup.parse(html, site.toString())

                val candidates = doc.select("a[href^='https://hentaigasm.com/']").mapNotNull { anchor ->
                    val url = site.resolve(anchor.attr("href")) ?: return@mapNotNull null
                    if (!url.isHttps || !url.host.equals(site.host, ignoreCase = true)) return@mapNotNull null
                    val path = url.encodedPath.trim('/')
                    if (path.isBlank() || path.contains('/')) return@mapNotNull null
                    val label = anchor.attr("title").ifBlank { anchor.text() }.trim()
                    if (label.isBlank()) return@mapNotNull null
                    val parsed = parseTitleAndEpisode(label)
                    if (parsed.isRaw) return@mapNotNull null
                    val epMatches = parsed.episode == episode || (parsed.episode == null && episode == 1)
                    if (!epMatches || !matchesSourceSeriesTitle(parsed.seriesTitle, aliases)) return@mapNotNull null
                    val score = (if (parsed.episode == episode) 20 else 0) +
                        (if (label.contains("subbed", ignoreCase = true)) 15 else 0) +
                        (if (label.contains("uncensored", ignoreCase = true)) 5 else 0)
                    url to score
                }.distinctBy { it.first.toString() }.sortedByDescending { it.second }

                for ((epUrl, _) in candidates.take(2)) {
                    if (!triedPages.add(epUrl.toString())) continue
                    val resolved = resolveEpisodePage(epUrl, lookupHealth)
                    if (resolved.isNotEmpty()) return@withContext resolved
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: IOException) {
                lookupHealth?.recordFailure()
            }
        }
        emptyList()
    }

    private suspend fun resolveEpisodePage(
        episodeUrl: HttpUrl,
        lookupHealth: StreamLookupHealth?
    ): List<StreamLink> {
        val html = fetch(browserRequest(episodeUrl), lookupHealth) ?: return emptyList()
        val rawUrls = buildList {
            mp4Regex.findAll(html).forEach { add(it.value) }
            genericFileMp4Regex.findAll(html).forEach { add(it.groupValues[1]) }
        }.mapNotNull(::sanitizeDirectMp4Url).distinct()

        return rawUrls.take(2).mapIndexed { idx, mp4Url ->
            StreamLink(
                url = mp4Url,
                quality = "720p",
                sourceName = SOURCE_NAME,
                methodType = "DIRECT",
                headers = mapOf(
                    "Referer" to site.toString(),
                    "User-Agent" to StremioAddonClient.BROWSER_UA
                ),
                formatBadge = "MP4",
                score = 740 - idx * 10,
                verifiedAdultEpisode = true
            )
        }
    }

    private fun browserRequest(url: HttpUrl): Request =
        Request.Builder()
            .url(url)
            .header("User-Agent", StremioAddonClient.BROWSER_UA)
            .header("Referer", site.toString())
            .build()

    private suspend fun fetch(request: Request, lookupHealth: StreamLookupHealth?): String? =
        client.newCall(request).readResponse { response ->
            if (response.isSuccessful) response.body?.string() else {
                if (response.code != 404) lookupHealth?.recordFailure()
                null
            }
        }
}
