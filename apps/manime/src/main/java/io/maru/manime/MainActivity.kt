package io.maru.manime

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.*
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.maru.manime.auth.NanamiQrAuthDialog
import io.maru.manime.cast.DownloadedCastMedia
import io.maru.manime.cast.DownloadedCastRemoteDialog
import io.maru.manime.cast.DownloadedNowCastingBar
import io.maru.manime.cast.NanamiCastUiTheme
import io.maru.manime.cast.rememberNanamiDownloadedCastController
import io.maru.manime.extensions.CrunchyEpisodeMeta
import io.maru.manime.player.ActiveMediaKeyBridge
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.player.LocalNanamiPipController
import io.maru.manime.player.NanamiPipController
import io.maru.manime.player.PlayerScreen
import io.maru.manime.screens.*
import io.maru.manime.torrent.OfflineEpisodeEntry
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.NanamiTheaterConfirmBanner
import io.maru.manime.tv.NanamiTheaterModeState
import io.maru.manime.tv.TheaterNavAction
import io.maru.manime.tv.isAndroidTv
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberIsTheaterMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.abs

enum class NavigationScreen(
    val title: String,
    val subtitle: String,
    val icon: ImageVector
) {
    DASHBOARD("Home", "Featured & Simulcasts", Icons.Default.Home),
    PROFILE("My Lists", "Downloads & Watchlists", Icons.Default.BookmarkBorder),
    SEARCH("Search", "Search & Browse Categories", Icons.Default.Search),
    SOCIAL("Social", "AniList Community & Feed", Icons.Default.Forum),
    SETTINGS("Account", "Accounts, Sync & Preferences", Icons.Default.PersonOutline)
}

data class ActiveAnimePlayback(
    val media: AnimeMedia,
    val episodeNum: Int,
    val episodeTitle: String,
    val initialAudioMode: String,
    val hasEnglishDub: Boolean = true,
    val episodes: List<CrunchyEpisodeMeta> = emptyList(),
    val isSingleStandalone: Boolean = false,
    val offlineOnly: Boolean = false,
    val lastPlayableEpisode: Int? = media.latestAiredEpisode
)

internal fun ensureDefaultLauncherEnabled(context: Context) {
    val appCtx = context.applicationContext
    val pm = appCtx.packageManager
    runCatching {
        val defaultAlias = ComponentName(appCtx.packageName, "io.maru.manime.LauncherDefault")
        val state = pm.getComponentEnabledSetting(defaultAlias)
        if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        ) {
            pm.setComponentEnabledSetting(
                defaultAlias,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP
            )
        }
    }
    runCatching {
        appCtx.getSharedPreferences("nanami_app_disguise", Context.MODE_PRIVATE)
            .edit()
            .remove("disguise_enabled")
            .apply()
    }
}

class LauncherRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            ensureDefaultLauncherEnabled(context)
        }
    }
}

class MainActivity : ComponentActivity() {
    private val authRedirects = Channel<Uri>(Channel.BUFFERED)
    private val pipController = NanamiPipController()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureDefaultLauncherEnabled(this)
        pipController.register(this)
        dispatchIncomingAuth(intent?.data)
        addOnNewIntentListener { newIntent ->
            dispatchIncomingAuth(newIntent.data)
        }
        if (!isAndroidTv(this) && !isInMultiWindowMode && resources.configuration.smallestScreenWidthDp in 1..599) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        applyDarkSystemBars()

