package io.maru.manime.extensions

import io.maru.manime.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
    ): List<StreamLink> {
        if (anilistId == HentaiMamaResolver.OTOME_DOMAIN_ID) {
            return if (episode == 1) HentaiMamaResolver.resolveOtomeDomain(lookupHealth) else emptyList()
        }
        val hstream = HstreamResolver.resolve(anilistId, episode, aliases, lookupHealth)
        if (hstream.isNotEmpty()) return hstream
        // Secondary direct-MP4 fallback via HentaiMama search when Hstream does not carry this title/episode
        return HentaiMamaResolver.resolveBySearch(episode, aliases, lookupHealth)
    }

    fun containsSource(streams: List<StreamLink>): Boolean = streams.any {
        it.sourceName == HstreamResolver.SOURCE_NAME || it.sourceName == HentaiMamaResolver.SOURCE_NAME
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
