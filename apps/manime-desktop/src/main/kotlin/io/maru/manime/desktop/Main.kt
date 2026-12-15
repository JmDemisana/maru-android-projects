package io.maru.manime.desktop

import android.content.Context
import android.widget.DesktopToastBus
import androidx.activity.compose.DesktopBackDispatcher
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.DesktopConfiguration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import io.maru.manime.*
import io.maru.manime.desktop.engine.DesktopPlatform
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.manime.desktop.ui.*
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.screens.*
import io.maru.manime.torrent.TorrentStreamService
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.jetbrains.skia.Image as SkiaImage
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent

// Exact Android OLED Pitch-Black Color Scheme from MainActivity.kt
private val NanamiColors = darkColorScheme(
    primary = CrunchyOrange,
    onPrimary = Color.Black,
    secondary = CrunchyTeal,
    background = CrunchyBgBlack,
    surface = CrunchySurface,
    surfaceVariant = CrunchyCardBg,
    onSurface = Color.White,
    onSurfaceVariant = MaruTextMuted,
    outline = CrunchyBorder
)

private sealed interface DesktopScreenRoute {
    data class Tab(val tab: MainTab) : DesktopScreenRoute
    data class Anime(val media: AnimeMedia) : DesktopScreenRoute
    data class User(val username: String) : DesktopScreenRoute
}

fun main() {
    if (!DesktopPlatform.acquireSingleInstanceLock()) return

    SingletonImageLoader.setSafe { ctx ->
        ImageLoader.Builder(ctx)
            .components { add(OkHttpNetworkFetcherFactory()) }
            .crossfade(true)
            .build()
    }

    val desktopContext = Context()
    val prefs = MAnimePrefs(desktopContext)
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val mpvPlayer = LibMpvPlayer().also { it.initialize() }

    val brandIcon: ImageBitmap? = runCatching {
        val bytes = DesktopPlaybackController::class.java.classLoader
            ?.getResourceAsStream("icon.png")?.use { it.readBytes() }
        bytes?.let { SkiaImage.makeFromEncoded(it).toComposeImageBitmap() }
    }.getOrNull()

    // Trigger initial loads for Android's real LocalLibraryStore, KnownDubRegistry, and OfflineVault
    appScope.launch(Dispatchers.IO) {
        KnownDubRegistry.ensureLoaded(desktopContext)
        LocalLibraryStore.ensureLoaded(desktopContext)
        TorrentStreamService.loadOfflineVault(desktopContext)
    }

    application {
        val navBackInvoker = remember { mutableStateOf<() -> Boolean>({ false }) }
        var mediaRefreshTrigger by remember { mutableStateOf(0) }

        val playbackController = remember {
            DesktopPlaybackController(
                context = desktopContext,
                prefs = prefs,
                mpv = mpvPlayer,
                scope = appScope,
                onProgressUpdated = { mediaRefreshTrigger++ }
            )
        }

        fun cleanExit() {
            playbackController.saveCurrentPosition()
            DesktopPlatform.stopMediaKeyListener()
            DesktopPlatform.cancelAniListOAuth()
            TorrentStreamService.shutdown()
            mpvPlayer.close()
            appScope.cancel()
            DesktopPlatform.releaseSingleInstanceLock()
            exitApplication()
        }

        // Global Windows Media Keys (Bluetooth earbuds + keyboard Play/Pause/Next/Prev)
        DisposableEffect(Unit) {
            DesktopPlatform.startMediaKeyListener(
                isActive = { playbackController.session.value != null },
                onPlayPause = { mpvPlayer.togglePlayPause() },
                onNext = { playbackController.playNextEpisode() },
                onPrev = { playbackController.playPreviousEpisode() }
            )
            val mouseBackListener = AWTEventListener { ev ->
                if (ev is MouseEvent && ev.id == MouseEvent.MOUSE_PRESSED && ev.button == 4) {
                    appScope.launch { navBackInvoker.value.invoke() }
                }
            }
            runCatching { Toolkit.getDefaultToolkit().addAWTEventListener(mouseBackListener, AWTEvent.MOUSE_EVENT_MASK) }
            onDispose {
                runCatching { Toolkit.getDefaultToolkit().removeAWTEventListener(mouseBackListener) }
                DesktopPlatform.stopMediaKeyListener()
            }
        }

        val watchSession by playbackController.session.collectAsState()
        val isPip = watchSession != null && watchSession!!.isPip

        // FULLSCREEN-ONLY DESKTOP WINDOW (hides cleanly when popped out into PiP!)
        val mainWindowState = rememberWindowState(placement = WindowPlacement.Fullscreen)
        LaunchedEffect(isPip) {
            if (!isPip) {
                mainWindowState.placement = WindowPlacement.Fullscreen
            }
        }

        val screenWidthDp = remember(mainWindowState.size) {
            mainWindowState.size.width.value.toInt().takeIf { it > 400 } ?: 1440
        }
        val screenHeightDp = remember(mainWindowState.size) {
            mainWindowState.size.height.value.toInt().takeIf { it > 300 } ?: 900
        }

        Window(
            onCloseRequest = ::cleanExit,
            state = mainWindowState,
            visible = !isPip,
            title = "Nanami Anime",
            icon = brandIcon?.let { BitmapPainter(it) },
            onPreviewKeyEvent = { keyEvent ->
                handleGlobalKeyEvent(keyEvent, playbackController, navBackInvoker.value)
            }
        ) {
            CompositionLocalProvider(
                LocalContext provides desktopContext,
                LocalConfiguration provides DesktopConfiguration(
                    screenWidthDp = screenWidthDp,
                    screenHeightDp = screenHeightDp,
                    smallestScreenWidthDp = minOf(screenWidthDp, screenHeightDp)
                )
            ) {
                MaterialTheme(colorScheme = NanamiColors) {
                    NanamiRealAndroidDesktopApp(
                        context = desktopContext,
                        prefs = prefs,
                        playbackController = playbackController,
                        brandIcon = brandIcon,
                        mediaRefreshTrigger = mediaRefreshTrigger,
                        onRegisterBackHandler = { navBackInvoker.value = it },
                        onExitApp = ::cleanExit
                    )
                }
            }
        }

        // Borderless Always-On-Top PiP Window when user clicks PiP
        val pipSession = watchSession
        if (isPip && pipSession != null) {
            val pipState = rememberWindowState(
                size = DpSize(480.dp, 270.dp),
                position = WindowPosition(Alignment.BottomEnd)
            )
            Window(
                onCloseRequest = { playbackController.togglePip() },
                state = pipState,
                title = "${pipSession.playback.media.title} • PiP",
                icon = brandIcon?.let { BitmapPainter(it) },
                undecorated = true,
                alwaysOnTop = true,
                resizable = true
            ) {
                MaterialTheme(colorScheme = NanamiColors) {
                    PipPlayerContent(controller = playbackController, session = pipSession)
                }
            }
        }
    }
}

