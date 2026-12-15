package io.maru.manime.desktop

import io.maru.manime.*
import io.maru.manime.desktop.engine.*
import io.maru.manime.desktop.ui.MainTab
import io.maru.manime.extensions.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import java.io.File
import kotlin.math.roundToLong

sealed interface DesktopRoute {
    data class Tab(val tab: MainTab) : DesktopRoute
    data class SeriesDetail(val media: AnimeMedia) : DesktopRoute
}

data class HomeShelfData(
    val title: String,
    val items: List<AnimeMedia>
)

data class SeriesDetailState(
    val media: AnimeMedia,
    val loading: Boolean = true,
    val mappings: AnimeIdMappings? = null,
    val episodes: List<CrunchyEpisodeMeta> = emptyList(),
    val dubSchedule: DubScheduleInfo? = null,
    val cast: List<CastMember> = emptyList(),
    val friends: List<FriendAnimeStatus> = emptyList(),
    val similar: List<AnimeMedia> = emptyList(),
    val error: String? = null
)

data class WatchSessionState(
    val media: AnimeMedia,
    val episodes: List<CrunchyEpisodeMeta>,
    val currentEpisode: CrunchyEpisodeMeta,
    val mappings: AnimeIdMappings? = null,
    val dubSchedule: DubScheduleInfo? = null,
    val streams: List<StreamLink> = emptyList(),
    val selectedStream: StreamLink? = null,
    val isOfflineFile: Boolean = false,
    val offlineFilePath: String? = null,
    val resolvingStreams: Boolean = false,
    val resolveMessage: String = "Finding fastest anime source...",
    val resolveError: String? = null,
    val externalSubtitles: List<ExternalSubtitleItem> = emptyList(),
    val loadingExternalSubs: Boolean = false,
    val skipIntervals: List<AniSkipInterval> = emptyList(),
    val advisory: ContentAdvisory? = null,
    val showAdvisory: Boolean = false,
    val slowBufferingDetected: Boolean = false,
    val slowBufferingDismissed: Boolean = false,
    val isMinimized: Boolean = false,
    val isFullscreen: Boolean = false,
    val isPip: Boolean = false,
    val settingsSheetOpen: Boolean = false,
    val clipStudioOpen: Boolean = false,
    val aspectCrop: Boolean = false,
    val subtitleDelaySec: Double = 0.0,
    val progressSyncedForEpisode: Boolean = false
)

data class UndubbedPromptState(
    val media: AnimeMedia,
    val episodes: List<CrunchyEpisodeMeta>,
    val episode: CrunchyEpisodeMeta,
    val mappings: AnimeIdMappings?,
    val dubSchedule: DubScheduleInfo?
)

data class UpdateUiState(
    val checking: Boolean = false,
    val installing: Boolean = false,
    val progressPercent: Int = 0,
    val statusText: String? = null,
    val availableRelease: DesktopReleaseCheck? = null
)

/**
 * Central state coordinator for Nanami Anime Desktop (KMP), reusing Android's exact
 * AniListClient, CrunchyrollStreamEngine, AniScheduleRepository, AdultStreamFallback,
 * HstreamResolver, and libtorrent4j streaming/download engines.
 */
