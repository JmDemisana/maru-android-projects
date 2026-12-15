package io.maru.movies

import android.text.format.Formatter
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.NanamiFocusMemory
import io.maru.manime.tv.isDesktopDevice
import io.maru.manime.tv.isWidescreenWidth
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.nanamiGridItemFocus
import io.maru.manime.tv.nanamiPagerDragScroll
import io.maru.manime.tv.nanamiRememberFocus
import io.maru.manime.tv.nanamiVerticalNav
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberIsTheaterMode
import io.maru.manime.tv.rememberNanamiFocusMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.time.Instant
import java.util.Locale

internal val CardBackground = NetflixCardBg
internal val WhiteButton = NetflixWhite
internal val TileShape = RoundedCornerShape(6.dp)
internal val PagePadding = 16.dp

private enum class HomeFilter(val label: String, val genre: String? = null) {
    ALL("All"),
    MOVIES("Movies"),
    SERIES("TV Shows"),
    CARTOONS("Cartoons", genre = "Animation"),
    ACTION("Action", genre = "Action"),
    COMEDY("Comedy", genre = "Comedy"),
    SCIFI("Sci-Fi", genre = "Sci-Fi"),
    THRILLER("Thriller", genre = "Thriller"),
    HORROR("Horror", genre = "Horror"),
    DRAMA("Drama", genre = "Drama"),
    CRIME("Crime", genre = "Crime"),
    ROMANCE("Romance", genre = "Romance"),
    FAMILY("Family", genre = "Family"),
}

private val browseCategories = listOf(
    "For You",
    "Trending Now",
    "New Releases",
    "Top Rated",
    "Movies",
    "TV Shows",
    "Cartoons",
    "Action",
    "Sci-Fi",
    "Comedy",
    "Thriller",
    "Horror",
    "Romance",
    "Family",
)

private data class Shelf(
    val label: String,
    val kind: MovieKind,
    val feed: MovieFeed = MovieFeed.POPULAR,
    val genre: String? = null,
) {
    fun encode(): String = listOf(label, kind.name, feed.name, genre.orEmpty()).joinToString("|")
}

private fun String.decodeShelf(): Shelf? {
    val parts = split('|')
    if (parts.size != 4) return null
    val kind = MovieKind.entries.firstOrNull { it.name == parts[1] } ?: return null
    val feed = MovieFeed.entries.firstOrNull { it.name == parts[2] } ?: return null
    return Shelf(parts[0], kind, feed, parts[3].takeIf(String::isNotBlank))
}

internal enum class PosterSort(val displayName: String) {
    ADDED("Recently Added"),
    RELEASE("Newest Release"),
    RATING_RELEASE("Rating, Then Released"),
    RATING_ADDED("Rating, Then Added"),
    RATING_TITLE("Rating, Then A-Z"),
    TITLE("Alphabetical (A-Z)");

    fun sort(titles: List<MovieTitle>, order: Map<TitleRef, Long>, userRatings: Map<TitleRef, Int> = emptyMap()): List<MovieTitle> {
        val added = compareByDescending<MovieTitle> { order[it.ref] ?: 0L }
        val date = compareByDescending<MovieTitle> { it.year?.take(4)?.toIntOrNull() ?: 0 }
        val effectiveScore = compareByDescending<MovieTitle> { item ->
            userRatings[item.ref]?.takeIf { it > 0 }?.toDouble() ?: item.rating ?: -1.0
        }
        val name = compareBy<MovieTitle> { it.title.lowercase(Locale.ROOT) }
        return titles.sortedWith(
            when (this) {
                ADDED -> added.then(name)
                RELEASE -> date.then(added)
                RATING_RELEASE -> effectiveScore.then(date)
                RATING_ADDED -> effectiveScore.then(added)
                RATING_TITLE -> effectiveScore.then(name)
                TITLE -> name
            }
        )
    }
}

