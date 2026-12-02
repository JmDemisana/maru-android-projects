package io.maru.manime.screens

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.rememberDeviceFormFactor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jsoup.Jsoup
import java.util.concurrent.ConcurrentHashMap

private enum class AnimeHomeFilter(val label: String) {
    ALL("All"),
    SERIES("TV Series"),
    MOVIES("Movies"),
    SIMULCASTS("Simulcasts"),
    TOP_RATED("Top Rated"),
    ACTION("Action"),
    ROMANCE("Romance"),
    SLICE_OF_LIFE("Slice of Life"),
    FANTASY("Fantasy"),
    COMEDY("Comedy"),
    SCIFI("Sci-Fi"),
    MUSIC("Music & Idols"),
}

private data class AnimeHomeShelf(
    val id: String,
    val label: String,
    val sort: List<String> = listOf("TRENDING_DESC", "POPULARITY_DESC"),
    val genre: String? = null,
    val tag: String? = null,
    val format: String? = null,
    val status: String? = null,
) {
    fun encode(): String = listOf(
        id,
        label,
        sort.joinToString(","),
        genre.orEmpty(),
        tag.orEmpty(),
        format.orEmpty(),
        status.orEmpty(),
    ).joinToString("|")
}

private fun String.decodeAnimeHomeShelf(): AnimeHomeShelf? {
    val parts = split('|')
    if (parts.size != 7) return null
    val sorts = parts[2].split(',').filter(String::isNotBlank).ifEmpty { listOf("TRENDING_DESC", "POPULARITY_DESC") }
    return AnimeHomeShelf(
        id = parts[0],
        label = parts[1],
        sort = sorts,
        genre = parts[3].takeIf(String::isNotBlank),
        tag = parts[4].takeIf(String::isNotBlank),
        format = parts[5].takeIf(String::isNotBlank),
        status = parts[6].takeIf(String::isNotBlank),
    )
}

private object AnimeHomeShelfCache {
    private const val TTL_MS = 5L * 60L * 1000L
    private data class Entry(val items: List<AnimeMedia>, val cachedAtMs: Long)
    private val map = ConcurrentHashMap<String, Entry>()

    fun get(key: String): List<AnimeMedia>? {
        val entry = map[key] ?: return null
        if (System.currentTimeMillis() - entry.cachedAtMs > TTL_MS) {
            map.remove(key)
            return null
        }
        return entry.items
    }

    fun put(key: String, items: List<AnimeMedia>) {
        if (items.isNotEmpty()) {
            map[key] = Entry(items, System.currentTimeMillis())
        }
    }

    fun clear() = map.clear()
}

