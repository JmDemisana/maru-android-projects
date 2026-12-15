package io.maru.manime.screens

import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding

import android.os.SystemClock
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.isDesktopDevice
import io.maru.manime.tv.isWidescreenWidth
import io.maru.manime.tv.nanamiDragScroll
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.nanamiGridItemFocus
import io.maru.manime.tv.nanamiRememberFocus
import io.maru.manime.tv.nanamiVerticalNav
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberIsTheaterMode
import io.maru.manime.tv.rememberNanamiFocusMemory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal const val HENTAI_BROWSE_CATEGORY = "Hentai"
internal const val HENTAI_CONFIRM_TOAST_MESSAGE =
    "Press this pill three times in a row to confirm that you want to see NSFW Anime suggestions."

internal fun nextHentaiConfirmTapState(
    previousCount: Int,
    lastTapAtMs: Long,
    nowMs: Long,
    maxIntervalMs: Long = 4_500L
): Pair<Int, Boolean> {
    val withinStreak = previousCount > 0 && lastTapAtMs > 0L && (nowMs - lastTapAtMs) in 0L..maxIntervalMs
    val nextCount = if (withinStreak) previousCount + 1 else 1
    return if (nextCount >= 3) 0 to true else nextCount to false
}

private val browseCategories = listOf(
    "For You", "Simulcast Calendar", "Trending Now", "Romance & CGDCT", "Music & Idols",
    "Slice of Life", "Action & Shounen", "Sci-Fi & Cyberpunk", "Fantasy", "Comedy"
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    anilistToken: String,
    browseItems: List<AnimeMedia> = emptyList(),
    hideNsfwContent: Boolean = true,
    nsfwEnabled: Boolean = !hideNsfwContent,
    isBrowseLoading: Boolean = false,
    browseLoadFailed: Boolean = false,
    onRetryBrowse: () -> Unit = {},
    isLoggedIn: Boolean = false,
    hasLocalSeeds: Boolean = false,
    username: String = "Guest",
    selectedBrowseCategory: String = "For You",
    onSelectBrowseCategory: (String) -> Unit = {},
    onLoginClick: () -> Unit = {},
    onAnimeClick: (AnimeMedia) -> Unit,
    onUserClick: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val formFactor = rememberDeviceFormFactor()
    val screenWidthDp = LocalConfiguration.current.screenWidthDp
    val isWidescreen = isWidescreenWidth(screenWidthDp)
    val posterMinSize = when {
        formFactor == NanamiDeviceFormFactor.PHONE -> 136.dp
        screenWidthDp >= 1280 -> 174.dp
        else -> 156.dp
    }
    val knownDubIds by KnownDubRegistry.dubbedIds.collectAsState()

    var query by rememberSaveable { mutableStateOf("") }
    var searchUsers by rememberSaveable { mutableStateOf(false) }
    var dubbedOnly by rememberSaveable { mutableStateOf(false) }
    var hentaiConfirmTapCount by remember { mutableIntStateOf(0) }
    var lastHentaiTapAtMs by remember { mutableLongStateOf(0L) }
    var activeHentaiToast by remember { mutableStateOf<Toast?>(null) }

    fun resetHentaiConfirmStreak() {
        hentaiConfirmTapCount = 0
        lastHentaiTapAtMs = 0L
    }
    val term = query.trim()
    val token = anilistToken.takeUnless { searchUsers || it.isBlank() }
    var submitCount by remember(term, searchUsers) { mutableIntStateOf(0) }
    var animeResults by remember(term, searchUsers, token, hideNsfwContent) { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var userResults by remember(term, searchUsers, token) { mutableStateOf<List<AniListProfile>>(emptyList()) }
    var isSearching by remember(term, searchUsers, token) { mutableStateOf(term.isNotEmpty()) }
    var isDebouncing by remember(term, searchUsers, token) { mutableStateOf(term.isNotEmpty()) }
    var searchFailed by remember(term, searchUsers, token) { mutableStateOf(false) }
    var searchError by remember(term, searchUsers, token) { mutableStateOf<Throwable?>(null) }
    var rateLimitCountdownSec by remember(term, searchUsers, token) { mutableIntStateOf(0) }
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val isTheaterMode = rememberIsTheaterMode()
    val topBarActiveRequester = LocalTheaterTopBarActiveRequester.current
    val searchBarRequester = remember { FocusRequester() }
    val belowSearchRequester = remember { FocusRequester() }
    val line2GenreRequester = remember { FocusRequester() }
    val line1Memory = rememberNanamiFocusMemory()
    val line2Memory = rememberNanamiFocusMemory()
    val browseGridMemory = rememberNanamiFocusMemory(selectedBrowseCategory, dubbedOnly)
    val resultsGridMemory = rememberNanamiFocusMemory(term, searchUsers, dubbedOnly)
    val browseGridState = rememberLazyGridState()
    val resultsGridState = rememberLazyGridState()
    val usersListState = rememberLazyListState()

    fun dismissKeyboard() {
        focusManager.clearFocus()
        keyboard?.hide()
    }

    fun moveFocusBelowSearch() {
        keyboard?.hide()
        val jumped = line1Memory.requestLast() || runCatching {
            belowSearchRequester.requestFocus()
            true
        }.getOrDefault(false)
        if (!jumped) {
            focusManager.moveFocus(FocusDirection.Down)
        }
    }

    LaunchedEffect(browseGridState.isScrollInProgress, resultsGridState.isScrollInProgress, usersListState.isScrollInProgress) {
        if (!isDesktopDevice() && formFactor != NanamiDeviceFormFactor.TV &&
            (browseGridState.isScrollInProgress || resultsGridState.isScrollInProgress || usersListState.isScrollInProgress)
        ) {
            dismissKeyboard()
        }
    }

    LaunchedEffect(term.isNotEmpty(), searchUsers, nsfwEnabled) {
        if (term.isNotEmpty() || searchUsers || !nsfwEnabled) {
            resetHentaiConfirmStreak()
        }
    }

    LaunchedEffect(term, searchUsers, token, submitCount, hideNsfwContent) {
        if (term.isEmpty()) return@LaunchedEffect
        isSearching = true
        searchFailed = false
        searchError = null
        rateLimitCountdownSec = 0
        try {
            if (submitCount == 0) delay(420)
            isDebouncing = false
            if (searchUsers) {
                userResults = withContext(Dispatchers.IO) {
                    AniListClient.searchUsers(term).distinctBy { it.id }
                }
            } else {
                animeResults = withContext(Dispatchers.IO) {
                    AniListClient.search(term, 1, 32, token, hideNsfwContent).results.distinctBy { it.mediaId }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            searchFailed = true
            searchError = e
            if (e is AniListRequestException && e.status == 429) {
                rateLimitCountdownSec = (e.retryAfterSeconds ?: 90).coerceAtLeast(1)
            }
        }
        isSearching = false
    }

    LaunchedEffect(searchFailed, searchError) {
        val err = searchError
        if (!searchFailed || err !is AniListRequestException || err.status != 429) return@LaunchedEffect
        while (rateLimitCountdownSec > 0) {
            delay(1_000L)
            rateLimitCountdownSec = (rateLimitCountdownSec - 1).coerceAtLeast(0)
        }
        if (searchFailed && term.isNotEmpty()) {
            submitCount++
        }
    }

    // Background stream dub check on visible search / browse items so new simuldubs flip to Dub | Sub!
    LaunchedEffect(term, animeResults, browseItems) {
        val pool = if (term.isNotEmpty()) animeResults else browseItems
        if (pool.isNotEmpty()) {
            KnownDubRegistry.verifyCandidatesInBackground(context, pool, maxProbes = 10)
        }
    }

    val filteredAnimeResults = remember(animeResults, dubbedOnly, knownDubIds) {
        if (!dubbedOnly) animeResults else animeResults.filter { it.hasEnglishDub || it.mediaId in knownDubIds }
    }
    val filteredBrowseItems = remember(browseItems, dubbedOnly, knownDubIds) {
        if (!dubbedOnly) browseItems else browseItems.filter { it.hasEnglishDub || it.mediaId in knownDubIds }
    }

    val isSimulcast = term.isEmpty() && selectedBrowseCategory == "Simulcast Calendar"
    val nowSec by produceState(System.currentTimeMillis() / 1000L, isSimulcast) {
        if (!isSimulcast) return@produceState
        while (true) {
            value = System.currentTimeMillis() / 1000L
            delay(60_000)
        }
    }

    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        val searchChipScroll = rememberScrollState()
        val browseCatScroll = rememberScrollState()
        val isShowingBrowseHub = term.isEmpty() && !searchUsers
        val activeGenreTarget = remember(selectedBrowseCategory, nsfwEnabled) {
            if (selectedBrowseCategory in browseCategories || (nsfwEnabled && selectedBrowseCategory == HENTAI_BROWSE_CATEGORY)) {
                selectedBrowseCategory
            } else {
                browseCategories.first()
            }
        }
        Column(
            modifier = Modifier
                .widthIn(max = 1480.dp)
                .fillMaxSize()
                .imePadding()
                .padding(horizontal = if (isWidescreen) 22.dp else 14.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = {
                    Text(
                        text = if (searchUsers) "Search AniList users…" else "Search anime…",
                        color = MaruTextMuted,
                        fontSize = 13.5.sp,
                        maxLines = 1,
                        softWrap = false
                    )
                },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, tint = CrunchyOrange) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 20.dp)
                        ) {
                            Icon(Icons.Default.Clear, contentDescription = "Clear search", tint = Color.White)
                        }
                    }
                },
                shape = RoundedCornerShape(6.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedContainerColor = CrunchySurface,
                    unfocusedContainerColor = CrunchySurface,
                    focusedBorderColor = CrunchyOrange,
                    unfocusedBorderColor = CrunchyBorder,
                    focusedTextColor = MaruTextStrong,
                    unfocusedTextColor = MaruTextStrong,
                    cursorColor = CrunchyOrange
                ),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = {
                    if (term.isNotBlank() && (isDebouncing || searchFailed)) submitCount++
                    if (isTheaterMode || isDesktopDevice()) {
                        moveFocusBelowSearch()
                    } else {
                        dismissKeyboard()
                    }
                }),
                singleLine = true,
                modifier = Modifier
                    .widthIn(max = 840.dp)
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .focusRequester(searchBarRequester)
                    .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 6.dp, focusedScale = 1.0f)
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
                                if (term.isNotBlank() && (isDebouncing || searchFailed)) submitCount++
                                if (isTheaterMode || isDesktopDevice()) {
                                    moveFocusBelowSearch()
                                    true
                                } else false
                            }
                            else -> false
                        }
                    }
            )

            // Line 1: Search Mode (Anime vs AniList Users) + Dubbed Filter Chips (always visible)
            val jumpToSearchBar: () -> Boolean = {
                runCatching { searchBarRequester.requestFocus(); true }.getOrDefault(false)
            }
            val jumpToLine1: () -> Boolean = {
                line1Memory.requestLast() || runCatching { belowSearchRequester.requestFocus(); true }.getOrDefault(false)
            }
            val jumpToLine2: () -> Boolean = {
                line2Memory.requestLast() || runCatching { line2GenreRequester.requestFocus(); true }.getOrDefault(false)
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .nanamiDragScroll(searchChipScroll, Orientation.Horizontal)
                    .horizontalScroll(searchChipScroll)
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val line1VerticalNav = Modifier.nanamiVerticalNav(
                    onUp = jumpToSearchBar,
                    onDown = {
                        if (isShowingBrowseHub) jumpToLine2()
                        else resultsGridMemory.requestLast()
                    }
                )
                CrunchyChip(
                    label = "Anime",
                    selected = !searchUsers,
                    modifier = Modifier
                        .focusRequester(belowSearchRequester)
                        .nanamiRememberFocus("l1_anime", line1Memory)
                        .then(line1VerticalNav),
                    onClick = {
                        resetHentaiConfirmStreak()
                        searchUsers = false
                    }
                )
                CrunchyChip(
                    label = "AniList Users",
                    selected = searchUsers,
                    modifier = Modifier
                        .nanamiRememberFocus("l1_users", line1Memory)
                        .then(line1VerticalNav),
                    onClick = {
                        resetHentaiConfirmStreak()
                        searchUsers = true
                    }
                )
                if (!searchUsers) {
                    CrunchyChip(
                        label = "Dubbed Only",
                        selected = dubbedOnly,
                        accent = CrunchyTeal,
                        modifier = Modifier
                            .nanamiRememberFocus("l1_dub", line1Memory)
                            .then(line1VerticalNav),
                        onClick = {
                            resetHentaiConfirmStreak()
                            dubbedOnly = !dubbedOnly
                        }
                    )
                }
            }

            // Line 2: Genre & Browse Category Strip (sibling to Line 1 so Up/Down never skips either filter row!)
            if (isShowingBrowseHub) {
                val line2VerticalNav = Modifier.nanamiVerticalNav(
                    onUp = jumpToLine1,
                    onDown = { browseGridMemory.requestLast() }
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .nanamiDragScroll(browseCatScroll, Orientation.Horizontal)
                        .horizontalScroll(browseCatScroll)
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    browseCategories.forEach { category ->
                        CrunchyChip(
                            label = category,
                            selected = category == selectedBrowseCategory,
                            modifier = Modifier
                                .then(if (category == activeGenreTarget) Modifier.focusRequester(line2GenreRequester) else Modifier)
                                .nanamiRememberFocus("l2_$category", line2Memory)
                                .then(line2VerticalNav),
                            onClick = {
                                resetHentaiConfirmStreak()
                                if (category != selectedBrowseCategory) onSelectBrowseCategory(category)
                            }
                        )
                    }
                    if (nsfwEnabled) {
                        val isHentaiSelected = selectedBrowseCategory == HENTAI_BROWSE_CATEGORY
                        CrunchyChip(
                            label = HENTAI_BROWSE_CATEGORY,
                            selected = isHentaiSelected,
                            modifier = Modifier
                                .then(if (activeGenreTarget == HENTAI_BROWSE_CATEGORY) Modifier.focusRequester(line2GenreRequester) else Modifier)
                                .nanamiRememberFocus("l2_$HENTAI_BROWSE_CATEGORY", line2Memory)
                                .then(line2VerticalNav),
                            onClick = {
                                if (isHentaiSelected) return@CrunchyChip
                                val now = SystemClock.elapsedRealtime()
                                val (nextCount, confirmed) = nextHentaiConfirmTapState(
                                    previousCount = hentaiConfirmTapCount,
                                    lastTapAtMs = lastHentaiTapAtMs,
                                    nowMs = now
                                )
                                hentaiConfirmTapCount = nextCount
                                lastHentaiTapAtMs = if (confirmed) 0L else now
                                activeHentaiToast?.cancel()
                                if (confirmed) {
                                    activeHentaiToast = null
                                    onSelectBrowseCategory(HENTAI_BROWSE_CATEGORY)
                                } else {
                                    activeHentaiToast = Toast.makeText(
                                        context,
                                        HENTAI_CONFIRM_TOAST_MESSAGE,
                                        Toast.LENGTH_SHORT
                                    ).also { it.show() }
                                }
                            }
                        )
                    }
                }
            }

            AnimatedContent(
                targetState = isShowingBrowseHub,
                transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(120)) },
                label = "search_or_browse",
                modifier = Modifier.fillMaxSize()
            ) { showingBrowseHub ->
                if (showingBrowseHub) {
                    val miniBottom = LocalNanamiMiniplayerBottomPadding.current
                    // ==================== EMBEDDED BROWSE HUB WHEN NOTHING IS SEARCHED ====================
                    LazyVerticalGrid(
                        state = browseGridState,
                        columns = GridCells.Adaptive(posterMinSize),
                        modifier = Modifier
                            .fillMaxSize()
                            .nanamiDragScroll(browseGridState, Orientation.Vertical),
                        contentPadding = PaddingValues(top = 2.dp, bottom = 28.dp + miniBottom),
                        horizontalArrangement = Arrangement.spacedBy(if (isWidescreen) 16.dp else 12.dp),
                        verticalArrangement = Arrangement.spacedBy(if (isWidescreen) 20.dp else 16.dp)
                    ) {

                        item(span = { GridItemSpan(maxLineSpan) }, key = "browse_header_row") {
                            val titleText = when {
                                selectedBrowseCategory == HENTAI_BROWSE_CATEGORY -> "NSFW Anime Suggestions"
                                selectedBrowseCategory != "For You" -> selectedBrowseCategory
                                isLoggedIn -> "For You, $username"
                                hasLocalSeeds -> "Recommended From Your Watchlist"
                                else -> "Popular & Trending Picks"
                            }
                            Text(
                                text = titleText,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.ExtraBold,
                                color = Color.White,
                                modifier = Modifier.padding(top = 4.dp)
                            )
                        }

                        if (!isLoggedIn && !hasLocalSeeds && selectedBrowseCategory == "For You") {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "browse_guest_hint") {
                                GlassCard(modifier = Modifier.fillMaxWidth()) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "Add shows to My Lists or connect AniList to personalize For You.",
                                            color = MaruTextMuted,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        TextButton(
                                            onClick = onLoginClick,
                                            modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                                        ) {
                                            Text("Connect", color = CrunchyOrange, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                        }

                        if (isBrowseLoading) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "browse_loading") {
                                if (filteredBrowseItems.isNotEmpty()) {
                                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth(), color = CrunchyOrange)
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 48.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator(color = CrunchyOrange)
                                    }
                                }
                            }
                        } else if (browseLoadFailed) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "browse_error") {
                                SearchMessage(
                                    describeAniListFailure(null, "Couldn't load this category."),
                                    "Try again",
                                    onRetryBrowse
                                )
                            }
                        } else if (filteredBrowseItems.isEmpty()) {
                            item(span = { GridItemSpan(maxLineSpan) }, key = "browse_empty") {
                                if (dubbedOnly && browseItems.isNotEmpty()) {
                                    SearchMessage(
                                        "No dubbed titles matched in this view.",
                                        "Show all titles"
                                    ) { dubbedOnly = false }
                                } else {
                                    SearchMessage("No titles found in this category.")
                                }
                            }
                        }

                        itemsIndexed(filteredBrowseItems, key = { _, it -> "browse_${it.mediaId}" }) { idx, media ->
                            val episodeAt = media.nextEpisodeAt
                            val episode = media.nextEpisode
                            val countdown = if (isSimulcast && episodeAt != null && episode != null && episodeAt > nowSec) {
                                val minutes = (episodeAt - nowSec + 59) / 60
                                val hours = minutes / 60
                                val relativeTime = when {
                                    hours >= 24 -> "${hours / 24}d ${hours % 24}h"
                                    hours >= 1 -> "${hours}h"
                                    else -> "${minutes}m"
                                }
                                "Ep $episode in $relativeTime"
                            } else null

                            Box {
                                PosterCard(
                                    media = media,
                                    modifier = Modifier.nanamiGridItemFocus(
                                        cardIndex = idx,
                                        totalCards = filteredBrowseItems.size,
                                        itemKey = "browse_${media.mediaId}",
                                        keyForIndex = { i -> "browse_${filteredBrowseItems[i].mediaId}" },
                                        gridState = browseGridState,
                                        memory = browseGridMemory,
                                        onEscapeUp = jumpToLine2,
                                    ),
                                    onClick = {
                                        dismissKeyboard()
                                        onAnimeClick(media)
                                    }
                                )
                                if (countdown != null) {
                                    Surface(
                                        color = CrunchyTeal,
                                        shape = MaruPillShape,
                                        modifier = Modifier
                                            .align(Alignment.TopEnd)
                                            .padding(6.dp)
                                    ) {
                                        Text(
                                            text = countdown,
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.ExtraBold,
                                            color = Color.Black,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else {
                    // ==================== ACTIVE SEARCH RESULTS ====================
                    when {
                        term.isEmpty() -> SearchMessage("Type an AniList username above to search profiles.")
                        isSearching -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = CrunchyOrange)
                        }
                        searchFailed -> SearchMessage(
                            describeAniListSearchFailure(
                                error = searchError,
                                countdownSeconds = rateLimitCountdownSec.takeIf { it > 0 }
                            ),
                            "Try again"
                        ) {
                            rateLimitCountdownSec = 0
                            submitCount++
                        }
                        searchUsers && userResults.isEmpty() -> SearchMessage("No AniList users matched your search.")
                        searchUsers -> LazyColumn(
                            state = usersListState,
                            modifier = Modifier
                                .widthIn(max = 960.dp)
                                .fillMaxSize()
                                .nanamiDragScroll(usersListState, Orientation.Vertical),
                            contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp + LocalNanamiMiniplayerBottomPadding.current),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(userResults, key = { it.id }) { user ->
                                UserCardRow(user = user, onClick = {
                                    dismissKeyboard()
                                    onUserClick(user.name)
                                })
                            }
                        }
                        animeResults.isEmpty() -> SearchMessage("No anime matched your search.")
                        filteredAnimeResults.isEmpty() -> SearchMessage(
                            "None of these results have an English dub.",
                            "Show all results"
                        ) { dubbedOnly = false }
                        else -> LazyVerticalGrid(
                            state = resultsGridState,
                            columns = GridCells.Adaptive(posterMinSize),
                            modifier = Modifier
                                .fillMaxSize()
                                .nanamiDragScroll(resultsGridState, Orientation.Vertical),
                            contentPadding = PaddingValues(top = 6.dp, bottom = 28.dp + LocalNanamiMiniplayerBottomPadding.current),
                            horizontalArrangement = Arrangement.spacedBy(if (isWidescreen) 16.dp else 12.dp),
                            verticalArrangement = Arrangement.spacedBy(if (isWidescreen) 20.dp else 16.dp)
                        ) {
                            itemsIndexed(filteredAnimeResults, key = { _, it -> it.mediaId }) { idx, media ->
                                PosterCard(
                                    media = media,
                                    modifier = Modifier.nanamiGridItemFocus(
                                        cardIndex = idx,
                                        totalCards = filteredAnimeResults.size,
                                        itemKey = media.mediaId,
                                        keyForIndex = { i -> filteredAnimeResults[i].mediaId },
                                        gridState = resultsGridState,
                                        memory = resultsGridMemory,
                                        onEscapeUp = jumpToLine1,
                                    ),
                                    onClick = {
                                        dismissKeyboard()
                                        onAnimeClick(media)
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CrunchyChip(
    label: String,
    selected: Boolean,
    accent: Color = CrunchyOrange,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(6.dp),
        color = if (selected) accent else CrunchyCardBg,
        border = BorderStroke(1.dp, if (selected) accent else CrunchyBorder),
        modifier = modifier.nanamiFocusHighlight(accent, cornerRadius = 6.dp)
    ) {
        Text(
            text = label,
            fontSize = 12.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
            color = if (selected) Color.Black else Color.White,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
        )
    }
}

@Composable
private fun SearchMessage(message: String, action: String? = null, onAction: () -> Unit = {}) {
    Box(modifier = Modifier.fillMaxWidth().padding(vertical = 36.dp), contentAlignment = Alignment.Center) {
        Column(
            modifier = Modifier
                .widthIn(max = 520.dp)
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(message, color = MaruTextMuted, textAlign = TextAlign.Center)
            if (action != null) {
                TextButton(
                    onClick = onAction,
                    modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 8.dp)
                ) {
                    Text(action, color = CrunchyOrange, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