// ============================================================================
// 1. NETFLIX HOME SCREEN (Full-Bleed 1080p Hero + Continue Watching + Top 10)
// ============================================================================
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun MoviesHomeScreen(
    catalog: MoviesCatalog,
    saved: Set<TitleRef>,
    recent: List<WatchProgress>,
    ratings: Map<TitleRef, Int>,
    history: List<WatchProgress>,
    hideMature: Boolean,
    open: (MovieTitle) -> Unit,
    @Suppress("UNUSED_PARAMETER") resume: (MovieTitle, WatchProgress) -> Unit,
    playFeatured: (MovieTitle, MovieEpisode?) -> Unit,
    toggleSaved: (MovieTitle) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV
    val isTheaterMode = rememberIsTheaterMode()
    val isDesktop = isDesktopDevice()
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val isWidescreen = isWidescreenWidth(screenWidthDp)
    val showShelfArrows = isWidescreen && !isTv && !isTheaterMode
    val showHeroArrows = (isWidescreen && !isTv) || isTheaterMode
    val horizontalPad by animateDpAsState(
        targetValue = if (isTheaterMode) 28.dp else if (isWidescreen) 24.dp else PagePadding,
        animationSpec = tween(240),
        label = "movies_hpad",
    )
    val targetPosterWidth = when {
        isTheaterMode -> if (screenWidthDp >= 1280) 200.dp else 182.dp
        screenWidthDp < 360 -> 126.dp
        screenWidthDp >= 1280 -> 182.dp
        isWidescreen -> 166.dp
        else -> 142.dp
    }
    val posterWidth by animateDpAsState(
        targetValue = targetPosterWidth,
        animationSpec = tween(260),
        label = "movies_poster_w",
    )

    var filter by rememberSaveable { mutableStateOf(HomeFilter.ALL) }
    var collectionKey by rememberSaveable { mutableStateOf<String?>(null) }
    val activeCollection = collectionKey?.decodeShelf()
    BackHandler(activeCollection != null) { collectionKey = null }

    if (activeCollection != null) {
        MovieCollectionScreen(
            shelf = activeCollection,
            catalog = catalog,
            ratings = ratings,
            history = history,
            hideMature = hideMature,
            onBack = { collectionKey = null },
            open = open,
        )
        return
    }

    val shelves = remember(filter) {
        when (filter) {
            HomeFilter.ALL -> listOf(
                Shelf("Trending Movies", MovieKind.MOVIE, MovieFeed.POPULAR),
                Shelf("Trending TV Shows", MovieKind.SERIES, MovieFeed.POPULAR),
                Shelf("New Movie Releases", MovieKind.MOVIE, MovieFeed.NEW),
                Shelf("New TV Series", MovieKind.SERIES, MovieFeed.NEW),
                Shelf("Action & Adventure Movies", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Action"),
                Shelf("Comedy Hits", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Comedy"),
                Shelf("Sci-Fi & Fantasy", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Sci-Fi"),
                Shelf("Binge-Worthy Drama Series", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Drama"),
                Shelf("Thriller & Mystery", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Thriller"),
                Shelf("Crime & Detective Shows", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Crime"),
                Shelf("Cartoons & Animation", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Animation"),
                Shelf("Animated Feature Films", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Animation"),
                Shelf("Critically Acclaimed Films", MovieKind.MOVIE, MovieFeed.TOP_RATED),
                Shelf("Top-Rated TV Shows", MovieKind.SERIES, MovieFeed.TOP_RATED),
            )
            HomeFilter.MOVIES -> listOf(
                Shelf("Popular Movies", MovieKind.MOVIE, MovieFeed.POPULAR),
                Shelf("New Releases", MovieKind.MOVIE, MovieFeed.NEW),
                Shelf("Action Blockbusters", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Action"),
                Shelf("Comedy Movies", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Comedy"),
                Shelf("Sci-Fi & Fantasy", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Sci-Fi"),
                Shelf("Thrillers & Suspense", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Thriller"),
                Shelf("Horror Picks", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Horror"),
                Shelf("Crime & Heists", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Crime"),
                Shelf("Romance & Feel-Good", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Romance"),
                Shelf("Drama Features", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Drama"),
                Shelf("Animated Films", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Animation"),
                Shelf("Critically Acclaimed", MovieKind.MOVIE, MovieFeed.TOP_RATED),
            )
            HomeFilter.SERIES -> listOf(
                Shelf("Popular TV Shows", MovieKind.SERIES, MovieFeed.POPULAR),
                Shelf("New Episodes & Seasons", MovieKind.SERIES, MovieFeed.NEW),
                Shelf("Drama Series", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Drama"),
                Shelf("Comedy Series", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Comedy"),
                Shelf("Action & Adventure TV", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Action"),
                Shelf("Sci-Fi & Fantasy TV", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Sci-Fi"),
                Shelf("Crime & Mystery", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Crime"),
                Shelf("Thriller Series", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Thriller"),
                Shelf("Cartoons & Animation", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Animation"),
                Shelf("Documentary Series", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Documentary"),
                Shelf("All-Time Top Series", MovieKind.SERIES, MovieFeed.TOP_RATED),
            )
            HomeFilter.CARTOONS -> listOf(
                Shelf("Popular Cartoons & Series", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Animation"),
                Shelf("Animated Movies", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Animation"),
                Shelf("Top-Rated Cartoons", MovieKind.SERIES, MovieFeed.TOP_RATED, genre = "Animation"),
                Shelf("Top-Rated Animated Films", MovieKind.MOVIE, MovieFeed.TOP_RATED, genre = "Animation"),
                Shelf("Family Favorites", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Family"),
                Shelf("Family TV Shows", MovieKind.SERIES, MovieFeed.POPULAR, genre = "Family"),
                Shelf("Adventure Animation", MovieKind.MOVIE, MovieFeed.POPULAR, genre = "Adventure"),
            )
            else -> {
                val g = filter.genre ?: filter.label
                listOf(
                    Shelf("Popular ${filter.label} Movies", MovieKind.MOVIE, MovieFeed.POPULAR, genre = g),
                    Shelf("Popular ${filter.label} TV Shows", MovieKind.SERIES, MovieFeed.POPULAR, genre = g),
                    Shelf("Top-Rated ${filter.label} Movies", MovieKind.MOVIE, MovieFeed.TOP_RATED, genre = g),
                    Shelf("Top-Rated ${filter.label} Series", MovieKind.SERIES, MovieFeed.TOP_RATED, genre = g),
                )
            }
        }
    }

    val loaded = remember(filter) { mutableStateMapOf<Shelf, List<MovieTitle>>() }
    var continueTitles by remember { mutableStateOf<List<MovieTitle>>(emptyList()) }
    var recommendedTitles by remember { mutableStateOf<List<MovieTitle>>(emptyList()) }
    var reload by remember { mutableIntStateOf(0) }
    var isRefreshing by remember { mutableStateOf(false) }
    var startingHeroId by remember { mutableStateOf<String?>(null) }
    var heroLaunchJob by remember { mutableStateOf<Job?>(null) }

    val watchedRefs = remember(history) {
        history.filter(WatchProgress::completed).mapTo(mutableSetOf()) { it.title }
    }

    LaunchedEffect(shelves, reload) {
        val forceFresh = reload > 0
        if (forceFresh) isRefreshing = true
        try {
            shelves.chunked(3).forEach { batch ->
                batch.map { spec ->
                    async {
                        val fetched = attempt { catalog.discover(spec.kind, spec.feed, genre = spec.genre, forceRefresh = forceFresh).titles }
                            .getOrNull()
                        if (fetched != null) {
                            loaded[spec] = fetched
                        } else if (spec !in loaded) {
                            loaded[spec] = emptyList()
                        }
                    }
                }.awaitAll()
            }
        } finally {
            isRefreshing = false
        }
    }

    LaunchedEffect(recent, reload) {
        continueTitles = if (recent.isNotEmpty()) catalog.resolve(recent.map(WatchProgress::title)) else emptyList()
    }

    val recommendationSeedRefs = remember(recent, watchedRefs, saved) {
        (recent.map(WatchProgress::title) + watchedRefs.take(4) + saved.take(4)).distinct().take(6)
    }

    LaunchedEffect(continueTitles, recommendationSeedRefs, hideMature, reload) {
        val resolvedSeeds = if (continueTitles.isNotEmpty()) {
            continueTitles
        } else if (recommendationSeedRefs.isNotEmpty()) {
            catalog.resolve(recommendationSeedRefs.take(4))
        } else {
            emptyList()
        }
        val seedGenres = resolvedSeeds
            .flatMap(MovieTitle::genres)
            .groupingBy { it }
            .eachCount()
            .entries
            .sortedByDescending { it.value }
            .map { it.key }
            .take(2)
        if (seedGenres.isEmpty()) {
            recommendedTitles = emptyList()
            return@LaunchedEffect
        }
        val excluded = (recent.map(WatchProgress::title) + watchedRefs).toSet()
        val fetched = seedGenres.flatMap { g ->
            listOf(
                async { attempt { catalog.discover(MovieKind.MOVIE, MovieFeed.POPULAR, genre = g).titles }.getOrDefault(emptyList()) },
                async { attempt { catalog.discover(MovieKind.SERIES, MovieFeed.POPULAR, genre = g).titles }.getOrDefault(emptyList()) },
            )
        }.awaitAll().flatten()
            .distinctBy(MovieTitle::ref)
            .filter { it.ref !in excluded && it.available }
            .visible(hideMature)
            .take(24)
        recommendedTitles = fetched
    }

    val currentShelves = shelves.mapNotNull { shelf ->
        loaded[shelf].orEmpty().visible(hideMature).takeIf { it.isNotEmpty() }?.let { shelf to it }
    }
    val stillLoading = loaded.size < shelves.size
    val pool = remember(currentShelves) {
        currentShelves.flatMap { it.second }.distinctBy(MovieTitle::ref).filter(MovieTitle::available)
    }

    // Strictly select spotlight items with clean textless 1080p backdrops so posters never stretch or double-render text!
    val spotlightItems = remember(currentShelves) {
        currentShelves.flatMap { it.second }
            .distinctBy(MovieTitle::ref)
            .filter { !it.backdrop.isNullOrBlank() && it.available }
            .take(5)
    }
    val topTenItems = remember(currentShelves) {
        currentShelves.firstOrNull()?.second
            ?.filter(MovieTitle::available)
            ?.take(10)
            .orEmpty()
    }

    val homeContent: @Composable BoxScope.() -> Unit = {
        val miniBottom = LocalNanamiMiniplayerBottomPadding.current
        val homeListState = rememberLazyListState()
        val filterScroll = rememberScrollState()
        LazyColumn(
            state = homeListState,
            modifier = Modifier
                .fillMaxSize()
                .nanamiDragScroll(homeListState, Orientation.Vertical),
            contentPadding = PaddingValues(bottom = 36.dp + miniBottom),
            verticalArrangement = Arrangement.spacedBy(24.dp),
        ) {
            // 0. Sleek Netflix Category Pills
            item(key = "netflix_filter_bar") {
                val topBarActive = LocalTheaterTopBarActiveRequester.current
                val upToTopBar = Modifier.nanamiVerticalNav(
                    onUp = { topBarActive?.let { runCatching { it.requestFocus(); true }.getOrDefault(false) } == true },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .nanamiDragScroll(filterScroll, Orientation.Horizontal)
                        .horizontalScroll(filterScroll)
                        .padding(horizontal = horizontalPad, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HomeFilter.entries.forEach { item ->
                        NetflixChip(
                            label = item.label,
                            selected = filter == item,
                            modifier = upToTopBar,
                            onClick = { filter = item },
                        )
                    }
                    if (pool.isNotEmpty()) {
                        NetflixChip(
                            label = "Surprise Me",
                            selected = false,
                            leadingIcon = Icons.Default.Shuffle,
                            modifier = upToTopBar,
                            onClick = { pool.randomOrNull()?.let(open) },
                        )
                    }
                }
            }

            // 1. Full-Bleed Edge-to-Edge Netflix Hero Spotlight
            if (spotlightItems.isNotEmpty()) {
                item(key = "netflix_billboard_${filter.name}") {
                    val pagerState = rememberPagerState(pageCount = { spotlightItems.size })
                    LaunchedEffect(pagerState.currentPage) {
                        heroLaunchJob?.cancel()
                        heroLaunchJob = null
                        startingHeroId = null
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Box(modifier = Modifier.fillMaxWidth()) {
                            HorizontalPager(
                                state = pagerState,
                                key = { idx -> spotlightItems.getOrNull(idx)?.ref?.key ?: idx },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .nanamiPagerDragScroll(pagerState)
                                    .heightIn(min = if (isWidescreen) 376.dp else 320.dp),
                            ) { page ->
                                val hero = spotlightItems[page]
                                val isHeroSaved = hero.ref in saved
                                val isStarting = startingHeroId == hero.ref.key
                                NetflixHeroBillboard(
                                    title = hero,
                                    saved = isHeroSaved,
                                    starting = isStarting,
                                    isWidescreen = isWidescreen,
                                    hasSideArrows = showHeroArrows && spotlightItems.size > 1,
                                    onOpen = { open(hero) },
                                    onToggleSave = { toggleSaved(hero) },
                                    onPlay = {
                                        if (isStarting) return@NetflixHeroBillboard
                                        heroLaunchJob?.cancel()
                                        heroLaunchJob = scope.launch {
                                            startingHeroId = hero.ref.key
                                            try {
                                                val full = attempt { catalog.details(hero.kind, hero.imdbId) }.getOrNull()
                                                val targetEpisode = if (full?.kind == MovieKind.SERIES) {
                                                    val heroHistory = (recent + history).filter { it.title == full.ref }
                                                    val resumeEntry = heroHistory.filter(WatchProgress::canResume).maxByOrNull(WatchProgress::updated)
                                                    val completedKeys = heroHistory.filter(WatchProgress::completed)
                                                        .mapTo(mutableSetOf()) { "${it.season}:${it.episode}" }
                                                    full.episodes.firstOrNull {
                                                        resumeEntry != null && it.season == resumeEntry.season && it.episode == resumeEntry.episode && it.available
                                                    } ?: full.episodes.firstOrNull {
                                                        it.season > 0 && it.available && "${it.season}:${it.episode}" !in completedKeys
                                                    } ?: full.episodes.firstOrNull { it.season > 0 && it.available }
                                                } else null
                                                if (full == null || (full.kind == MovieKind.SERIES && targetEpisode == null)) open(hero)
                                                else playFeatured(full, targetEpisode)
                                            } finally {
                                                if (startingHeroId == hero.ref.key) startingHeroId = null
                                            }
                                        }
                                    },
                                )
                            }

                            if (showHeroArrows && spotlightItems.size > 1) {
                                Surface(
                                    onClick = {
                                        val target = (pagerState.currentPage - 1 + spotlightItems.size) % spotlightItems.size
                                        scope.launch { pagerState.animateScrollToPage(target) }
                                    },
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0x99000000),
                                    modifier = Modifier
                                        .align(Alignment.CenterStart)
                                        .padding(start = 12.dp)
                                        .width(36.dp)
                                        .height(54.dp)
                                        .then(
                                            if (isTheaterMode) Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp, focusedScale = 1.0f)
                                            else Modifier.focusProperties { canFocus = false }
                                        ),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Previous", tint = Color.White)
                                    }
                                }
                                Surface(
                                    onClick = {
                                        val target = (pagerState.currentPage + 1) % spotlightItems.size
                                        scope.launch { pagerState.animateScrollToPage(target) }
                                    },
                                    shape = RoundedCornerShape(4.dp),
                                    color = Color(0x99000000),
                                    modifier = Modifier
                                        .align(Alignment.CenterEnd)
                                        .padding(end = 12.dp)
                                        .width(36.dp)
                                        .height(54.dp)
                                        .then(
                                            if (isTheaterMode) Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp, focusedScale = 1.0f)
                                            else Modifier.focusProperties { canFocus = false }
                                        ),
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Next", tint = Color.White)
                                    }
                                }
                            }
                        }

                        if (spotlightItems.size > 1) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                repeat(spotlightItems.size) { idx ->
                                    val active = pagerState.currentPage == idx
                                    val dotWidth by animateDpAsState(
                                        targetValue = if (active) 20.dp else 6.dp,
                                        animationSpec = tween(220),
                                        label = "hero_dot_w",
                                    )
                                    val dotColor by animateColorAsState(
                                        targetValue = if (active) NetflixRed else NetflixBorder,
                                        animationSpec = tween(220),
                                        label = "hero_dot_c",
                                    )
                                    Box(
                                        modifier = Modifier
                                            .padding(horizontal = 3.dp)
                                            .width(dotWidth)
                                            .height(6.dp)
                                            .clip(CircleShape)
                                            .background(dotColor, CircleShape)
                                            .focusProperties { canFocus = false }
                                            .clickable { scope.launch { pagerState.animateScrollToPage(idx) } },
                                    )
                                }
                            }
                        }
                    }
                }
            } else if (stillLoading) {
                item(key = "hero_shimmer") {
                    val shimmer = rememberShimmerBrush()
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(if (isWidescreen) 376.dp else 310.dp)
                            .background(shimmer),
                    )
                }
            }

            // 2. Continue Watching Lane
            val continuing = continueTitles.visible(hideMature).filter { title ->
                when (filter) {
                    HomeFilter.ALL -> true
                    HomeFilter.MOVIES -> title.kind == MovieKind.MOVIE
                    HomeFilter.SERIES -> title.kind == MovieKind.SERIES
                    else -> {
                        val g = filter.genre
                        g == null || title.genres.any { it.equals(g, true) }
                    }
                }
            }
            if (continuing.isNotEmpty()) {
                item(key = "lane_continue_watching") {
                    val progressMap = remember(recent) { recent.associateBy(WatchProgress::title) }
                    val contRowState = rememberLazyListState()
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(
                            text = "Continue Watching",
                            fontSize = 19.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = horizontalPad),
                        )
                        MovieShelfArrowWrapper(
                            rowState = contRowState,
                            itemCount = continuing.size,
                            showArrows = showShelfArrows,
                        ) {
                            LazyRow(
                                state = contRowState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .nanamiDragScroll(contRowState, Orientation.Horizontal),
                                contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(continuing, key = { "cont_${it.ref.key}" }) { title ->
                                    val prog = progressMap[title.ref]
                                    if (prog != null) {
                                        NetflixContinueCard(
                                            title = title,
                                            progress = prog,
                                            onClick = { open(title) },
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 2b. Personalized "Recommended For You" Lane (All tab)
            if (filter == HomeFilter.ALL && recommendedTitles.isNotEmpty()) {
                item(key = "lane_recommended_for_you") {
                    TitleShelf(
                        label = "Recommended For You",
                        titles = recommendedTitles,
                        ratings = ratings,
                        watchedRefs = watchedRefs,
                        posterWidth = posterWidth,
                        horizontalPad = horizontalPad,
                        showArrows = showShelfArrows,
                        more = null,
                        open = open,
                    )
                }
            }

            // 3. Netflix Top 10 Row with Oversized Outlined Rank Numbers
            if (topTenItems.size >= 5) {
                item(key = "lane_top_10_${filter.name}") {
                    val topRowState = rememberLazyListState()
                    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Row(
                            modifier = Modifier.padding(horizontal = horizontalPad),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Surface(
                                color = NetflixRed,
                                shape = RoundedCornerShape(3.dp),
                            ) {
                                Text(
                                    text = "TOP 10",
                                    color = Color.White,
                                    fontWeight = FontWeight.Black,
                                    fontSize = 10.sp,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                )
                            }
                            Text(
                                text = when (filter) {
                                    HomeFilter.MOVIES -> "Movies Today"
                                    HomeFilter.SERIES -> "TV Shows Today"
                                    HomeFilter.CARTOONS -> "Cartoons Today"
                                    HomeFilter.ALL -> "Trending Today"
                                    else -> "${filter.label} Today"
                                },
                                fontSize = 19.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                            )
                        }
                        MovieShelfArrowWrapper(
                            rowState = topRowState,
                            itemCount = topTenItems.size,
                            showArrows = showShelfArrows,
                        ) {
                            LazyRow(
                                state = topRowState,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .nanamiDragScroll(topRowState, Orientation.Horizontal),
                                contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(14.dp),
                            ) {
                                itemsIndexed(topTenItems, key = { _, item -> "top10_${item.ref.key}" }) { index, item ->
                                    NetflixPosterCard(
                                        title = item,
                                        userRating = ratings[item.ref] ?: 0,
                                        watched = item.ref in watchedRefs,
                                        rankNumber = index + 1,
                                        onClick = { open(item) },
                                        modifier = Modifier.width(if (isWidescreen) 176.dp else 156.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. Curated Shelves
            items(currentShelves, key = { it.first.encode() }) { (shelf, titles) ->
                TitleShelf(
                    label = shelf.label,
                    titles = titles.take(30),
                    ratings = ratings,
                    watchedRefs = watchedRefs,
                    posterWidth = posterWidth,
                    horizontalPad = horizontalPad,
                    showArrows = showShelfArrows,
                    more = { collectionKey = shelf.encode() },
                    open = open,
                )
            }

            if (stillLoading && currentShelves.isEmpty()) {
                items(2) { idx ->
                    ShimmerShelfPlaceholder(keySeed = idx, posterWidth = posterWidth)
                }
            } else if (!stillLoading && currentShelves.isEmpty() && continuing.isEmpty()) {
                item(key = "home_empty") {
                    EmptyState("Couldn't load the catalog right now.") { reload++ }
                }
            }
        }
    }

    if (isDesktop) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NetflixBlack),
            content = homeContent,
        )
    } else {
        PullToRefreshBox(
            isRefreshing = isRefreshing,
            onRefresh = { reload++ },
            modifier = Modifier
                .fillMaxSize()
                .background(NetflixBlack),
            content = homeContent,
        )
    }
}

@Composable
private fun ShimmerShelfPlaceholder(keySeed: Int, posterWidth: androidx.compose.ui.unit.Dp) {
    val shimmer = rememberShimmerBrush()
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(
            modifier = Modifier
                .padding(horizontal = PagePadding)
                .width(160.dp)
                .height(20.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(shimmer),
        )
        Row(
            modifier = Modifier.padding(horizontal = PagePadding),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            repeat(3) { sub ->
                Box(
                    modifier = Modifier
                        .width(posterWidth)
                        .aspectRatio(2f / 3f)
                        .clip(RoundedCornerShape(6.dp))
                        .background(shimmer),
                )
            }
        }
    }
}

@Composable
private fun NetflixHeroBillboard(
    title: MovieTitle,
    saved: Boolean,
    starting: Boolean,
    isWidescreen: Boolean = false,
    hasSideArrows: Boolean = false,
    onOpen: () -> Unit,
    onToggleSave: () -> Unit,
    onPlay: () -> Unit,
) {
    val matchPercent = remember(title.rating, title.imdbId) {
        val base = ((title.rating ?: 7.8) * 10.0).toInt()
        base.coerceIn(78, 99)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (isWidescreen) 376.dp else 330.dp)
            .focusProperties { canFocus = false }
            .clickable(onClick = onOpen),
    ) {
        // Strictly use clean 1080p backdrop (never low-res poster with burned-in text!)
        CrossfadeArtwork(
            model = title.backdrop ?: title.poster,
            contentDescription = title.title,
            modifier = Modifier.matchParentSize(),
        )
        if (isWidescreen) {
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.horizontalGradient(
                            0.0f to Color(0xCC000000),
                            0.46f to Color(0x55000000),
                            1.0f to Color(0x14000000),
                        ),
                    ),
            )
        }
        Box(
            modifier = Modifier
                .matchParentSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color(0x33000000),
                        0.45f to Color(0x88000000),
                        0.82f to Color(0xEB000000),
                        1f to NetflixBlack,
                    ),
                ),
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .then(if (isWidescreen) Modifier.widthIn(max = 680.dp) else Modifier.fillMaxWidth())
                .padding(
                    start = when {
                        isWidescreen && hasSideArrows -> 68.dp
                        isWidescreen -> 28.dp
                        else -> PagePadding
                    },
                    end = when {
                        isWidescreen && hasSideArrows -> 68.dp
                        isWidescreen -> 28.dp
                        else -> PagePadding
                    },
                    top = 64.dp,
                    bottom = if (isWidescreen) 18.dp else 10.dp,
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 100% Transparent ClearLogoImage (zero dark bar behind logos, graceful text fallback!)
            ClearLogoImage(
                logoUrl = title.logo,
                titleFallback = title.title,
                fallbackFontSize = 24,
                modifier = Modifier
                    .height(58.dp)
                    .widthIn(max = 260.dp),
            )

            val metaParts = remember(title) {
                buildList {
                    add("$matchPercent% Match")
                    title.year?.take(4)?.let(::add)
                    title.certification?.let(::add)
                    if (title.genres.isNotEmpty()) {
                        add(title.genres.take(2).joinToString(" • "))
                    }
                }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                metaParts.forEachIndexed { idx, part ->
                    Text(
                        text = part,
                        fontSize = 12.sp,
                        fontWeight = if (idx == 0) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = if (idx == 0) NetflixMatchGreen else Color(0xFFE0E2EC),
                        maxLines = 1,
                        softWrap = false,
                    )
                    if (idx < metaParts.lastIndex) {
                        Text("•", fontSize = 11.sp, color = NetflixTextMuted)
                    }
                }
            }

            title.overview?.takeIf(String::isNotBlank)?.let { desc ->
                Text(
                    text = desc,
                    fontSize = 12.5.sp,
                    color = Color(0xFFD2D5E0),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    lineHeight = 17.sp,
                )
            }

            Row(
                modifier = Modifier.padding(top = 2.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Button(
                    onClick = onPlay,
                    enabled = !starting,
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NetflixWhite,
                        contentColor = Color.Black,
                    ),
                    contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = if (starting) "OPENING…" else "PLAY",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 13.sp,
                    )
                }

                OutlinedButton(
                    onClick = onToggleSave,
                    shape = RoundedCornerShape(4.dp),
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                    border = BorderStroke(1.dp, Color(0x66FFFFFF)),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = Color(0x7716161C),
                        contentColor = Color.White,
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Icon(
                        if (saved) Icons.Default.Check else Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(5.dp))
                    Text(
                        text = "MY LIST",
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 12.5.sp,
                    )
                }

                Surface(
                    onClick = onOpen,
                    shape = RoundedCornerShape(4.dp),
                    color = Color(0x7716161C),
                    border = BorderStroke(1.dp, Color(0x55FFFFFF)),
                    modifier = Modifier
                        .size(40.dp)
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.Outlined.Info, contentDescription = "Info", tint = Color.White, modifier = Modifier.size(20.dp))
                    }
                }
            }
        }
    }
}

// ============================================================================
// 2. MY LIST SCREEN (Downloads-First + Always Opens Info Screen on Card Tap!)
// ============================================================================
private enum class MoviesLibraryCategory(val label: String) {
    DOWNLOADS("Downloads"),
    WATCHING("Watching"),
    PLAN("Plan to Watch"),
    COMPLETED("Completed"),
    HOLD("On Hold"),
    DROPPED("Dropped"),
}

@Composable
internal fun MoviesMyListScreen(
    saved: Set<TitleRef>,
    catalog: MoviesCatalog,
    recent: List<WatchProgress>,
    history: List<WatchProgress>,
    savedOrder: Map<TitleRef, Long>,
    ratings: Map<TitleRef, Int>,
    tracking: Map<TitleRef, MovieWatchStatus>,
    hideMature: Boolean,
    isLoggedIn: Boolean,
    pendingSyncCount: Int,
    isSyncingQueue: Boolean,
    onConnectClick: () -> Unit,
    open: (MovieTitle) -> Unit,
    @Suppress("UNUSED_PARAMETER") resume: (MovieTitle, WatchProgress) -> Unit,
    playOffline: (MovieTitle, MovieEpisode?, File) -> Unit,
    onCastOffline: (MovieDownload) -> Unit = {},
    activeCastKey: String? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV
    val visibleCategories = remember(isTv) {
        if (isTv) {
            MoviesLibraryCategory.entries.filterNot { it == MoviesLibraryCategory.DOWNLOADS }
        } else {
            MoviesLibraryCategory.entries.toList()
        }
    }
    val vault = MoviesDownloadVault
    val allDownloads by vault.items.collectAsState()
    val visibleDownloads = remember(allDownloads, hideMature) {
        if (hideMature) allDownloads.filterNot { it.title.isMature } else allDownloads
    }

    var selectedCategory by rememberSaveable {
        mutableStateOf(if (isTv) MoviesLibraryCategory.WATCHING else MoviesLibraryCategory.DOWNLOADS)
    }
    val tabScrollState = rememberScrollState()
    val isTheaterMode = rememberIsTheaterMode()
    val topBarActiveRequester = LocalTheaterTopBarActiveRequester.current
    val tabRequesters = remember(visibleCategories) {
        visibleCategories.associateWith { FocusRequester() }
    }
    val dlGridMemory = rememberNanamiFocusMemory("movies_dl")
    val pagerState = rememberPagerState(
        initialPage = visibleCategories.indexOf(selectedCategory).coerceAtLeast(0),
        pageCount = { visibleCategories.size.coerceAtLeast(1) },
    )
    LaunchedEffect(visibleCategories, isTv) {
        if (isTv && selectedCategory == MoviesLibraryCategory.DOWNLOADS) {
            selectedCategory = MoviesLibraryCategory.WATCHING
        }
        val targetIdx = visibleCategories.indexOf(selectedCategory)
        if (targetIdx >= 0 && !pagerState.isScrollInProgress && pagerState.currentPage != targetIdx) {
            pagerState.scrollToPage(targetIdx)
        }
    }
    var selectedOfflineSeriesImdb by rememberSaveable { mutableStateOf<String?>(null) }
    var kindFilter by rememberSaveable { mutableStateOf<MovieKind?>(null) }
    var sortOption by rememberSaveable {
        val savedName = MoviesPreferences.myListsSortOption(context)
        mutableStateOf(runCatching { PosterSort.valueOf(savedName) }.getOrDefault(PosterSort.ADDED))
    }

    LaunchedEffect(pagerState, visibleCategories) {
        snapshotFlow { pagerState.settledPage }.collect { page ->
            val cat = visibleCategories.getOrNull(page) ?: return@collect
            if (selectedCategory != cat) {
                selectedCategory = cat
                if (cat != MoviesLibraryCategory.DOWNLOADS) selectedOfflineSeriesImdb = null
            }
        }
    }
    val visualSelectedCategory = visibleCategories.getOrNull(pagerState.targetPage) ?: selectedCategory

    val watched = remember(history) { history.filter(WatchProgress::completed).distinctBy(WatchProgress::title) }
    val watchedRefs = remember(watched, tracking) {
        (watched.map(WatchProgress::title) + tracking.filterValues { it == MovieWatchStatus.COMPLETED }.keys).toSet()
    }
    val plannedRefs = remember(saved, tracking) {
        (saved + tracking.filterValues { it == MovieWatchStatus.PLAN }.keys).distinct()
    }
    val watchingRefs = remember(recent, tracking) {
        (recent.map(WatchProgress::title) + tracking.filterValues { it == MovieWatchStatus.WATCHING }.keys).distinct()
    }
    val holdRefs = remember(tracking) { tracking.filterValues { it == MovieWatchStatus.HOLD }.keys.toList() }
    val droppedRefs = remember(tracking) { tracking.filterValues { it == MovieWatchStatus.DROPPED }.keys.toList() }

    fun countFor(cat: MoviesLibraryCategory): Int = when (cat) {
        MoviesLibraryCategory.DOWNLOADS -> visibleDownloads.size
        MoviesLibraryCategory.WATCHING -> watchingRefs.size
        MoviesLibraryCategory.PLAN -> plannedRefs.size
        MoviesLibraryCategory.COMPLETED -> watchedRefs.size
        MoviesLibraryCategory.HOLD -> holdRefs.size
        MoviesLibraryCategory.DROPPED -> droppedRefs.size
    }

    fun refsFor(cat: MoviesLibraryCategory): List<TitleRef> = when (cat) {
        MoviesLibraryCategory.DOWNLOADS -> emptyList()
        MoviesLibraryCategory.WATCHING -> watchingRefs
        MoviesLibraryCategory.PLAN -> plannedRefs
        MoviesLibraryCategory.COMPLETED -> watchedRefs.toList()
        MoviesLibraryCategory.HOLD -> holdRefs
        MoviesLibraryCategory.DROPPED -> droppedRefs
    }

    fun orderMapFor(cat: MoviesLibraryCategory): Map<TitleRef, Long> = when (cat) {
        MoviesLibraryCategory.WATCHING -> savedOrder + recent.associate { it.title to it.updated }
        MoviesLibraryCategory.COMPLETED -> watched.associate { it.title to it.updated }
        else -> savedOrder
    }

    val resolvedByCategory = remember { mutableStateMapOf<MoviesLibraryCategory, List<MovieTitle>>() }
    var listRetry by remember { mutableIntStateOf(0) }

    BackHandler(visualSelectedCategory == MoviesLibraryCategory.DOWNLOADS && selectedOfflineSeriesImdb != null) {
        selectedOfflineSeriesImdb = null
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(NetflixBlack),
    ) {
        // Single-line scrolling category strip with Downloads FIRST (non-lazy so tab requesters stay 100% attached!)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(NetflixBlack)
                .nanamiDragScroll(tabScrollState, Orientation.Horizontal)
                .horizontalScroll(tabScrollState)
                .padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            visibleCategories.forEachIndexed { index, cat ->
                val isSelected = visualSelectedCategory == cat
                val count = countFor(cat)
                val textColor by animateColorAsState(
                    targetValue = if (isSelected) Color.White else NetflixTextMuted,
                    animationSpec = tween(180),
                    label = "list_tab_text",
                )
                val barColor by animateColorAsState(
                    targetValue = if (isSelected) NetflixRed else Color.Transparent,
                    animationSpec = tween(180),
                    label = "list_tab_bar",
                )

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Bottom,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .width(IntrinsicSize.Max)
                        .focusRequester(tabRequesters.getValue(cat))
                        .nanamiVerticalNav(
                            onUp = {
                                topBarActiveRequester?.let {
                                    runCatching { it.requestFocus(); true }.getOrDefault(false)
                                } == true
                            },
                            onDown = {
                                if (cat == visualSelectedCategory && cat == MoviesLibraryCategory.DOWNLOADS) {
                                    dlGridMemory.requestLast()
                                } else {
                                    false
                                }
                            },
                        )
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp)
                        .semantics { selected = isSelected }
                        .clickable(role = Role.Tab) {
                            selectedCategory = cat
                            selectedOfflineSeriesImdb = null
                            scope.launch { pagerState.animateScrollToPage(index) }
                        }
                        .padding(top = 8.dp),
                ) {
                    Text(
                        text = if (count > 0) "${cat.label} ($count)" else cat.label,
                        fontSize = 13.sp,
                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                        color = textColor,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(barColor, RoundedCornerShape(topStart = 2.dp, topEnd = 2.dp)),
                    )
                }
            }
        }

        HorizontalDivider(color = NetflixBorder, thickness = 1.dp)

        // Show subtle sync bar ONLY when offline changes are queued!
        if (pendingSyncCount > 0 && isLoggedIn) {
            Surface(color = Color(0xFF14181E), modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = if (isSyncingQueue) Icons.Default.Sync else Icons.Default.CloudQueue,
                        contentDescription = null,
                        tint = NetflixMatchGreen,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = if (isSyncingQueue) {
                            "Syncing $pendingSyncCount update${if (pendingSyncCount == 1) "" else "s"} to SIMKL…"
                        } else {
                            "$pendingSyncCount update${if (pendingSyncCount == 1) "" else "s"} queued • Syncs automatically when online"
                        },
                        fontSize = 11.5.sp,
                        color = NetflixMatchGreen,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            HorizontalDivider(color = NetflixBorder, thickness = 1.dp)
        } else if (!isLoggedIn && visualSelectedCategory != MoviesLibraryCategory.DOWNLOADS) {
            Surface(color = NetflixSurface, modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Managing lists on this device. Connect SIMKL anytime for cloud sync.",
                        fontSize = 11.5.sp,
                        color = NetflixTextMuted,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(
                        onClick = onConnectClick,
                        modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp),
                    ) {
                        Text("Connect", color = NetflixRed, fontWeight = FontWeight.Bold, fontSize = 12.sp)
                    }
                }
            }
            HorizontalDivider(color = NetflixBorder, thickness = 1.dp)
        }

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = if (isTheaterMode) 0 else 1,
            key = { page -> visibleCategories.getOrNull(page)?.name ?: page },
            modifier = Modifier
                .fillMaxSize()
                .nanamiPagerDragScroll(pagerState),
        ) { page ->
            val activeCat = visibleCategories.getOrNull(page) ?: return@HorizontalPager
            val jumpToActiveCatTab: () -> Boolean = {
                tabRequesters[activeCat]?.let { runCatching { it.requestFocus(); true }.getOrDefault(false) } == true
            }
            if (activeCat == MoviesLibraryCategory.DOWNLOADS && !isTv) {
                MoviesDownloadsVaultTab(
                    downloads = visibleDownloads,
                    history = history,
                    watchedRefs = watchedRefs,
                    onOpenTitle = open,
                    onPlayOffline = playOffline,
                    onCastOffline = onCastOffline,
                    activeCastKey = activeCastKey,
                    focusMemory = dlGridMemory,
                    onEscapeUp = jumpToActiveCatTab,
                )
            } else {
                val pageRefs = refsFor(activeCat)
                val pageOrderMap = orderMapFor(activeCat)
                LaunchedEffect(activeCat, pageRefs, listRetry) {
                    if (pageRefs.isEmpty()) {
                        resolvedByCategory[activeCat] = emptyList()
                    } else {
                        val fetched = catalog.resolve(pageRefs)
                        val offlineFallback = pageRefs.mapNotNull { ref -> vault.cachedTitle(ref.imdbId) }
                        resolvedByCategory[activeCat] = (fetched + offlineFallback).distinctBy(MovieTitle::ref)
                    }
                }
                val pageResolved = resolvedByCategory[activeCat]
                val baseTitles = pageResolved.orEmpty().visible(hideMature)
                    .filter { kindFilter == null || it.kind == kindFilter }
                val sortedList = remember(baseTitles, sortOption, pageOrderMap, ratings) {
                    sortOption.sort(baseTitles, pageOrderMap, ratings)
                }

                if (pageResolved == null && pageRefs.isNotEmpty()) {
                    Loading()
                } else {
                    val listGridMemory = rememberNanamiFocusMemory(activeCat, sortOption, kindFilter)
                    val sortBarMemory = rememberNanamiFocusMemory(activeCat)
                    val sortPrimaryRequester = remember(activeCat) { FocusRequester() }
                    val jumpToSortBar: () -> Boolean = {
                        sortBarMemory.requestLast() || runCatching { sortPrimaryRequester.requestFocus(); true }.getOrDefault(false)
                    }
                    val sortBarVerticalNav = Modifier.nanamiVerticalNav(
                        onUp = jumpToActiveCatTab,
                        onDown = { listGridMemory.requestLast() },
                    )
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = PagePadding, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Box {
                                var showSortMenu by remember { mutableStateOf(false) }
                                Surface(
                                    onClick = { showSortMenu = true },
                                    shape = CircleShape,
                                    color = Color(0xFF191920),
                                    border = BorderStroke(1.dp, Color(0xFF32323E)),
                                    modifier = Modifier
                                        .focusRequester(sortPrimaryRequester)
                                        .nanamiRememberFocus("msort_btn", sortBarMemory)
                                        .then(sortBarVerticalNav)
                                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 18.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                    ) {
                                        Icon(Icons.AutoMirrored.Filled.Sort, contentDescription = "Sort", tint = NetflixRed, modifier = Modifier.size(15.dp))
                                        Text(sortOption.displayName, fontSize = 12.sp, fontWeight = FontWeight.Bold, color = Color.White)
                                        Icon(Icons.Default.ArrowDropDown, contentDescription = null, tint = NetflixTextMuted, modifier = Modifier.size(16.dp))
                                    }
                                }
                                DropdownMenu(
                                    expanded = showSortMenu,
                                    onDismissRequest = { showSortMenu = false },
                                    containerColor = NetflixSurface,
                                ) {
                                    PosterSort.entries.forEach { opt ->
                                        val chosen = sortOption == opt
                                        DropdownMenuItem(
                                            text = {
                                                Text(
                                                    text = opt.displayName,
                                                    fontWeight = if (chosen) FontWeight.ExtraBold else FontWeight.Medium,
                                                    color = if (chosen) NetflixRed else Color.White,
                                                    fontSize = 12.5.sp,
                                                )
                                            },
                                            leadingIcon = {
                                                if (chosen) Icon(Icons.Default.Check, null, tint = NetflixRed, modifier = Modifier.size(16.dp))
                                                else Spacer(Modifier.size(16.dp))
                                            },
                                            onClick = {
                                                sortOption = opt
                                                MoviesPreferences.setMyListsSortOption(context, opt.name)
                                                showSortMenu = false
                                            },
                                        )
                                    }
                                }
                            }

                            NetflixChip(
                                label = "All",
                                selected = kindFilter == null,
                                modifier = Modifier.nanamiRememberFocus("msort_all", sortBarMemory).then(sortBarVerticalNav),
                            ) { kindFilter = null }
                            NetflixChip(
                                label = "Movies",
                                selected = kindFilter == MovieKind.MOVIE,
                                modifier = Modifier.nanamiRememberFocus("msort_mov", sortBarMemory).then(sortBarVerticalNav),
                            ) { kindFilter = MovieKind.MOVIE }
                            NetflixChip(
                                label = "TV Shows",
                                selected = kindFilter == MovieKind.SERIES,
                                modifier = Modifier.nanamiRememberFocus("msort_tv", sortBarMemory).then(sortBarVerticalNav),
                            ) { kindFilter = MovieKind.SERIES }

                            if (sortedList.isNotEmpty()) {
                                NetflixChip(
                                    label = "Random",
                                    selected = false,
                                    leadingIcon = Icons.Default.Shuffle,
                                    modifier = Modifier.nanamiRememberFocus("msort_rand", sortBarMemory).then(sortBarVerticalNav),
                                    onClick = { sortedList.randomOrNull()?.let(open) },
                                )
                            }
                        }

                        if (sortedList.isEmpty()) {
                            if (pageRefs.isNotEmpty() && kindFilter == null) {
                                EmptyState("Couldn't load your saved titles offline.") {
                                    resolvedByCategory.remove(activeCat)
                                    listRetry++
                                }
                            } else {
                                EmptyState(
                                    when (activeCat) {
                                        MoviesLibraryCategory.WATCHING -> "Movies and shows you are currently watching appear here."
                                        MoviesLibraryCategory.PLAN -> "Tap + My List on any movie or show to save it here."
                                        MoviesLibraryCategory.COMPLETED -> "Completed movies and series appear here."
                                        MoviesLibraryCategory.HOLD -> "No titles marked On Hold yet."
                                        MoviesLibraryCategory.DROPPED -> "No titles marked Dropped."
                                        else -> "Nothing in this list yet."
                                    }
                                )
                            }
                        } else {
                            // Tapping ANY card in My List ALWAYS opens the Info screen (just like Nanami Anime!)
                            PosterGrid(
                                titles = sortedList,
                                ratings = ratings,
                                watchedRefs = if (activeCat == MoviesLibraryCategory.COMPLETED) emptySet() else watchedRefs,
                                open = open,
                                focusMemory = listGridMemory,
                                onEscapeUp = jumpToSortBar,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MoviesCastInfoNoticeCard(modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(8.dp),
        color = Color(0xFF14151B),
        border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.4f)),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Default.Tv,
                contentDescription = null,
                tint = NetflixRed,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = "Casting only works on Downloaded Content. To directly access content from the catalog, install this app on your Android TV.",
                color = Color(0xFFD8DBE6),
                fontSize = 12.sp,
                lineHeight = 16.sp,
            )
        }
    }
}

@Composable
private fun MoviesDownloadsVaultTab(
    downloads: List<MovieDownload>,
    history: List<WatchProgress>,
    watchedRefs: Set<TitleRef>,
    onOpenTitle: (MovieTitle) -> Unit,
    onPlayOffline: (MovieTitle, MovieEpisode?, File) -> Unit,
    onCastOffline: (MovieDownload) -> Unit = {},
    activeCastKey: String? = null,
    focusMemory: NanamiFocusMemory? = null,
    onEscapeUp: (() -> Boolean)? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberDeviceFormFactor()
    val posterMinSize = if (formFactor == NanamiDeviceFormFactor.PHONE) 124.dp else 156.dp
    val vault = MoviesDownloadVault
    var bulkDeleteGroup by remember { mutableStateOf<List<MovieDownload>?>(null) }

    fun isDownloadWatched(item: MovieDownload): Boolean {
        val ep = item.episode
        return if (ep == null) {
            item.title.ref in watchedRefs || history.any {
                it.title == item.title.ref && it.season == null && it.episode == null && it.completed
            }
        } else if (item.coveredEpisodes.isNotEmpty()) {
            item.coveredEpisodes.all { coveredNum ->
                history.any {
                    it.title == item.title.ref &&
                        it.season == ep.season &&
                        it.episode == coveredNum &&
                        it.completed
                }
            }
        } else {
            history.any {
                it.title == item.title.ref &&
                    it.season == ep.season &&
                    it.episode == ep.episode &&
                    it.completed
            }
        }
    }

    if (downloads.isEmpty()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (!isDesktopDevice()) {
                MoviesCastInfoNoticeCard(
                    modifier = Modifier.padding(horizontal = PagePadding, vertical = 12.dp),
                )
            }
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(28.dp),
                ) {
                    Icon(Icons.Default.DownloadForOffline, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(46.dp))
                    Text("No Downloads Yet", color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Bold)
                    Text(
                        if (isDesktopDevice()) "Click Download on any movie or episode to watch offline."
                        else "Tap Download on any movie or episode to watch offline or cast to your TV.",
                        color = NetflixTextMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
        return
    }

    val queueItems = remember(downloads) {
        downloads.filter { it.state != MovieDownloadState.COMPLETE }
            .sortedWith(
                compareBy<MovieDownload> {
                    when (it.state) {
                        MovieDownloadState.DOWNLOADING -> 0
                        MovieDownloadState.QUEUED -> 1
                        MovieDownloadState.WAITING_FOR_NETWORK, MovieDownloadState.WAITING_FOR_WIFI -> 2
                        MovieDownloadState.PAUSED -> 3
                        MovieDownloadState.FAILED -> 4
                        else -> 5
                    }
                }.thenByDescending { it.requestedAt }
            )
    }
    val hasResumableQueue = remember(queueItems) {
        queueItems.any { it.isPaused || it.isWaiting || it.state == MovieDownloadState.FAILED || it.state == MovieDownloadState.CANCELLED }
    }
    val completedDownloads = remember(downloads) {
        downloads.filter { it.state == MovieDownloadState.COMPLETE }
    }
    val grouped = remember(completedDownloads) {
        completedDownloads.groupBy { it.title.imdbId }.values
            .sortedByDescending { group -> group.maxOf { it.requestedAt } }
    }
    val totalBytes = remember(completedDownloads) {
        completedDownloads.sumOf { it.progress?.total ?: 0L }
    }

    bulkDeleteGroup?.let { targetGroup ->
        val first = targetGroup.first()
        val isSingleMovie = targetGroup.size == 1 && first.title.kind == MovieKind.MOVIE
        val activeInGroup = targetGroup.count { it.isInProgressOrWaiting }
        val groupBytes = targetGroup.filter { it.state == MovieDownloadState.COMPLETE }.sumOf { it.progress?.total ?: 0L }
        val sizeSuffix = groupBytes.takeIf { it > 0L }?.let { " (${Formatter.formatFileSize(context, it)})" }.orEmpty()
        val bodyText = buildString {
            if (isSingleMovie) {
                append("Remove the saved download for ${first.title.title}$sizeSuffix?")
            } else {
                val noun = if (targetGroup.size == 1) "download" else "downloads"
                append("Remove all ${targetGroup.size} $noun for ${first.title.title}$sizeSuffix?")
            }
            if (activeInGroup > 0) {
                append("\n\nActive or queued downloads for this title will also be canceled.")
            }
        }
        AlertDialog(
            onDismissRequest = { bulkDeleteGroup = null },
            containerColor = NetflixSurface,
            title = {
                Text(
                    text = if (isSingleMovie) "Delete Download?" else "Delete Series Downloads?",
                    color = Color.White,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = { Text(text = bodyText, color = NetflixTextMuted) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val imdbId = first.title.imdbId
                        val titleName = first.title.title
                        bulkDeleteGroup = null
                        scope.launch {
                            val removed = runCatching { vault.deleteAllForTitle(context, imdbId) }.getOrDefault(0)
                            if (removed > 0) {
                                Toast.makeText(
                                    context,
                                    if (removed == 1) "Removed download for $titleName"
                                    else "Removed $removed downloads for $titleName",
                                    Toast.LENGTH_SHORT,
                                ).show()
                            }
                        }
                    },
                ) {
                    Text(
                        text = if (targetGroup.size > 1) "Delete All (${targetGroup.size})" else "Delete",
                        color = NetflixRed,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { bulkDeleteGroup = null }) {
                    Text("Cancel", color = Color.White)
                }
            },
        )
    }

    val miniBottom = LocalNanamiMiniplayerBottomPadding.current
    val dlGridState = rememberLazyGridState()
    LazyVerticalGrid(
        state = dlGridState,
        columns = GridCells.Adaptive(posterMinSize),
        modifier = Modifier
            .fillMaxSize()
            .nanamiDragScroll(dlGridState, Orientation.Vertical),
        contentPadding = PaddingValues(start = PagePadding, end = PagePadding, top = 12.dp, bottom = 12.dp + miniBottom),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }, key = "dl_cast_notice") {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!isDesktopDevice()) {
                    MoviesCastInfoNoticeCard()
                }
                if (completedDownloads.isNotEmpty()) {
                    Text(
                        text = "${completedDownloads.size} saved • ${Formatter.formatFileSize(context, totalBytes)} • Hold a cover to delete",
                        fontSize = 12.sp,
                        color = NetflixTextMuted,
                    )
                }
            }
        }

        // Active, Queued, Waiting for Network, Paused & Failed Download Manager Queue!
        if (queueItems.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, key = "dl_queue_header") {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Active & Queued (${queueItems.size})",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                    )
                    if (hasResumableQueue) {
                        TextButton(
                            onClick = { scope.launch { runCatching { vault.resumeAll(context) } } },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                            modifier = Modifier
                                .nanamiVerticalNav(onUp = onEscapeUp)
                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp),
                        ) {
                            Icon(Icons.Default.PlayArrow, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(3.dp))
                            Text("Resume All", color = NetflixRed, fontWeight = FontWeight.ExtraBold, fontSize = 12.5.sp)
                        }
                    }
                }
            }

            items(queueItems, span = { GridItemSpan(maxLineSpan) }, key = { "dl_q_${it.key}" }) { item ->
                VaultDownloadCard(
                    item = item,
                    isActiveCast = activeCastKey == item.key,
                    isWatched = isDownloadWatched(item),
                    onPlay = {
                        val file = vault.completedFile(context, item)
                        if (file != null) onPlayOffline(vault.cachedTitle(item.title.imdbId) ?: item.title, item.episode, file)
                        else onOpenTitle(vault.cachedTitle(item.title.imdbId) ?: item.title)
                    },
                    onCast = { onCastOffline(item) },
                    onPause = { scope.launch { runCatching { vault.pause(context, item.key) } } },
                    onResume = { scope.launch { runCatching { vault.resume(context, item.key) } } },
                    onCancel = { scope.launch { runCatching { vault.cancel(context, item.key) } } },
                    onRetry = { scope.launch { runCatching { vault.retry(context, item) } } },
                    onDelete = { scope.launch { runCatching { vault.delete(context, item) } } },
                )
            }
        }

        if (grouped.isNotEmpty()) {
            if (queueItems.isNotEmpty()) {
                item(span = { GridItemSpan(maxLineSpan) }, key = "dl_saved_header") {
                    Text(
                        text = "Saved Offline (${completedDownloads.size})",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.ExtraBold,
                        color = Color.White,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
            }

            itemsIndexed(grouped, key = { _, it -> "dl_grp_${it.first().title.imdbId}" }) { idx, group ->
                val first = group.first()
                val readyCount = group.size
                val watchedCount = group.count(::isDownloadWatched)
                val allWatched = readyCount > 0 && watchedCount >= readyCount
                val isSingleMovie = readyCount == 1 && first.title.kind == MovieKind.MOVIE
                val subLabel = when {
                    isSingleMovie -> first.progress?.total?.let { Formatter.formatFileSize(context, it) } ?: "Ready offline"
                    !allWatched && watchedCount > 0 -> "$readyCount Saved • $watchedCount/$readyCount Watched"
                    readyCount == 1 -> "1 Episode Saved"
                    else -> "$readyCount Episodes Saved"
                }
                Box(modifier = Modifier.animateItem()) {
                    NetflixPosterCard(
                        title = first.title,
                        watched = allWatched,
                        subtitleOverride = subLabel,
                        modifier = Modifier.nanamiGridItemFocus(
                            cardIndex = idx,
                            totalCards = grouped.size,
                            itemKey = "dl_grp_${first.title.imdbId}",
                            keyForIndex = { i -> "dl_grp_${grouped[i].first().title.imdbId}" },
                            gridState = dlGridState,
                            memory = focusMemory,
                            onEscapeUp = if (queueItems.isEmpty()) onEscapeUp else null,
                        ),
                        onClick = { onOpenTitle(vault.cachedTitle(first.title.imdbId) ?: first.title) },
                        onLongClick = { bulkDeleteGroup = group },
                    )
                }
            }
        }
    }
}

@Composable
private fun VaultDownloadCard(
    item: MovieDownload,
    isActiveCast: Boolean = false,
    isWatched: Boolean = false,
    resumeFraction: Float? = null,
    onPlay: () -> Unit,
    onCast: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onCancel: () -> Unit,
    onRetry: () -> Unit,
    onDelete: () -> Unit,
) {
    val context = LocalContext.current
    val pairingVersion by MoviesSeasonPairingResolver.version.collectAsState()
    val rawPct = item.progress?.fraction ?: 0f
    val animPct by animateFloatAsState(targetValue = rawPct, animationSpec = tween(250), label = "vault_pct")
    val isComplete = item.state == MovieDownloadState.COMPLETE
    val displayTitle = remember(item, pairingVersion) {
        if (item.episode != null) "${item.title.title} · ${item.label}" else item.title.title
    }

    NetflixCard(
        modifier = Modifier.fillMaxWidth(),
        border = when {
            item.isWaiting -> NetflixGold.copy(alpha = 0.65f)
            item.state == MovieDownloadState.FAILED -> Color(0xFFFF8A80).copy(alpha = 0.65f)
            item.state == MovieDownloadState.DOWNLOADING -> NetflixRed.copy(alpha = 0.7f)
            else -> NetflixBorder
        },
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(6.dp))
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp, focusedScale = 1.01f)
                        .clickable(onClick = onPlay),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                Box(
                    modifier = Modifier
                        .width(104.dp)
                        .aspectRatio(16f / 9f)
                        .clip(RoundedCornerShape(4.dp))
                        .background(NetflixSurface),
                    contentAlignment = Alignment.Center,
                ) {
                    CrossfadeArtwork(
                        model = item.segmentThumbnail ?: item.episode?.thumbnail ?: item.title.backdrop ?: item.title.poster,
                        contentDescription = item.title.title,
                        modifier = Modifier.fillMaxSize(),
                    )
                    if (isWatched) {
                        Surface(
                            shape = CircleShape,
                            color = Color(0xD8000000),
                            border = BorderStroke(1.dp, NetflixMatchGreen),
                            modifier = Modifier.align(Alignment.TopEnd).padding(4.dp).size(20.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Default.Check, contentDescription = "Watched", tint = NetflixMatchGreen, modifier = Modifier.size(13.dp))
                            }
                        }
                    } else if (resumeFraction != null) {
                        Box(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(3.dp)
                                .background(Color(0x88000000)),
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth(resumeFraction)
                                    .fillMaxHeight()
                                    .background(NetflixRed),
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        text = displayTitle,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isWatched) Color(0xFFD5D8E0) else Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val statusText = when (item.state) {
                        MovieDownloadState.COMPLETE -> item.progress?.total?.let { Formatter.formatFileSize(context, it) } ?: "Ready offline"
                        MovieDownloadState.QUEUED -> item.message ?: "Queued for download"
                        MovieDownloadState.DOWNLOADING -> item.message ?: "Downloading ${(rawPct * 100).toInt()}%"
                        MovieDownloadState.PAUSED -> item.message ?: "Paused"
                        MovieDownloadState.WAITING_FOR_NETWORK -> item.message ?: "Waiting for internet (auto-resumes)…"
                        MovieDownloadState.WAITING_FOR_WIFI -> item.message ?: "Waiting for Wi-Fi (auto-resumes)…"
                        MovieDownloadState.FAILED -> item.message ?: "Download failed"
                        MovieDownloadState.CANCELLED -> "Canceled"
                    }
                    Text(
                        text = statusText,
                        fontSize = 11.5.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        color = when (item.state) {
                            MovieDownloadState.COMPLETE -> NetflixMatchGreen
                            MovieDownloadState.FAILED -> Color(0xFFFF8A80)
                            MovieDownloadState.WAITING_FOR_NETWORK, MovieDownloadState.WAITING_FOR_WIFI -> NetflixGold
                            MovieDownloadState.PAUSED -> Color(0xFFD0D4DE)
                            else -> NetflixRed
                        },
                    )
                }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    when {
                        item.isActive -> {
                            IconButton(onClick = onPause, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(Icons.Default.Pause, contentDescription = "Pause", tint = Color.White)
                            }
                            IconButton(onClick = onCancel, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(Icons.Default.Close, contentDescription = "Cancel", tint = NetflixTextMuted)
                            }
                        }
                        item.isPaused || item.isWaiting -> {
                            IconButton(onClick = onResume, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(Icons.Default.PlayArrow, contentDescription = "Resume", tint = NetflixMatchGreen)
                            }
                            IconButton(onClick = onDelete, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove", tint = NetflixTextMuted)
                            }
                        }
                        isComplete -> {
                            IconButton(onClick = onCast, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(
                                    imageVector = if (isActiveCast) Icons.Default.CastConnected else Icons.Default.Cast,
                                    contentDescription = "Cast to TV",
                                    tint = if (isActiveCast) NetflixRed else Color.White,
                                )
                            }
                            IconButton(onClick = onDelete, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Delete", tint = NetflixTextMuted)
                            }
                        }
                        else -> {
                            IconButton(onClick = onRetry, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(Icons.Default.Refresh, contentDescription = "Retry", tint = NetflixRed)
                            }
                            IconButton(onClick = onDelete, modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp)) {
                                Icon(Icons.Default.DeleteOutline, contentDescription = "Remove", tint = NetflixTextMuted)
                            }
                        }
                    }
                }
            }

            if (item.state == MovieDownloadState.DOWNLOADING || (rawPct > 0f && (item.isPaused || item.isWaiting))) {
                Spacer(Modifier.height(8.dp))
                val barColor = when {
                    item.isWaiting -> NetflixGold
                    item.isPaused -> Color(0xFF8C92A4)
                    else -> NetflixRed
                }
                if (item.state == MovieDownloadState.DOWNLOADING && item.progress?.fraction == null) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = barColor,
                        trackColor = NetflixBorder,
                    )
                } else {
                    LinearProgressIndicator(
                        progress = { animPct },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = barColor,
                        trackColor = NetflixBorder,
                    )
                }
            }
        }
    }
}

// ============================================================================
// 3. UNIFIED SEARCH & EXPLORE HUB (Clean Single-Row Category Strip!)
// ============================================================================
@Composable
internal fun MoviesSearchScreen(
    catalog: MoviesCatalog,
    saved: Set<TitleRef>,
    recent: List<WatchProgress>,
    ratings: Map<TitleRef, Int>,
    watchedRefs: Set<TitleRef> = emptySet(),
    isLoggedIn: Boolean,
    username: String?,
    hideMature: Boolean,
    @Suppress("UNUSED_PARAMETER") onConnectClick: () -> Unit,
    open: (MovieTitle) -> Unit,
) {
    val formFactor = rememberDeviceFormFactor()
    val posterMinSize = if (formFactor == NanamiDeviceFormFactor.PHONE) 134.dp else 156.dp
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val browseGridState = androidx.compose.foundation.lazy.grid.rememberLazyGridState()

    var query by rememberSaveable { mutableStateOf("") }
    var searchKindFilter by rememberSaveable { mutableStateOf<MovieKind?>(null) }
    var selectedCategory by rememberSaveable { mutableStateOf("For You") }

    val term = query.trim()
    var searchSubmit by remember(term) { mutableIntStateOf(0) }
    var searchResults by remember(term) { mutableStateOf<List<MovieTitle>>(emptyList()) }
    var isSearching by remember(term) { mutableStateOf(term.length >= 2) }
    var searchFailed by remember(term) { mutableStateOf(false) }

    val browseCache = remember { mutableStateMapOf<String, List<MovieTitle>>() }
    var isBrowseLoading by remember(selectedCategory) { mutableStateOf(selectedCategory !in browseCache) }
    var browseFailed by remember(selectedCategory) { mutableStateOf(false) }
    var browseRetry by remember { mutableIntStateOf(0) }

    fun dismissKeyboard() {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    LaunchedEffect(browseGridState.isScrollInProgress) {
        if (!isDesktopDevice() && formFactor != NanamiDeviceFormFactor.TV && browseGridState.isScrollInProgress) {
            dismissKeyboard()
        }
    }

    LaunchedEffect(term, searchSubmit) {
        if (term.length < 2) {
            isSearching = false
            searchFailed = false
            return@LaunchedEffect
        }
        isSearching = true
        searchFailed = false
        if (searchSubmit == 0) delay(280)
        attempt { catalog.search(term) }
            .onSuccess { searchResults = it.distinctBy(MovieTitle::ref) }
            .onFailure { searchFailed = true }
        isSearching = false
    }

    val seedRefs = remember(saved, recent) {
        (recent.map(WatchProgress::title) + saved).distinct().take(6)
    }

    // Never key on term.isEmpty() (stops re-shimmer on clear!), and isolate async children with supervisorScope so offline errors NEVER freeze on shimmer!
    LaunchedEffect(selectedCategory, browseRetry, seedRefs) {
        if (browseRetry == 0 && browseCache[selectedCategory]?.isNotEmpty() == true) {
            isBrowseLoading = false
            browseFailed = false
            return@LaunchedEffect
        }
        isBrowseLoading = true
        browseFailed = false
        val result = attempt {
            supervisorScope {
                suspend fun discoverSafe(kind: MovieKind, feed: MovieFeed, genre: String? = null, limit: Int = 20): List<MovieTitle> =
                    attempt { catalog.discover(kind, feed, genre = genre).titles.take(limit) }.getOrThrow()

                when (selectedCategory) {
                    "For You" -> {
                        val seedGenre = if (seedRefs.isNotEmpty()) {
                            catalog.resolve(seedRefs.take(3)).flatMap(MovieTitle::genres).firstOrNull()
                        } else null
                        MovieKind.entries.map { k -> async { discoverSafe(k, MovieFeed.POPULAR, seedGenre, 20) } }
                            .awaitAll().flatten()
                    }
                    "Trending Now" -> MovieKind.entries.map { k -> async { discoverSafe(k, MovieFeed.POPULAR, null, 20) } }.awaitAll().flatten()
                    "New Releases" -> MovieKind.entries.map { k -> async { discoverSafe(k, MovieFeed.NEW, null, 20) } }.awaitAll().flatten()
                    "Top Rated" -> MovieKind.entries.map { k -> async { discoverSafe(k, MovieFeed.TOP_RATED, null, 20) } }.awaitAll().flatten()
                    "Movies" -> discoverSafe(MovieKind.MOVIE, MovieFeed.POPULAR, null, 36)
                    "TV Shows" -> discoverSafe(MovieKind.SERIES, MovieFeed.POPULAR, null, 36)
                    "Cartoons" -> MovieKind.entries.map { k -> async { discoverSafe(k, MovieFeed.POPULAR, "Animation", 20) } }.awaitAll().flatten()
                    else -> MovieKind.entries.map { k -> async { discoverSafe(k, MovieFeed.POPULAR, selectedCategory, 20) } }.awaitAll().flatten()
                }.distinctBy(MovieTitle::ref)
            }
        }
        result.onSuccess { browseCache[selectedCategory] = it }
            .onFailure { browseFailed = true }
        isBrowseLoading = false
    }

    val isTheaterMode = rememberIsTheaterMode()
    val topBarActiveRequester = LocalTheaterTopBarActiveRequester.current
    val searchBarRequester = remember { FocusRequester() }
    val browseFirstChipRequester = remember { FocusRequester() }
    val searchFirstChipRequester = remember { FocusRequester() }
    val browseCatMemory = rememberNanamiFocusMemory()
    val searchFilterMemory = rememberNanamiFocusMemory()
    val browseGridMemory = rememberNanamiFocusMemory(selectedCategory)
    val searchGridMemory = rememberNanamiFocusMemory(term, searchKindFilter)
    val browseCatScroll = rememberScrollState()
    val jumpToSearchBar: () -> Boolean = {
        runCatching { searchBarRequester.requestFocus(); true }.getOrDefault(false)
    }
    val jumpToBrowseCats: () -> Boolean = {
        browseCatMemory.requestLast() || runCatching { browseFirstChipRequester.requestFocus(); true }.getOrDefault(false)
    }
    val jumpToSearchFilters: () -> Boolean = {
        searchFilterMemory.requestLast() || runCatching { searchFirstChipRequester.requestFocus(); true }.getOrDefault(false)
    }
    fun moveFocusBelowSearch() {
        keyboard?.hide()
        val jumped = if (term.length < 2) jumpToBrowseCats() else jumpToSearchFilters()
        if (!jumped) {
            focusManager.moveFocus(FocusDirection.Down)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(NetflixBlack), contentAlignment = Alignment.TopCenter) {
        Column(
            modifier = Modifier
                .widthIn(max = 980.dp)
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = 14.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        text = "Search movies, TV shows & cartoons…",
                        color = NetflixTextMuted,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        softWrap = false,
                    )
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = NetflixRed) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search", tint = Color.White)
                        }
                    }
                },
                shape = RoundedCornerShape(6.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = NetflixSurface,
                    unfocusedContainerColor = NetflixSurface,
                    focusedBorderColor = NetflixRed,
                    unfocusedBorderColor = NetflixBorder,
                    focusedTextColor = Color.White,
                    unfocusedTextColor = Color.White,
                    cursorColor = NetflixRed,
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    if (term.length >= 2) searchSubmit++
                    if (isTheaterMode || isDesktopDevice()) {
                        moveFocusBelowSearch()
                    } else {
                        dismissKeyboard()
                    }
                }),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 10.dp)
                    .focusRequester(searchBarRequester)
                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 6.dp, focusedScale = 1.0f)
                    .onPreviewKeyEvent { keyEvent ->
                        if (keyEvent.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                        when (keyEvent.key) {
                            Key.DirectionDown -> {
                                moveFocusBelowSearch()
                                true
                            }
                            Key.DirectionUp -> {
                                keyboard?.hide()
                                val jumpedTop = topBarActiveRequester?.let {
                                    runCatching { it.requestFocus(); true }.getOrDefault(false)
                                } == true
                                if (!jumpedTop) focusManager.moveFocus(FocusDirection.Up)
                                true
                            }
                            Key.Enter, Key.NumPadEnter -> {
                                if (term.length >= 2) searchSubmit++
                                if (isTheaterMode || isDesktopDevice()) {
                                    moveFocusBelowSearch()
                                    true
                                } else false
                            }
                            else -> false
                        }
                    },
            )

            if (term.length < 2) {
                val browseCatNav = Modifier.nanamiVerticalNav(
                    onUp = jumpToSearchBar,
                    onDown = { browseGridMemory.requestLast() },
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .nanamiDragScroll(browseCatScroll, Orientation.Horizontal)
                        .horizontalScroll(browseCatScroll)
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    browseCategories.forEachIndexed { idx, cat ->
                        NetflixChip(
                            label = cat,
                            selected = cat == selectedCategory,
                            modifier = Modifier
                                .then(if (idx == 0) Modifier.focusRequester(browseFirstChipRequester) else Modifier)
                                .nanamiRememberFocus("mcat_$cat", browseCatMemory)
                                .then(browseCatNav),
                            onClick = { selectedCategory = cat },
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = term.length < 2,
                transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(130)) },
                label = "movies_search_or_browse",
                modifier = Modifier.fillMaxSize(),
            ) { showingBrowseHub ->
                if (showingBrowseHub) {
                    val visibleBrowse = browseCache[selectedCategory].orEmpty().visible(hideMature)
                    val miniBottom = LocalNanamiMiniplayerBottomPadding.current
                    LazyVerticalGrid(
                        state = browseGridState,
                        columns = GridCells.Adaptive(posterMinSize),
                        modifier = Modifier.fillMaxSize(),
                        contentPadding = PaddingValues(top = 2.dp, bottom = 28.dp + miniBottom),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalArrangement = Arrangement.spacedBy(16.dp),
                    ) {

                        item(span = { GridItemSpan(maxLineSpan) }, key = "search_browse_title") {
                            val heading = when {
                                selectedCategory != "For You" -> selectedCategory
                                isLoggedIn && !username.isNullOrBlank() -> "For You, @$username"
                                isLoggedIn -> "For You"
                                seedRefs.isNotEmpty() -> "Recommended From Your List"
                                else -> "Top Picks"
                            }
                            Text(
                                text = heading,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }

                        when {
                            isBrowseLoading -> items(6, key = { "shimmer_$it" }) {
                                val shimmer = rememberShimmerBrush()
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .aspectRatio(2f / 3f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(shimmer),
                                )
                            }
                            browseFailed -> item(span = { GridItemSpan(maxLineSpan) }, key = "browse_err") {
                                EmptyState("Couldn't load this category.") { browseRetry++ }
                            }
                            visibleBrowse.isEmpty() -> item(span = { GridItemSpan(maxLineSpan) }, key = "browse_none") {
                                EmptyState("No titles matched in this category.")
                            }
                            else -> itemsIndexed(visibleBrowse, key = { _, it -> "br_${it.ref.key}" }) { idx, item ->
                                Box(modifier = Modifier.animateItem()) {
                                    NetflixPosterCard(
                                        title = item,
                                        userRating = ratings[item.ref] ?: 0,
                                        watched = item.ref in watchedRefs,
                                        modifier = Modifier.nanamiGridItemFocus(
                                            cardIndex = idx,
                                            totalCards = visibleBrowse.size,
                                            itemKey = "br_${item.ref.key}",
                                            keyForIndex = { i -> "br_${visibleBrowse[i].ref.key}" },
                                            gridState = browseGridState,
                                            memory = browseGridMemory,
                                            onEscapeUp = jumpToBrowseCats,
                                        ),
                                        onClick = {
                                            dismissKeyboard()
                                            open(item)
                                        },
                                    )
                                }
                            }
                        }
                    }
                } else {
                    val searchFilterNav = Modifier.nanamiVerticalNav(
                        onUp = jumpToSearchBar,
                        onDown = { searchGridMemory.requestLast() },
                    )
                    Column(modifier = Modifier.fillMaxSize()) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            NetflixChip(
                                label = "All",
                                selected = searchKindFilter == null,
                                modifier = Modifier
                                    .focusRequester(searchFirstChipRequester)
                                    .nanamiRememberFocus("msf_all", searchFilterMemory)
                                    .then(searchFilterNav),
                            ) { searchKindFilter = null }
                            NetflixChip(
                                label = "Movies",
                                selected = searchKindFilter == MovieKind.MOVIE,
                                modifier = Modifier
                                    .nanamiRememberFocus("msf_mov", searchFilterMemory)
                                    .then(searchFilterNav),
                            ) { searchKindFilter = MovieKind.MOVIE }
                            NetflixChip(
                                label = "TV Shows",
                                selected = searchKindFilter == MovieKind.SERIES,
                                modifier = Modifier
                                    .nanamiRememberFocus("msf_tv", searchFilterMemory)
                                    .then(searchFilterNav),
                            ) { searchKindFilter = MovieKind.SERIES }
                        }

                        val visibleSearch = searchResults.visible(hideMature)
                            .filter { searchKindFilter == null || it.kind == searchKindFilter }
                        when {
                            isSearching -> Loading()
                            searchFailed -> EmptyState("Couldn't search right now.") { searchSubmit++ }
                            visibleSearch.isEmpty() -> EmptyState("No movies or TV shows found for “$term”.")
                            else -> PosterGrid(
                                titles = visibleSearch,
                                ratings = ratings,
                                watchedRefs = watchedRefs,
                                open = {
                                    dismissKeyboard()
                                    open(it)
                                },
                                contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp),
                                focusMemory = searchGridMemory,
                                onEscapeUp = jumpToSearchFilters,
                            )
                        }
                    }
                }
            }
        }
    }
}

// ============================================================================
// 4. SHARED SHELVES & COLLECTION DRILLDOWN
// ============================================================================
@Composable
private fun MovieCollectionScreen(
    shelf: Shelf,
    catalog: MoviesCatalog,
    ratings: Map<TitleRef, Int>,
    history: List<WatchProgress>,
    hideMature: Boolean,
    onBack: () -> Unit,
    open: (MovieTitle) -> Unit,
) {
    var titles by remember(shelf) { mutableStateOf(emptyList<MovieTitle>()) }
    var offset by remember(shelf) { mutableStateOf<Int?>(0) }
    var request by remember(shelf) { mutableIntStateOf(0) }
    var loading by remember(shelf) { mutableStateOf(true) }
    var error by remember(shelf) { mutableStateOf(false) }
    val watchedRefs = remember(history) { history.filter(WatchProgress::completed).mapTo(mutableSetOf()) { it.title } }

    LaunchedEffect(shelf, request) {
        val start = offset ?: return@LaunchedEffect
        loading = true
        error = false
        attempt { catalog.discover(shelf.kind, shelf.feed, start, shelf.genre) }
            .onSuccess { next ->
                titles = (titles + next.titles).distinctBy(MovieTitle::ref)
                offset = next.nextOffset
            }
            .onFailure { error = true }
        loading = false
    }

    val visible = titles.visible(hideMature)
    Column(modifier = Modifier.fillMaxSize().background(NetflixBlack)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 20.dp),
            ) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back", tint = Color.White)
            }
            Text(
                text = shelf.label,
                fontWeight = FontWeight.ExtraBold,
                fontSize = 18.sp,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        when {
            loading && visible.isEmpty() -> Loading()
            error && visible.isEmpty() -> EmptyState("Couldn't load this collection.") { request++ }
            else -> PosterGrid(
                titles = visible,
                ratings = ratings,
                watchedRefs = watchedRefs,
                open = open,
                footer = if (offset != null) {
                    {
                        if (loading) CircularProgressIndicator(color = NetflixRed, modifier = Modifier.size(24.dp))
                        else TextButton(
                            onClick = { request++ },
                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp),
                        ) {
                            Text(if (error) "Try again" else "Load More", color = NetflixRed, fontWeight = FontWeight.Bold)
                        }
                    }
                } else null,
            )
        }
    }
}