        setContent {
            val view = LocalView.current
            if (!view.isInEditMode) {
                SideEffect {
                    WindowCompat.getInsetsController(window, view).apply {
                        isAppearanceLightStatusBars = false
                        isAppearanceLightNavigationBars = false
                    }
                }
            }
            val prefs = remember { MAnimePrefs(applicationContext) }
            CompositionLocalProvider(LocalNanamiPipController provides pipController) {
                MaterialTheme(colorScheme = NanamiColors) {
                    AppNavigation(prefs = prefs, authRedirects = authRedirects)
                }
            }
        }
        window.decorView.post { applyDarkSystemBars() }
    }

    override fun onResume() {
        super.onResume()
        applyDarkSystemBars()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) applyDarkSystemBars()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyDarkSystemBars()
    }

    private fun applyDarkSystemBars() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT < 35) {
            @Suppress("DEPRECATION")
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            @Suppress("DEPRECATION")
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val lp = window.attributes
            val cutoutMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            if (lp.layoutInDisplayCutoutMode != cutoutMode) {
                lp.layoutInDisplayCutoutMode = cutoutMode
                window.attributes = lp
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
            window.decorView.isForceDarkAllowed = false
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pipController.handleUserLeaveHint(this)
    }

    override fun onDestroy() {
        pipController.unregister(this)
        super.onDestroy()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN && !isAndroidTv(this) && NanamiTheaterModeState.isTheaterMode.value) {
            NanamiTheaterModeState.exitTheaterMode()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ActiveMediaKeyBridge.dispatch(event)) return true
        // Support Bluetooth/USB Gamepad B button as smooth Back navigation on Android Tablets & TV
        if (event.action == KeyEvent.ACTION_UP && event.keyCode == KeyEvent.KEYCODE_BUTTON_B) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        if (event.action == KeyEvent.ACTION_DOWN && !isAndroidTv(this) && !NanamiTheaterModeState.isTheaterMode.value && !theaterBypassForPlayer) {
            val navKey = when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> "DPAD_UP" to "↑"
                KeyEvent.KEYCODE_DPAD_DOWN -> "DPAD_DOWN" to "↓"
                KeyEvent.KEYCODE_DPAD_LEFT -> "DPAD_LEFT" to "←"
                KeyEvent.KEYCODE_DPAD_RIGHT -> "DPAD_RIGHT" to "→"
                KeyEvent.KEYCODE_TAB -> "TAB" to "Tab"
                else -> null
            }
            if (navKey != null) {
                val isHoriz = event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                if (!(theaterBypassForTextInput && isHoriz)) {
                    val action = NanamiTheaterModeState.onNavigationKeyPressed(navKey.first, navKey.second)
                    if (action != TheaterNavAction.ALREADY_IN_THEATER) return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    companion object {
        @Volatile
        internal var theaterBypassForPlayer: Boolean = false

        @Volatile
        internal var theaterBypassForTextInput: Boolean = false
    }

    private fun dispatchIncomingAuth(uri: Uri?) {
        if (uri != null && uri.scheme == "nanamianime" && uri.host == "anilist-auth") {
            authRedirects.trySend(uri)
        }
    }
}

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

private sealed interface ScreenRoute {
    data class Tab(val screen: NavigationScreen) : ScreenRoute
    data class Anime(val media: AnimeMedia, val id: Int) : ScreenRoute
    data class User(val username: String, val id: Int) : ScreenRoute
    data class Social(val id: Int) : ScreenRoute

    val stateKey: String
        get() = when (this) {
            is Tab -> screen.name
            is Anime -> "anime_$id"
            is User -> "user_$id"
            is Social -> "social_$id"
        }

    val depth: Int
        get() = when (this) {
            is Tab -> 0
            is Anime -> 1 + id
            is User -> 1 + id
            is Social -> 1 + id
        }
}

private suspend fun <T> loadAniList(request: suspend () -> T): Result<T> {
    return try {
        Result.success(withContext(Dispatchers.IO) { request() })
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation(
    prefs: MAnimePrefs,
    authRedirects: Channel<Uri> = remember { Channel(Channel.BUFFERED) }
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val formFactor = rememberDeviceFormFactor()
    val useSideRail = formFactor != NanamiDeviceFormFactor.PHONE

    val session by prefs.anilistSession.collectAsStateWithLifecycle(initialValue = null)
    val savedAccounts by prefs.savedAnilistAccounts.collectAsStateWithLifecycle(initialValue = emptyList())
    val trackingAccounts by prefs.trackingAccounts.collectAsStateWithLifecycle(initialValue = AniListTrackingAccounts())
    val anilistToken = session?.token.orEmpty()
    val anilistUsername = session?.username.orEmpty()
    val scoreFormat by prefs.anilistScoreFormat.collectAsStateWithLifecycle(initialValue = "POINT_100")
    val reportProgress by prefs.reportProgress.collectAsStateWithLifecycle(initialValue = true)
    val trackWatchedPercent by prefs.trackWatchedPercent.collectAsStateWithLifecycle(initialValue = 80)
    val rememberPosition by prefs.rememberPosition.collectAsStateWithLifecycle(initialValue = true)
    val playbackSpeed by prefs.playbackSpeed.collectAsStateWithLifecycle(initialValue = 1.0f)
    val allowCellularDownload by prefs.allowCellularDownload.collectAsStateWithLifecycle(initialValue = false)
    val seedDownloadOnWifi by prefs.seedDownloadOnWifi.collectAsStateWithLifecycle(initialValue = false)
    val confirmDeleteDownloads by prefs.confirmDeleteDownloads.collectAsStateWithLifecycle(initialValue = true)
    val preferredAudio by prefs.preferredAudio.collectAsStateWithLifecycle(initialValue = "SUB")
    val preferredQuality by prefs.preferredQuality.collectAsStateWithLifecycle(initialValue = "1080p")
    val autoSkipIntro by prefs.autoSkipIntro.collectAsStateWithLifecycle(initialValue = false)
    val autoplayNextEpisode by prefs.autoplayNextEpisode.collectAsStateWithLifecycle(initialValue = true)
    val swipeGesturesEnabled by prefs.swipeGesturesEnabled.collectAsStateWithLifecycle(initialValue = true)
    val subtitleBlackFill by prefs.subtitleBlackFill.collectAsStateWithLifecycle(initialValue = true)
    val subtitleSize by prefs.subtitleSize.collectAsStateWithLifecycle(initialValue = "MEDIUM")
    val persistentDurationLine by prefs.persistentDurationLine.collectAsStateWithLifecycle(initialValue = false)
    val hideNsfwPreference by prefs.hideNsfwContent.collectAsStateWithLifecycle(initialValue = true)
    val doNotTrackNsfw by prefs.doNotTrackNsfw.collectAsStateWithLifecycle(initialValue = false)
    val autoFallbackSubWhenUndubbed by prefs.autoFallbackSubWhenUndubbed.collectAsStateWithLifecycle(initialValue = false)
    val nsfwAnilistAccountId by prefs.nsfwAnilistAccountId.collectAsStateWithLifecycle(initialValue = null)
    val contentOptions = session?.contentOptions
    val canShowNsfwContent = anilistToken.isNotBlank() && contentOptions?.displayAdultContent == true
    val hideNsfwContent = hideNsfwPreference || !canShowNsfwContent
    val hideNsfwSearch = hideNsfwContent || contentOptions?.includeAdultContentInSearch != true
    val hideNsfwActivities = hideNsfwContent || contentOptions?.displayAdultActivities != true

    val localEntries by LocalLibraryStore.localEntries.collectAsStateWithLifecycle()
    val pendingQueue by LocalLibraryStore.pendingQueue.collectAsStateWithLifecycle()
    val isSyncingQueue by LocalLibraryStore.isSyncing.collectAsStateWithLifecycle()
    val isOnline by LocalLibraryStore.observeNetworkOnline(context).collectAsStateWithLifecycle(initialValue = true)
    val offlineEpisodes by TorrentStreamService.offlineEpisodes.collectAsStateWithLifecycle()

    var selectedScreen by rememberSaveable { mutableStateOf(NavigationScreen.DASHBOARD) }
    var detailStack by remember { mutableStateOf<List<ScreenRoute>>(emptyList()) }
    var nextRouteId by rememberSaveable { mutableIntStateOf(0) }
    val currentRoute = detailStack.lastOrNull() ?: ScreenRoute.Tab(selectedScreen)
    val screenStateHolder = rememberSaveableStateHolder()

    var showAnilistAuthDialog by remember { mutableStateOf(false) }
    var authClearCookies by remember { mutableStateOf(false) }
    var showQrAuthDialog by remember { mutableStateOf(false) }
    val oauthPrefs = remember(context) {
        context.applicationContext.getSharedPreferences("manime_oauth", android.content.Context.MODE_PRIVATE)
    }
    var showTopAccountMenu by remember { mutableStateOf(false) }
    var activePlayback by remember { mutableStateOf<ActiveAnimePlayback?>(null) }
    var isPlayerMinimized by remember { mutableStateOf(false) }
    val composerHost = remember { AniListComposerHost() }

    val installedVersionName = remember(context) {
        runCatching { NanamiUpdater.installedVersionName(context) }.getOrDefault("")
    }
    val installedVersionCode = remember(context) {
        runCatching { NanamiUpdater.installedCode(context) }.getOrDefault(0L)
    }
    var showWhatsNewDialog by remember { mutableStateOf(false) }
    var activeRemoteNotice by remember { mutableStateOf<RemoteNotice?>(null) }
    var checkedRemoteNoticeOnline by remember { mutableStateOf(false) }
    var isRemoteUpdating by remember { mutableStateOf(false) }
    var remoteUpdateStatus by remember { mutableStateOf<String?>(null) }

    fun startPlayback(request: ActiveAnimePlayback) {
        val current = activePlayback
        if (current != null &&
            current.media.mediaId == request.media.mediaId &&
            current.episodeNum == request.episodeNum &&
            current.initialAudioMode.equals(request.initialAudioMode, ignoreCase = true) &&
            current.offlineOnly == request.offlineOnly
        ) {
            isPlayerMinimized = false
            return
        }
        activePlayback = request
        isPlayerMinimized = false
    }

    val isExpandedPlayer = activePlayback != null && !isPlayerMinimized
    val showNavigationBars = currentRoute is ScreenRoute.Tab

    fun launchBrowserAuth(clearCookies: Boolean = false) {
        if (!clearCookies) {
            val stateToken = "app_${UUID.randomUUID()}"
            oauthPrefs.edit().putString("pending_state", stateToken).apply()
            val authUrl = Uri.parse("https://anilist.co/api/v2/oauth/authorize").buildUpon()
                .appendQueryParameter("client_id", AniListClient.MASTER_CLIENT_ID)
                .appendQueryParameter("redirect_uri", AniListClient.REDIRECT_URI)
                .appendQueryParameter("response_type", "code")
                .appendQueryParameter("state", stateToken)
                .build()
            val launchedCustomTab = runCatching {
                CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .build()
                    .launchUrl(context, authUrl)
            }.isSuccess
            if (launchedCustomTab) return
            oauthPrefs.edit().remove("pending_state").apply()
        }
        authClearCookies = clearCookies
        showAnilistAuthDialog = true
    }

    fun openAuthDialog(clearCookies: Boolean = false) {
        if (formFactor == NanamiDeviceFormFactor.TV || formFactor == NanamiDeviceFormFactor.TABLET) {
            authClearCookies = clearCookies
            showQrAuthDialog = true
            return
        }
        launchBrowserAuth(clearCookies)
    }

    fun openAnime(media: AnimeMedia) {
        if (hideNsfwContent && !media.isVisibleWithNsfwHidden) return
        if ((detailStack.lastOrNull() as? ScreenRoute.Anime)?.media?.mediaId == media.mediaId) return
        detailStack = detailStack + ScreenRoute.Anime(media, nextRouteId++)
    }

    fun openUser(username: String) {
        if ((detailStack.lastOrNull() as? ScreenRoute.User)?.username.equals(username, true)) return
        detailStack = detailStack + ScreenRoute.User(username, nextRouteId++)
    }

    fun openSocial() {
        detailStack = emptyList()
        selectedScreen = NavigationScreen.SOCIAL
    }

    fun closeRoute(route: ScreenRoute) {
        if (detailStack.lastOrNull() == route) {
            screenStateHolder.removeState(route.stateKey)
            detailStack = detailStack.dropLast(1)
        }
    }

    LaunchedEffect(hideNsfwContent, detailStack, activePlayback) {
        if (hideNsfwContent) {
            val hiddenRoutes = detailStack.filterIsInstance<ScreenRoute.Anime>()
                .filterNot { it.media.isVisibleWithNsfwHidden }
            if (hiddenRoutes.isNotEmpty()) {
                hiddenRoutes.forEach { screenStateHolder.removeState(it.stateKey) }
                detailStack = detailStack - hiddenRoutes.toSet()
            }
            if (activePlayback != null && !activePlayback!!.media.isVisibleWithNsfwHidden) {
                activePlayback = null
                isPlayerMinimized = false
            }
        }
    }

    // Initialize persistent stores on launch
    val legacyCacheFile = remember { File(context.filesDir, "cached_user_lists.json") }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) { legacyCacheFile.delete() }
        LocalLibraryStore.ensureLoaded(context)
        KnownDubRegistry.ensureLoaded(context)
        TorrentStreamService.loadOfflineVault(context)
        if (installedVersionCode > 0L) {
            val seenCode = prefs.lastSeenVersionCode.first()
            if (seenCode == 0L) {
                prefs.setLastSeenVersionCode(installedVersionCode)
            } else if (seenCode < installedVersionCode) {
                showWhatsNewDialog = true
            }
        }
    }

    // Fail-open remote announcement & force-update check (offline-safe, retries once if opened offline then reconnected)
    LaunchedEffect(isOnline) {
        if (isOnline && !checkedRemoteNoticeOnline) {
            val dismissed = prefs.dismissedNoticeIds.first()
            val notice = RemoteNoticeManager.fetchActiveNotice(context, dismissed)
            checkedRemoteNoticeOnline = true
            if (notice != null) {
                activeRemoteNotice = notice
            }
        }
    }

    val accountKey = anilistToken to anilistUsername
    var userAnimeLists by remember(accountKey) { mutableStateOf<Map<String, List<AnimeMedia>>>(emptyMap()) }
    var isProfileLoading by remember(accountKey) { mutableStateOf(accountKey.first.isNotBlank()) }
    var profileLoadFailed by remember(accountKey) { mutableStateOf(false) }
    var profileRefresh by remember { mutableIntStateOf(0) }

    // Automatically flush queued 80%-watch & offline AniList edits as soon as internet reconnects!
    val accountPendingCount = remember(pendingQueue, trackingAccounts) {
        pendingQueue.count { trackingAccounts.forUpdate(it) != null }
    }

    LaunchedEffect(isOnline, trackingAccounts, accountPendingCount) {
        if (isOnline && accountPendingCount > 0) {
            val synced = LocalLibraryStore.flushPendingQueue(context, trackingAccounts)
            if (synced > 0) {
                profileRefresh++
                Toast.makeText(
                    context,
                    "Synced $synced offline update${if (synced == 1) "" else "s"} to AniList!",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    // Unified lists: works seamlessly in Guest Mode (localEntries) AND AniList Mode (remote + offline queue)!
    val activeTrackingAccountId = trackingAccounts.active?.id?.takeIf { it > 0 }
    val mergedLists = remember(userAnimeLists, localEntries, pendingQueue, anilistToken, anilistUsername, activeTrackingAccountId) {
        LocalLibraryStore.buildMergedLists(
            remoteLists = userAnimeLists,
            localMap = localEntries,
            pending = pendingQueue,
            isLoggedIn = anilistToken.isNotBlank(),
            activeUsername = anilistUsername,
            activeAccountId = activeTrackingAccountId
        )
    }
    val visibleLists = remember(mergedLists, hideNsfwContent) {
        mergedLists.mapValues { (_, entries) -> entries.filterNsfw(hideNsfwContent) }
    }
    val castAnimeTargets = remember { mutableStateMapOf<String, OfflineEpisodeEntry>() }
    val scrobbledCastKeys = remember { mutableSetOf<String>() }
    val castLastSavedPosMs = remember { mutableMapOf<String, Long>() }
    val latestReportProgress by rememberUpdatedState(reportProgress)
    val latestTrackWatchedPercent by rememberUpdatedState(trackWatchedPercent)
    val latestRememberPosition by rememberUpdatedState(rememberPosition)
    val latestVisibleLists by rememberUpdatedState(visibleLists)

    LaunchedEffect(authRedirects) {
        for (uri in authRedirects) {
            val expectedState = oauthPrefs.getString("pending_state", null)
            val returnedState = uri.getQueryParameter("state")
            if (expectedState.isNullOrBlank() || returnedState != expectedState) {
                Toast.makeText(context, "AniList sign-in expired or didn't match. Please try again.", Toast.LENGTH_SHORT).show()
                continue
            }
            oauthPrefs.edit().remove("pending_state").apply()
            val authCode = uri.getQueryParameter("code")
            val accessToken = uri.getQueryParameter("access_token")
            if (authCode.isNullOrBlank() && accessToken.isNullOrBlank()) {
                Toast.makeText(context, "AniList sign-in was interrupted. Please try again.", Toast.LENGTH_SHORT).show()
                continue
            }
            val result = loadAniList {
                val token = if (!accessToken.isNullOrBlank()) accessToken else {
                    AniListClient.exchangeAuthCode(authCode!!) ?: error("AniList did not return a token.")
                }
                val viewer = AniListClient.getViewer(token)
                prefs.setAnilistSession(token, viewer)
                viewer
            }
            val message = result.getOrNull()?.let {
                profileRefresh++
                "Connected as @${it.name}."
            } ?: "Couldn't connect to AniList. Please try again."
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    val castController = rememberNanamiDownloadedCastController(
        context = context,
        appTitle = "Nanami Anime",
        onProgress = { castMedia, posMs, durMs ->
            val entry = castAnimeTargets[castMedia.key] ?: return@rememberNanamiDownloadedCastController
            val prevSaved = castLastSavedPosMs[castMedia.key] ?: 0L
            if (latestRememberPosition && posMs > 5_000L && abs(posMs - prevSaved) >= 10_000L) {
                castLastSavedPosMs[castMedia.key] = posMs
                scope.launch {
                    prefs.savePosition(entry.mediaId, entry.episodeNumber, posMs / 1000L)
                }
            }
            if (durMs > 15_000L && castMedia.key !in scrobbledCastKeys) {
                val threshold = latestTrackWatchedPercent.coerceIn(10, 100) / 100.0
                if ((posMs.toDouble() / durMs.toDouble()) >= threshold) {
                    scrobbledCastKeys += castMedia.key
                    val summary = latestVisibleLists.values.asSequence().flatten()
                        .firstOrNull { it.mediaId == entry.mediaId }
                        ?: entry.toAnimeSummary()
                    scope.launch(Dispatchers.IO) {
                        val accounts = prefs.trackingAccounts.first()
                        val recorded = LocalLibraryStore.recordEpisodeWatchedAt80Percent(
                            context = context.applicationContext,
                            media = summary,
                            episodeNum = entry.episodeNumber,
                            reportProgress = latestReportProgress && (summary.hasKnownAdultRating || accounts.nsfw == null),
                            accounts = accounts
                        )
                        if (recorded) {
                            withContext(Dispatchers.Main) { profileRefresh++ }
                        }
                    }
                }
            }
        }
    )
    val castTheme = remember {
        NanamiCastUiTheme(
            appTitle = "Nanami Anime",
            accentColor = CrunchyOrange,
            accentOnColor = Color.Black,
            surfaceColor = CrunchySurface,
            cardColor = CrunchyCardBg,
            borderColor = CrunchyBorder,
            textMutedColor = MaruTextMuted,
            activeStatusColor = CrunchyTeal
        )
    }
    val legacyAdultRatingIds = remember(localEntries, offlineEpisodes) {
        (localEntries.values.filterNot { it.hasKnownAdultRating }.map { it.mediaId } +
            offlineEpisodes.filter { it.isCompleted && it.isAdultContent == null }.map { it.mediaId })
            .distinct()
    }
    LaunchedEffect(isOnline, anilistToken, legacyAdultRatingIds) {
        if (isOnline && legacyAdultRatingIds.isNotEmpty()) {
            loadAniList {
                val ratings = AniListClient.getAdultContentRatings(legacyAdultRatingIds, anilistToken.ifBlank { null })
                TorrentStreamService.applyOfflineAdultRatings(context, ratings)
                LocalLibraryStore.applyAdultRatings(context, ratings)
            }
        }
    }
    val library = remember(visibleLists) { visibleLists.values.flatten().distinctBy { it.mediaId } }
    val watchingList = remember(library) {
        library.filter { it.listStatus in listOf("CURRENT", "REPEATING") }
    }

    var trendingList by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var simulcastList by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var isDashboardLoading by remember { mutableStateOf(true) }
    var dashboardLoadFailed by remember { mutableStateOf(false) }
    var dashboardRefresh by remember { mutableIntStateOf(0) }

    var selectedRecCategory by rememberSaveable { mutableStateOf("For You") }
    LaunchedEffect(hideNsfwContent, selectedRecCategory) {
        if (hideNsfwContent && selectedRecCategory == HENTAI_BROWSE_CATEGORY) {
            selectedRecCategory = "For You"
        }
    }
    var recommendations by remember(accountKey, selectedRecCategory) { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var isRecLoading by remember(accountKey, selectedRecCategory) { mutableStateOf(true) }
    var recLoadFailed by remember(accountKey, selectedRecCategory) { mutableStateOf(false) }
    var recRefresh by remember { mutableIntStateOf(0) }
    val recommendationSeeds = if (selectedRecCategory == "For You") watchingList.take(12).map { it.mediaId } else emptyList()
    val hentaiRecommendationSeeds = remember(mergedLists, selectedRecCategory) {
        if (selectedRecCategory != HENTAI_BROWSE_CATEGORY) emptyList()
        else mergedLists.values.asSequence().flatten()
            .filter { isExplicitAdultAnime(it.isAdult, it.genres) }
            .map { it.mediaId }
            .distinct()
            .take(12)
            .toList()
    }
    val waitingForSeeds = selectedRecCategory == "For You" && isProfileLoading && recommendationSeeds.isEmpty()

    LaunchedEffect(anilistToken) {
        if (anilistToken.isNotBlank()) {
            val viewer = loadAniList { AniListClient.getViewer(anilistToken) }.getOrNull()
            if (viewer != null) prefs.updateAnilistViewer(anilistToken, viewer)
        }
    }

    LaunchedEffect(accountKey, profileRefresh) {
        if (anilistToken.isBlank() || anilistUsername.isBlank()) {
            isProfileLoading = false
            return@LaunchedEffect
        }
        isProfileLoading = true
        profileLoadFailed = false
        val result = loadAniList { AniListClient.getUserListRawJson(anilistUsername, anilistToken).second }
        result.onSuccess { userAnimeLists = it }
        profileLoadFailed = result.isFailure
        isProfileLoading = false
    }

    LaunchedEffect(dashboardRefresh) {
        isDashboardLoading = true
        dashboardLoadFailed = false
        val trending = async { loadAniList { AniListClient.getTrending(28) } }
        val simulcasts = async { loadAniList { AniListClient.getSimulcastSchedule(28) } }
        val trendingResult = trending.await().onSuccess { trendingList = it }
        val simulcastResult = simulcasts.await().onSuccess { simulcastList = it }
        dashboardLoadFailed = trendingResult.isFailure || simulcastResult.isFailure
        isDashboardLoading = false
    }

    val isSearchTabActive = selectedScreen == NavigationScreen.SEARCH
    LaunchedEffect(isSearchTabActive, accountKey, selectedRecCategory, recommendationSeeds, hentaiRecommendationSeeds, waitingForSeeds, recRefresh, hideNsfwContent) {
        if (!isSearchTabActive || waitingForSeeds) return@LaunchedEffect
        if (selectedRecCategory == HENTAI_BROWSE_CATEGORY && hideNsfwContent) return@LaunchedEffect
        isRecLoading = true
        recLoadFailed = false
        val result = loadAniList {
            when (selectedRecCategory) {
                HENTAI_BROWSE_CATEGORY -> AniListClient.browseHentaiSuggestions(
                    seedMediaIds = hentaiRecommendationSeeds,
                    perPage = 40,
                    token = anilistToken.ifBlank { null }
                )
                "For You" -> {
                    if (recommendationSeeds.isEmpty()) AniListClient.getTrending(36)
                    else AniListClient.getRecommendations(recommendationSeeds)
                }
                "Simulcast Calendar" -> AniListClient.getSimulcastSchedule(45)
                "Trending Now" -> AniListClient.getTrending(36)
                "Slice of Life" -> AniListClient.browseCategory(genre = "Slice of Life", perPage = 40)
                "Romance & CGDCT" -> AniListClient.browseCategory(genre = "Romance", tag = "Cute Girls Doing Cute Things", perPage = 40)
                "Action & Shounen" -> AniListClient.browseCategory(genre = "Action", perPage = 40)
                "Sci-Fi & Cyberpunk" -> AniListClient.browseCategory(genre = "Sci-Fi", tag = "Cyberpunk", perPage = 40)
                "Music & Idols" -> AniListClient.browseCategory(genre = "Music", tag = "Idol", perPage = 40)
                "Fantasy" -> AniListClient.browseCategory(genre = "Fantasy", perPage = 40)
                "Comedy" -> AniListClient.browseCategory(genre = "Comedy", perPage = 40)
                else -> AniListClient.getTrending(36)
            }
        }
        result.onSuccess { recommendations = it.distinctBy(AnimeMedia::mediaId) }
        recLoadFailed = result.isFailure
        isRecLoading = false
    }

    val effectiveUser = session?.takeIf { it.token.isNotBlank() && it.username.isNotBlank() }?.let {
        AniListUser(
            id = trackingAccounts.active?.id ?: 0,
            name = it.username,
            avatarUrl = it.avatarUrl,
            scoreFormat = scoreFormat
        )
    }

    val completedDownloads = remember(offlineEpisodes, hideNsfwContent) {
        offlineEpisodes.filter { it.isCompleted && (!hideNsfwContent || it.isAdultContent == false) }
    }
    val offlineTotalBytes = remember(completedDownloads) {
        completedDownloads.sumOf { it.sizeBytes }
    }
    val offlineTotalMb = remember(offlineTotalBytes) {
        offlineTotalBytes / (1024L * 1024L)
    }

    androidx.activity.compose.BackHandler(enabled = !isExpandedPlayer && (detailStack.isNotEmpty() || selectedScreen != NavigationScreen.DASHBOARD)) {
        if (detailStack.isNotEmpty()) closeRoute(currentRoute)
        else selectedScreen = NavigationScreen.DASHBOARD
    }

    val isTheaterMode = rememberIsTheaterMode()
    SideEffect {
        MainActivity.theaterBypassForPlayer = activePlayback != null && !isPlayerMinimized
        MainActivity.theaterBypassForTextInput = currentRoute is ScreenRoute.Tab &&
            (selectedScreen == NavigationScreen.SEARCH || selectedScreen == NavigationScreen.SOCIAL)
    }

    CompositionLocalProvider(LocalAniListComposerHost provides composerHost) {
    Surface(
        modifier = Modifier.fillMaxSize(),
        color = CrunchyBgBlack
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
        Row(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = useSideRail && showNavigationBars && !isTheaterMode,
                enter = slideInHorizontally(tween(240)) { -it } + expandHorizontally(tween(240)) + fadeIn(tween(180)),
                exit = slideOutHorizontally(tween(220)) { -it } + shrinkHorizontally(tween(220)) + fadeOut(tween(150))
            ) {
                Row(modifier = Modifier.fillMaxHeight()) {
                    NavigationRail(
                        containerColor = Color(0xFF0D0E12),
                        contentColor = Color.White,
                        header = {
                            Image(
                                painter = painterResource(id = R.drawable.ic_nanami_anime_logo),
                                contentDescription = "Nanami Anime",
                                modifier = Modifier
                                    .padding(top = 12.dp, bottom = 8.dp)
                                    .size(38.dp)
                            )
                        }
                    ) {
                        Spacer(Modifier.height(8.dp))
                        NavigationScreen.entries.forEach { screen ->
                            val isSelected = selectedScreen == screen
                            NavigationRailItem(
                                selected = isSelected,
                                onClick = { selectedScreen = screen },
                                modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 10.dp),
                                icon = {
                                    Icon(
                                        imageVector = screen.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(23.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = screen.title,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.Medium
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = CrunchyOrange,
                                    selectedTextColor = CrunchyOrange,
                                    indicatorColor = CrunchyOrange.copy(alpha = 0.14f),
                                    unselectedIconColor = Color(0xFFD5D7DF),
                                    unselectedTextColor = Color(0xFFD5D7DF)
                                )
                            )
                        }
                    }
                    VerticalDivider(color = Color(0xFF1A1B20), thickness = 1.dp)
                }
            }

            Scaffold(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight(),
                containerColor = CrunchyBgBlack,
                contentWindowInsets = if (showNavigationBars) ScaffoldDefaults.contentWindowInsets else WindowInsets(0, 0, 0, 0),
            topBar = {
                if (showNavigationBars) {
                    AnimatedContent(
                        targetState = isTheaterMode,
                        transitionSpec = {
                            (slideInVertically(tween(240)) { -it / 3 } + fadeIn(tween(200))) togetherWith
                                (slideOutVertically(tween(180)) { -it / 3 } + fadeOut(tween(140)))
                        },
                        label = "android_anime_topbar_theater"
                    ) { theater ->
                    if (theater) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color(0xFF10121A),
                                        1f to CrunchyBgBlack
                                    )
                                )
                                .statusBarsPadding()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(64.dp)
                                    .focusGroup()
                                    .padding(horizontal = 20.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Image(
                                        painter = painterResource(id = R.drawable.ic_nanami_anime_logo),
                                        contentDescription = "Nanami Anime",
                                        modifier = Modifier.size(30.dp)
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text("nanami", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = CrunchyOrange)
                                        Text("anime", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Color.White)
                                    }
                                }

                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .horizontalScroll(rememberScrollState())
                                        .focusGroup(),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    NavigationScreen.entries.forEach { screen ->
                                        val isSelected = selectedScreen == screen
                                        val pillBg by animateColorAsState(
                                            targetValue = if (isSelected) CrunchyOrange.copy(alpha = 0.20f) else Color.White.copy(alpha = 0.04f),
                                            animationSpec = tween(180),
                                            label = "tv_anime_tab_bg"
                                        )
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = pillBg,
                                            border = BorderStroke(1.dp, if (isSelected) CrunchyOrange.copy(alpha = 0.75f) else Color.White.copy(alpha = 0.08f)),
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(999.dp))
                                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 999.dp, focusedScale = 1.05f)
                                                .clickable { selectedScreen = screen }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                                            ) {
                                                Icon(
                                                    imageVector = screen.icon,
                                                    contentDescription = screen.title,
                                                    tint = if (isSelected) CrunchyOrange else Color(0xFFE0E3EC),
                                                    modifier = Modifier.size(18.dp)
                                                )
                                                Text(
                                                    text = screen.title,
                                                    color = if (isSelected) Color.White else Color(0xFFD5D8E4),
                                                    fontSize = 13.sp,
                                                    fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                    maxLines = 1
                                                )
                                            }
                                        }
                                    }

                                    // Live focusable Now Playing pill whenever a video is minimized!
                                    val miniPlaying = activePlayback?.takeIf { isPlayerMinimized }
                                    if (miniPlaying != null) {
                                        Surface(
                                            shape = RoundedCornerShape(999.dp),
                                            color = CrunchyOrange.copy(alpha = 0.16f),
                                            border = BorderStroke(1.2.dp, CrunchyOrange.copy(alpha = 0.85f)),
                                            modifier = Modifier
                                                .widthIn(max = 220.dp)
                                                .clip(RoundedCornerShape(999.dp))
                                                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 999.dp, focusedScale = 1.05f)
                                                .clickable { isPlayerMinimized = false }
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                                            ) {
                                                Icon(Icons.Default.PlayArrow, contentDescription = "Open Now Playing", tint = CrunchyOrange, modifier = Modifier.size(16.dp))
                                                Text(
                                                    text = "${miniPlaying.media.title} • E${miniPlaying.episodeNum}",
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.ExtraBold,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }

                                if (savedAccounts.isNotEmpty()) {
                                    Surface(
                                        onClick = { selectedScreen = NavigationScreen.SETTINGS },
                                        shape = RoundedCornerShape(18.dp),
                                        color = CrunchyCardBg,
                                        border = BorderStroke(1.dp, if (anilistToken.isNotBlank()) CrunchyOrange else CrunchyBorder),
                                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (effectiveUser?.avatarUrl != null) {
                                                CrossfadeImage(
                                                    model = effectiveUser.avatarUrl,
                                                    contentDescription = effectiveUser.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier.size(20.dp).clip(CircleShape)
                                                )
                                            } else {
                                                Icon(Icons.Default.PersonOutline, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(18.dp))
                                            }
                                            Text(
                                                text = if (anilistToken.isNotBlank()) anilistUsername else "Guest",
                                                color = Color.White,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Bold,
                                                maxLines = 1
                                            )
                                        }
                                    }
                                } else {
                                    Surface(
                                        onClick = { openAuthDialog(clearCookies = false) },
                                        shape = RoundedCornerShape(18.dp),
                                        color = CrunchyCardBg,
                                        border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.7f)),
                                        modifier = Modifier.nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                                        ) {
                                            Icon(Icons.Default.PersonOutline, contentDescription = null, tint = CrunchyOrange, modifier = Modifier.size(16.dp))
                                            Text("Sign In", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            }
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(
                                        Brush.horizontalGradient(
                                            0f to Color.Transparent,
                                            0.2f to CrunchyOrange.copy(alpha = 0.35f),
                                            0.8f to CrunchyOrange.copy(alpha = 0.25f),
                                            1f to Color.Transparent
                                        )
                                    )
                            )
                        }
                    } else {
                    TopAppBar(
                        title = {
                            if (selectedScreen == NavigationScreen.DASHBOARD) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    if (!useSideRail) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_nanami_anime_logo),
                                            contentDescription = "Nanami Anime",
                                            modifier = Modifier.size(34.dp)
                                        )
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = "nanami",
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 19.sp,
                                            color = CrunchyOrange
                                        )
                                        Text(
                                            text = "anime",
                                            fontWeight = FontWeight.Bold,
                                            fontSize = 19.sp,
                                            color = Color.White
                                        )
                                    }
                                }
                            } else {
                                Text(
                                    text = selectedScreen.title,
                                    fontWeight = FontWeight.ExtraBold,
                                    fontSize = 21.sp,
                                    color = Color.White
                                )
                            }
                        },
                        actions = {
                            // Quick 1-Tap Account Switcher in TopAppBar when accounts are saved, or Sign In pill on Home
                            if (savedAccounts.isNotEmpty()) {
                                Box {
                                    Surface(
                                        onClick = { showTopAccountMenu = true },
                                        shape = RoundedCornerShape(18.dp),
                                        color = CrunchyCardBg,
                                        border = BorderStroke(1.dp, if (anilistToken.isNotBlank()) CrunchyOrange else CrunchyBorder),
                                        modifier = Modifier
                                            .padding(end = 8.dp)
                                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                                        ) {
                                            if (effectiveUser?.avatarUrl != null) {
                                                CrossfadeImage(
                                                    model = effectiveUser.avatarUrl,
                                                    contentDescription = effectiveUser.name,
                                                    contentScale = ContentScale.Crop,
                                                    modifier = Modifier
                                                        .size(20.dp)
                                                        .clip(CircleShape)
                                                )
                                            } else {
                                                Icon(
                                                    Icons.Default.PersonOutline,
                                                    contentDescription = null,
                                                    tint = CrunchyOrange,
                                                    modifier = Modifier.size(18.dp)
                                                )
                                            }
                                            Text(
                                                text = if (anilistToken.isNotBlank()) anilistUsername else "Guest",
                                                color = Color.White,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold
                                            )
                                            if (savedAccounts.size > 1) {
                                                Icon(
                                                    Icons.Default.ArrowDropDown,
                                                    contentDescription = null,
                                                    tint = MaruTextMuted,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }

                                    DropdownMenu(
                                        expanded = showTopAccountMenu,
                                        onDismissRequest = { showTopAccountMenu = false },
                                        containerColor = CrunchySurface
                                    ) {
                                        savedAccounts.forEach { acc ->
                                            val isCurrent = anilistToken.isNotBlank() && acc.username.equals(anilistUsername, ignoreCase = true)
                                            DropdownMenuItem(
                                                text = {
                                                    Text(
                                                        text = if (isCurrent) "@${acc.username} (Active)" else "@${acc.username}",
                                                        color = if (isCurrent) CrunchyOrange else Color.White,
                                                        fontWeight = if (isCurrent) FontWeight.ExtraBold else FontWeight.Medium
                                                    )
                                                },
                                                onClick = {
                                                    showTopAccountMenu = false
                                                    if (!isCurrent) {
                                                        scope.launch { prefs.switchAnilistAccount(acc) }
                                                    }
                                                }
                                            )
                                        }
                                        HorizontalDivider(color = CrunchyBorder)
                                        DropdownMenuItem(
                                            text = { Text("+ Add AniList Account", color = CrunchyOrange, fontWeight = FontWeight.Bold) },
                                            onClick = {
                                                showTopAccountMenu = false
                                                openAuthDialog(clearCookies = true)
                                            }
                                        )
                                        if (anilistToken.isNotBlank()) {
                                            DropdownMenuItem(
                                                text = { Text("Switch to Guest Mode", color = MaruTextMuted) },
                                                onClick = {
                                                    showTopAccountMenu = false
                                                    scope.launch { prefs.useGuestMode() }
                                                }
                                            )
                                        }
                                    }
                                }
                            } else if (selectedScreen == NavigationScreen.DASHBOARD) {
                                Surface(
                                    onClick = { openAuthDialog(clearCookies = false) },
                                    shape = RoundedCornerShape(18.dp),
                                    color = CrunchyCardBg,
                                    border = BorderStroke(1.dp, CrunchyBorder),
                                    modifier = Modifier
                                        .padding(end = 10.dp)
                                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 18.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (formFactor == NanamiDeviceFormFactor.TV) Icons.Default.QrCode2 else Icons.Default.PersonOutline,
                                            contentDescription = null,
                                            tint = CrunchyOrange,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Text(
                                            text = if (formFactor == NanamiDeviceFormFactor.TV) "QR Sign In" else "Sign In",
                                            color = Color.White,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    }
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = CrunchyBgBlack,
                            titleContentColor = Color.White
                        )
                    )
                    }
                    }
                }
            },
            bottomBar = {
                if (showNavigationBars) {
                    Column {
                        if (formFactor != NanamiDeviceFormFactor.TV) {
                            DownloadedNowCastingBar(
                                controller = castController,
                                theme = castTheme,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                            )
                        }
                        if (!useSideRail && !isTheaterMode) {
                            HorizontalDivider(color = Color(0xFF1A1B20), thickness = 1.dp)
                            NavigationBar(
                                containerColor = Color(0xFF0D0E12),
                                contentColor = Color.White,
                                tonalElevation = 0.dp
                            ) {
                                NavigationScreen.entries.forEach { screen ->
                                    val isSelected = selectedScreen == screen
                                    NavigationBarItem(
                                        selected = isSelected,
                                        onClick = {
                                            selectedScreen = screen
                                        },
                                        icon = {
                                            Icon(
                                                imageVector = screen.icon,
                                                contentDescription = null,
                                                modifier = Modifier.size(23.dp)
                                            )
                                        },
                                        label = {
                                            Text(
                                                text = screen.title,
                                                fontSize = 11.sp,
                                                fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.Medium
                                            )
                                        },
                                        colors = NavigationBarItemDefaults.colors(
                                            selectedIconColor = CrunchyOrange,
                                            selectedTextColor = CrunchyOrange,
                                            indicatorColor = CrunchyOrange.copy(alpha = 0.14f),
                                            unselectedIconColor = Color(0xFFD5D7DF),
                                            unselectedTextColor = Color(0xFFD5D7DF)
                                        )
                                    )
                                }
                            }
                        }
                    }
                }
            }
        ) { paddingValues ->
            val miniplayerScrollPadding = if (formFactor != NanamiDeviceFormFactor.TV && activePlayback != null && isPlayerMinimized) 88.dp else 0.dp
            CompositionLocalProvider(LocalNanamiMiniplayerBottomPadding provides miniplayerScrollPadding) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .consumeWindowInsets(paddingValues)
            ) {
                AnimatedContent(
                    targetState = currentRoute,
                    transitionSpec = {
                        when {
                            targetState.depth > initialState.depth -> {
                                (slideInHorizontally(tween(220)) { it / 5 } + fadeIn(tween(180))) togetherWith
                                    (slideOutHorizontally(tween(200)) { -it / 10 } + fadeOut(tween(140)))
                            }
                            targetState.depth < initialState.depth -> {
                                (slideInHorizontally(tween(200)) { -it / 10 } + fadeIn(tween(160))) togetherWith
                                    (slideOutHorizontally(tween(200)) { it / 5 } + fadeOut(tween(140)))
                            }
                            else -> {
                                (fadeIn(tween(170)) + scaleIn(tween(170), initialScale = 0.985f)) togetherWith
                                    fadeOut(tween(120))
                            }
                        }.using(SizeTransform(clip = false))
                    },
                    label = "Screen transition"
                ) { route ->
                    val castOfflineAnime: (OfflineEpisodeEntry) -> Unit = { entry ->
                        val videoFile = File(entry.vaultFilePath)
                        if (!videoFile.isFile) {
                            Toast.makeText(
                                context,
                                "Saved file missing; remove or re-download this episode.",
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            val castKey = "anime:${entry.mediaId}:e${entry.episodeNumber}"
                            castAnimeTargets[castKey] = entry
                            scope.launch {
                                val startMs = if (rememberPosition) {
                                    val savedSec = prefs.getPositionFlow(entry.mediaId, entry.episodeNumber).first()
                                    (savedSec * 1000L).takeIf { it >= 10_000L } ?: 0L
                                } else 0L
                                castController.requestCast(
                                    DownloadedCastMedia(
                                        key = castKey,
                                        title = "E${entry.episodeNumber} · ${entry.episodeTitle}",
                                        seriesTitle = entry.animeTitle,
                                        subtitle = "${entry.quality} · ${entry.audioType}",
                                        seasonNumber = null,
                                        episodeNumber = entry.episodeNumber,
                                        artworkUrl = entry.thumbnailUrl ?: entry.coverUrl,
                                        file = videoFile,
                                        startPositionMs = startMs,
                                        isMovie = false
                                    )
                                )
                            }
                        }
                    }
                    val currentActiveCastKey = (castController.activeMedia ?: castController.pendingMedia)?.key
                    when (route) {
                        is ScreenRoute.Anime -> screenStateHolder.SaveableStateProvider(route.stateKey) {
                            if (!hideNsfwContent || route.media.isVisibleWithNsfwHidden) {
                                AnimeDetailScreen(
                                    media = route.media,
                                    anilistToken = anilistToken,
                                    anilistUsername = anilistUsername,
                                    prefs = prefs,
                                    isActive = route == currentRoute && !isExpandedPlayer,
                                    hideNsfwContent = hideNsfwContent,
                                    onBack = { closeRoute(route) },
                                    onMediaUpdated = { profileRefresh++ },
                                    onAnimeClick = { if (route == currentRoute) openAnime(it) },
                                    onUserClick = { if (route == currentRoute) openUser(it) },
                                    onLoginClick = { openAuthDialog(clearCookies = false) },
                                    onCastOffline = castOfflineAnime,
                                    activeCastKey = currentActiveCastKey,
                                    onStartPlayback = ::startPlayback
                                )
                            }
                        }
                        is ScreenRoute.User -> screenStateHolder.SaveableStateProvider(route.stateKey) {
                            UserProfileScreen(
                                username = route.username,
                                anilistToken = anilistToken,
                                viewerUsername = anilistUsername,
                                isActive = route == currentRoute,
                                hideNsfwContent = hideNsfwContent,
                                onBack = { closeRoute(route) },
                                onAnimeClick = { if (route == currentRoute) openAnime(it) },
                                onUserClick = { if (route == currentRoute) openUser(it) }
                            )
                        }
                        is ScreenRoute.Social -> screenStateHolder.SaveableStateProvider(route.stateKey) {
                            AniListSocialScreen(
                                user = effectiveUser,
                                anilistToken = anilistToken,
                                hideNsfwContent = hideNsfwActivities,
                                onBack = { closeRoute(route) },
                                onAnimeClick = { if (route == currentRoute) openAnime(it) },
                                onUserClick = { if (route == currentRoute) openUser(it) }
                            )
                        }
                        is ScreenRoute.Tab -> screenStateHolder.SaveableStateProvider(route.stateKey) {
                            when (route.screen) {
                                NavigationScreen.DASHBOARD -> {
                                    val homeLibrarySeeds = remember(watchingList, visibleLists) {
                                        val completed = visibleLists.entries
                                            .filter { (k, _) -> k.equals("Completed", ignoreCase = true) || k.startsWith("Completed", ignoreCase = true) }
                                            .flatMap { it.value }
                                        val planning = visibleLists.entries
                                            .filter { (k, _) -> k.equals("Planning", ignoreCase = true) || k.startsWith("Planning", ignoreCase = true) }
                                            .flatMap { it.value }
                                        buildList {
                                            addAll(watchingList.map { it.mediaId })
                                            addAll(completed.take(8).map { it.mediaId })
                                            addAll(planning.take(4).map { it.mediaId })
                                        }.distinct().take(12)
                                    }
                                    DashboardScreen(
                                        user = effectiveUser,
                                        anilistToken = anilistToken,
                                        watchingList = watchingList,
                                        trendingList = trendingList.filterNsfw(hideNsfwContent),
                                        simulcastList = simulcastList.filterNsfw(hideNsfwContent),
                                        activitiesList = emptyList(),
                                        isLoading = isDashboardLoading,
                                        loadFailed = dashboardLoadFailed,
                                        isActivityLoading = false,
                                        activityLoadFailed = false,
                                        onLoginClick = { openAuthDialog(clearCookies = false) },
                                        onOpenSocial = ::openSocial,
                                        onRefresh = {
                                            dashboardRefresh++
                                            profileRefresh++
                                        },
                                        onAnimeClick = ::openAnime,
                                        onUserClick = ::openUser,
                                        hideNsfwContent = hideNsfwContent,
                                        librarySeeds = homeLibrarySeeds
                                    )
                                }
                                NavigationScreen.PROFILE -> ProfileScreen(
                                    allLists = visibleLists,
                                    anilistToken = anilistToken,
                                    prefs = prefs,
                                    hideNsfwContent = hideNsfwContent,
                                    pendingSyncCount = accountPendingCount,
                                    isSyncingQueue = isSyncingQueue,
                                    isLoading = isProfileLoading,
                                    loadFailed = profileLoadFailed,
                                    onRetry = { profileRefresh++ },
                                    onLoginClick = { openAuthDialog(clearCookies = false) },
                                    onAnimeClick = ::openAnime,
                                    onMediaUpdated = { profileRefresh++ },
                                    onStartPlayback = ::startPlayback,
                                    onCastOffline = castOfflineAnime,
                                    activeCastKey = currentActiveCastKey
                                )
                                NavigationScreen.SEARCH -> SearchScreen(
                                    anilistToken = anilistToken,
                                    browseItems = recommendations.filterNsfw(hideNsfwContent),
                                    hideNsfwContent = hideNsfwSearch,
                                    nsfwEnabled = !hideNsfwContent,
                                    isBrowseLoading = isRecLoading,
                                    browseLoadFailed = recLoadFailed,
                                    onRetryBrowse = { recRefresh++ },
                                    isLoggedIn = anilistToken.isNotBlank(),
                                    hasLocalSeeds = recommendationSeeds.isNotEmpty(),
                                    username = effectiveUser?.name ?: "Guest",
                                    selectedBrowseCategory = selectedRecCategory,
                                    onSelectBrowseCategory = { selectedRecCategory = it },
                                    onLoginClick = { openAuthDialog(clearCookies = false) },
                                    onAnimeClick = ::openAnime,
                                    onUserClick = ::openUser
                                )
                                NavigationScreen.SOCIAL -> AniListSocialScreen(
                                    user = effectiveUser,
                                    anilistToken = anilistToken,
                                    hideNsfwContent = hideNsfwActivities,
                                    isTabMode = true,
                                    onLoginClick = { openAuthDialog(clearCookies = false) },
                                    onBack = { selectedScreen = NavigationScreen.DASHBOARD },
                                    onAnimeClick = ::openAnime,
                                    onUserClick = ::openUser
                                )
                                NavigationScreen.SETTINGS -> SettingsScreen(
                                    user = effectiveUser,
                                    anilistUsername = anilistUsername,
                                    isLoggedIn = anilistToken.isNotBlank(),
                                    savedAccounts = savedAccounts,
                                    hideNsfwContent = hideNsfwContent,
                                    canShowNsfwContent = canShowNsfwContent,
                                    onToggleHideNsfwContent = { value -> scope.launch { prefs.setHideNsfwContent(value) } },
                                    doNotTrackNsfw = doNotTrackNsfw,
                                    onToggleDoNotTrackNsfw = { value -> scope.launch { prefs.setDoNotTrackNsfw(value) } },
                                    nsfwAnilistAccountId = nsfwAnilistAccountId,
                                    onSelectNsfwAnilistAccount = { accountId -> scope.launch { prefs.setNsfwAnilistAccountId(accountId) } },
                                    pendingSyncCount = accountPendingCount,
                                    isSyncingQueue = isSyncingQueue,
                                    onSyncNow = {
                                        scope.launch {
                                            val synced = LocalLibraryStore.flushPendingQueue(context, trackingAccounts)
                                            if (synced > 0) profileRefresh++
                                        }
                                    },
                                    offlineCount = completedDownloads.size,
                                    offlineTotalMb = offlineTotalMb,
                                    offlineTotalBytes = offlineTotalBytes,
                                    allowCellularDownload = allowCellularDownload,
                                    onToggleAllowCellularDownload = { enabled ->
                                        scope.launch {
                                            prefs.setAllowCellularDownload(enabled)
                                            TorrentStreamService.onNetworkPolicyChanged(context)
                                        }
                                    },
                                    seedDownloadOnWifi = seedDownloadOnWifi,
                                    onToggleSeedDownloadOnWifi = { scope.launch { prefs.setSeedDownloadOnWifi(it) } },
                                    confirmDeleteDownloads = confirmDeleteDownloads,
                                    onToggleConfirmDeleteDownloads = { scope.launch { prefs.setConfirmDeleteDownloads(it) } },
                                    preferredAudio = preferredAudio,
                                    onSelectPreferredAudio = { scope.launch { prefs.setPreferredAudio(it) } },
                                    autoFallbackSubWhenUndubbed = autoFallbackSubWhenUndubbed,
                                    onToggleAutoFallbackSubWhenUndubbed = { scope.launch { prefs.setAutoFallbackSubWhenUndubbed(it) } },
                                    preferredQuality = preferredQuality,
                                    onSelectPreferredQuality = { scope.launch { prefs.setPreferredQuality(it) } },
                                    playbackSpeed = playbackSpeed,
                                    onSelectPlaybackSpeed = { scope.launch { prefs.setPlaybackSpeed(it) } },
                                    autoSkipIntro = autoSkipIntro,
                                    onToggleAutoSkipIntro = { scope.launch { prefs.setAutoSkipIntro(it) } },
                                    autoplayNextEpisode = autoplayNextEpisode,
                                    onToggleAutoplayNextEpisode = { scope.launch { prefs.setAutoplayNextEpisode(it) } },
                                    swipeGesturesEnabled = swipeGesturesEnabled,
                                    onToggleSwipeGestures = { scope.launch { prefs.setSwipeGesturesEnabled(it) } },
                                    persistentDurationLine = persistentDurationLine,
                                    onTogglePersistentDurationLine = { scope.launch { prefs.setPersistentDurationLine(it) } },
                                    subtitleBlackFill = subtitleBlackFill,
                                    onToggleSubtitleBlackFill = { scope.launch { prefs.setSubtitleBlackFill(it) } },
                                    subtitleSize = subtitleSize,
                                    onSelectSubtitleSize = { scope.launch { prefs.setSubtitleSize(it) } },
                                    reportProgress = reportProgress,
                                    onToggleReportProgress = { scope.launch { prefs.setReportProgress(it) } },
                                    trackWatchedPercent = trackWatchedPercent,
                                    onSelectTrackWatchedPercent = { scope.launch { prefs.setTrackWatchedPercent(it) } },
                                    rememberPosition = rememberPosition,
                                    onToggleRememberPosition = { scope.launch { prefs.setRememberPosition(it) } },
                                    onShowWhatsNew = { showWhatsNewDialog = true },
                                    onLoginClick = { openAuthDialog(clearCookies = false) },
                                    onOpenQrAuth = { showQrAuthDialog = true },
                                    onAddAccountClick = { openAuthDialog(clearCookies = true) },
                                    onSwitchAccount = { acc ->
                                        scope.launch {
                                            prefs.switchAnilistAccount(acc)
                                            Toast.makeText(context, "Switched to @${acc.username}", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onRemoveAccount = { acc ->
                                        scope.launch {
                                            prefs.removeAnilistAccount(acc.username)
                                            Toast.makeText(context, "Removed @${acc.username}", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onGuestModeClick = {
                                        scope.launch {
                                            prefs.useGuestMode()
                                            Toast.makeText(context, "Switched to Local Guest Mode", Toast.LENGTH_SHORT).show()
                                        }
                                    },
                                    onLogoutClick = {
                                        scope.launch { prefs.clearAnilistSession(removeSavedAccount = true) }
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

        if (formFactor != NanamiDeviceFormFactor.TV) {
            DownloadedCastRemoteDialog(
                controller = castController,
                theme = castTheme,
                onDismiss = { castController.isRemoteSheetOpen = false }
            )
        }

        if (showQrAuthDialog) {
            NanamiQrAuthDialog(
                providerId = "anilist",
                providerLabel = "AniList",
                accentColor = CrunchyOrange,
                accentOnColor = Color.Black,
                surfaceColor = CrunchySurface,
                borderColor = CrunchyBorder,
                mutedTextColor = MaruTextMuted,
                onTokenReceived = { token ->
                    showQrAuthDialog = false
                    scope.launch {
                        val result = loadAniList {
                            val viewer = AniListClient.getViewer(token)
                            prefs.setAnilistSession(token, viewer)
                            viewer
                        }
                        val message = result.getOrNull()?.let {
                            profileRefresh++
                            "Connected as @${it.name}."
                        } ?: "Couldn't verify AniList account. Please try again."
                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                    }
                },
                onOpenBrowserOnThisDevice = { qrUrl ->
                    if (formFactor == NanamiDeviceFormFactor.TV) {
                        val target = qrUrl?.takeIf { it.isNotBlank() } ?: "https://maruchan.pages.dev/tv-auth"
                        val opened = runCatching {
                            context.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.isSuccess
                        if (!opened) {
                            Toast.makeText(context, "No browser found on this TV. Scan the QR code with your phone instead.", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        showQrAuthDialog = false
                        launchBrowserAuth(authClearCookies)
                    }
                },
                onDismiss = { showQrAuthDialog = false }
            )
        }

        if (showAnilistAuthDialog) {
            AniListAuthDialog(
                prefs = prefs,
                clearCookies = authClearCookies,
                onConnected = { profileRefresh++ },
                onClose = { showAnilistAuthDialog = false }
            )
        }

        // Root-level YouTube-style Watch Overlay & Draggable Miniplayer (persists across ALL app navigation!)
        val playing = activePlayback
        if (playing != null) {
            val isCastBarVisible = formFactor != NanamiDeviceFormFactor.TV &&
                showNavigationBars &&
                (castController.isCastingActive || castController.isPreparing)
            val miniBottomClearance = when {
                !useSideRail && showNavigationBars && isCastBarVisible -> 150.dp
                !useSideRail && showNavigationBars -> 88.dp
                else -> 12.dp
            }
            val offlineSeriesEps = remember(offlineEpisodes, playing.media.mediaId, playing.offlineOnly) {
                if (!playing.offlineOnly) emptyList()
                else offlineEpisodes
                    .filter { it.mediaId == playing.media.mediaId && it.isCompleted }
                    .sortedBy { it.episodeNumber }
            }
            val lastPlayable = if (playing.offlineOnly) {
                offlineSeriesEps.lastOrNull()?.episodeNumber ?: playing.episodeNum
            } else {
                playing.episodes.lastOrNull()?.episodeNumber
                    ?: playing.lastPlayableEpisode
                    ?: playing.episodeNum
            }
            val hasPrev = if (playing.offlineOnly) {
                offlineSeriesEps.any { it.episodeNumber < playing.episodeNum }
            } else {
                !playing.isSingleStandalone && playing.episodeNum > 1
            }
            val hasNext = if (playing.offlineOnly) {
                offlineSeriesEps.any { it.episodeNumber > playing.episodeNum }
            } else {
                !playing.isSingleStandalone && playing.episodeNum < lastPlayable
            }
            PlayerScreen(
                media = playing.media,
                episodeNum = playing.episodeNum,
                episodeTitle = playing.episodeTitle,
                initialAudioMode = playing.initialAudioMode,
                hasEnglishDub = playing.hasEnglishDub,
                prefs = prefs,
                episodes = playing.episodes,
                isMinimized = isPlayerMinimized,
                onMinimizedChange = { isPlayerMinimized = it },
                bottomNavClearance = miniBottomClearance,
                onOpenSeriesDetail = { targetMedia ->
                    isPlayerMinimized = true
                    openAnime(targetMedia)
                },
                onEpisodeWatched = { watchedNum ->
                    activePlayback = activePlayback?.let { cur ->
                        if (cur.media.mediaId == playing.media.mediaId && watchedNum > cur.media.progress) {
                            cur.copy(
                                media = cur.media.copy(
                                    progress = watchedNum,
                                    listStatus = cur.media.listStatus ?: "CURRENT"
                                )
                            )
                        } else cur
                    }
                    profileRefresh++
                },
                onSwitchEpisode = { targetNum ->
                    activePlayback = activePlayback?.let { cur ->
                        if (cur.offlineOnly) {
                            val match = offlineSeriesEps.firstOrNull { it.episodeNumber == targetNum }
                                ?: if (targetNum < cur.episodeNum) {
                                    offlineSeriesEps.lastOrNull { it.episodeNumber < cur.episodeNum }
                                } else {
                                    offlineSeriesEps.firstOrNull { it.episodeNumber > cur.episodeNum }
                                }
                            if (match != null) {
                                cur.copy(
                                    episodeNum = match.episodeNumber,
                                    episodeTitle = match.episodeTitle
                                )
                            } else cur
                        } else {
                            val epMeta = cur.episodes.firstOrNull { it.episodeNumber == targetNum }
                            cur.copy(
                                episodeNum = targetNum,
                                episodeTitle = epMeta?.title ?: "Episode $targetNum"
                            )
                        }
                    }
                },
                hasPrevEpisode = hasPrev,
                hasNextEpisode = hasNext,
                offlineOnly = playing.offlineOnly,
                lastPlayableEpisode = lastPlayable,
                onAudioModeChanged = { newMode ->
                    activePlayback = activePlayback?.let { cur ->
                        if (cur.media.mediaId == playing.media.mediaId) {
                            cur.copy(initialAudioMode = newMode)
                        } else cur
                    }
                },
                onBack = {
                    activePlayback = null
                    isPlayerMinimized = false
                }
            )
        }
        composerHost.activeRequest?.let { req ->
            AniListPostComposerOverlay(
                title = req.title,
                submitLabel = req.submitLabel,
                placeholder = req.placeholder,
                initialText = req.initialText,
                viewerName = req.viewerName,
                viewerAvatar = req.viewerAvatar,
                onDismiss = {
                    composerHost.activeRequest = null
                    req.onDismiss()
                },
                onSubmit = req.onSubmit
            )
        }

            NanamiTheaterConfirmBanner(
                accentColor = CrunchyOrange,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = if (activePlayback != null && isPlayerMinimized) 96.dp else 24.dp)
            )

        // Modal priority: Force Update > What's New > Soft Update / Announcement (never stack two modals!)
        val remoteNotice = activeRemoteNotice
        val launchRemoteUpdate: () -> Unit = {
            if (!isRemoteUpdating) {
                scope.launch {
                    isRemoteUpdating = true
                    remoteUpdateStatus = "Checking latest release…"
                    try {
                        val release = NanamiUpdater.checkUpdate(context)
                        if (release == null || release.code <= installedVersionCode) {
                            remoteUpdateStatus = "No newer APK published yet. You can check the Releases page."
                        } else {
                            remoteUpdateStatus = "Downloading ${formatNanamiVersionLabel(release.version)}…"
                            val apk = NanamiUpdater.download(context, release)
                            remoteUpdateStatus = "Opening installer…"
                            val opened = NanamiUpdater.openInstaller(context, apk)
                            if (!opened) {
                                remoteUpdateStatus = "Allow app installs in Settings, then tap Update again."
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        remoteUpdateStatus = e.message?.takeIf { it.isNotBlank() }
                            ?: "Couldn't download update right now. Try Releases page."
                    } finally {
                        isRemoteUpdating = false
                    }
                }
            }
        }
        when {
            remoteNotice != null && remoteNotice.isForceUpdate -> {
                RemoteNoticeDialog(
                    notice = remoteNotice,
                    isUpdating = isRemoteUpdating,
                    updateStatus = remoteUpdateStatus,
                    onTriggerUpdate = launchRemoteUpdate,
                    onOpenUrl = { url -> RemoteNoticeManager.openSafeHttpsUrl(context, url) },
                    onDismiss = {}
                )
            }
            showWhatsNewDialog -> {
                WhatsNewDialog(
                    versionName = installedVersionName,
                    onDismiss = {
                        showWhatsNewDialog = false
                        if (installedVersionCode > 0L) {
                            scope.launch { prefs.setLastSeenVersionCode(installedVersionCode) }
                        }
                    }
                )
            }
            remoteNotice != null -> {
                RemoteNoticeDialog(
                    notice = remoteNotice,
                    isUpdating = isRemoteUpdating,
                    updateStatus = remoteUpdateStatus,
                    onTriggerUpdate = launchRemoteUpdate,
                    onOpenUrl = { url -> RemoteNoticeManager.openSafeHttpsUrl(context, url) },
                    onDismiss = {
                        val dismissedId = remoteNotice.id
                        val rememberDismiss = remoteNotice.showOnce
                        activeRemoteNotice = null
                        if (rememberDismiss) {
                            scope.launch { prefs.dismissNoticeId(dismissedId) }
                        }
                    }
                )
            }
        }
        }
    }
    }
}

@Composable
private fun AniListAuthDialog(
    prefs: MAnimePrefs,
    clearCookies: Boolean = false,
    onConnected: () -> Unit = {},
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val expectedRedirect = remember { Uri.parse(AniListClient.REDIRECT_URI) }
    val oauthState = remember { UUID.randomUUID().toString() }
    val authUrl = remember(oauthState) {
        Uri.parse("https://anilist.co/api/v2/oauth/authorize").buildUpon()
            .appendQueryParameter("client_id", AniListClient.MASTER_CLIENT_ID)
            .appendQueryParameter("redirect_uri", AniListClient.REDIRECT_URI)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("state", oauthState)
            .build().toString()
    }
    var code by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(code) {
        val authCode = code ?: return@LaunchedEffect
        val result = loadAniList {
            val token = AniListClient.exchangeAuthCode(authCode) ?: error("AniList did not return a token.")
            val viewer = AniListClient.getViewer(token)
            prefs.setAnilistSession(token, viewer)
            viewer
        }
        val message = result.getOrNull()?.let {
            onConnected()
            "Connected as @${it.name}."
        } ?: "Couldn't connect to AniList. Please try again."
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        onClose()
    }

    fun handleRedirect(uri: Uri): Boolean {
        if (uri.scheme != expectedRedirect.scheme || uri.host != expectedRedirect.host ||
            uri.port != expectedRedirect.port || uri.encodedPath != expectedRedirect.encodedPath || uri.userInfo != null
        ) return false
        if (code != null) return true
        val returnedCode = uri.getQueryParameter("code")
        if (uri.getQueryParameter("state") == oauthState && !returnedCode.isNullOrBlank()) {
            code = returnedCode
        } else {
            Toast.makeText(context, "AniList sign-in was interrupted. Please try again.", Toast.LENGTH_SHORT).show()
            onClose()
        }
        return true
    }

    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = CrunchyBgBlack) {
            Column(modifier = Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CrunchySurface)
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = if (clearCookies) "Add Another AniList Account" else "Connect AniList",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 15.sp
                    )
                    IconButton(onClick = onClose) {
                        Icon(Icons.Default.Close, contentDescription = "Close", tint = Color.White)
                    }
                }

                if (code != null) {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(color = CrunchyOrange)
                            Text("Connecting your AniList account…", color = Color.White)
                        }
                    }
                } else {
                    AndroidView(
                        factory = { ctx ->
                            if (clearCookies) {
                                runCatching {
                                    CookieManager.getInstance().apply {
                                        removeAllCookies(null)
                                        flush()
                                    }
                                }
                            }
                            WebView(ctx).apply {
                                if (clearCookies) {
                                    clearCache(true)
                                    clearHistory()
                                }
                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                        return request.isForMainFrame &&
                                            (handleRedirect(request.url) || request.url.scheme != "https")
                                    }

                                    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                                        if (url != null && handleRedirect(Uri.parse(url))) view.stopLoading()
                                    }
                                }
                                loadUrl(authUrl)
                            }
                        },
                        modifier = Modifier.fillMaxSize(),
                        onRelease = { webView ->
                            webView.stopLoading()
                            webView.destroy()
                        }
                    )
                }
            }
        }
    }
}