class NanamiDesktopController(
    val mpv: LibMpvPlayer,
    private val scope: CoroutineScope
) {
    val prefs: StateFlow<DesktopPreferences> = DesktopStore.prefs
    val mpvState: StateFlow<MpvPlaybackState> = mpv.state
    val videoFrame: StateFlow<RenderedVideoFrame?> = mpv.frame
    val streamStatus: StateFlow<DesktopStreamStatus> = DesktopTorrentEngine.streamStatus
    val downloads: StateFlow<List<DesktopOfflineEpisode>> = DesktopTorrentEngine.downloads

    private val _routeStack = MutableStateFlow<List<DesktopRoute>>(listOf(DesktopRoute.Tab(MainTab.HOME)))
    val routeStack: StateFlow<List<DesktopRoute>> = _routeStack.asStateFlow()

    val currentRoute: StateFlow<DesktopRoute> = _routeStack
        .map { it.lastOrNull() ?: DesktopRoute.Tab(MainTab.HOME) }
        .stateIn(scope, SharingStarted.Eagerly, DesktopRoute.Tab(MainTab.HOME))

    // Home state
    private val _homeLoading = MutableStateFlow(true)
    val homeLoading: StateFlow<Boolean> = _homeLoading.asStateFlow()
    private val _homeFilter = MutableStateFlow("ALL")
    val homeFilter: StateFlow<String> = _homeFilter.asStateFlow()
    private val _heroItems = MutableStateFlow<List<AnimeMedia>>(emptyList())
    val heroItems: StateFlow<List<AnimeMedia>> = _heroItems.asStateFlow()
    private val _homeShelves = MutableStateFlow<List<HomeShelfData>>(emptyList())
    val homeShelves: StateFlow<List<HomeShelfData>> = _homeShelves.asStateFlow()

    // Lists state
    private val _userLists = MutableStateFlow<Map<String, List<AnimeMedia>>>(emptyMap())
    val userLists: StateFlow<Map<String, List<AnimeMedia>>> = _userLists.asStateFlow()
    private val _listsLoading = MutableStateFlow(false)
    val listsLoading: StateFlow<Boolean> = _listsLoading.asStateFlow()

    // Search state
    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()
    private val _searchGenre = MutableStateFlow<String?>(null)
    val searchGenre: StateFlow<String?> = _searchGenre.asStateFlow()
    private val _searchFormat = MutableStateFlow<String?>(null)
    val searchFormat: StateFlow<String?> = _searchFormat.asStateFlow()
    private val _searchSort = MutableStateFlow("TRENDING_DESC")
    val searchSort: StateFlow<String> = _searchSort.asStateFlow()
    private val _searchAdult = MutableStateFlow(false)
    val searchAdult: StateFlow<Boolean> = _searchAdult.asStateFlow()
    private val _searchResults = MutableStateFlow<List<AnimeMedia>>(emptyList())
    val searchResults: StateFlow<List<AnimeMedia>> = _searchResults.asStateFlow()
    private val _searchPage = MutableStateFlow(1)
    private val _searchHasMore = MutableStateFlow(false)
    val searchHasMore: StateFlow<Boolean> = _searchHasMore.asStateFlow()
    private val _searchLoading = MutableStateFlow(false)
    val searchLoading: StateFlow<Boolean> = _searchLoading.asStateFlow()
    private val _searchError = MutableStateFlow<String?>(null)
    val searchError: StateFlow<String?> = _searchError.asStateFlow()

    // Social state
    private val _socialFollowingOnly = MutableStateFlow(false)
    val socialFollowingOnly: StateFlow<Boolean> = _socialFollowingOnly.asStateFlow()
    private val _activities = MutableStateFlow<List<AniListActivity>>(emptyList())
    val activities: StateFlow<List<AniListActivity>> = _activities.asStateFlow()
    private val _socialLoading = MutableStateFlow(false)
    val socialLoading: StateFlow<Boolean> = _socialLoading.asStateFlow()

    // Series detail state
    private val _detailState = MutableStateFlow<SeriesDetailState?>(null)
    val detailState: StateFlow<SeriesDetailState?> = _detailState.asStateFlow()

    // Active watch session
    private val _watchSession = MutableStateFlow<WatchSessionState?>(null)
    val watchSession: StateFlow<WatchSessionState?> = _watchSession.asStateFlow()

    // Prompts, Dialogs, Toasts
    private val _undubbedPrompt = MutableStateFlow<UndubbedPromptState?>(null)
    val undubbedPrompt: StateFlow<UndubbedPromptState?> = _undubbedPrompt.asStateFlow()

    private val _showWhatsNew = MutableStateFlow(false)
    val showWhatsNew: StateFlow<Boolean> = _showWhatsNew.asStateFlow()

    private val _remoteNotice = MutableStateFlow<DesktopRemoteNotice?>(null)
    val remoteNotice: StateFlow<DesktopRemoteNotice?> = _remoteNotice.asStateFlow()

    private val _updateState = MutableStateFlow(UpdateUiState())
    val updateState: StateFlow<UpdateUiState> = _updateState.asStateFlow()

    private val _signInBusy = MutableStateFlow(false)
    val signInBusy: StateFlow<Boolean> = _signInBusy.asStateFlow()

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private var watchResolveJob: Job? = null
    private var watchMonitorJob: Job? = null
    private var detailJob: Job? = null
    private var searchJob: Job? = null
    private var toastJob: Job? = null
    private var streamForwardJob: Job? = null
    private var pendingSlowBufferStartMs: Long = 0L

    fun boot() {
        scope.launch { KnownDubRegistry.ensureLoaded() }
        // Show What's New once per new version
        val seenVer = prefs.value.lastSeenWhatsNewVersion
        if (seenVer != DesktopBuildInfo.VERSION_NAME) {
            _showWhatsNew.value = true
        }
        // Check remote notice fail-open offline
        scope.launch {
            val notice = DesktopRemoteNoticeManager.fetchActiveNotice(
                versionName = DesktopBuildInfo.VERSION_NAME,
                channel = DesktopBuildInfo.CHANNEL,
                dismissedIds = prefs.value.dismissedNoticeIds
            )
            if (notice != null) _remoteNotice.value = notice
        }
        refreshUserLists()
        loadHome()
        startPlaybackMonitor()
    }

    fun showToast(msg: String) {
        toastJob?.cancel()
        _toastMessage.value = msg
        toastJob = scope.launch {
            delay(3_200L)
            if (_toastMessage.value == msg) _toastMessage.value = null
        }
    }

    fun dismissWhatsNew() {
        _showWhatsNew.value = false
        DesktopStore.update { it.copy(lastSeenWhatsNewVersion = DesktopBuildInfo.VERSION_NAME) }
    }

    fun openWhatsNew() {
        _showWhatsNew.value = true
    }

    fun dismissRemoteNotice() {
        val current = _remoteNotice.value ?: return
        if (!current.dismissible) return
        _remoteNotice.value = null
        if (current.showOnce) {
            DesktopStore.update { it.copy(dismissedNoticeIds = it.dismissedNoticeIds + current.id) }
        }
    }

    fun selectTab(tab: MainTab) {
        // Minimize expanded player cleanly if user taps a navigation tab
        _watchSession.update { s -> if (s != null && !s.isMinimized) s.copy(isMinimized = true, isFullscreen = false, settingsSheetOpen = false) else s }
        _routeStack.value = listOf(DesktopRoute.Tab(tab))
        when (tab) {
            MainTab.HOME -> if (_homeShelves.value.isEmpty()) loadHome()
            MainTab.LISTS -> refreshUserLists()
            MainTab.SEARCH -> if (_searchResults.value.isEmpty()) runSearch(resetPage = true)
            MainTab.SOCIAL -> if (_activities.value.isEmpty()) loadSocial()
            MainTab.ACCOUNT -> {}
        }
    }

    fun openSeriesDetail(media: AnimeMedia) {
        _watchSession.update { s -> if (s != null && !s.isMinimized) s.copy(isMinimized = true, isFullscreen = false, settingsSheetOpen = false) else s }
        _routeStack.update { stack -> stack + DesktopRoute.SeriesDetail(media) }
        loadSeriesDetail(media)
    }

    /**
     * Unified Back action shared by Phone-Simulated Back button, Esc key, and Mouse XButton1!
     */
    fun navigateBack(): Boolean {
        if (_undubbedPrompt.value != null) {
            _undubbedPrompt.value = null
            return true
        }
        val watch = _watchSession.value
        if (watch != null && !watch.isMinimized) {
            if (watch.settingsSheetOpen) {
                _watchSession.update { it?.copy(settingsSheetOpen = false) }
                return true
            }
            if (watch.clipStudioOpen) {
                _watchSession.update { it?.copy(clipStudioOpen = false) }
                return true
            }
            if (watch.isFullscreen) {
                _watchSession.update { it?.copy(isFullscreen = false) }
                return true
            }
            if (watch.isPip) {
                _watchSession.update { it?.copy(isPip = false) }
                return true
            }
            // Minimize active theater player to bottom-right Miniplayer (exact Tauri/Android behavior!)
            _watchSession.update { it?.copy(isMinimized = true) }
            return true
        }
        val stack = _routeStack.value
        if (stack.size > 1) {
            val popped = stack.dropLast(1)
            _routeStack.value = popped
            val top = popped.lastOrNull()
            if (top is DesktopRoute.SeriesDetail) {
                loadSeriesDetail(top.media)
            }
            return true
        }
        val top = stack.lastOrNull()
        if (top is DesktopRoute.Tab && top.tab != MainTab.HOME) {
            _routeStack.value = listOf(DesktopRoute.Tab(MainTab.HOME))
            return true
        }
        return false
    }

    // =========================================================================
    // HOME & LISTS
    // =========================================================================
    fun setHomeFilter(filter: String) {
        _homeFilter.value = filter
        loadHome()
    }

    fun loadHome() {
        scope.launch {
            _homeLoading.value = true
            val hideNsfw = prefs.value.hideNsfw
            val filter = _homeFilter.value
            try {
                val trendingJob = async(Dispatchers.IO) { runCatching { AniListClient.getTrending(20) }.getOrDefault(emptyList()) }
                val specs = when (filter) {
                    "TRENDING" -> listOf(
                        AniListClient.HomeShelfQuerySpec("trending", sort = listOf("TRENDING_DESC")),
                        AniListClient.HomeShelfQuerySpec("airing", status = "RELEASING", sort = listOf("POPULARITY_DESC"))
                    )
                    "POPULAR" -> listOf(
                        AniListClient.HomeShelfQuerySpec("popular", sort = listOf("POPULARITY_DESC")),
                        AniListClient.HomeShelfQuerySpec("top", sort = listOf("SCORE_DESC"))
                    )
                    "ACTION" -> listOf(
                        AniListClient.HomeShelfQuerySpec("action", genre = "Action", sort = listOf("TRENDING_DESC")),
                        AniListClient.HomeShelfQuerySpec("fantasy", genre = "Fantasy", sort = listOf("POPULARITY_DESC"))
                    )
                    "ROMANCE" -> listOf(
                        AniListClient.HomeShelfQuerySpec("romance", genre = "Romance", sort = listOf("TRENDING_DESC")),
                        AniListClient.HomeShelfQuerySpec("sol", genre = "Slice of Life", sort = listOf("POPULARITY_DESC"))
                    )
                    else -> listOf(
                        AniListClient.HomeShelfQuerySpec("airing", status = "RELEASING", sort = listOf("TRENDING_DESC")),
                        AniListClient.HomeShelfQuerySpec("popular", sort = listOf("POPULARITY_DESC")),
                        AniListClient.HomeShelfQuerySpec("top", sort = listOf("SCORE_DESC")),
                        AniListClient.HomeShelfQuerySpec("romance", genre = "Romance", sort = listOf("POPULARITY_DESC")),
                        AniListClient.HomeShelfQuerySpec("sol", genre = "Slice of Life", sort = listOf("POPULARITY_DESC"))
                    )
                }
                val batchJob = async(Dispatchers.IO) {
                    runCatching {
                        AniListClient.browseHomeShelvesBatch(specs, perPage = 22, hideNsfwContent = hideNsfw)
                    }.getOrDefault(emptyMap())
                }
                val trending = trendingJob.await().filterNsfw(hideNsfw)
                val batch = batchJob.await()

                val titleMap = mapOf(
                    "trending" to "Trending Now",
                    "airing" to "Simulcasts & Airing Now",
                    "popular" to "All-Time Popular",
                    "top" to "Highest Rated",
                    "action" to "Action & Shonen Hits",
                    "fantasy" to "Fantasy Worlds",
                    "romance" to "Romance & Comedy",
                    "sol" to "Slice of Life & Cozy"
                )
                val shelves = buildList {
                    if (trending.isNotEmpty() && filter == "ALL") {
                        add(HomeShelfData("Trending Now", trending))
                    }
                    for (spec in specs) {
                        val items = batch[spec.id].orEmpty().filterNsfw(hideNsfw)
                        if (items.isNotEmpty()) {
                            add(HomeShelfData(titleMap[spec.id] ?: spec.id, items))
                        }
                    }
                }
                _heroItems.value = (trending.ifEmpty { shelves.firstOrNull()?.items.orEmpty() }).take(8)
                _homeShelves.value = shelves

                // Quietly probe seasonal simuldub availability in background
                val candidates = (_heroItems.value + shelves.flatMap { it.items }).distinctBy { it.mediaId }
                launch(Dispatchers.IO) { KnownDubRegistry.verifyCandidatesInBackground(candidates, maxProbes = 8) }
            } catch (_: Exception) {
            } finally {
                _homeLoading.value = false
            }
        }
    }

    fun refreshUserLists() {
        scope.launch {
            val acc = prefs.value.activeAccount
            if (acc == null) {
                val grouped = prefs.value.guestEntries.values
                    .map { it.toAnimeMedia() }
                    .groupBy { it.listStatus ?: "CURRENT" }
                _userLists.value = grouped
                return@launch
            }
            _listsLoading.value = true
            try {
                val map = withContext(Dispatchers.IO) { AniListClient.getUserList(acc.username, acc.token) }
                _userLists.value = map
            } catch (e: Exception) {
                showToast("Could not sync AniList library: ${e.message ?: "Network error"}")
            } finally {
                _listsLoading.value = false
            }
        }
    }

    fun saveListEntry(media: AnimeMedia, status: String, progress: Int, score: Double?, notes: String?) {
        scope.launch {
            val acc = prefs.value.activeAccount
            if (acc == null) {
                DesktopStore.saveGuestEntry(media, status, progress, score, notes)
                refreshUserLists()
                _detailState.update { st ->
                    if (st != null && st.media.mediaId == media.mediaId) {
                        st.copy(media = st.media.copy(listStatus = status, progress = progress, score = score, notes = notes))
                    } else st
                }
                showToast("Saved to Guest List")
                return@launch
            }
            try {
                withContext(Dispatchers.IO) {
                    AniListClient.saveEntry(
                        mediaId = media.mediaId,
                        status = status,
                        progress = progress,
                        score = score,
                        notes = notes,
                        isPrivate = null,
                        token = acc.token,
                        scoreFormat = acc.scoreFormat
                    )
                }
                refreshUserLists()
                _detailState.update { st ->
                    if (st != null && st.media.mediaId == media.mediaId) {
                        st.copy(media = st.media.copy(listStatus = status, progress = progress, score = score, notes = notes))
                    } else st
                }
                showToast("Synced with AniList!")
            } catch (e: Exception) {
                showToast("AniList update failed: ${e.message ?: "Error"}")
            }
        }
    }

    fun deleteListEntry(media: AnimeMedia) {
        scope.launch {
            val acc = prefs.value.activeAccount
            if (acc == null) {
                DesktopStore.removeGuestEntry(media.mediaId)
                refreshUserLists()
                showToast("Removed from Guest List")
                return@launch
            }
            val entryId = media.listEntryId ?: return@launch
            try {
                withContext(Dispatchers.IO) { AniListClient.deleteEntry(entryId, acc.token) }
                refreshUserLists()
                _detailState.update { st ->
                    if (st != null && st.media.mediaId == media.mediaId) {
                        st.copy(media = st.media.copy(listEntryId = null, listStatus = null, progress = 0, score = null))
                    } else st
                }
                showToast("Removed from AniList")
            } catch (e: Exception) {
                showToast("Remove failed: ${e.message ?: "Error"}")
            }
        }
    }

    // =========================================================================
    // SEARCH & SOCIAL
    // =========================================================================
    fun updateSearchParams(
        query: String = _searchQuery.value,
        genre: String? = _searchGenre.value,
        format: String? = _searchFormat.value,
        sort: String = _searchSort.value,
        adult: Boolean = _searchAdult.value
    ) {
        _searchQuery.value = query
        _searchGenre.value = genre
        _searchFormat.value = format
        _searchSort.value = sort
        _searchAdult.value = adult
        runSearch(resetPage = true)
    }

    fun runSearch(resetPage: Boolean) {
        searchJob?.cancel()
        searchJob = scope.launch {
            val nextPage = if (resetPage) 1 else _searchPage.value + 1
            _searchLoading.value = true
            _searchError.value = null
            try {
                val hideNsfw = prefs.value.hideNsfw && !_searchAdult.value
                val q = _searchQuery.value.trim()
                val token = prefs.value.activeAccount?.token
                val page = withContext(Dispatchers.IO) {
                    when {
                        _searchAdult.value && q.isBlank() -> {
                            val list = AniListClient.browseHentaiSuggestions(perPage = 28, token = token)
                            SearchPage(results = list, hasNextPage = false, total = list.size)
                        }
                        q.isNotBlank() -> {
                            AniListClient.search(
                                queryStr = q,
                                page = nextPage,
                                perPage = 28,
                                token = token,
                                hideNsfwContent = hideNsfw
                            )
                        }
                        else -> {
                            AniListClient.browseHomeShelf(
                                sort = listOf(_searchSort.value),
                                genre = _searchGenre.value,
                                format = _searchFormat.value,
                                page = nextPage,
                                perPage = 28,
                                hideNsfwContent = hideNsfw
                            )
                        }
                    }
                }
                val filtered = if (_searchAdult.value) {
                    page.results.filter { isExplicitAdultAnime(it.isAdult, it.genres) || q.isNotBlank() }
                } else {
                    page.results.filterNsfw(hideNsfw)
                }
                _searchResults.value = if (resetPage) filtered else (_searchResults.value + filtered).distinctBy { it.mediaId }
                _searchPage.value = nextPage
                _searchHasMore.value = page.hasNextPage
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _searchError.value = describeAniListSearchFailure(e)
            } finally {
                _searchLoading.value = false
            }
        }
    }

    fun setSocialScope(followingOnly: Boolean) {
        _socialFollowingOnly.value = followingOnly
        loadSocial()
    }

    fun loadSocial() {
        scope.launch {
            _socialLoading.value = true
            try {
                val token = prefs.value.activeAccount?.token
                val list = withContext(Dispatchers.IO) {
                    AniListClient.getActivities(
                        token = token,
                        isFollowing = _socialFollowingOnly.value && token != null,
                        page = 1,
                        perPage = 25
                    )
                }
                _activities.value = list
            } catch (e: Exception) {
                showToast("Could not load Social feed: ${e.message ?: "Error"}")
            } finally {
                _socialLoading.value = false
            }
        }
    }

    fun postSocialActivity(text: String) {
        val token = prefs.value.activeAccount?.token ?: run {
            showToast("Sign in to AniList to post updates")
            return
        }
        scope.launch {
            try {
                val created = withContext(Dispatchers.IO) { AniListClient.postTextActivity(text, token) }
                _activities.update { listOf(created) + it }
                showToast("Posted to AniList!")
            } catch (e: Exception) {
                showToast("Post failed: ${e.message ?: "Error"}")
            }
        }
    }

    fun toggleActivityLike(activityId: Int) {
        val token = prefs.value.activeAccount?.token ?: run {
            showToast("Sign in to AniList to like posts")
            return
        }
        scope.launch {
            runCatching {
                val (liked, count) = withContext(Dispatchers.IO) { AniListClient.toggleActivityLike(activityId, token) }
                _activities.update { list ->
                    list.map { if (it.id == activityId) it.copy(isLiked = liked, likeCount = count) else it }
                }
            }
        }
    }

    // =========================================================================
    // SERIES DETAIL
    // =========================================================================
    private fun loadSeriesDetail(initialMedia: AnimeMedia) {
        detailJob?.cancel()
        _detailState.value = SeriesDetailState(media = initialMedia, loading = true)
        detailJob = scope.launch {
            try {
                val token = prefs.value.activeAccount?.token
                val fullMedia = withContext(Dispatchers.IO) {
                    runCatching { AniListClient.getMediaDetail(initialMedia.mediaId, token) }.getOrDefault(initialMedia)
                }
                // Merge guest list status if not signed into AniList
                val mergedMedia = if (token == null) {
                    val g = prefs.value.guestEntries[fullMedia.mediaId]
                    if (g != null) fullMedia.copy(listStatus = g.listStatus, progress = g.progress, score = g.score, notes = g.notes)
                    else fullMedia
                } else fullMedia

                _detailState.update { it?.copy(media = mergedMedia) }

                val isAdult = isExplicitAdultAnime(mergedMedia.isAdult, mergedMedia.genres)
                val mappingsJob = async(Dispatchers.IO) {
                    runCatching {
                        CrunchyrollStreamEngine.getAnimeMappings(
                            anilistId = mergedMedia.mediaId,
                            fallbackTitle = mergedMedia.title,
                            includeEpisodeMetadata = true,
                            candidateTitles = mergedMedia.candidateTitlesForStream,
                            isAdult = isAdult
                        )
                    }.getOrNull()
                }
                val streamingEpsJob = async(Dispatchers.IO) {
                    runCatching { AniListClient.getStreamingEpisodes(mergedMedia.mediaId) }.getOrDefault(emptyList())
                }
                val castJob = async(Dispatchers.IO) {
                    runCatching { AniListClient.getCast(mergedMedia.mediaId, token) }.getOrDefault(emptyList())
                }
                val friendsJob = async(Dispatchers.IO) {
                    if (token != null) runCatching { AniListClient.getFriendsMediaStatus(mergedMedia.mediaId, token) }.getOrDefault(emptyList())
                    else emptyList()
                }
                val similarJob = async(Dispatchers.IO) {
                    runCatching { AniListClient.getSimilarAnime(mergedMedia.mediaId) }.getOrDefault(emptyList())
                }

                val mappings = mappingsJob.await()
                val streamingEps = streamingEpsJob.await()
                val episodes = CrunchyrollStreamEngine.buildCompleteEpisodeList(
                    mappings = mappings,
                    anilistStreamingEps = streamingEps,
                    totalEpisodes = mergedMedia.episodes,
                    latestAired = mergedMedia.latestAiredEpisode,
                    isReleasing = mergedMedia.isReleasing
                ).ifEmpty {
                    if (mergedMedia.format.equals("MOVIE", true) || mergedMedia.episodes == 1) {
                        listOf(CrunchyEpisodeMeta(episodeNumber = 1, title = mergedMedia.title))
                    } else emptyList()
                }

                val dubSchedule = withContext(Dispatchers.IO) {
                    runCatching { AniScheduleRepository.getDubSchedule(mergedMedia.mediaId, mappings?.malId) }.getOrNull()
                }

                _detailState.value = SeriesDetailState(
                    media = mergedMedia,
                    loading = false,
                    mappings = mappings,
                    episodes = episodes,
                    dubSchedule = dubSchedule,
                    cast = castJob.await(),
                    friends = friendsJob.await(),
                    similar = similarJob.await().filterNsfw(prefs.value.hideNsfw)
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _detailState.update { it?.copy(loading = false, error = e.message ?: "Failed to load details") }
            }
        }
    }

    // =========================================================================
    // WATCH & PLAYBACK ENGINE
    // =========================================================================
    fun playEpisodeWithDubCheck(
        media: AnimeMedia,
        episodes: List<CrunchyEpisodeMeta>,
        episode: CrunchyEpisodeMeta,
        mappings: AnimeIdMappings? = _detailState.value?.mappings,
        dubSchedule: DubScheduleInfo? = _detailState.value?.dubSchedule
    ) {
        val wantsDub = prefs.value.preferredAudio.equals("DUB", ignoreCase = true)
        val offline = DesktopTorrentEngine.findCompletedEpisode(media.mediaId, episode.episodeNumber)
        if (offline == null && wantsDub && dubSchedule?.isEpisodeKnownUndubbed(episode.episodeNumber) == true) {
            _undubbedPrompt.value = UndubbedPromptState(media, episodes, episode, mappings, dubSchedule)
            return
        }
        startEpisodePlayback(media, episodes, episode, mappings, dubSchedule, audioOverride = null)
    }

    fun confirmPlayUndubbedSubtitled() {
        val prompt = _undubbedPrompt.value ?: return
        _undubbedPrompt.value = null
        startEpisodePlayback(prompt.media, prompt.episodes, prompt.episode, prompt.mappings, prompt.dubSchedule, audioOverride = "SUB")
    }

    fun dismissUndubbedPrompt() {
        _undubbedPrompt.value = null
    }

    fun startEpisodePlayback(
        media: AnimeMedia,
        episodes: List<CrunchyEpisodeMeta>,
        episode: CrunchyEpisodeMeta,
        mappings: AnimeIdMappings? = _detailState.value?.mappings,
        dubSchedule: DubScheduleInfo? = _detailState.value?.dubSchedule,
        audioOverride: String? = null
    ) {
        watchResolveJob?.cancel()
        streamForwardJob?.cancel()
        DesktopTorrentEngine.stopLiveStream()
        mpv.stopMedia()
        pendingSlowBufferStartMs = System.currentTimeMillis()

        val advisory = deriveContentAdvisory(media.isAdult, media.genres, media.tags)
        val offline = DesktopTorrentEngine.findCompletedEpisode(media.mediaId, episode.episodeNumber)
        val prevFullscreen = _watchSession.value?.isFullscreen == true

        _watchSession.value = WatchSessionState(
            media = media,
            episodes = episodes,
            currentEpisode = episode,
            mappings = mappings,
            dubSchedule = dubSchedule,
            isOfflineFile = offline != null,
            offlineFilePath = offline?.localFilePath,
            resolvingStreams = offline == null,
            resolveMessage = if (offline != null) "Loading downloaded copy..." else "Finding fastest anime source...",
            advisory = advisory,
            showAdvisory = true,
            isMinimized = false,
            isFullscreen = prevFullscreen
        )

        // Auto-hide opening advisory strip after 6 seconds
        scope.launch {
            delay(6_000L)
            _watchSession.update { it?.copy(showAdvisory = false) }
        }

        // Fetch AniSkip OP/ED intervals & External Subtitles concurrently
        scope.launch(Dispatchers.IO) {
            val resolvedMappings = mappings ?: runCatching {
                CrunchyrollStreamEngine.getAnimeMappings(
                    anilistId = media.mediaId,
                    fallbackTitle = media.title,
                    includeEpisodeMetadata = false,
                    candidateTitles = media.candidateTitlesForStream,
                    isAdult = isExplicitAdultAnime(media.isAdult, media.genres)
                )
            }.getOrNull()
            if (resolvedMappings != null) {
                _watchSession.update { it?.copy(mappings = resolvedMappings) }
                val skips = runCatching {
                    CrunchyrollStreamEngine.getAniSkipIntervals(resolvedMappings.malId, episode.episodeNumber)
                }.getOrDefault(emptyList())
                if (skips.isNotEmpty()) {
                    _watchSession.update { it?.copy(skipIntervals = skips) }
                }
            }
        }

        val resumeSec = DesktopStore.getResumePositionMs(media.mediaId, episode.episodeNumber) / 1000.0
        val p = prefs.value

        if (offline != null) {
            val sidecar = offline.subtitleFilePath?.takeIf { File(it).isFile }
                ?.let { DeferredExternalSubtitle(it, "Downloaded Subtitles") }
            mpv.loadMedia(
                url = offline.localFilePath,
                startSec = resumeSec,
                volume = p.volume,
                muted = p.muted,
                speed = p.defaultSpeed,
                externalSubtitle = sidecar,
                subtitleScale = p.subtitleScale,
                subtitleMarginY = p.subtitleMarginY,
                subtitleColorHex = p.subtitleColorHex,
                subtitleBgOpacity = p.subtitleBgOpacity
            )
            // Also fetch cross-source adult subs if offline adult file has no sidecar!
            if (sidecar == null && isExplicitAdultAnime(media.isAdult, media.genres)) {
                fetchExternalSubtitles(autoAttach = true)
            }
            return
        }

        watchResolveJob = scope.launch {
            try {
                val prefAudio = audioOverride ?: p.preferredAudio
                val isAdult = isExplicitAdultAnime(media.isAdult, media.genres)
                val ranked = withContext(Dispatchers.IO) {
                    CrunchyrollStreamEngine.resolveRankedStreams(
                        anilistId = media.mediaId,
                        animeTitle = media.title,
                        episodeNum = episode.episodeNumber,
                        preferredAudio = prefAudio,
                        preferredQuality = p.preferredQuality,
                        isMovie = media.format.equals("MOVIE", ignoreCase = true),
                        altTitles = media.candidateTitlesForStream,
                        isStandalone = media.format.equals("MOVIE", ignoreCase = true) || media.episodes == 1,
                        isAdult = media.isAdult,
                        genres = media.genres,
                        trailerYoutubeId = media.trailerYoutubeId,
                        externalLinks = media.externalLinks,
                        onStreamsUpdated = { partial ->
                            _watchSession.update { it?.copy(streams = partial) }
                        }
                    )
                }
                if (ranked.isEmpty()) {
                    _watchSession.update {
                        it?.copy(
                            resolvingStreams = false,
                            resolveError = "No playable sources found for Episode ${episode.episodeNumber}."
                        )
                    }
                    return@launch
                }

                // Honor remembered series source preference if available
                val savedPref = PlaybackSourcePreference.decode(p.seriesSourcePrefs[media.mediaId])
                val chosen = savedPref?.pick(ranked) ?: ranked.first()
                _watchSession.update { it?.copy(streams = ranked, resolvingStreams = false) }
                playStreamLink(chosen, startSec = resumeSec, isAdult = isAdult)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _watchSession.update {
                    it?.copy(
                        resolvingStreams = false,
                        resolveError = e.message ?: "Failed to resolve streams."
                    )
                }
            }
        }
    }

    fun selectStreamSource(stream: StreamLink, rememberForSeries: Boolean = false) {
        val session = _watchSession.value ?: return
        if (rememberForSeries) {
            val encoded = PlaybackSourcePreference.from(stream, prefs.value.preferredAudio).forSeries()?.encode()
            if (encoded != null) {
                DesktopStore.update { cur ->
                    cur.copy(seriesSourcePrefs = cur.seriesSourcePrefs + (session.media.mediaId to encoded))
                }
            }
        }
        val curPos = mpvState.value.positionSec
        val isAdult = isExplicitAdultAnime(session.media.isAdult, session.media.genres)
        playStreamLink(stream, startSec = curPos, isAdult = isAdult)
    }

    private fun playStreamLink(stream: StreamLink, startSec: Double, isAdult: Boolean) {
        streamForwardJob?.cancel()
        DesktopTorrentEngine.stopLiveStream()
        pendingSlowBufferStartMs = System.currentTimeMillis()

        val p = prefs.value
        val bestInlineSub = stream.subtitles.firstOrNull { it.isDefault } ?: stream.subtitles.firstOrNull()
        val deferredSub = bestInlineSub?.let { DeferredExternalSubtitle(it.url, "${it.language.uppercase()} Subtitles") }

        _watchSession.update {
            it?.copy(
                selectedStream = stream,
                isOfflineFile = false,
                offlineFilePath = null,
                resolveError = null,
                slowBufferingDetected = false,
                slowBufferingDismissed = false
            )
        }

        if (!stream.isTorrent) {
            mpv.loadMedia(
                url = stream.url,
                headers = stream.headers,
                startSec = startSec,
                volume = p.volume,
                muted = p.muted,
                speed = p.defaultSpeed,
                externalSubtitle = deferredSub,
                subtitleScale = p.subtitleScale,
                subtitleMarginY = p.subtitleMarginY,
                subtitleColorHex = p.subtitleColorHex,
                subtitleBgOpacity = p.subtitleBgOpacity
            )
            // Skip auto-fetching adult subs for hardsubbed direct sources (HentaiMama/HentaiCity/HentaiGasm)
            val isHardsubDirect = stream.sourceName.contains("HentaiMama", true) ||
                stream.sourceName.contains("HentaiCity", true) ||
                stream.sourceName.contains("HentaiGasm", true)
            if (deferredSub == null && isAdult && !isHardsubDirect) {
                fetchExternalSubtitles(autoAttach = true)
            }
            return
        }

        // Torrent stream via local libtorrent4j HTTP Range server
        val session = _watchSession.value ?: return
        val reqId = DesktopTorrentEngine.startTorrentStream(
            magnetUri = stream.url,
            preferredFileIdx = stream.fileIdx,
            episodeNum = session.currentEpisode.episodeNumber,
            speedLimitKbps = p.torrentSpeedLimitKbps
        )
        streamForwardJob = scope.launch {
            DesktopTorrentEngine.streamStatus.collect { st ->
                if (st.requestId != reqId) return@collect
                if (st.error != null) {
                    _watchSession.update { it?.copy(resolveError = st.error) }
                    cancel()
                    return@collect
                }
                val localUrl = st.streamUrl
                if (st.isReady && !localUrl.isNullOrBlank()) {
                    mpv.loadMedia(
                        url = localUrl,
                        startSec = startSec,
                        volume = p.volume,
                        muted = p.muted,
                        speed = p.defaultSpeed,
                        externalSubtitle = deferredSub,
                        subtitleScale = p.subtitleScale,
                        subtitleMarginY = p.subtitleMarginY,
                        subtitleColorHex = p.subtitleColorHex,
                        subtitleBgOpacity = p.subtitleBgOpacity
                    )
                    if (deferredSub == null && isAdult) {
                        fetchExternalSubtitles(autoAttach = true)
                    }
                    cancel()
                }
            }
        }
    }

    fun fetchExternalSubtitles(autoAttach: Boolean = false) {
        val session = _watchSession.value ?: return
        if (session.loadingExternalSubs) return
        _watchSession.update { it?.copy(loadingExternalSubs = true) }
        scope.launch {
            try {
                val isAdult = isExplicitAdultAnime(session.media.isAdult, session.media.genres)
                val subs = withContext(Dispatchers.IO) {
                    CrunchyrollStreamEngine.fetchOpenSubtitles(
                        anilistId = session.media.mediaId,
                        animeTitle = session.media.title,
                        episodeNum = session.currentEpisode.episodeNumber,
                        isMovie = session.media.format.equals("MOVIE", true),
                        candidateTitles = session.media.candidateTitlesForStream,
                        isAdult = isAdult
                    )
                }
                _watchSession.update { it?.copy(externalSubtitles = subs, loadingExternalSubs = false) }
                if (autoAttach && subs.isNotEmpty() && mpvState.value.subTracks.isEmpty()) {
                    val best = subs.first()
                    mpv.loadExternalSubtitle(best.url, best.langName)
                    showToast("Loaded ${best.langName}")
                }
            } catch (_: Exception) {
                _watchSession.update { it?.copy(loadingExternalSubs = false) }
            }
        }
    }

    fun attachExternalSubtitle(sub: ExternalSubtitleItem) {
        mpv.loadExternalSubtitle(sub.url, sub.langName)
        showToast("Attached ${sub.langName}")
    }

    fun promoteCurrentStreamToDownload() {
        val session = _watchSession.value ?: return
        DesktopTorrentEngine.enqueueDownload(
            media = session.media,
            episodeNum = session.currentEpisode.episodeNumber,
            episodeTitle = session.currentEpisode.title,
            thumbnailUrl = session.currentEpisode.thumbnail,
            stream = session.selectedStream
        )
        showToast("Downloading Episode ${session.currentEpisode.episodeNumber} for smooth offline playback!")
    }

    fun switchToOfflineCopyNow() {
        val session = _watchSession.value ?: return
        val completed = DesktopTorrentEngine.findCompletedEpisode(session.media.mediaId, session.currentEpisode.episodeNumber)
            ?: return
        val curPos = mpvState.value.positionSec
        DesktopTorrentEngine.stopLiveStream()
        val p = prefs.value
        val sidecar = completed.subtitleFilePath?.takeIf { File(it).isFile }
            ?.let { DeferredExternalSubtitle(it, "Downloaded Subtitles") }
        _watchSession.update {
            it?.copy(
                isOfflineFile = true,
                offlineFilePath = completed.localFilePath,
                slowBufferingDetected = false,
                resolveError = null
            )
        }
        mpv.loadMedia(
            url = completed.localFilePath,
            startSec = curPos,
            volume = p.volume,
            muted = p.muted,
            speed = p.defaultSpeed,
            externalSubtitle = sidecar,
            subtitleScale = p.subtitleScale,
            subtitleMarginY = p.subtitleMarginY,
            subtitleColorHex = p.subtitleColorHex,
            subtitleBgOpacity = p.subtitleBgOpacity
        )
        showToast("Switched to Offline Copy!")
    }

    fun playNextEpisode(): Boolean {
        val session = _watchSession.value ?: return false
        val idx = session.episodes.indexOfFirst { it.episodeNumber == session.currentEpisode.episodeNumber }
        val next = session.episodes.getOrNull(idx + 1) ?: return false
        playEpisodeWithDubCheck(session.media, session.episodes, next, session.mappings, session.dubSchedule)
        return true
    }

    fun playPreviousEpisode(): Boolean {
        val session = _watchSession.value ?: return false
        val idx = session.episodes.indexOfFirst { it.episodeNumber == session.currentEpisode.episodeNumber }
        val prev = session.episodes.getOrNull(idx - 1) ?: return false
        playEpisodeWithDubCheck(session.media, session.episodes, prev, session.mappings, session.dubSchedule)
        return true
    }

    fun closeWatchSession() {
        saveCurrentResume()
        watchResolveJob?.cancel()
        streamForwardJob?.cancel()
        DesktopTorrentEngine.stopLiveStream()
        mpv.stopMedia()
        _watchSession.value = null
    }

    fun minimizePlayer() {
        _watchSession.update { it?.copy(isMinimized = true, isFullscreen = false, isPip = false, settingsSheetOpen = false, clipStudioOpen = false) }
    }

    fun expandMiniplayer() {
        _watchSession.update { it?.copy(isMinimized = false, isPip = false) }
    }

    fun toggleFullscreen() {
        _watchSession.update { it?.copy(isFullscreen = !it.isFullscreen, isPip = false, isMinimized = false) }
    }

    fun togglePip() {
        _watchSession.update {
            if (it == null) null
            else it.copy(isPip = !it.isPip, isFullscreen = false, isMinimized = false, settingsSheetOpen = false, clipStudioOpen = false)
        }
    }

    fun toggleSettingsSheet() {
        _watchSession.update { it?.copy(settingsSheetOpen = !it.settingsSheetOpen) }
    }

    fun toggleClipStudio() {
        _watchSession.update { it?.copy(clipStudioOpen = !it.clipStudioOpen, settingsSheetOpen = false) }
    }

    fun toggleAspectCrop() {
        _watchSession.update { it?.copy(aspectCrop = !it.aspectCrop) }
    }

    fun dismissSlowBufferingBar() {
        _watchSession.update { it?.copy(slowBufferingDismissed = true) }
    }

    fun setSubtitleDelay(deltaSec: Double) {
        val next = ((_watchSession.value?.subtitleDelaySec ?: 0.0) + deltaSec).coerceIn(-10.0, 10.0)
        _watchSession.update { it?.copy(subtitleDelaySec = next) }
        mpv.setSubtitleDelay(next)
    }

    fun saveCurrentResume() {
        val session = _watchSession.value ?: return
        val st = mpvState.value
        if (st.loaded && st.durationSec > 10.0) {
            DesktopStore.saveResumePosition(
                session.media.mediaId,
                session.currentEpisode.episodeNumber,
                (st.positionSec * 1000.0).roundToLong(),
                (st.durationSec * 1000.0).roundToLong()
            )
        }
    }

    private fun startPlaybackMonitor() {
        watchMonitorJob?.cancel()
        watchMonitorJob = scope.launch {
            var lastSaveAt = 0L
            while (isActive) {
                delay(1_000L)
                val session = _watchSession.value ?: continue
                val st = mpvState.value
                val p = prefs.value

                // Periodic resume position persistence
                val now = System.currentTimeMillis()
                if (st.loaded && now - lastSaveAt >= 8_000L) {
                    lastSaveAt = now
                    saveCurrentResume()
                }

                // Slow buffering detection (triggers below-controls "Download Instead" bar!)
                if (!session.isOfflineFile && !session.slowBufferingDismissed) {
                    val isStuckBuffering = (!st.loaded && (session.resolvingStreams || streamStatus.value.isBuffering)) ||
                        (st.loaded && st.buffering && !st.paused)
                    if (isStuckBuffering) {
                        if (pendingSlowBufferStartMs == 0L) pendingSlowBufferStartMs = now
                        if (now - pendingSlowBufferStartMs >= 11_000L && !session.slowBufferingDetected) {
                            _watchSession.update { it?.copy(slowBufferingDetected = true) }
                        }
                    } else {
                        pendingSlowBufferStartMs = 0L
                    }
                }

                // Auto-Skip OP / ED via AniSkip
                if (st.loaded && !st.paused && session.skipIntervals.isNotEmpty()) {
                    val activeSkip = session.skipIntervals.firstOrNull {
                        st.positionSec >= it.startTimeSeconds && st.positionSec < (it.endTimeSeconds - 1.5)
                    }
                    if (activeSkip != null) {
                        if ((activeSkip.skipType == "op" && p.autoSkipOp) || (activeSkip.skipType == "ed" && p.autoSkipEd)) {
                            mpv.seekAbsolute(activeSkip.endTimeSeconds)
                            showToast(if (activeSkip.skipType == "op") "Auto-skipped Opening" else "Auto-skipped Ending")
                        }
                    }
                }

                // Auto-sync progress at 85% watched
                if (st.loaded && st.durationSec > 60.0 && !session.progressSyncedForEpisode &&
                    st.positionSec / st.durationSec >= 0.85
                ) {
                    _watchSession.update { it?.copy(progressSyncedForEpisode = true) }
                    val epNum = session.currentEpisode.episodeNumber
                    if (epNum > session.media.progress) {
                        val totalEps = session.media.episodes ?: 0
                        val nextStatus = if (totalEps > 0 && epNum >= totalEps) "COMPLETED" else "CURRENT"
                        saveListEntry(session.media, nextStatus, epNum, session.media.score, session.media.notes)
                    }
                }

                // Auto-Next Episode on EOF
                if (st.loaded && st.eof && p.autoNext && !session.clipStudioOpen) {
                    if (playNextEpisode()) {
                        showToast("Up next: Episode ${session.currentEpisode.episodeNumber + 1}")
                    }
                }
            }
        }
    }

    // =========================================================================
    // AUTH & UPDATER
    // =========================================================================
    fun signInWithAniListBrowser() {
        if (_signInBusy.value) return
        _signInBusy.value = true
        scope.launch {
            try {
                val token = DesktopPlatform.signInWithAniListBrowser()
                val viewer = withContext(Dispatchers.IO) { AniListClient.getViewer(token) }
                DesktopStore.saveAccount(viewer, token)
                refreshUserLists()
                showToast("Welcome back, ${viewer.name}!")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast("AniList sign-in failed: ${e.message ?: "Cancelled"}")
            } finally {
                _signInBusy.value = false
            }
        }
    }

    fun cancelAniListSignIn() {
        DesktopPlatform.cancelAniListOAuth()
        _signInBusy.value = false
    }

    fun checkForUpdates(rotatorChannel: Boolean) {
        if (_updateState.value.checking || _updateState.value.installing) return
        _updateState.value = UpdateUiState(
            checking = true,
            statusText = if (rotatorChannel) "Checking latest Rotator build..." else "Checking for updates..."
        )
        scope.launch {
            try {
                val check = DesktopUpdater.checkForUpdate(DesktopBuildInfo.VERSION_NAME, rotatorChannel)
                if (check.available) {
                    _updateState.value = UpdateUiState(
                        checking = false,
                        statusText = "Update ready: v${check.version}",
                        availableRelease = check
                    )
                } else {
                    _updateState.value = UpdateUiState(
                        checking = false,
                        statusText = if (rotatorChannel) "Already on latest Rotator (${DesktopBuildInfo.VERSION_NAME})"
                        else "You're up to date (v${DesktopBuildInfo.VERSION_NAME})"
                    )
                }
            } catch (e: Exception) {
                _updateState.value = UpdateUiState(
                    checking = false,
                    statusText = "Update check failed: ${e.message ?: "Network error"}"
                )
            }
        }
    }

    fun installAvailableUpdate(onExitForInstaller: () -> Unit) {
        val rel = _updateState.value.availableRelease ?: return
        val url = rel.downloadUrl ?: return
        _updateState.update { it.copy(installing = true, progressPercent = 5, statusText = "Downloading v${rel.version}...") }
        scope.launch {
            try {
                DesktopUpdater.downloadAndRunInstaller(url, rel.expectedSha256) { pct, msg ->
                    _updateState.update { it.copy(progressPercent = pct, statusText = msg) }
                }
                delay(400L)
                onExitForInstaller()
            } catch (e: Exception) {
                _updateState.update {
                    it.copy(installing = false, statusText = "Install failed: ${e.message ?: "Error"}")
                }
            }
        }
    }
}