@Composable
private fun MovieShelfArrowWrapper(
    rowState: LazyListState,
    itemCount: Int,
    showArrows: Boolean,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    Box(modifier = Modifier.fillMaxWidth()) {
        content()
        if (showArrows && itemCount > 1) {
            if (rowState.canScrollBackward) {
                Surface(
                    onClick = {
                        val target = (rowState.firstVisibleItemIndex - 4).coerceAtLeast(0)
                        scope.launch { rowState.animateScrollToItem(target) }
                    },
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xCC0C0D12),
                    border = BorderStroke(1.dp, NetflixBorder),
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 6.dp)
                        .width(34.dp)
                        .height(54.dp)
                        .focusProperties { canFocus = false },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, contentDescription = "Scroll Left", tint = Color.White)
                    }
                }
            }
            if (rowState.canScrollForward) {
                Surface(
                    onClick = {
                        val target = (rowState.firstVisibleItemIndex + 4).coerceAtMost((itemCount - 1).coerceAtLeast(0))
                        scope.launch { rowState.animateScrollToItem(target) }
                    },
                    shape = RoundedCornerShape(6.dp),
                    color = Color(0xCC0C0D12),
                    border = BorderStroke(1.dp, NetflixBorder),
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .padding(end = 6.dp)
                        .width(34.dp)
                        .height(54.dp)
                        .focusProperties { canFocus = false },
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = "Scroll Right", tint = Color.White)
                    }
                }
            }
        }
    }
}