@Composable
private fun NanamiRealAndroidDesktopApp(
    context: Context,
    prefs: MAnimePrefs,
    playbackController: DesktopPlaybackController,
    brandIcon: ImageBitmap?,
    mediaRefreshTrigger: Int,
    onRegisterBackHandler: (() -> Boolean) -> Unit,
    onExitApp: () -> Unit
) {
    val scope = rememberCoroutineScope()

    // Exact Android Prefs Flows
    val session by prefs.anilistSession.collectAsState(initial = AniListSession())
    val savedAccounts by prefs.savedAnilistAccounts.collectAsState(initial = emptyList())
    val hideNsfwContent by prefs.hideNsfwContent.collectAsState(initial = true)
    val doNotTrackNsfw by prefs.doNotTrackNsfw.collectAsState(initial = false)
    val nsfwAnilistAccountId by prefs.nsfwAnilistAccountId.collectAsState(initial = null)
    val preferredAudio by prefs.preferredAudio.collectAsState(initial = "SUB")
    val autoFallbackSub by prefs.autoFallbackSubWhenUndubbed.collectAsState(initial = false)
    val preferredQuality by prefs.preferredQuality.collectAsState(initial = "1080p")
    val playbackSpeed by prefs.playbackSpeed.collectAsState(initial = 1.0f)
    val autoSkipIntro by prefs.autoSkipIntro.collectAsState(initial = false)
    val autoplayNext by prefs.autoplayNextEpisode.collectAsState(initial = true)
    val swipeGestures by prefs.swipeGesturesEnabled.collectAsState(initial = true)
    val persistentDurationLine by prefs.persistentDurationLine.collectAsState(initial = false)
    val subtitleBlackFill by prefs.subtitleBlackFill.collectAsState(initial = true)
    val subtitleSize by prefs.subtitleSize.collectAsState(initial = "MEDIUM")
    val reportProgress by prefs.reportProgress.collectAsState(initial = true)
    val trackWatchedPercent by prefs.trackWatchedPercent.collectAsState(initial = 80)
    val rememberPosition by prefs.rememberPosition.collectAsState(initial = true)
    val allowCellular by prefs.allowCellularDownload.collectAsState(initial = true)
    val seedWifi by prefs.seedDownloadOnWifi.collectAsState(initial = false)
    val confirmDelete by prefs.confirmDeleteDownloads.collectAsState(initial = true)
    val lastSeenCode by prefs.lastSeenVersionCode.collectAsState(initial = -1L)
    val dismissedNotices by prefs.dismissedNoticeIds.collectAsState(initial = emptySet())

    val localEntries by LocalLibraryStore.localEntries.collectAsState()
    val pendingQueue by LocalLibraryStore.pendingQueue.collectAsState()
    val offlineEpisodes by TorrentStreamService.offlineEpisodes.collectAsState()
    val watchSession by playbackController.session.collectAsState()

    // App Navigation Stack
    var routeStack by remember { mutableStateOf<List<DesktopScreenRoute>>(listOf(DesktopScreenRoute.Tab(MainTab.HOME))) }
    val currentRoute = routeStack.lastOrNull() ?: DesktopScreenRoute.Tab(MainTab.HOME)
    val activeTab = (currentRoute as? DesktopScreenRoute.Tab)?.tab ?: MainTab.HOME

    // Shared Data States fed into Android's REAL DashboardScreen, ProfileScreen, SearchScreen, SettingsScreen
    var viewer by remember { mutableStateOf<AniListUser?>(null) }
    var remoteLists by remember { mutableStateOf<Map<String, List<AnimeMedia>>>(emptyMap()) }
    var listsLoading by remember { mutableStateOf(false) }
    var listsLoadFailed by remember { mutableStateOf(false) }
    var trendingList by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var simulcastList by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var activitiesList by remember { mutableStateOf<List<AniListActivity>>(emptyList()) }
    var homeLoading by remember { mutableStateOf(true) }
    var homeLoadFailed by remember { mutableStateOf(false) }
    var selectedBrowseCategory by remember { mutableStateOf("For You") }
    var browseItems by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var browseLoading by remember { mutableStateOf(false) }
    var browseLoadFailed by remember { mutableStateOf(false) }
    var isSyncingQueue by remember { mutableStateOf(false) }
    var signInBusy by remember { mutableStateOf(false) }

    // What's New & Remote Notice Dialogs (Android's REAL dialogs!)
    var showWhatsNew by remember { mutableStateOf(false) }
    var activeRemoteNotice by remember { mutableStateOf<RemoteNotice?>(null) }
    var noticeUpdating by remember { mutableStateOf(false) }
    var noticeUpdateStatus by remember { mutableStateOf<String?>(null) }

    // Live Toast overlay bridged directly from android.widget.Toast!
    var toastMsg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        DesktopToastBus.messages.collect { msg ->
            toastMsg = msg
            delay(3_000L)
            if (toastMsg == msg) toastMsg = null
        }
    }

    val isLoggedIn = session.token.isNotBlank()
    val activeAccountObj = remember(savedAccounts, session.token) {
        savedAccounts.firstOrNull { it.token == session.token }
    }
    val mergedLists = remember(remoteLists, localEntries, pendingQueue, isLoggedIn, session.username, activeAccountObj) {
        LocalLibraryStore.buildMergedLists(
            remoteLists = remoteLists,
            localMap = localEntries,
            pending = pendingQueue,
            isLoggedIn = isLoggedIn,
            activeUsername = session.username,
            activeAccountId = activeAccountObj?.id
        )
    }
    val watchingList = remember(mergedLists) { mergedLists["CURRENT"].orEmpty() }
    val librarySeeds = remember(mergedLists) {
        mergedLists.values.asSequence().flatten().map { it.mediaId }.distinct().take(24).toList()
    }
    val completedOffline = remember(offlineEpisodes) { offlineEpisodes.filter { it.isCompleted } }
    val offlineTotalBytes = remember(completedOffline) { completedOffline.sumOf { it.sizeBytes } }
    val activeDownloadCount = remember(offlineEpisodes) { offlineEpisodes.count { !it.isCompleted } }

    fun openAnime(media: AnimeMedia) {
        if (watchSession != null && !watchSession!!.isMinimized) playbackController.minimize()
        routeStack = routeStack + DesktopScreenRoute.Anime(media)
    }

    fun openUser(username: String) {
        if (watchSession != null && !watchSession!!.isMinimized) playbackController.minimize()
        routeStack = routeStack + DesktopScreenRoute.User(username)
    }

    fun selectTab(tab: MainTab) {
        if (watchSession != null && !watchSession!!.isMinimized) playbackController.minimize()
        routeStack = listOf(DesktopScreenRoute.Tab(tab))
    }

    fun handleBack(): Boolean {
        val ws = playbackController.session.value
        if (ws != null && !ws.isMinimized && !ws.isPip) {
            if (ws.settingsSheetOpen) {
                playbackController.toggleSettingsSheet()
                return true
            }
            if (ws.clipStudioOpen) {
                playbackController.closeClipStudio()
                return true
            }
            if (ws.isVideoFullscreen) {
                playbackController.toggleVideoFullscreen()
                return true
            }
            playbackController.minimize()
            return true
        }
        // Let real Android screens' BackHandler run first (modals, edit sheets, voice actor popup, home collection!)
        if (DesktopBackDispatcher.dispatchBack()) return true
        if (routeStack.size > 1) {
            routeStack = routeStack.dropLast(1)
            return true
        }
        if (activeTab != MainTab.HOME) {
            routeStack = listOf(DesktopScreenRoute.Tab(MainTab.HOME))
            return true
        }
        return false
    }

    SideEffect { onRegisterBackHandler(::handleBack) }

    fun startAniListSignIn() {
        if (signInBusy) return
        signInBusy = true
        DesktopToastBus.emit("Opening AniList sign-in in your browser...")
        scope.launch {
            try {
                val token = DesktopPlatform.signInWithAniListBrowser()
                val fetchedViewer = withContext(Dispatchers.IO) { AniListClient.getViewer(token) }
                prefs.setAnilistSession(token, fetchedViewer)
                viewer = fetchedViewer
                DesktopToastBus.emit("Signed in as ${fetchedViewer.name}!")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                DesktopToastBus.emit("Sign-in cancelled or failed: ${e.message ?: "Error"}")
            } finally {
                signInBusy = false
            }
        }
    }

    suspend fun refreshDashboardAndLists() {
        homeLoading = true
        homeLoadFailed = false
        val tok = session.token
        val uname = session.username
        coroutineScope {
            val tJob = async(Dispatchers.IO) { runCatching { AniListClient.getTrending(24) }.getOrNull() }
            val sJob = async(Dispatchers.IO) { runCatching { AniListClient.getSimulcastSchedule(24) }.getOrNull() }
            val aJob = async(Dispatchers.IO) {
                runCatching {
                    AniListClient.getActivities(page = 1, perPage = 18, isFollowing = tok.isNotBlank(), token = tok.takeIf { it.isNotBlank() })
                }.getOrDefault(emptyList())
            }
            val listJob = if (tok.isNotBlank() && uname.isNotBlank()) {
                listsLoading = true
                async(Dispatchers.IO) { runCatching { AniListClient.getUserList(uname, tok) }.getOrNull() }
            } else null
            val viewerJob = if (tok.isNotBlank()) {
                async(Dispatchers.IO) { runCatching { AniListClient.getViewer(tok) }.getOrNull() }
            } else null

            val t = tJob.await()
            val s = sJob.await()
            if (t == null && s == null) {
                homeLoadFailed = true
            } else {
                trendingList = t.orEmpty()
                simulcastList = s.orEmpty()
            }
            activitiesList = aJob.await()
            if (listJob != null) {
                val res = listJob.await()
                if (res != null) {
                    remoteLists = res
                    listsLoadFailed = false
                } else {
                    listsLoadFailed = true
                }
                listsLoading = false
            } else {
                remoteLists = emptyMap()
            }
            viewerJob?.await()?.let { v ->
                viewer = v
                prefs.updateAnilistViewer(tok, v)
            }
        }
        homeLoading = false
    }

    suspend fun loadBrowseCategory(cat: String) {
        browseLoading = true
        browseLoadFailed = false
        val result = withContext(Dispatchers.IO) {
            runCatching {
                when (cat) {
                    "For You" -> if (librarySeeds.isNotEmpty()) AniListClient.getRecommendations(librarySeeds) else AniListClient.getTrending(36)
                    "Simulcast Calendar" -> AniListClient.getSimulcastSchedule(36)
                    "Trending Now" -> AniListClient.getTrending(36)
                    "Romance & CGDCT" -> AniListClient.browseCategory(genre = "Romance", perPage = 36)
                    "Music & Idols" -> AniListClient.browseCategory(genre = "Music", perPage = 36)
                    "Slice of Life" -> AniListClient.browseCategory(genre = "Slice of Life", perPage = 36)
                    "Action & Shounen" -> AniListClient.browseCategory(genre = "Action", perPage = 36)
                    "Sci-Fi & Cyberpunk" -> AniListClient.browseCategory(genre = "Sci-Fi", perPage = 36)
                    "Fantasy" -> AniListClient.browseCategory(genre = "Fantasy", perPage = 36)
                    "Comedy" -> AniListClient.browseCategory(genre = "Comedy", perPage = 36)
                    else -> AniListClient.getTrending(36)
                }
            }.getOrNull()
        }
        if (result == null) browseLoadFailed = true else browseItems = result
        browseLoading = false
    }

    LaunchedEffect(session.token, session.username, mediaRefreshTrigger) {
        refreshDashboardAndLists()
    }

    LaunchedEffect(selectedBrowseCategory, librarySeeds.size) {
        loadBrowseCategory(selectedBrowseCategory)
    }

    // What's New once per version + Remote Notice check
    LaunchedEffect(lastSeenCode) {
        if (lastSeenCode >= 0L && lastSeenCode < DesktopBuildInfo.VERSION_CODE) {
            showWhatsNew = true
        }
    }
    LaunchedEffect(dismissedNotices) {
        val fetched = RemoteNoticeManager.fetchActiveNotice(context, dismissedNotices)
        if (fetched != null) activeRemoteNotice = fetched
    }

    val isExpandedWatch = watchSession != null && !watchSession!!.isMinimized && !watchSession!!.isPip
    val isVideoFs = isExpandedWatch && watchSession!!.isVideoFullscreen
    val showMiniplayer = watchSession != null && watchSession!!.isMinimized
    val isSubScreen = currentRoute !is DesktopScreenRoute.Tab
    val miniPad = if (showMiniplayer) 88.dp else 0.dp

    CompositionLocalProvider(LocalNanamiMiniplayerBottomPadding provides miniPad) {
        Box(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
            Row(modifier = Modifier.fillMaxSize()) {
                // Left NavigationRail + Desktop-only Phone-Simulated Sidebar Dock
                if (!isVideoFs) {
                    NanamiAdaptiveNavigationRail(
                        activeTab = activeTab,
                        onSelectTab = ::selectTab,
                        onBrandClick = { selectTab(MainTab.HOME) },
                        activeDownloadCount = activeDownloadCount,
                        phoneFocusMode = isSubScreen || isExpandedWatch,
                        showDesktopPhoneDock = true,
                        canEnterPip = watchSession != null,
                        onSystemVolumeUp = { DesktopPlatform.stepSystemVolume(up = true) },
                        onSystemVolumeDown = { DesktopPlatform.stepSystemVolume(up = false) },
                        onBackClick = { handleBack() },
                        onPipClick = { playbackController.togglePip() },
                        onExitClick = onExitApp,
                        brandIcon = brandIcon
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight().background(CrunchyBgBlack)) {
                    if (isExpandedWatch && watchSession != null) {
                        TheaterWatchView(
                            controller = playbackController,
                            session = watchSession!!,
                            brandIcon = brandIcon,
                            showDesktopPhoneDock = true,
                            onOpenSeriesDetail = ::openAnime,
                            onBackClick = { handleBack() },
                            onSystemVolumeUp = { DesktopPlatform.stepSystemVolume(up = true) },
                            onSystemVolumeDown = { DesktopPlatform.stepSystemVolume(up = false) }
                        )
                    } else {
                        Column(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
                            if (!isSubScreen) {
                                NanamiTopBar(
                                    activeTab = activeTab,
                                    activeUsername = session.username,
                                    activeAvatarUrl = session.avatarUrl,
                                    isLoggedIn = isLoggedIn,
                                    savedAccounts = savedAccounts,
                                    onBrandClick = { selectTab(MainTab.HOME) },
                                    onSignInClick = ::startAniListSignIn,
                                    onSwitchAccount = { acc -> scope.launch { prefs.switchAnilistAccount(acc) } },
                                    onManageAccount = { selectTab(MainTab.ACCOUNT) },
                                    onUseGuest = { scope.launch { prefs.useGuestMode() } }
                                )
                            }

                            Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                when (val r = currentRoute) {
                                    is DesktopScreenRoute.Anime -> {
                                        AnimeDetailScreen(
                                            media = r.media,
                                            anilistToken = session.token,
                                            anilistUsername = session.username,
                                            prefs = prefs,
                                            isActive = true,
                                            hideNsfwContent = hideNsfwContent,
                                            onBack = { handleBack() },
                                            onMediaUpdated = { scope.launch { refreshDashboardAndLists() } },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser,
                                            onLoginClick = ::startAniListSignIn,
                                            onStartPlayback = { playback -> playbackController.startPlayback(playback) }
                                        )
                                    }

                                    is DesktopScreenRoute.User -> {
                                        UserProfileScreen(
                                            username = r.username,
                                            anilistToken = session.token,
                                            viewerUsername = session.username,
                                            isActive = true,
                                            hideNsfwContent = hideNsfwContent,
                                            onBack = { handleBack() },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser
                                        )
                                    }

                                    is DesktopScreenRoute.Tab -> when (r.tab) {
                                        MainTab.HOME -> DashboardScreen(
                                            user = viewer,
                                            anilistToken = session.token,
                                            watchingList = watchingList,
                                            trendingList = trendingList,
                                            simulcastList = simulcastList,
                                            activitiesList = activitiesList,
                                            isLoading = homeLoading,
                                            onRefresh = { scope.launch { refreshDashboardAndLists() } },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser,
                                            onOpenSocial = { selectTab(MainTab.SOCIAL) },
                                            onActivityPosted = { created -> activitiesList = listOf(created) + activitiesList },
                                            onActivityDeleted = { id -> activitiesList = activitiesList.filterNot { it.id == id } },
                                            loadFailed = homeLoadFailed,
                                            onLoginClick = ::startAniListSignIn,
                                            hideNsfwContent = hideNsfwContent,
                                            librarySeeds = librarySeeds
                                        )

                                        MainTab.LISTS -> ProfileScreen(
                                            allLists = mergedLists,
                                            anilistToken = session.token,
                                            prefs = prefs,
                                            hideNsfwContent = hideNsfwContent,
                                            pendingSyncCount = pendingQueue.size,
                                            isSyncingQueue = isSyncingQueue,
                                            isLoading = listsLoading,
                                            loadFailed = listsLoadFailed,
                                            onRetry = { scope.launch { refreshDashboardAndLists() } },
                                            onLoginClick = ::startAniListSignIn,
                                            onAnimeClick = ::openAnime,
                                            onMediaUpdated = { scope.launch { refreshDashboardAndLists() } },
                                            onStartPlayback = { playback -> playbackController.startPlayback(playback) }
                                        )

                                        MainTab.SEARCH -> SearchScreen(
                                            anilistToken = session.token,
                                            browseItems = browseItems,
                                            hideNsfwContent = hideNsfwContent,
                                            nsfwEnabled = !hideNsfwContent,
                                            isBrowseLoading = browseLoading,
                                            browseLoadFailed = browseLoadFailed,
                                            onRetryBrowse = { scope.launch { loadBrowseCategory(selectedBrowseCategory) } },
                                            isLoggedIn = isLoggedIn,
                                            hasLocalSeeds = librarySeeds.isNotEmpty(),
                                            username = session.username.ifBlank { "Guest" },
                                            selectedBrowseCategory = selectedBrowseCategory,
                                            onSelectBrowseCategory = { selectedBrowseCategory = it },
                                            onLoginClick = ::startAniListSignIn,
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser
                                        )

                                        MainTab.SOCIAL -> AniListSocialScreen(
                                            user = viewer,
                                            anilistToken = session.token,
                                            hideNsfwContent = hideNsfwContent,
                                            isTabMode = true,
                                            onLoginClick = ::startAniListSignIn,
                                            onBack = { handleBack() },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser,
                                            onActivityPosted = { created -> activitiesList = listOf(created) + activitiesList },
                                            onActivityDeleted = { id -> activitiesList = activitiesList.filterNot { it.id == id } }
                                        )

                                        MainTab.ACCOUNT -> SettingsScreen(
                                            user = viewer,
                                            anilistUsername = session.username,
                                            isLoggedIn = isLoggedIn,
                                            savedAccounts = savedAccounts,
                                            hideNsfwContent = hideNsfwContent,
                                            canShowNsfwContent = true,
                                            onToggleHideNsfwContent = { v -> scope.launch { prefs.setHideNsfwContent(v) } },
                                            doNotTrackNsfw = doNotTrackNsfw,
                                            onToggleDoNotTrackNsfw = { v -> scope.launch { prefs.setDoNotTrackNsfw(v) } },
                                            nsfwAnilistAccountId = nsfwAnilistAccountId,
                                            onSelectNsfwAnilistAccount = { id -> scope.launch { prefs.setNsfwAnilistAccountId(id) } },
                                            pendingSyncCount = pendingQueue.size,
                                            isSyncingQueue = isSyncingQueue,
                                            onSyncNow = {
                                                scope.launch {
                                                    isSyncingQueue = true
                                                    val accs = prefs.trackingAccounts.first()
                                                    LocalLibraryStore.flushPendingQueue(context, accs)
                                                    refreshDashboardAndLists()
                                                    isSyncingQueue = false
                                                }
                                            },
                                            offlineCount = completedOffline.size,
                                            offlineTotalBytes = offlineTotalBytes,
                                            allowCellularDownload = allowCellular,
                                            onToggleAllowCellularDownload = { v -> scope.launch { prefs.setAllowCellularDownload(v) } },
                                            seedDownloadOnWifi = seedWifi,
                                            onToggleSeedDownloadOnWifi = { v -> scope.launch { prefs.setSeedDownloadOnWifi(v) } },
                                            confirmDeleteDownloads = confirmDelete,
                                            onToggleConfirmDeleteDownloads = { v -> scope.launch { prefs.setConfirmDeleteDownloads(v) } },
                                            preferredAudio = preferredAudio,
                                            onSelectPreferredAudio = { v -> scope.launch { prefs.setPreferredAudio(v) } },
                                            autoFallbackSubWhenUndubbed = autoFallbackSub,
                                            onToggleAutoFallbackSubWhenUndubbed = { v -> scope.launch { prefs.setAutoFallbackSubWhenUndubbed(v) } },
                                            preferredQuality = preferredQuality,
                                            onSelectPreferredQuality = { v -> scope.launch { prefs.setPreferredQuality(v) } },
                                            playbackSpeed = playbackSpeed,
                                            onSelectPlaybackSpeed = { v -> scope.launch { prefs.setPlaybackSpeed(v) } },
                                            autoSkipIntro = autoSkipIntro,
                                            onToggleAutoSkipIntro = { v -> scope.launch { prefs.setAutoSkipIntro(v) } },
                                            autoplayNextEpisode = autoplayNext,
                                            onToggleAutoplayNextEpisode = { v -> scope.launch { prefs.setAutoplayNextEpisode(v) } },
                                            swipeGesturesEnabled = swipeGestures,
                                            onToggleSwipeGestures = { v -> scope.launch { prefs.setSwipeGesturesEnabled(v) } },
                                            persistentDurationLine = persistentDurationLine,
                                            onTogglePersistentDurationLine = { v -> scope.launch { prefs.setPersistentDurationLine(v) } },
                                            subtitleBlackFill = subtitleBlackFill,
                                            onToggleSubtitleBlackFill = { v -> scope.launch { prefs.setSubtitleBlackFill(v) } },
                                            subtitleSize = subtitleSize,
                                            onSelectSubtitleSize = { v -> scope.launch { prefs.setSubtitleSize(v) } },
                                            reportProgress = reportProgress,
                                            onToggleReportProgress = { v -> scope.launch { prefs.setReportProgress(v) } },
                                            trackWatchedPercent = trackWatchedPercent,
                                            onSelectTrackWatchedPercent = { v -> scope.launch { prefs.setTrackWatchedPercent(v) } },
                                            rememberPosition = rememberPosition,
                                            onToggleRememberPosition = { v -> scope.launch { prefs.setRememberPosition(v) } },
                                            onShowWhatsNew = { showWhatsNew = true },
                                            onLoginClick = ::startAniListSignIn,
                                            onOpenQrAuth = ::startAniListSignIn,
                                            onAddAccountClick = ::startAniListSignIn,
                                            onSwitchAccount = { acc -> scope.launch { prefs.switchAnilistAccount(acc) } },
                                            onRemoveAccount = { acc -> scope.launch { prefs.removeAnilistAccount(acc.username) } },
                                            onGuestModeClick = { scope.launch { prefs.useGuestMode() } },
                                            onLogoutClick = { scope.launch { prefs.clearAnilistSession(removeSavedAccount = true) } }
                                        )
                                    }
                                }
                            }
                        }

                        if (showMiniplayer && watchSession != null) {
                            FloatingMiniplayerCard(
                                controller = playbackController,
                                session = watchSession!!,
                                modifier = Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(end = 22.dp, bottom = 18.dp)
                            )
                        }
                    }
                }
            }

            // Toast Overlay (renders android.widget.Toast.makeText(...) natively!)
            if (!toastMsg.isNullOrBlank()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xF0181A22),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    shadowElevation = 16.dp,
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(end = 24.dp, bottom = if (showMiniplayer) 102.dp else 24.dp)
                ) {
                    Text(
                        text = toastMsg!!,
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }

    // Real Android What's New Dialog
    if (showWhatsNew && activeRemoteNotice == null) {
        WhatsNewDialog(
            versionName = DesktopBuildInfo.VERSION_NAME,
            headline = "True 1:1 Android + Desktop Kotlin Multiplatform Edition",
            highlights = listOf(
                "Runs the exact same Compose UI screens, OLED theme, AniList Markdown social feed, and stream resolvers as Nanami Anime Android.",
                "Fullscreen-first desktop interface with the Phone-Simulated Sidebar Dock (+ / - System Volume Rocker, Back, PiP, and Exit).",
                "Zero-HWND libmpv Skia rendering eliminates fullscreen black screens, double progress bars, and frozen player buttons.",
                "Includes HentaiCity & HentaiGasm adult mirrors, cross-source Hstream + OpenSubtitles v3+ subtitles, dual Sub/Dub countdowns, and resilient offline downloads."
            ),
            onDismiss = {
                showWhatsNew = false
                scope.launch { prefs.setLastSeenVersionCode(DesktopBuildInfo.VERSION_CODE) }
            }
        )
    }

    // Real Android Remote Notice / Force-Update Dialog
    activeRemoteNotice?.let { notice ->
        RemoteNoticeDialog(
            notice = notice,
            isUpdating = noticeUpdating,
            updateStatus = noticeUpdateStatus,
            onTriggerUpdate = {
                if (noticeUpdating) return@RemoteNoticeDialog
                noticeUpdating = true
                noticeUpdateStatus = "Checking for update..."
                scope.launch {
                    val rel = runCatching { NanamiUpdater.checkUpdate(context) }.getOrNull()
                    if (rel == null) {
                        noticeUpdating = false
                        noticeUpdateStatus = "No newer installer found yet."
                    } else {
                        noticeUpdateStatus = "Downloading v${rel.version}..."
                        runCatching { NanamiUpdater.download(context, rel) }
                            .onSuccess { onExitApp() }
                            .onFailure {
                                noticeUpdating = false
                                noticeUpdateStatus = "Update failed: ${it.message}"
                            }
                    }
                }
            },
            onOpenUrl = { url -> DesktopPlatform.openExternalUrl(url) },
            onDismiss = {
                if (notice.dismissible) {
                    activeRemoteNotice = null
                    if (notice.showOnce) scope.launch { prefs.dismissNoticeId(notice.id) }
                }
            }
        )
    }
}

private fun handleGlobalKeyEvent(
    event: KeyEvent,
    controller: DesktopPlaybackController,
    onBack: () -> Boolean
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (event.key == Key.Escape) return onBack()

    val watch = controller.session.value
    val activeWatch = watch != null && !watch.isMinimized && !watch.isPip && !watch.clipStudioOpen
    if (!activeWatch) return false

    return when (event.key) {
        Key.Spacebar, Key.K -> {
            controller.mpv.togglePlayPause()
            true
        }
        Key.J, Key.DirectionLeft -> {
            controller.mpv.seekRelative(-10.0)
            true
        }
        Key.L, Key.DirectionRight -> {
            controller.mpv.seekRelative(10.0)
            true
        }
        Key.F -> {
            controller.toggleVideoFullscreen()
            true
        }
        Key.M -> {
            controller.mpv.setMuted(!controller.mpvState.value.muted)
            true
        }
        Key.S -> {
            controller.mpv.seekRelative(85.0)
            true
        }
        Key.N -> if (event.isShiftPressed) controller.playNextEpisode() else false
        Key.P -> if (event.isShiftPressed) controller.playPreviousEpisode() else false
        else -> false
    }
}