private fun curatedShelvesForFilter(filter: AnimeHomeFilter): List<AnimeHomeShelf> = when (filter) {
    AnimeHomeFilter.ALL -> listOf(
        AnimeHomeShelf("all_top_rated", "Top Rated All-Time", sort = listOf("SCORE_DESC", "POPULARITY_DESC")),
        AnimeHomeShelf("all_popular", "All-Time Fan Favorites", sort = listOf("POPULARITY_DESC")),
        AnimeHomeShelf("all_movies", "Acclaimed Anime Movies", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), format = "MOVIE"),
        AnimeHomeShelf("all_action", "Action & Shounen", genre = "Action"),
        AnimeHomeShelf("all_romance", "Romance & CGDCT", genre = "Romance"),
        AnimeHomeShelf("all_sol", "Slice of Life & Cozy", genre = "Slice of Life"),
        AnimeHomeShelf("all_fantasy", "Fantasy & Adventure", genre = "Fantasy"),
        AnimeHomeShelf("all_comedy", "Comedy Hits", genre = "Comedy"),
        AnimeHomeShelf("all_scifi", "Sci-Fi & Psychological", genre = "Sci-Fi"),
        AnimeHomeShelf("all_music", "Music & Idols", genre = "Music"),
        AnimeHomeShelf("all_upcoming", "Upcoming & Anticipated", sort = listOf("POPULARITY_DESC"), status = "NOT_YET_RELEASED"),
    )
    AnimeHomeFilter.SERIES -> listOf(
        AnimeHomeShelf("tv_trending", "Trending TV Series", sort = listOf("TRENDING_DESC", "POPULARITY_DESC"), format = "TV"),
        AnimeHomeShelf("tv_airing", "Currently Airing TV", sort = listOf("POPULARITY_DESC", "TRENDING_DESC"), format = "TV", status = "RELEASING"),
        AnimeHomeShelf("tv_top", "Top-Rated TV Series", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), format = "TV"),
        AnimeHomeShelf("tv_popular", "All-Time Popular TV", sort = listOf("POPULARITY_DESC"), format = "TV"),
        AnimeHomeShelf("tv_action", "Action TV Series", genre = "Action", format = "TV"),
        AnimeHomeShelf("tv_romance", "Romance TV Series", genre = "Romance", format = "TV"),
        AnimeHomeShelf("tv_fantasy", "Fantasy TV Series", genre = "Fantasy", format = "TV"),
        AnimeHomeShelf("tv_sol", "Slice of Life TV", genre = "Slice of Life", format = "TV"),
    )
    AnimeHomeFilter.MOVIES -> listOf(
        AnimeHomeShelf("mov_popular", "Popular Anime Movies", sort = listOf("POPULARITY_DESC"), format = "MOVIE"),
        AnimeHomeShelf("mov_top", "Top-Rated Anime Movies", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), format = "MOVIE"),
        AnimeHomeShelf("mov_trending", "Trending Movies", sort = listOf("TRENDING_DESC", "POPULARITY_DESC"), format = "MOVIE"),
        AnimeHomeShelf("mov_action", "Action & Adventure Movies", genre = "Action", format = "MOVIE"),
        AnimeHomeShelf("mov_romance", "Romance & Drama Movies", genre = "Romance", format = "MOVIE"),
        AnimeHomeShelf("mov_fantasy", "Fantasy Movies", genre = "Fantasy", format = "MOVIE"),
        AnimeHomeShelf("mov_scifi", "Sci-Fi Movies", genre = "Sci-Fi", format = "MOVIE"),
    )
    AnimeHomeFilter.SIMULCASTS -> listOf(
        AnimeHomeShelf("sim_trending", "Airing This Season", sort = listOf("TRENDING_DESC", "POPULARITY_DESC"), status = "RELEASING"),
        AnimeHomeShelf("sim_popular", "Most Popular Airing", sort = listOf("POPULARITY_DESC"), status = "RELEASING"),
        AnimeHomeShelf("sim_top", "Highest Rated Airing", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), status = "RELEASING"),
        AnimeHomeShelf("sim_action", "Airing Action", genre = "Action", status = "RELEASING"),
        AnimeHomeShelf("sim_romance", "Airing Romance", genre = "Romance", status = "RELEASING"),
        AnimeHomeShelf("sim_upcoming", "Upcoming Next Season", sort = listOf("POPULARITY_DESC"), status = "NOT_YET_RELEASED"),
    )
    AnimeHomeFilter.TOP_RATED -> listOf(
        AnimeHomeShelf("top_all", "Highest Rated All-Time", sort = listOf("SCORE_DESC", "POPULARITY_DESC")),
        AnimeHomeShelf("top_tv", "Top-Rated TV Series", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), format = "TV"),
        AnimeHomeShelf("top_movies", "Top-Rated Movies", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), format = "MOVIE"),
        AnimeHomeShelf("top_drama", "Top-Rated Drama", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Drama"),
        AnimeHomeShelf("top_action", "Top-Rated Action", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Action"),
        AnimeHomeShelf("top_sol", "Top-Rated Slice of Life", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Slice of Life"),
    )
    AnimeHomeFilter.ACTION -> listOf(
        AnimeHomeShelf("act_trending", "Trending Action", genre = "Action"),
        AnimeHomeShelf("act_top", "Top-Rated Action", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Action"),
        AnimeHomeShelf("act_popular", "All-Time Action Classics", sort = listOf("POPULARITY_DESC"), genre = "Action"),
        AnimeHomeShelf("act_movies", "Action Movies", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Action", format = "MOVIE"),
    )
    AnimeHomeFilter.ROMANCE -> listOf(
        AnimeHomeShelf("rom_trending", "Trending Romance", genre = "Romance"),
        AnimeHomeShelf("rom_cgdct", "Romance & CGDCT", genre = "Romance", tag = "Cute Girls Doing Cute Things"),
        AnimeHomeShelf("rom_top", "Top-Rated Romance", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Romance"),
        AnimeHomeShelf("rom_popular", "All-Time Romance Favorites", sort = listOf("POPULARITY_DESC"), genre = "Romance"),
        AnimeHomeShelf("rom_movies", "Romance Movies", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Romance", format = "MOVIE"),
    )
    AnimeHomeFilter.SLICE_OF_LIFE -> listOf(
        AnimeHomeShelf("sol_trending", "Trending Slice of Life", genre = "Slice of Life"),
        AnimeHomeShelf("sol_cgdct", "Cute Girls Doing Cute Things", tag = "Cute Girls Doing Cute Things"),
        AnimeHomeShelf("sol_top", "Top-Rated Slice of Life", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Slice of Life"),
        AnimeHomeShelf("sol_iyashikei", "Cozy & Healing (Iyashikei)", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), tag = "Iyashikei"),
    )
    AnimeHomeFilter.FANTASY -> listOf(
        AnimeHomeShelf("fan_trending", "Trending Fantasy", genre = "Fantasy"),
        AnimeHomeShelf("fan_isekai", "Popular Isekai", tag = "Isekai"),
        AnimeHomeShelf("fan_top", "Top-Rated Fantasy", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Fantasy"),
        AnimeHomeShelf("fan_movies", "Fantasy Movies", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Fantasy", format = "MOVIE"),
    )
    AnimeHomeFilter.COMEDY -> listOf(
        AnimeHomeShelf("com_trending", "Trending Comedy", genre = "Comedy"),
        AnimeHomeShelf("com_top", "Top-Rated Comedy", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Comedy"),
        AnimeHomeShelf("com_popular", "All-Time Comedy Hits", sort = listOf("POPULARITY_DESC"), genre = "Comedy"),
        AnimeHomeShelf("com_parody", "Parody & Slapstick", sort = listOf("POPULARITY_DESC"), genre = "Comedy", tag = "Parody"),
    )
    AnimeHomeFilter.SCIFI -> listOf(
        AnimeHomeShelf("sci_trending", "Trending Sci-Fi", genre = "Sci-Fi"),
        AnimeHomeShelf("sci_cyberpunk", "Cyberpunk & Mecha", genre = "Sci-Fi", tag = "Cyberpunk"),
        AnimeHomeShelf("sci_top", "Top-Rated Sci-Fi", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Sci-Fi"),
        AnimeHomeShelf("sci_movies", "Sci-Fi Movies", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Sci-Fi", format = "MOVIE"),
    )
    AnimeHomeFilter.MUSIC -> listOf(
        AnimeHomeShelf("mus_idols", "Idols & Stage Shows", genre = "Music", tag = "Idol"),
        AnimeHomeShelf("mus_bands", "Bands & Music Anime", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Music"),
        AnimeHomeShelf("mus_popular", "All-Time Music Favorites", sort = listOf("POPULARITY_DESC"), genre = "Music"),
        AnimeHomeShelf("mus_cgdct", "Music & CGDCT", sort = listOf("SCORE_DESC", "POPULARITY_DESC"), genre = "Music", tag = "Cute Girls Doing Cute Things"),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    user: AniListUser?,
    anilistToken: String,
    watchingList: List<AnimeMedia>,
    trendingList: List<AnimeMedia>,
    simulcastList: List<AnimeMedia> = emptyList(),
    activitiesList: List<AniListActivity>,
    isLoading: Boolean,
    onRefresh: () -> Unit,
    onAnimeClick: (AnimeMedia) -> Unit,
    onUserClick: (String) -> Unit = {},
    onActivityPosted: (AniListActivity) -> Unit = {},
    loadFailed: Boolean = false,
    isActivityLoading: Boolean = false,
    activityLoadFailed: Boolean = false,
    onLoginClick: (() -> Unit)? = null,
    hideNsfwContent: Boolean = false,
    librarySeeds: List<Int> = emptyList()
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val posterWidth = if (LocalConfiguration.current.screenWidthDp < 360) 132.dp else 152.dp
    val knownDubIds by KnownDubRegistry.dubbedIds.collectAsState()

    var selectedFilter by rememberSaveable { mutableStateOf(AnimeHomeFilter.ALL) }
    var activeCollectionKey by rememberSaveable { mutableStateOf<String?>(null) }
    var shelvesRefreshTick by remember { mutableIntStateOf(0) }
    val activeCollection = activeCollectionKey?.decodeAnimeHomeShelf()

    BackHandler(activeCollection != null) { activeCollectionKey = null }

    if (activeCollection != null) {
        AnimeHomeCollectionScreen(
            shelf = activeCollection,
            hideNsfwContent = hideNsfwContent,
            onBack = { activeCollectionKey = null },
            onAnimeClick = onAnimeClick
        )
        return
    }

    val curatedShelves = remember(selectedFilter) { curatedShelvesForFilter(selectedFilter) }
    val loadedShelves = remember(selectedFilter, hideNsfwContent) { mutableStateMapOf<String, List<AnimeMedia>>() }
    var isLoadingShelves by remember(selectedFilter, hideNsfwContent) { mutableStateOf(true) }
    var recommendedForYou by remember(librarySeeds, hideNsfwContent) { mutableStateOf<List<AnimeMedia>>(emptyList()) }

    LaunchedEffect(selectedFilter, hideNsfwContent, shelvesRefreshTick) {
        isLoadingShelves = true
        val nsfwTag = if (hideNsfwContent) "safe" else "all"
        val missing = mutableListOf<AnimeHomeShelf>()
        for (shelf in curatedShelves) {
            val cacheKey = "${shelf.id}:$nsfwTag"
            val cached = AnimeHomeShelfCache.get(cacheKey)
            if (cached != null) {
                loadedShelves[shelf.id] = cached
            } else {
                missing += shelf
            }
        }
        try {
            missing.chunked(2).forEachIndexed { idx, batch ->
                if (idx > 0) delay(160)
                batch.map { shelf ->
                    async(Dispatchers.IO) {
                        val items = try {
                            AniListClient.browseHomeShelf(
                                sort = shelf.sort,
                                genre = shelf.genre,
                                tag = shelf.tag,
                                format = shelf.format,
                                status = shelf.status,
                                page = 1,
                                perPage = 25,
                                hideNsfwContent = hideNsfwContent
                            ).results
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            emptyList()
                        }
                        shelf to items
                    }
                }.awaitAll().forEach { (shelf, items) ->
                    if (items.isNotEmpty()) {
                        loadedShelves[shelf.id] = items
                        AnimeHomeShelfCache.put("${shelf.id}:$nsfwTag", items)
                    }
                }
            }
        } finally {
            isLoadingShelves = false
        }
    }

    LaunchedEffect(librarySeeds, hideNsfwContent, shelvesRefreshTick) {
        val seeds = librarySeeds.distinct().take(10)
        if (seeds.isEmpty()) {
            recommendedForYou = emptyList()
            return@LaunchedEffect
        }
        val cacheKey = "home_recs:${seeds.joinToString(",")}:${if (hideNsfwContent) "safe" else "all"}"
        AnimeHomeShelfCache.get(cacheKey)?.let {
            recommendedForYou = it
            return@LaunchedEffect
        }
        val recs = withContext(Dispatchers.IO) {
            try {
                AniListClient.getRecommendations(seeds)
                    .filterNsfw(hideNsfwContent)
                    .filter { it.mediaId !in seeds }
                    .distinctBy(AnimeMedia::mediaId)
                    .take(24)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyList()
            }
        }
        if (recs.isNotEmpty()) {
            AnimeHomeShelfCache.put(cacheKey, recs)
            recommendedForYou = recs
        }
    }

    // Background stream dub check for visible Home items
    LaunchedEffect(watchingList, trendingList, simulcastList) {
        val combined = (watchingList + trendingList + simulcastList).distinctBy { it.mediaId }
        if (combined.isNotEmpty()) {
            KnownDubRegistry.verifyCandidatesInBackground(context, combined, maxProbes = 12)
        }
    }

    val likedStateMap = remember(anilistToken) { mutableStateMapOf<Int, Pair<Boolean, Int>>() }
    val pendingLikes = remember(anilistToken) { mutableStateMapOf<Int, Boolean>() }
    var expandedReplyActivityId by remember(anilistToken) { mutableStateOf<Int?>(null) }
    val repliesByActivity = remember(anilistToken) { mutableStateMapOf<Int, List<ActivityReply>>() }
    var isLoadingReplies by remember(expandedReplyActivityId) { mutableStateOf(expandedReplyActivityId != null) }
    var repliesLoadFailed by remember(expandedReplyActivityId) { mutableStateOf(false) }
    var replyReload by remember { mutableIntStateOf(0) }
    val draftsByActivity = remember(anilistToken) { mutableStateMapOf<Int, String>() }
    val pendingReplies = remember(anilistToken) { mutableStateMapOf<Int, Boolean>() }

    var statusPostDraft by remember(anilistToken) { mutableStateOf("") }
    var isPostingStatus by remember { mutableStateOf(false) }

    LaunchedEffect(expandedReplyActivityId, anilistToken, replyReload) {
        val id = expandedReplyActivityId ?: return@LaunchedEffect
        isLoadingReplies = true
        repliesLoadFailed = false
        try {
            val replies = withContext(Dispatchers.IO) {
                AniListClient.getActivityReplies(id, anilistToken.ifBlank { null })
            }
            repliesByActivity[id] = (replies + repliesByActivity[id].orEmpty()).distinctBy { it.id }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            repliesLoadFailed = true
        }
        isLoadingReplies = false
    }

    val visibleCuratedShelves = curatedShelves.mapNotNull { shelf ->
        loadedShelves[shelf.id]?.takeIf { it.isNotEmpty() }?.let { shelf to it }
    }

    val homePool = remember(selectedFilter, trendingList, simulcastList, recommendedForYou, visibleCuratedShelves) {
        buildList {
            if (selectedFilter == AnimeHomeFilter.ALL) {
                addAll(trendingList)
                addAll(simulcastList)
                addAll(recommendedForYou)
            }
            visibleCuratedShelves.forEach { addAll(it.second) }
        }.distinctBy { it.mediaId }
    }

    val spotlightItems = remember(selectedFilter, trendingList, simulcastList, visibleCuratedShelves) {
        val source = if (selectedFilter == AnimeHomeFilter.ALL) {
            trendingList + simulcastList
        } else {
            visibleCuratedShelves.flatMap { it.second }.ifEmpty { trendingList }
        }
        source
            .distinctBy { it.mediaId }
            .filter { !it.bannerUrl.isNullOrBlank() || !it.coverUrl.isNullOrBlank() }
            .take(5)
    }

    val filteredWatchingList = remember(watchingList, selectedFilter) {
        when (selectedFilter) {
            AnimeHomeFilter.ALL -> watchingList
            AnimeHomeFilter.SERIES -> watchingList.filter { it.format.equals("TV", true) || it.format.equals("TV_SHORT", true) }
            AnimeHomeFilter.MOVIES -> watchingList.filter { it.format.equals("MOVIE", true) }
            AnimeHomeFilter.SIMULCASTS -> watchingList.filter { it.status.equals("RELEASING", true) }
            AnimeHomeFilter.TOP_RATED -> watchingList
            AnimeHomeFilter.ACTION -> watchingList.filter { m -> m.genres.any { it.equals("Action", true) } }
            AnimeHomeFilter.ROMANCE -> watchingList.filter { m -> m.genres.any { it.equals("Romance", true) } }
            AnimeHomeFilter.SLICE_OF_LIFE -> watchingList.filter { m -> m.genres.any { it.equals("Slice of Life", true) } }
            AnimeHomeFilter.FANTASY -> watchingList.filter { m -> m.genres.any { it.equals("Fantasy", true) } }
            AnimeHomeFilter.COMEDY -> watchingList.filter { m -> m.genres.any { it.equals("Comedy", true) } }
            AnimeHomeFilter.SCIFI -> watchingList.filter { m -> m.genres.any { it.equals("Sci-Fi", true) } }
            AnimeHomeFilter.MUSIC -> watchingList.filter { m -> m.genres.any { it.equals("Music", true) } }
        }
    }

    val dubbedFavorites = remember(trendingList, simulcastList, knownDubIds) {
        (trendingList + simulcastList)
            .distinctBy { it.mediaId }
            .filter { it.hasEnglishDub || it.mediaId in knownDubIds }
    }

    PullToRefreshBox(
        isRefreshing = isLoading,
        onRefresh = {
            AnimeHomeShelfCache.clear()
            shelvesRefreshTick++
            onRefresh()
        },
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 36.dp),
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            // -1. Sleek Home Category & Genre Filter Bar (Parity with Nanami Movies!)
            item(key = "anime_home_filter_bar") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    AnimeHomeFilter.entries.forEach { item ->
                        AnimeHomeChip(
                            label = item.label,
                            selected = selectedFilter == item,
                            onClick = { selectedFilter = item }
                        )
                    }
                    if (homePool.isNotEmpty()) {
                        AnimeHomeChip(
                            label = "Surprise Me",
                            selected = false,
                            leadingIcon = Icons.Default.Shuffle,
                            onClick = { homePool.randomOrNull()?.let(onAnimeClick) }
                        )
                    }
                }
            }

            // 0. Crunchyroll Featured Hero Spotlight Carousel
            if (spotlightItems.isNotEmpty()) {
                item(key = "hero_spotlight_${selectedFilter.name}") {
                    val pagerState = rememberPagerState(pageCount = { spotlightItems.size })
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        HorizontalPager(
                            state = pagerState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 290.dp)
                        ) { page ->
                            val hero = spotlightItems[page]
                            val heroIsDubbed = hero.hasEnglishDub || hero.mediaId in knownDubIds
                            val cleanHeroDesc = remember(hero.description) {
                                val raw = hero.description
                                if (raw.isNullOrBlank()) ""
                                else runCatching { Jsoup.parse(raw).text() }.getOrDefault(raw)
                            }

                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 290.dp)
                                    .clickable { onAnimeClick(hero) }
                            ) {
                                CrossfadeImage(
                                    model = hero.bannerUrl ?: hero.coverUrl,
                                    contentDescription = hero.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.matchParentSize()
                                )
                                Box(
                                    modifier = Modifier
                                        .matchParentSize()
                                        .background(
                                            Brush.verticalGradient(
                                                listOf(
                                                    Color(0x33000000),
                                                    Color(0xAA000000),
                                                    CrunchyBgBlack
                                                )
                                            )
                                        )
                                )

                                Column(
                                    modifier = Modifier
                                        .align(Alignment.BottomStart)
                                        .padding(start = 16.dp, end = 16.dp, top = 72.dp, bottom = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = hero.title,
                                        fontSize = 21.sp,
                                        fontWeight = FontWeight.ExtraBold,
                                        color = Color.White,
                                        lineHeight = 25.sp
                                    )

                                    Text(
                                        text = buildString {
                                            append(if (heroIsDubbed) "Dub | Sub" else "Subtitled")
                                            if (hero.averageScore != null && hero.averageScore > 0) {
                                                append("  •  ★ ${hero.averageScore}%")
                                            }
                                        },
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = if (heroIsDubbed) CrunchyTeal else MaruTextMuted
                                    )

                                    if (cleanHeroDesc.isNotBlank()) {
                                        Text(
                                            text = cleanHeroDesc,
                                            fontSize = 12.5.sp,
                                            color = Color(0xFFD0D3DC),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            lineHeight = 17.sp
                                        )
                                    }

                                    Button(
                                        onClick = { onAnimeClick(hero) },
                                        modifier = Modifier.nanamiFocusHighlight(Color.White, cornerRadius = 4.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = CrunchyOrange,
                                            contentColor = Color.Black
                                        ),
                                        shape = RoundedCornerShape(4.dp),
                                        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp)
                                    ) {
                                        Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("WATCH NOW", fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                                    }
                                }
                            }
                        }

                        if (spotlightItems.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                repeat(spotlightItems.size) { idx ->
                                    val active = pagerState.currentPage == idx
                                    val dotWidth by animateDpAsState(
                                        targetValue = if (active) 20.dp else 6.dp,
                                        animationSpec = tween(200),
                                        label = "pager_dot"
                                    )
                                    val dotColor by animateColorAsState(
                                        targetValue = if (active) CrunchyOrange else CrunchyBorder,
                                        animationSpec = tween(200),
                                        label = "pager_dot_color"
                                    )
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 3.dp)
                                            .width(dotWidth)
                                            .height(6.dp)
                                            .background(dotColor, CircleShape)
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 1. Continue Watching Lane (Works for BOTH AniList & Local Guest Mode!)
            if (filteredWatchingList.isNotEmpty()) {
                item(key = "lane_continue_watching") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Continue Watching",
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 16.dp)
                        )
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(filteredWatchingList, key = { "watch_${it.mediaId}" }) { anime ->
                                WatchingCard(
                                    media = anime,
                                    onClick = { onAnimeClick(anime) },
                                    modifier = Modifier.width(posterWidth)
                                )
                            }
                        }
                    }
                }
            }

            // 1b. Personalized "Recommended For You" Lane on Home (All tab)
            if (selectedFilter == AnimeHomeFilter.ALL && recommendedForYou.isNotEmpty()) {
                item(key = "lane_recommended_for_you") {
                    AnimeHomeShelfRow(
                        label = "Recommended For You",
                        items = recommendedForYou,
                        posterWidth = posterWidth,
                        onAnimeClick = onAnimeClick,
                        onExploreAll = null
                    )
                }
            }

            // 2. Trending Now Lane (All tab)
            if (selectedFilter == AnimeHomeFilter.ALL && trendingList.isNotEmpty()) {
                item(key = "lane_trending") {
                    AnimeHomeShelfRow(
                        label = "Trending Now",
                        items = trendingList,
                        posterWidth = posterWidth,
                        onAnimeClick = onAnimeClick,
                        onExploreAll = {
                            activeCollectionKey = AnimeHomeShelf(
                                id = "all_trending",
                                label = "Trending Now",
                                sort = listOf("TRENDING_DESC", "POPULARITY_DESC")
                            ).encode()
                        }
                    )
                }
            }

            if (selectedFilter == AnimeHomeFilter.ALL && (loadFailed || (!isLoading && trendingList.isEmpty() && simulcastList.isEmpty() && visibleCuratedShelves.isEmpty()))) {
                item(key = "home_status") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        val message = if (loadFailed) "Couldn't load Home right now." else "No anime to show yet."
                        Text(message, color = MaruTextMuted)
                        TextButton(onClick = {
                            AnimeHomeShelfCache.clear()
                            shelvesRefreshTick++
                            onRefresh()
                        }, enabled = !isLoading) {
                            Text("Try again", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // 3. Airing Simulcasts Lane (All tab)
            if (selectedFilter == AnimeHomeFilter.ALL && simulcastList.isNotEmpty()) {
                item(key = "lane_simulcasts") {
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Airing Simulcasts",
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier.weight(1f)
                            )
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                                    .clickable {
                                        activeCollectionKey = AnimeHomeShelf(
                                            id = "all_simulcasts",
                                            label = "Airing Simulcasts",
                                            sort = listOf("POPULARITY_DESC", "TRENDING_DESC"),
                                            status = "RELEASING"
                                        ).encode()
                                    }
                                    .padding(horizontal = 6.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("Explore All", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = CrunchyOrange)
                                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(16.dp))
                            }
                        }
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            items(simulcastList, key = { "sim_${it.mediaId}" }) { anime ->
                                val aired = anime.latestAiredEpisode
                                val isDub = anime.hasEnglishDub || anime.mediaId in knownDubIds
                                val sub = buildString {
                                    append(if (isDub) "Dub | Sub" else "Subtitled")
                                    if (aired != null && aired > 0) append(" • $aired Out")
                                }
                                PosterCard(
                                    media = anime,
                                    subtitleOverride = sub,
                                    onClick = { onAnimeClick(anime) },
                                    modifier = Modifier.width(posterWidth)
                                )
                            }
                        }
                    }
                }
            }

            // 4. English & Dual-Audio Dubbed Lane (All tab)
            if (selectedFilter == AnimeHomeFilter.ALL && dubbedFavorites.isNotEmpty()) {
                item(key = "lane_dubbed") {
                    AnimeHomeShelfRow(
                        label = "Popular Dubs & Dual Audio",
                        items = dubbedFavorites,
                        posterWidth = posterWidth,
                        onAnimeClick = onAnimeClick,
                        onExploreAll = null
                    )
                }
            }

            // 4b. Rich Curated Discovery Shelves (Genres, Top Rated, Movies, Fan Favorites, Upcoming)
            items(visibleCuratedShelves, key = { (shelf, _) -> "curated_${selectedFilter.name}_${shelf.id}" }) { (shelf, titles) ->
                AnimeHomeShelfRow(
                    label = shelf.label,
                    items = titles,
                    posterWidth = posterWidth,
                    onAnimeClick = onAnimeClick,
                    onExploreAll = { activeCollectionKey = shelf.encode() }
                )
            }

            if (isLoadingShelves && visibleCuratedShelves.isEmpty() && selectedFilter != AnimeHomeFilter.ALL) {
                item(key = "curated_loading_${selectedFilter.name}") {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(color = CrunchyOrange)
                    }
                }
            } else if (!isLoadingShelves && visibleCuratedShelves.isEmpty() && selectedFilter != AnimeHomeFilter.ALL) {
                item(key = "curated_empty_${selectedFilter.name}") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text("Couldn't load ${selectedFilter.label} anime right now.", color = MaruTextMuted)
                        TextButton(onClick = {
                            AnimeHomeShelfCache.clear()
                            shelvesRefreshTick++
                        }) {
                            Text("Try again", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }

            // 5. Friends & Watch Activity (Shown cleanly only when signed into AniList on All tab!)
            if (selectedFilter == AnimeHomeFilter.ALL && anilistToken.isNotBlank()) {
                item(key = "social_header") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Friends & Watch Activity",
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier.weight(1f)
                            )
                            if (user != null) {
                                Surface(
                                    onClick = { onUserClick(user.name) },
                                    shape = RoundedCornerShape(4.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(Icons.Default.People, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(14.dp))
                                        Text(
                                            text = "MY PROFILE",
                                            fontSize = 10.5.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = CrunchyOrange
                                        )
                                    }
                                }
                            }
                        }

                        // Quick Status Post Bar
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = statusPostDraft,
                                onValueChange = { statusPostDraft = it },
                                placeholder = { Text("Share an anime update…", fontSize = 12.sp, color = MaruTextMuted) },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(6.dp),
                                colors = OutlinedTextFieldDefaults.colors(
                                    focusedContainerColor = CrunchySurface,
                                    unfocusedContainerColor = CrunchySurface,
                                    focusedBorderColor = CrunchyOrange,
                                    unfocusedBorderColor = CrunchyBorder,
                                    focusedTextColor = Color.White,
                                    unfocusedTextColor = Color.White
                                )
                            )
                            Button(
                                onClick = {
                                    val text = statusPostDraft.trim()
                                    if (text.isEmpty() || isPostingStatus) return@Button
                                    isPostingStatus = true
                                    scope.launch {
                                        try {
                                            val posted = withContext(Dispatchers.IO) {
                                                AniListClient.postTextActivity(text, anilistToken)
                                            }
                                            statusPostDraft = ""
                                            onActivityPosted(posted)
                                        } catch (e: CancellationException) {
                                            throw e
                                        } catch (_: Exception) {
                                            Toast.makeText(context, "Couldn't post status right now.", Toast.LENGTH_SHORT).show()
                                        } finally {
                                            isPostingStatus = false
                                        }
                                    }
                                },
                                enabled = statusPostDraft.isNotBlank() && !isPostingStatus,
                                colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                                shape = RoundedCornerShape(6.dp)
                            ) {
                                Text("POST", fontWeight = FontWeight.ExtraBold, fontSize = 12.sp)
                            }
                        }
                    }
                }

                if (activitiesList.isEmpty() || activityLoadFailed) {
                    item(key = "activity_status") {
                        Column(modifier = Modifier.padding(horizontal = 16.dp)) {
                            val message = when {
                                isActivityLoading -> "Loading activity…"
                                activityLoadFailed -> "Couldn't load AniList activity."
                                else -> "No recent activity from people you follow."
                            }
                            Text(message, color = MaruTextMuted, style = MaterialTheme.typography.bodyMedium)
                            if (activityLoadFailed) {
                                TextButton(onClick = onRefresh, enabled = !isActivityLoading) {
                                    Text("Try again", color = CrunchyOrange)
                                }
                            }
                        }
                    }
                }

                items(activitiesList, key = { "act_${it.id}" }) { act ->
                    val likeInfo = likedStateMap[act.id] ?: Pair(act.isLiked, act.likeCount)
                    val isLiked = likeInfo.first
                    val currentLikes = likeInfo.second
                    val isRepliesOpen = expandedReplyActivityId == act.id
                    val loadedReplies = repliesByActivity[act.id].orEmpty()
                    val replyDraftText = draftsByActivity[act.id].orEmpty()
                    val isSendingReply = pendingReplies[act.id] == true

                    GlassCard(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp)
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                if (act.userAvatar != null) {
                                    CrossfadeImage(
                                        model = act.userAvatar,
                                        contentDescription = act.userName,
                                        contentScale = ContentScale.Crop,
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clip(CircleShape)
                                            .border(BorderStroke(1.dp, CrunchyOrange), CircleShape)
                                            .clickable { onUserClick(act.userName) }
                                    )
                                } else {
                                    Surface(
                                        shape = CircleShape,
                                        color = CrunchyCardBg,
                                        modifier = Modifier
                                            .size(38.dp)
                                            .clickable { onUserClick(act.userName) }
                                    ) {
                                        Box(contentAlignment = Alignment.Center) {
                                            Icon(Icons.Default.Person, contentDescription = null, tint = MaruTextMuted)
                                        }
                                    }
                                }

                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = act.userName,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = Color.White,
                                            modifier = Modifier
                                                .weight(1f)
                                                .clickable { onUserClick(act.userName) }
                                        )
                                        if (act.createdAt > 0L) {
                                            Text(
                                                text = formatRelativeTime(act.createdAt),
                                                fontSize = 11.sp,
                                                color = MaruTextMuted
                                            )
                                        }
                                    }
                                    if (act.type == "ANIME_LIST" && act.status != null) {
                                        val prog = act.progress?.takeIf { it.isNotBlank() && !it.equals("null", ignoreCase = true) }
                                        val statusStr = if (prog != null) "${act.status} $prog" else act.status
                                        Text(
                                            text = statusStr.replaceFirstChar { it.uppercase() },
                                            fontSize = 11.5.sp,
                                            color = CrunchyOrange
                                        )
                                    }
                                }
                            }

                            if (!act.text.isNullOrBlank()) {
                                Text(
                                    text = act.text,
                                    fontSize = 13.5.sp,
                                    color = Color.White,
                                    lineHeight = 19.sp
                                )
                            }

                            if (act.mediaTitle != null) {
                                val rawMedia = act.rawMedia
                                val mediaIsDub = rawMedia != null && (rawMedia.hasEnglishDub || rawMedia.mediaId in knownDubIds)
                                Surface(
                                    onClick = { rawMedia?.let(onAnimeClick) },
                                    enabled = rawMedia != null,
                                    shape = RoundedCornerShape(4.dp),
                                    color = CrunchySurface,
                                    border = BorderStroke(1.dp, CrunchyBorder),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(
                                        modifier = Modifier.padding(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        if (act.mediaCover != null) {
                                            CrossfadeImage(
                                                model = act.mediaCover,
                                                contentDescription = act.mediaTitle,
                                                contentScale = ContentScale.Crop,
                                                modifier = Modifier
                                                    .width(42.dp)
                                                    .height(60.dp)
                                                    .clip(RoundedCornerShape(3.dp))
                                            )
                                        }
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = act.mediaTitle,
                                                fontSize = 13.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = Color.White
                                            )
                                            if (rawMedia != null) {
                                                Text(
                                                    text = if (mediaIsDub) "Dub | Sub • Tap to Watch" else "Subtitled • Tap to Watch",
                                                    fontSize = 11.sp,
                                                    color = if (mediaIsDub) CrunchyTeal else MaruTextMuted
                                                )
                                            }
                                        }
                                        if (rawMedia != null) {
                                            Icon(Icons.Default.PlayCircleOutline, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(22.dp))
                                        }
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable(enabled = pendingLikes[act.id] != true) {
                                            val nextLiked = !isLiked
                                            val nextCount = (currentLikes + if (nextLiked) 1 else -1).coerceAtLeast(0)
                                            if (pendingLikes[act.id] == true) return@clickable
                                            pendingLikes[act.id] = true
                                            likedStateMap[act.id] = Pair(nextLiked, nextCount)
                                            scope.launch {
                                                try {
                                                    val res = AniListClient.toggleActivityLike(act.id, anilistToken)
                                                    likedStateMap[act.id] = res
                                                } catch (e: CancellationException) {
                                                    throw e
                                                } catch (_: Exception) {
                                                    likedStateMap[act.id] = likeInfo
                                                    Toast.makeText(context, "Couldn't update the like.", Toast.LENGTH_SHORT).show()
                                                } finally {
                                                    pendingLikes.remove(act.id)
                                                }
                                            }
                                        }
                                        .heightIn(min = 44.dp)
                                        .padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = if (isLiked) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        contentDescription = if (isLiked) "Remove like" else "Like",
                                        tint = if (isLiked) CrunchyOrange else MaruTextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = "$currentLikes",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isLiked) CrunchyOrange else MaruTextMuted
                                    )
                                }

                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(4.dp))
                                        .clickable {
                                            expandedReplyActivityId = if (isRepliesOpen) null else act.id
                                        }
                                        .heightIn(min = 44.dp)
                                        .padding(horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.ChatBubbleOutline,
                                        contentDescription = if (isRepliesOpen) "Hide replies" else "Show replies",
                                        tint = if (isRepliesOpen) CrunchyTeal else MaruTextMuted,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    val replyTotal = loadedReplies.size.takeIf { it > act.replyCount } ?: act.replyCount
                                    Text(
                                        text = "$replyTotal Replies",
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isRepliesOpen) CrunchyTeal else MaruTextMuted
                                    )
                                }
                            }

                            AnimatedVisibility(
                                visible = isRepliesOpen,
                                enter = expandVertically(tween(200)) + fadeIn(tween(160)),
                                exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(CrunchySurface, RoundedCornerShape(4.dp))
                                        .padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (isLoadingReplies && loadedReplies.isEmpty()) {
                                        Text("Loading replies…", fontSize = 11.5.sp, color = MaruTextMuted)
                                    } else if (loadedReplies.isEmpty() && !repliesLoadFailed) {
                                        Text("No replies yet.", fontSize = 11.5.sp, color = MaruTextMuted)
                                    } else {
                                        loadedReplies.forEach { rep ->
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                                verticalAlignment = Alignment.Top
                                            ) {
                                                if (rep.userAvatar != null) {
                                                    CrossfadeImage(
                                                        model = rep.userAvatar,
                                                        contentDescription = rep.userName,
                                                        contentScale = ContentScale.Crop,
                                                        modifier = Modifier
                                                            .size(24.dp)
                                                            .clip(CircleShape)
                                                            .clickable { onUserClick(rep.userName) }
                                                    )
                                                }
                                                Column(modifier = Modifier.weight(1f)) {
                                                    Text(
                                                        text = rep.userName,
                                                        fontSize = 11.5.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = CrunchyOrange,
                                                        modifier = Modifier.clickable { onUserClick(rep.userName) }
                                                    )
                                                    Text(
                                                        text = rep.text,
                                                        fontSize = 12.sp,
                                                        color = Color.White
                                                    )
                                                }
                                            }
                                        }
                                    }
                                    if (repliesLoadFailed) {
                                        Text("Couldn't load replies.", color = MaruTextMuted, fontSize = 12.sp)
                                        TextButton(onClick = { replyReload++ }) {
                                            Text("Try again", color = CrunchyOrange)
                                        }
                                    }

                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        OutlinedTextField(
                                            value = replyDraftText,
                                            onValueChange = { draftsByActivity[act.id] = it },
                                            placeholder = { Text("Write a reply…", fontSize = 11.5.sp, color = MaruTextMuted) },
                                            singleLine = true,
                                            modifier = Modifier.weight(1f),
                                            colors = OutlinedTextFieldDefaults.colors(
                                                focusedBorderColor = CrunchyOrange,
                                                unfocusedBorderColor = CrunchyBorder,
                                                focusedTextColor = Color.White,
                                                unfocusedTextColor = Color.White
                                            )
                                        )
                                        Button(
                                            onClick = {
                                                val draft = draftsByActivity[act.id].orEmpty()
                                                if (draft.isBlank() || pendingReplies[act.id] == true) return@Button
                                                pendingReplies[act.id] = true
                                                scope.launch {
                                                    try {
                                                        val created = withContext(Dispatchers.IO) {
                                                            AniListClient.postActivityReply(act.id, draft.trim(), anilistToken)
                                                        }
                                                        val existing = repliesByActivity[act.id].orEmpty()
                                                        repliesByActivity[act.id] = (existing + created).distinctBy { it.id }
                                                        if (draftsByActivity[act.id] == draft) draftsByActivity.remove(act.id)
                                                    } catch (e: CancellationException) {
                                                        throw e
                                                    } catch (_: Exception) {
                                                        Toast.makeText(context, "Couldn't send the reply.", Toast.LENGTH_SHORT).show()
                                                    } finally {
                                                        pendingReplies.remove(act.id)
                                                    }
                                                }
                                            },
                                            enabled = !isSendingReply && replyDraftText.isNotBlank(),
                                            colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black),
                                            shape = RoundedCornerShape(4.dp),
                                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                        ) {
                                            Text("REPLY", fontWeight = FontWeight.ExtraBold, fontSize = 11.sp)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun formatRelativeTime(epochSec: Long): String {
    val nowSec = System.currentTimeMillis() / 1000L
    val diff = (nowSec - epochSec).coerceAtLeast(0L)
    return when {
        diff < 60 -> "Just now"
        diff < 3600 -> "${diff / 60}m ago"
        diff < 86_400 -> "${diff / 3600}h ago"
        diff < 604_800 -> "${diff / 86_400}d ago"
        else -> "${diff / 604_800}w ago"
    }
}

@Composable
private fun AnimeHomeChip(
    label: String,
    selected: Boolean,
    leadingIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = if (selected) CrunchyOrange else CrunchyCardBg,
        border = BorderStroke(1.dp, if (selected) CrunchyOrange else CrunchyBorder),
        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (leadingIcon != null) {
                Icon(
                    imageVector = leadingIcon,
                    contentDescription = null,
                    tint = if (selected) Color.Black else CrunchyOrange,
                    modifier = Modifier.size(15.dp)
                )
            }
            Text(
                text = label,
                fontSize = 12.5.sp,
                fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                color = if (selected) Color.Black else Color.White,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun AnimeHomeShelfRow(
    label: String,
    items: List<AnimeMedia>,
    posterWidth: Dp,
    onAnimeClick: (AnimeMedia) -> Unit,
    onExploreAll: (() -> Unit)?
) {
    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = label,
                fontSize = 18.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                modifier = Modifier.weight(1f)
            )
            if (onExploreAll != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 4.dp)
                        .clickable(onClick = onExploreAll)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Explore All", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = CrunchyOrange)
                    Icon(
                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                        contentDescription = null,
                        tint = CrunchyOrange,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            items(items, key = { "${label}_${it.mediaId}" }) { anime ->
                PosterCard(
                    media = anime,
                    onClick = { onAnimeClick(anime) },
                    modifier = Modifier.width(posterWidth)
                )
            }
        }
    }
}

@Composable
private fun AnimeHomeCollectionScreen(
    shelf: AnimeHomeShelf,
    hideNsfwContent: Boolean,
    onBack: () -> Unit,
    onAnimeClick: (AnimeMedia) -> Unit
) {
    var titles by remember(shelf, hideNsfwContent) { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var nextPage by remember(shelf, hideNsfwContent) { mutableIntStateOf(1) }
    var hasNextPage by remember(shelf, hideNsfwContent) { mutableStateOf(true) }
    var requestTick by remember(shelf, hideNsfwContent) { mutableIntStateOf(0) }
    var loading by remember(shelf, hideNsfwContent) { mutableStateOf(true) }
    var error by remember(shelf, hideNsfwContent) { mutableStateOf(false) }

    val formFactor = rememberDeviceFormFactor()
    val gridMinSize = if (formFactor == NanamiDeviceFormFactor.PHONE) 124.dp else 156.dp

    LaunchedEffect(shelf, hideNsfwContent, requestTick) {
        if (!hasNextPage && titles.isNotEmpty()) return@LaunchedEffect
        loading = true
        error = false
        try {
            val pageResult = withContext(Dispatchers.IO) {
                AniListClient.browseHomeShelf(
                    sort = shelf.sort,
                    genre = shelf.genre,
                    tag = shelf.tag,
                    format = shelf.format,
                    status = shelf.status,
                    page = nextPage,
                    perPage = 30,
                    hideNsfwContent = hideNsfwContent
                )
            }
            titles = (titles + pageResult.results).distinctBy(AnimeMedia::mediaId)
            hasNextPage = pageResult.hasNextPage
            if (pageResult.results.isNotEmpty()) {
                nextPage++
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = true
        }
        loading = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(CrunchyBgBlack)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                text = shelf.label,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 18.sp,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        when {
            loading && titles.isEmpty() -> {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = CrunchyOrange)
                }
            }
            error && titles.isEmpty() -> {
                Box(Modifier.fillMaxSize().padding(16.dp), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Couldn't load this collection.", color = MaruTextMuted, textAlign = TextAlign.Center)
                        TextButton(onClick = { requestTick++ }) {
                            Text("Try again", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            else -> {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(gridMinSize),
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(titles, key = { "col_${it.mediaId}" }) { anime ->
                        PosterCard(
                            media = anime,
                            onClick = { onAnimeClick(anime) },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    if (hasNextPage) {
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                if (loading) {
                                    CircularProgressIndicator(color = CrunchyOrange, modifier = Modifier.size(24.dp))
                                } else {
                                    TextButton(onClick = { requestTick++ }) {
                                        Text(
                                            if (error) "Try again" else "Load More",
                                            color = CrunchyOrange,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