@Composable
internal fun TitleShelf(
    label: String,
    titles: List<MovieTitle>,
    ratings: Map<TitleRef, Int> = emptyMap(),
    watchedRefs: Set<TitleRef> = emptySet(),
    posterWidth: androidx.compose.ui.unit.Dp = 142.dp,
    horizontalPad: androidx.compose.ui.unit.Dp = PagePadding,
    showArrows: Boolean = false,
    more: (() -> Unit)? = null,
    open: (MovieTitle) -> Unit,
) {
    val rowState = rememberLazyListState()
    Column(verticalArrangement = Arrangement.spacedBy(11.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = horizontalPad),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                modifier = Modifier.weight(1f),
                fontSize = 18.5.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
            )
            if (more != null) {
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 4.dp)
                        .clickable(onClick = more)
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Explore All", fontSize = 12.sp, fontWeight = FontWeight.Bold, color = NetflixRed)
                    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(16.dp))
                }
            }
        }
        MovieShelfArrowWrapper(
            rowState = rowState,
            itemCount = titles.size,
            showArrows = showArrows,
        ) {
            LazyRow(
                state = rowState,
                modifier = Modifier
                    .fillMaxWidth()
                    .nanamiDragScroll(rowState, Orientation.Horizontal),
                contentPadding = PaddingValues(horizontal = horizontalPad, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(titles, key = { it.ref.key }) { title ->
                    Box(modifier = Modifier.animateItem()) {
                        NetflixPosterCard(
                            title = title,
                            userRating = ratings[title.ref] ?: 0,
                            watched = title.ref in watchedRefs,
                            onClick = { open(title) },
                            modifier = Modifier.width(posterWidth),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PosterGrid(
    titles: List<MovieTitle>,
    ratings: Map<TitleRef, Int>,
    watchedRefs: Set<TitleRef>,
    open: (MovieTitle) -> Unit,
    contentPadding: PaddingValues = PaddingValues(horizontal = PagePadding, vertical = 12.dp),
    footer: (@Composable () -> Unit)? = null,
    focusMemory: NanamiFocusMemory? = null,
    onEscapeUp: (() -> Boolean)? = null,
) {
    val formFactor = rememberDeviceFormFactor()
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val gridMinSize = when {
        formFactor == NanamiDeviceFormFactor.PHONE -> 124.dp
        screenWidthDp >= 1280 -> 174.dp
        else -> 156.dp
    }
    val miniBottom = LocalNanamiMiniplayerBottomPadding.current
    val layoutDirection = LocalLayoutDirection.current
    val gridState = rememberLazyGridState()
    val effectiveMemory = focusMemory ?: rememberNanamiFocusMemory(titles.firstOrNull()?.ref?.key)
    val effectivePadding = PaddingValues(
        start = contentPadding.calculateStartPadding(layoutDirection),
        top = contentPadding.calculateTopPadding(),
        end = contentPadding.calculateEndPadding(layoutDirection),
        bottom = contentPadding.calculateBottomPadding() + miniBottom,
    )
    LazyVerticalGrid(
        state = gridState,
        columns = GridCells.Adaptive(gridMinSize),
        modifier = Modifier
            .fillMaxSize()
            .nanamiDragScroll(gridState, Orientation.Vertical),
        contentPadding = effectivePadding,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        itemsIndexed(titles, key = { _, it -> it.ref.key }) { idx, title ->
            Box(modifier = Modifier.animateItem()) {
                NetflixPosterCard(
                    title = title,
                    userRating = ratings[title.ref] ?: 0,
                    watched = title.ref in watchedRefs,
                    modifier = Modifier.nanamiGridItemFocus(
                        cardIndex = idx,
                        totalCards = titles.size,
                        itemKey = title.ref.key,
                        keyForIndex = { i -> titles[i].ref.key },
                        gridState = gridState,
                        memory = effectiveMemory,
                        onEscapeUp = onEscapeUp,
                    ),
                    onClick = { open(title) },
                )
            }
        }
        if (footer != null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(Modifier.fillMaxWidth().padding(10.dp), contentAlignment = Alignment.Center) { footer() }
            }
        }
    }
}

@Composable
internal fun Artwork(url: String?, modifier: Modifier) {
    CrossfadeArtwork(model = url, modifier = modifier)
}

@Composable
private fun Loading() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = NetflixRed)
    }
}

@Composable
private fun EmptyState(message: String, retry: (() -> Unit)? = null) {
    Box(Modifier.fillMaxSize().padding(PagePadding), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(message, color = NetflixTextMuted, textAlign = TextAlign.Center)
            if (retry != null) {
                TextButton(
                    onClick = retry,
                    modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 8.dp),
                ) {
                    Text("Try again", color = NetflixRed, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}

internal val MovieTitle.available: Boolean get() = releasedAt?.isAfter(Instant.now()) != true
internal val MovieEpisode.available: Boolean get() = releasedAt?.isAfter(Instant.now()) != true
internal fun List<MovieTitle>.visible(hideMature: Boolean): List<MovieTitle> = if (hideMature) filterNot(MovieTitle::isMature) else this
internal fun MovieTitle.subtitle(): String = listOfNotNull(year, certification, runtime, genres.firstOrNull()).joinToString("  •  ")

internal suspend fun MoviesCatalog.resolve(refs: List<TitleRef>): List<MovieTitle> = kotlinx.coroutines.coroutineScope {
    val limit = Semaphore(6)
    refs.map { ref -> async { limit.withPermit { attempt { details(ref.kind, ref.imdbId) }.getOrNull() } } }
        .mapNotNull { it.await() }
}

internal suspend fun <T> attempt(block: suspend () -> T): Result<T> = try {
    Result.success(block())
} catch (error: Exception) {
    if (error is CancellationException) throw error
    Result.failure(error)
}
