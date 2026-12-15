package io.maru.movies

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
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
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.browser.customtabs.CustomTabColorSchemeParams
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.maru.manime.auth.NanamiQrAuthDialog
import io.maru.manime.cast.DownloadedCastMedia
import io.maru.manime.cast.DownloadedCastRemoteDialog
import io.maru.manime.cast.DownloadedNowCastingBar
import io.maru.manime.cast.NanamiCastUiTheme
import io.maru.manime.cast.rememberNanamiDownloadedCastController
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.player.LocalNanamiPipController
import io.maru.manime.player.NanamiPipController
import io.maru.manime.tv.NanamiDeviceFormFactor
import io.maru.manime.tv.NanamiTheaterConfirmBanner
import io.maru.manime.tv.NanamiTheaterModeState
import io.maru.manime.tv.TheaterNavAction
import io.maru.manime.tv.isAndroidTv
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.manime.tv.rememberDeviceFormFactor
import io.maru.manime.tv.rememberIsTheaterMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File

internal val MoviesBackground = NetflixBlack
internal val MoviesAccent = NetflixRed

internal enum class MoviesNavTab(val title: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    LIST("My List", Icons.Default.BookmarkBorder),
    SEARCH("Search", Icons.Default.Search),
    ACCOUNT("Account", Icons.Default.PersonOutline),
}

private sealed interface MoviesRoute {
    data class Tab(val tab: MoviesNavTab) : MoviesRoute
    data class Detail(val title: MovieTitle, val id: Int) : MoviesRoute

    val stateKey: String
        get() = when (this) {
            is Tab -> tab.name
            is Detail -> "detail_$id"
        }

    val depth: Int
        get() = when (this) {
            is Tab -> 0
            is Detail -> 1 + id
        }
}

internal fun openCinemaCustomTab(context: Context, url: String) {
    val uri = Uri.parse(url)
    runCatching {
        val colors = CustomTabColorSchemeParams.Builder()
            .setToolbarColor(android.graphics.Color.BLACK)
            .setNavigationBarColor(android.graphics.Color.BLACK)
            .build()
        val intent = CustomTabsIntent.Builder()
            .setDefaultColorSchemeParams(colors)
            .setShowTitle(true)
            .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
            .build()
        intent.launchUrl(context, uri)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

internal fun ensureDefaultMoviesLauncherEnabled(context: Context) {
    val appCtx = context.applicationContext
    val pm = appCtx.packageManager
    runCatching {
        val defaultAlias = ComponentName(appCtx.packageName, "io.maru.movies.LauncherDefault")
        val state = pm.getComponentEnabledSetting(defaultAlias)
        if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
        ) {
            pm.setComponentEnabledSetting(
                defaultAlias,
                PackageManager.COMPONENT_ENABLED_STATE_DEFAULT,
                PackageManager.DONT_KILL_APP,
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

class MoviesLauncherRestoreReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            ensureDefaultMoviesLauncherEnabled(context)
        }
    }
}

class MainActivity : ComponentActivity() {
    internal val incomingAuthCallbacks = Channel<Uri>(Channel.BUFFERED)
    private val pipController = NanamiPipController()
    private var lastDispatchedAuthUri: String? = null

    private fun dispatchIncomingAuth(uri: Uri?) {
        if (uri == null) return
        val raw = uri.toString()
        if (raw == lastDispatchedAuthUri) return
        lastDispatchedAuthUri = raw
        incomingAuthCallbacks.trySend(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureDefaultMoviesLauncherEnabled(this)
        pipController.register(this)
        dispatchIncomingAuth(intent?.data)
        if (!isAndroidTv(this) && !isInMultiWindowMode && resources.configuration.smallestScreenWidthDp in 1..599) {
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        applyDarkSystemBars()
        val catalog = MoviesCatalog()
        val library = MovieLibrary(applicationContext)
        val simkl = Simkl(applicationContext)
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
            CompositionLocalProvider(LocalNanamiPipController provides pipController) {
                MaterialTheme(colorScheme = NanamiMoviesColorScheme) {
                    MoviesApp(this, catalog, library, simkl)
                }
            }
        }
        window.decorView.post { applyDarkSystemBars() }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        pipController.handleUserLeaveHint(this)
    }

    override fun onDestroy() {
        pipController.unregister(this)
        super.onDestroy()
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

    override fun onKeyDown(keyCode: Int, event: android.view.KeyEvent?): Boolean {
        if (keyCode == android.view.KeyEvent.KEYCODE_BUTTON_B) {
            onBackPressedDispatcher.onBackPressed()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN && !isAndroidTv(this) && NanamiTheaterModeState.isTheaterMode.value) {
            NanamiTheaterModeState.exitTheaterMode()
        }
        return super.dispatchTouchEvent(ev)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (ActiveMoviesMediaKeyBridge.dispatch(event)) return true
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        dispatchIncomingAuth(intent.data)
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
}

private data class PlaybackRequest(
    val title: MovieTitle,
    val episode: MovieEpisode?,
    val position: Long,
    val offlineFile: File?,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MoviesApp(
    activity: MainActivity,
    catalog: MoviesCatalog,
    library: MovieLibrary,
    simkl: Simkl,
) {
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val routeStateHolder = rememberSaveableStateHolder()
    val formFactor = rememberDeviceFormFactor()
    val isTv = formFactor == NanamiDeviceFormFactor.TV
    val useSideRail = formFactor != NanamiDeviceFormFactor.PHONE
    val vault = MoviesDownloadVault
    val downloads by vault.items.collectAsState()

    var selectedTab by rememberSaveable { mutableStateOf(MoviesNavTab.HOME) }
    var detailStack by remember { mutableStateOf<List<MoviesRoute.Detail>>(emptyList()) }
    var nextRouteId by rememberSaveable { mutableIntStateOf(0) }
    val currentRoute: MoviesRoute = detailStack.lastOrNull() ?: MoviesRoute.Tab(selectedTab)

    var playback by remember { mutableStateOf<PlaybackRequest?>(null) }
    var isPlayerMinimized by remember { mutableStateOf(false) }
    val isExpandedPlayer = playback != null && !isPlayerMinimized

    var showSimklAuthDialog by remember { mutableStateOf(false) }
    var showSimklQrDialog by remember { mutableStateOf(false) }
    var completingSimklCallback by remember { mutableStateOf(false) }
    var showTopAccountMenu by remember { mutableStateOf(false) }

    var hideMature by remember { mutableStateOf(MoviesPreferences.hideMature(activity)) }
    var doNotTrackMature by remember { mutableStateOf(MoviesPreferences.doNotTrackMature(activity)) }
    var reportProgress by remember { mutableStateOf(MoviesPreferences.reportProgress(activity)) }
    var rememberPosition by remember { mutableStateOf(MoviesPreferences.rememberPosition(activity)) }
    var preferredQuality by remember { mutableStateOf(MoviesPreferences.preferredQuality(activity)) }

    var saved by remember { mutableStateOf(library.saved()) }
    var savedOrder by remember { mutableStateOf(library.savedOrder()) }
    var recent by remember { mutableStateOf(library.recent()) }
    var history by remember { mutableStateOf(library.history()) }
    var slotResumes by remember { mutableStateOf(library.slotResumes()) }
    LaunchedEffect(Unit) {
        MoviesSeasonPairingResolver.init(activity)
    }
    var remote by remember { mutableStateOf(emptySet<TitleRef>()) }
    var remoteHistory by remember { mutableStateOf(emptyList<WatchProgress>()) }
    var ratings by remember { mutableStateOf(library.ratings()) }
    var tracking by remember { mutableStateOf(library.tracking()) }

    var accountKey by remember { mutableStateOf(simkl.connectionKey.takeIf { simkl.isConnected }) }
    var activeSimklAccount by remember(accountKey) { mutableStateOf(simkl.activeAccount()) }
    var savedSimklAccounts by remember(accountKey) { mutableStateOf(simkl.accounts()) }
    var syncMessage by remember { mutableStateOf<String?>(null) }
    var pendingSyncCount by remember { mutableIntStateOf(0) }
    var isSyncingQueue by remember { mutableStateOf(false) }

    val syncSignal = remember { Channel<Unit>(Channel.CONFLATED) }
    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    var prompted by rememberSaveable { mutableStateOf(false) }

    val installedVersionName = remember(activity) {
        runCatching { MoviesUpdater.installedVersionName(activity) }.getOrDefault("")
    }
    val installedVersionCode = remember(activity) {
        runCatching { MoviesUpdater.installedCode(activity) }.getOrDefault(0L)
    }
    var showWhatsNewDialog by remember { mutableStateOf(false) }
    var activeRemoteNotice by remember { mutableStateOf<MoviesRemoteNotice?>(null) }
    var lastRemoteNoticeCheckAt by remember { mutableLongStateOf(0L) }
    var isRemoteUpdating by remember { mutableStateOf(false) }
    var remoteUpdateStatus by remember { mutableStateOf<String?>(null) }

    fun refreshRemoteNotice(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && activeRemoteNotice != null) return
        if (!force && lastRemoteNoticeCheckAt > 0L && now - lastRemoteNoticeCheckAt < 30L * 60L * 1000L) return
        lastRemoteNoticeCheckAt = now
        scope.launch {
            val dismissed = MoviesPreferences.dismissedNoticeIds(activity)
            val notice = MoviesRemoteNoticeManager.fetchActiveNotice(activity, dismissed)
            if (notice != null) {
                activeRemoteNotice = notice
            }
        }
    }

    LaunchedEffect(Unit) {
        if (installedVersionCode > 0L) {
            val seen = MoviesPreferences.lastSeenVersionCode(activity)
            if (seen == 0L) {
                MoviesPreferences.setLastSeenVersionCode(activity, installedVersionCode)
            } else if (seen < installedVersionCode) {
                showWhatsNewDialog = true
            }
        }
        refreshRemoteNotice(force = true)
    }

    fun refreshAccountModels() {
        accountKey = simkl.connectionKey.takeIf { simkl.isConnected }
        activeSimklAccount = simkl.activeAccount()
        savedSimklAccounts = simkl.accounts()
    }

    fun computePendingCount(key: String?): Int {
        if (key == null) return 0
        return library.pendingList(key).size +
            library.pendingWatch(key).size +
            library.pendingRatings(key).size +
            library.pendingStatuses(key).size
    }

    fun refreshProgress() {
        recent = library.recent()
        history = library.history()
        slotResumes = library.slotResumes()
        pendingSyncCount = computePendingCount(accountKey)
    }

    fun openDetail(title: MovieTitle, allowWhileExpanded: Boolean = false) {
        if (isExpandedPlayer && !allowWhileExpanded) return
        if (hideMature && title.isMature) return
        if (detailStack.lastOrNull()?.title?.ref == title.ref) return
        detailStack = detailStack + MoviesRoute.Detail(title, nextRouteId++)
    }

    fun closeDetail(route: MoviesRoute.Detail) {
        if (detailStack.lastOrNull() == route) {
            routeStateHolder.removeState(route.stateKey)
            detailStack = detailStack.dropLast(1)
        }
    }

    var simklAuthClearCookies by remember { mutableStateOf(false) }

    fun launchSimklBrowserAuth(clearCookies: Boolean = false) {
        if (clearCookies) {
            Toast.makeText(
                activity,
                "Sign out of your current SIMKL account in the browser if prompted to add another account.",
                Toast.LENGTH_LONG,
            ).show()
        }
        scope.launch {
            runCatching {
                val session = simkl.createPkceSession(forAppDeepLink = true)
                openCinemaCustomTab(activity, session.authorizeUrl)
            }.onFailure {
                showSimklAuthDialog = true
            }
        }
    }

    fun openSimklWebAuth(clearCookies: Boolean = false) {
        if (formFactor == NanamiDeviceFormFactor.TV || formFactor == NanamiDeviceFormFactor.TABLET) {
            simklAuthClearCookies = clearCookies
            showSimklQrDialog = true
            return
        }
        launchSimklBrowserAuth(clearCookies)
    }

    // Intercept returning `nanamimovies://simkl-auth?code=...&state=...` callback without self-cancellation!
    LaunchedEffect(Unit) {
        for (uri in activity.incomingAuthCallbacks) {
            if (!simkl.isAppAuthCallback(uri)) continue
            completingSimklCallback = true
            try {
                val account = simkl.completeAppCallback(uri)
                refreshAccountModels()
                showSimklAuthDialog = false
                syncSignal.trySend(Unit)
                Toast.makeText(activity, "Connected to SIMKL as ${account.label}", Toast.LENGTH_SHORT).show()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Toast.makeText(activity, e.message ?: "Couldn't complete SIMKL sign-in.", Toast.LENGTH_LONG).show()
            } finally {
                completingSimklCallback = false
            }
        }
    }

    LaunchedEffect(vault) { vault.load(activity.applicationContext) }
    LaunchedEffect(playback) { if (playback == null) refreshProgress() }

    LaunchedEffect(hideMature, detailStack, playback) {
        if (hideMature) {
            val hidden = detailStack.filter { it.title.isMature }
            if (hidden.isNotEmpty()) {
                hidden.forEach { routeStateHolder.removeState(it.stateKey) }
                detailStack = detailStack - hidden.toSet()
            }
            if (playback?.title?.isMature == true) {
                playback = null
                isPlayerMinimized = false
            }
        }
    }

    DisposableEffect(activity) {
        val watcher = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_START) {
                syncSignal.trySend(Unit)
                refreshRemoteNotice(force = false)
            }
        }
        activity.lifecycle.addObserver(watcher)
        onDispose { activity.lifecycle.removeObserver(watcher) }
    }

    LaunchedEffect(accountKey) {
        remote = emptySet()
        remoteHistory = emptyList()
        syncMessage = null
        activeSimklAccount = simkl.activeAccount()
        savedSimklAccounts = simkl.accounts()
        val key = accountKey ?: run {
            ratings = library.ratings()
            tracking = library.tracking()
            pendingSyncCount = 0
            isSyncingQueue = false
            return@LaunchedEffect
        }
        if (activeSimklAccount?.username.isNullOrBlank()) {
            runCatching { simkl.refreshViewerProfile() }.onSuccess {
                activeSimklAccount = simkl.activeAccount()
                savedSimklAccounts = simkl.accounts()
            }
        }
        ratings = library.pendingRatings(key).associate { it.title to it.score }
        tracking = library.pendingStatuses(key).associate { it.title to it.status }
        pendingSyncCount = computePendingCount(key)

        while (isActive) {
            var retry = false
            try {
                isSyncingQueue = true
                val list = library.pendingList(key)
                val watch = library.pendingWatch(key)
                syncMessage = "Syncing with SIMKL…"
                for (pending in list) {
                    val ref = pending.title
                    try { simkl.setWatchlisted(ref.imdbId, ref.kind == MovieKind.SERIES, pending.listed, key) }
                    catch (_: SimklTitleUnavailable) { }
                    library.finishList(key, pending)
                }
                for (pending in watch) {
                    val entry = pending.progress
                    try { simkl.markWatched(entry.title.imdbId, entry.season, entry.episode, pending.watched, key) }
                    catch (_: SimklTitleUnavailable) { }
                    library.finishWatch(key, pending)
                }
                for (rating in library.pendingRatings(key)) {
                    try { simkl.rate(rating.title, rating.score, key) }
                    catch (_: SimklTitleUnavailable) { }
                    library.finishRating(key, rating)
                }
                for (status in library.pendingStatuses(key)) {
                    try { simkl.track(status.title, status.status, key) }
                    catch (_: SimklTitleUnavailable) { }
                    library.finishStatus(key, status)
                }
                val snapshot = simkl.librarySnapshot()
                val listFromSimkl = snapshot.planned.toMutableSet()
                for (pending in library.pendingList(key)) {
                    if (pending.listed) listFromSimkl.add(pending.title) else listFromSimkl.remove(pending.title)
                }
                val pendingStatuses = library.pendingStatuses(key)
                for (pending in pendingStatuses) {
                    if (pending.status == MovieWatchStatus.PLAN) listFromSimkl.add(pending.title) else listFromSimkl.remove(pending.title)
                }
                remote = listFromSimkl
                val pendingUnlisted = library.pendingList(key).filterNot { it.listed }.mapTo(mutableSetOf()) { it.title }
                val pendingDeletes = library.pendingWatch(key).filterNot { it.watched }.mapTo(mutableSetOf()) { it.progress.key }
                remoteHistory = snapshot.completed.filterNot { it.key in pendingDeletes || it.title in pendingUnlisted }
                ratings = snapshot.ratings + library.pendingRatings(key).associate { it.title to it.score }
                tracking = (snapshot.statuses - pendingUnlisted) + pendingStatuses.associate { it.title to it.status }
                pendingSyncCount = computePendingCount(key)
                syncMessage = "My List & watch history synced"
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                refreshAccountModels()
                val pending = computePendingCount(key)
                pendingSyncCount = pending
                syncMessage = if (pending > 0) "$pending changes queued to sync when online"
                else "Couldn't refresh SIMKL right now"
                retry = pending > 0
            } finally {
                isSyncingQueue = false
            }
            if (retry) withTimeoutOrNull(30_000) { syncSignal.receive() } else syncSignal.receive()
        }
    }

    fun startPlayback(title: MovieTitle, episode: MovieEpisode?, file: File? = null) {
        val current = playback
        if (current != null && current.title.ref == title.ref && current.episode?.id == episode?.id) {
            isPlayerMinimized = false
            return
        }
        val position = if (rememberPosition) {
            library.resumePositionFor(title.ref, episode)
        } else 0L
        playback = PlaybackRequest(title, episode, position, file ?: vault.completedFile(activity, title, episode))
        isPlayerMinimized = false
    }

    fun toggleSaved(title: MovieTitle) {
        if (doNotTrackMature && title.isMature) return
        val ref = title.ref
        val adding = ref !in saved && ref !in remote
        saved = if (adding) saved + ref else saved - ref
        library.save(saved)
        savedOrder = library.savedOrder()
        accountKey?.let { key ->
            if (!adding) remote = remote - ref
            library.queueList(key, ref, adding)
            pendingSyncCount = computePendingCount(key)
            syncSignal.trySend(Unit)
        }
        if (accountKey == null && (adding && ref !in tracking || !adding && tracking[ref] == MovieWatchStatus.PLAN)) {
            val status = MovieWatchStatus.PLAN.takeIf { adding }
            library.track(ref, status, null)
            tracking = library.tracking()
        }
    }

    fun markWatched(title: MovieTitle, episode: MovieEpisode?, watched: Boolean) {
        if (doNotTrackMature && title.isMature) return
        val batch = if (title.kind == MovieKind.SERIES && episode == null) title.episodes else listOf(episode)
        for (entry in batch) {
            val progress = library.markWatched(title.ref, entry, watched)
            if (!watched) remoteHistory = remoteHistory.filterNot { it.key == progress.key }
            accountKey?.let { key ->
                if (library.queueWatch(key, progress, watched)) {
                    pendingSyncCount = computePendingCount(key)
                    syncSignal.trySend(Unit)
                }
            }
        }
        refreshProgress()
    }

    fun rate(title: MovieTitle, score: Int) {
        if (doNotTrackMature && title.isMature) return
        library.rate(title.ref, score, accountKey)
        ratings = ratings + (title.ref to score)
        if (accountKey != null) {
            pendingSyncCount = computePendingCount(accountKey)
            syncSignal.trySend(Unit)
        }
    }

    fun track(title: MovieTitle, status: MovieWatchStatus?) {
        if (doNotTrackMature && title.isMature) return
        val key = accountKey
        val ref = title.ref
        if (status == null) {
            library.track(ref, null, key)
            tracking = tracking - ref
            saved = saved - ref
            library.save(saved)
            savedOrder = library.savedOrder()
            if (title.kind == MovieKind.MOVIE) {
                markWatched(title, null, false)
            }
            if (key != null) {
                remote = remote - ref
                library.queueList(key, ref, false)
                pendingSyncCount = computePendingCount(key)
                syncSignal.trySend(Unit)
            }
            return
        }
        val wasCompleted = tracking[ref] == MovieWatchStatus.COMPLETED ||
            (title.kind == MovieKind.MOVIE && combinedHistoryValue(history, remoteHistory, ref))
        library.track(ref, status, key)
        tracking = tracking + (ref to status)
        if (title.kind == MovieKind.MOVIE) {
            if (status == MovieWatchStatus.COMPLETED) {
                markWatched(title, null, true)
            } else if (wasCompleted) {
                markWatched(title, null, false)
            }
        }
        if (key == null) {
            saved = if (status == MovieWatchStatus.PLAN) saved + ref else saved - ref
            library.save(saved)
            savedOrder = library.savedOrder()
        } else {
            remote = if (status == MovieWatchStatus.PLAN) remote + ref else remote - ref
            pendingSyncCount = computePendingCount(key)
            syncSignal.trySend(Unit)
        }
    }

    fun queueDownloads(title: MovieTitle, episodes: List<MovieEpisode?>) {
        if (Build.VERSION.SDK_INT >= 33 && !prompted && ContextCompat.checkSelfPermission(activity, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            prompted = true
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        scope.launch {
            try {
                val count = vault.enqueue(activity, title, episodes)
                val msg = when (count) {
                    0 -> "Already in Downloads."
                    1 -> "Added to Downloads."
                    else -> "$count episodes added to Downloads."
                }
                snackbar.showSnackbar(msg)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                snackbar.showSnackbar(error.message ?: "Couldn't start the download.")
            }
        }
    }

    BackHandler(!isExpandedPlayer && (detailStack.isNotEmpty() || selectedTab != MoviesNavTab.HOME)) {
        when {
            detailStack.isNotEmpty() -> closeDetail(detailStack.last())
            else -> selectedTab = MoviesNavTab.HOME
        }
    }

    val showNavigationChrome = currentRoute is MoviesRoute.Tab
    val combinedHistory = remember(history, remoteHistory) {
        (history + remoteHistory).distinctBy(WatchProgress::key).sortedByDescending(WatchProgress::updated)
    }
    val watchedMovieRefs = remember(combinedHistory) {
        combinedHistory
            .filter { it.completed && it.season == null && it.episode == null }
            .mapTo(mutableSetOf()) { it.title }
    }

    val castTargets = remember { mutableStateMapOf<String, Pair<MovieTitle, MovieEpisode?>>() }
    val latestReportProgress by rememberUpdatedState(reportProgress)
    val latestRememberPosition by rememberUpdatedState(rememberPosition)
    val latestDoNotTrackMature by rememberUpdatedState(doNotTrackMature)
    val latestAccountKey by rememberUpdatedState(accountKey)
    val castController = rememberNanamiDownloadedCastController(
        context = activity,
        appTitle = "Nanami Movies",
        onProgress = { media, posMs, durMs ->
            val target = castTargets[media.key] ?: return@rememberNanamiDownloadedCastController
            val (castTitle, castEpisode) = target
            if (latestDoNotTrackMature && castTitle.isMature) return@rememberNanamiDownloadedCastController
            if (!latestReportProgress && !latestRememberPosition) return@rememberNanamiDownloadedCastController
            val progress = library.record(
                title = castTitle.ref,
                episode = castEpisode,
                position = posMs,
                duration = durMs,
                completion = MoviesPreferences.completion(activity),
                allowCompletion = latestReportProgress,
            )
            if (progress != null) {
                if (latestReportProgress && progress.completed) {
                    latestAccountKey?.let { key ->
                        if (library.queueWatch(key, progress, true)) {
                            syncSignal.trySend(Unit)
                        }
                    }
                }
                refreshProgress()
            }
        },
    )
    val castTheme = remember {
        NanamiCastUiTheme(
            appTitle = "Nanami Movies",
            accentColor = NetflixRed,
            accentOnColor = Color.White,
            surfaceColor = NetflixSurface,
            cardColor = NetflixCardBg,
            borderColor = NetflixBorder,
            textMutedColor = NetflixTextMuted,
            activeStatusColor = NetflixMatchGreen,
        )
    }

    val isTheaterMode = rememberIsTheaterMode()
    SideEffect {
        MainActivity.theaterBypassForPlayer = playback != null && !isPlayerMinimized
        MainActivity.theaterBypassForTextInput = currentRoute is MoviesRoute.Tab && selectedTab == MoviesNavTab.SEARCH
    }

    Box(modifier = Modifier.fillMaxSize().background(NetflixBlack)) {
        Row(modifier = Modifier.fillMaxSize()) {
            AnimatedVisibility(
                visible = useSideRail && showNavigationChrome && !isTheaterMode,
                enter = slideInHorizontally(tween(240)) { -it } + expandHorizontally(tween(240)) + fadeIn(tween(180)),
                exit = slideOutHorizontally(tween(220)) { -it } + shrinkHorizontally(tween(220)) + fadeOut(tween(150)),
            ) {
                Row(modifier = Modifier.fillMaxHeight()) {
                    NavigationRail(
                        containerColor = Color(0xFF0A0A0D),
                        contentColor = Color.White,
                        header = {
                            Image(
                                painter = painterResource(id = R.drawable.ic_nanami_movies_logo),
                                contentDescription = "Nanami Movies",
                                modifier = Modifier
                                    .padding(top = 12.dp, bottom = 8.dp)
                                    .size(38.dp),
                            )
                        },
                    ) {
                        Spacer(Modifier.height(8.dp))
                        MoviesNavTab.entries.forEach { navItem ->
                            val isSelected = selectedTab == navItem
                            NavigationRailItem(
                                selected = isSelected,
                                onClick = { selectedTab = navItem },
                                modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 10.dp),
                                icon = {
                                    Icon(
                                        imageVector = navItem.icon,
                                        contentDescription = null,
                                        modifier = Modifier.size(23.dp),
                                    )
                                },
                                label = {
                                    Text(
                                        text = navItem.title,
                                        fontSize = 11.sp,
                                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.Medium,
                                    )
                                },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = NetflixRed,
                                    selectedTextColor = NetflixRed,
                                    indicatorColor = NetflixRed.copy(alpha = 0.16f),
                                    unselectedIconColor = Color(0xFFD5D7DF),
                                    unselectedTextColor = Color(0xFFD5D7DF),
                                ),
                            )
                        }
                    }
                    VerticalDivider(color = Color(0xFF1A1A22), thickness = 1.dp)
                }
            }

            Scaffold(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                containerColor = NetflixBlack,
                snackbarHost = {
                    SnackbarHost(
                        hostState = snackbar,
                        modifier = Modifier.padding(
                            bottom = if (!isTv && playback != null && isPlayerMinimized) 84.dp else 0.dp,
                        ),
                    )
                },
                contentWindowInsets = if (showNavigationChrome) ScaffoldDefaults.contentWindowInsets else WindowInsets(0, 0, 0, 0),
                topBar = {
                    if (showNavigationChrome) {
                        AnimatedContent(
                            targetState = isTheaterMode,
                            transitionSpec = {
                                (slideInVertically(tween(240)) { -it / 3 } + fadeIn(tween(200))) togetherWith
                                    (slideOutVertically(tween(180)) { -it / 3 } + fadeOut(tween(140)))
                            },
                            label = "android_movies_topbar_theater",
                        ) { theater ->
                        if (theater) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .background(
                                        Brush.verticalGradient(
                                            0f to Color(0xFF120E12),
                                            1f to NetflixBlack,
                                        )
                                    )
                                    .statusBarsPadding(),
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(64.dp)
                                        .focusGroup()
                                        .padding(horizontal = 20.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Image(
                                            painter = painterResource(id = R.drawable.ic_nanami_movies_logo),
                                            contentDescription = "Nanami Movies",
                                            modifier = Modifier.size(30.dp),
                                        )
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text("nanami", fontWeight = FontWeight.ExtraBold, fontSize = 17.sp, color = NetflixRed)
                                            Text("movies", fontWeight = FontWeight.Bold, fontSize = 17.sp, color = Color.White)
                                        }
                                    }

                                    Row(
                                        modifier = Modifier
                                            .weight(1f)
                                            .horizontalScroll(rememberScrollState())
                                            .focusGroup(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    ) {
                                        MoviesNavTab.entries.forEach { navItem ->
                                            val isSelected = selectedTab == navItem
                                            val pillBg by animateColorAsState(
                                                targetValue = if (isSelected) NetflixRed.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.04f),
                                                animationSpec = tween(180),
                                                label = "tv_movies_tab_bg",
                                            )
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = pillBg,
                                                border = BorderStroke(1.dp, if (isSelected) NetflixRed.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.08f)),
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1.05f)
                                                    .clickable { selectedTab = navItem },
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(7.dp),
                                                ) {
                                                    Icon(
                                                        imageVector = navItem.icon,
                                                        contentDescription = navItem.title,
                                                        tint = if (isSelected) NetflixRed else Color(0xFFE0E3EC),
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                    Text(
                                                        text = navItem.title,
                                                        color = if (isSelected) Color.White else Color(0xFFD5D8E4),
                                                        fontSize = 13.sp,
                                                        fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                                        maxLines = 1,
                                                    )
                                                }
                                            }
                                        }

                                        val miniPlaying = playback?.takeIf { isPlayerMinimized }
                                        if (miniPlaying != null) {
                                            val miniLabel = miniPlaying.episode?.let { ep ->
                                                "${miniPlaying.title.title} • S${ep.season}:E${ep.episode}"
                                            } ?: miniPlaying.title.title
                                            Surface(
                                                shape = RoundedCornerShape(999.dp),
                                                color = NetflixRed.copy(alpha = 0.18f),
                                                border = BorderStroke(1.2.dp, NetflixRed.copy(alpha = 0.85f)),
                                                modifier = Modifier
                                                    .widthIn(max = 220.dp)
                                                    .clip(RoundedCornerShape(999.dp))
                                                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1.05f)
                                                    .clickable { isPlayerMinimized = false },
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                                ) {
                                                    Icon(Icons.Default.PlayArrow, contentDescription = "Open Now Playing", tint = NetflixRed, modifier = Modifier.size(16.dp))
                                                    Text(
                                                        text = miniLabel,
                                                        color = Color.White,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.ExtraBold,
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    if (savedSimklAccounts.isNotEmpty()) {
                                        Surface(
                                            onClick = { selectedTab = MoviesNavTab.ACCOUNT },
                                            shape = RoundedCornerShape(18.dp),
                                            color = NetflixCardBg,
                                            border = BorderStroke(1.dp, if (accountKey != null) NetflixRed else NetflixBorder),
                                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 18.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                if (activeSimklAccount?.avatarUrl != null && accountKey != null) {
                                                    CrossfadeArtwork(
                                                        model = activeSimklAccount?.avatarUrl,
                                                        contentDescription = activeSimklAccount?.label,
                                                        modifier = Modifier.size(20.dp).clip(CircleShape),
                                                    )
                                                } else {
                                                    Icon(Icons.Default.PersonOutline, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(18.dp))
                                                }
                                                Text(
                                                    text = if (accountKey != null) {
                                                        activeSimklAccount?.username ?: activeSimklAccount?.label?.removePrefix("@") ?: "SIMKL"
                                                    } else "Guest",
                                                    color = Color.White,
                                                    fontSize = 12.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    maxLines = 1,
                                                )
                                            }
                                        }
                                    } else {
                                        Surface(
                                            onClick = { openSimklWebAuth(false) },
                                            shape = RoundedCornerShape(18.dp),
                                            color = NetflixCardBg,
                                            border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.7f)),
                                            modifier = Modifier.nanamiFocusHighlight(NetflixRed, cornerRadius = 18.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                            ) {
                                                Icon(Icons.Default.PersonOutline, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(16.dp))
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
                                                0.2f to NetflixRed.copy(alpha = 0.42f),
                                                0.8f to NetflixRed.copy(alpha = 0.25f),
                                                1f to Color.Transparent,
                                            )
                                        ),
                                )
                            }
                        } else {
                        TopAppBar(
                            title = {
                                if (selectedTab == MoviesNavTab.HOME) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    ) {
                                        if (!useSideRail) {
                                            Image(
                                                painter = painterResource(id = R.drawable.ic_nanami_movies_logo),
                                                contentDescription = "Nanami Movies",
                                                modifier = Modifier.size(34.dp),
                                            )
                                        }
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "nanami",
                                                fontWeight = FontWeight.ExtraBold,
                                                fontSize = 19.sp,
                                                color = NetflixRed,
                                            )
                                            Text(
                                                text = "movies",
                                                fontWeight = FontWeight.Bold,
                                                fontSize = 19.sp,
                                                color = Color.White,
                                            )
                                        }
                                    }
                                } else {
                                    Text(
                                        text = selectedTab.title,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 21.sp,
                                        color = Color.White,
                                    )
                                }
                            },
                            actions = {
                                if (savedSimklAccounts.isNotEmpty()) {
                                    Box {
                                        Surface(
                                            onClick = { showTopAccountMenu = true },
                                            shape = RoundedCornerShape(18.dp),
                                            color = NetflixCardBg,
                                            border = BorderStroke(1.dp, if (accountKey != null) NetflixRed else NetflixBorder),
                                            modifier = Modifier
                                                .padding(end = 8.dp)
                                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 18.dp),
                                        ) {
                                            Row(
                                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                            ) {
                                                if (activeSimklAccount?.avatarUrl != null && accountKey != null) {
                                                    CrossfadeArtwork(
                                                        model = activeSimklAccount?.avatarUrl,
                                                        contentDescription = activeSimklAccount?.label,
                                                        modifier = Modifier
                                                            .size(20.dp)
                                                            .clip(CircleShape),
                                                    )
                                                } else {
                                                    Icon(
                                                        Icons.Default.PersonOutline,
                                                        contentDescription = null,
                                                        tint = NetflixRed,
                                                        modifier = Modifier.size(18.dp),
                                                    )
                                                }
                                                Text(
                                                    text = if (accountKey != null) {
                                                        activeSimklAccount?.username ?: activeSimklAccount?.label?.removePrefix("@") ?: "SIMKL"
                                                    } else "Guest",
                                                    color = Color.White,
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Bold,
                                                )
                                                if (savedSimklAccounts.size > 1) {
                                                    Icon(
                                                        Icons.Default.ArrowDropDown,
                                                        contentDescription = null,
                                                        tint = NetflixTextMuted,
                                                        modifier = Modifier.size(16.dp),
                                                    )
                                                }
                                            }
                                        }

                                        DropdownMenu(
                                            expanded = showTopAccountMenu,
                                            onDismissRequest = { showTopAccountMenu = false },
                                            containerColor = NetflixSurface,
                                        ) {
                                            savedSimklAccounts.forEach { acc ->
                                                val isCurrent = accountKey == acc.id
                                                DropdownMenuItem(
                                                    text = {
                                                        Text(
                                                            text = if (isCurrent) "${acc.label} (Active)" else acc.label,
                                                            color = if (isCurrent) NetflixRed else Color.White,
                                                            fontWeight = if (isCurrent) FontWeight.ExtraBold else FontWeight.Medium,
                                                        )
                                                    },
                                                    onClick = {
                                                        showTopAccountMenu = false
                                                        if (!isCurrent) {
                                                            scope.launch {
                                                                runCatching { simkl.selectAccount(acc.id) }
                                                                refreshAccountModels()
                                                            }
                                                        }
                                                    },
                                                )
                                            }
                                            HorizontalDivider(color = NetflixBorder)
                                            DropdownMenuItem(
                                                text = { Text("+ Add SIMKL Account", color = NetflixRed, fontWeight = FontWeight.Bold) },
                                                onClick = {
                                                    showTopAccountMenu = false
                                                    openSimklWebAuth(clearCookies = true)
                                                },
                                            )
                                            if (accountKey != null) {
                                                DropdownMenuItem(
                                                    text = { Text("Switch to Guest Mode", color = NetflixTextMuted) },
                                                    onClick = {
                                                        showTopAccountMenu = false
                                                        scope.launch {
                                                            runCatching { simkl.selectAccount(null) }
                                                            refreshAccountModels()
                                                        }
                                                    },
                                                )
                                            }
                                        }
                                    }
                                } else if (selectedTab == MoviesNavTab.HOME) {
                                    Surface(
                                        onClick = { openSimklWebAuth(false) },
                                        shape = RoundedCornerShape(18.dp),
                                        color = NetflixCardBg,
                                        border = BorderStroke(1.dp, NetflixBorder),
                                        modifier = Modifier
                                            .padding(end = 10.dp)
                                            .nanamiFocusHighlight(NetflixRed, cornerRadius = 18.dp),
                                    ) {
                                        Row(
                                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(5.dp),
                                        ) {
                                            Icon(
                                                Icons.Default.PersonOutline,
                                                contentDescription = null,
                                                tint = NetflixRed,
                                                modifier = Modifier.size(16.dp),
                                            )
                                            Text(
                                                text = if (isTv) "QR Sign In" else "Sign In",
                                                color = Color.White,
                                                fontSize = 11.5.sp,
                                                fontWeight = FontWeight.Bold,
                                            )
                                        }
                                    }
                                }
                            },
                            colors = TopAppBarDefaults.topAppBarColors(
                                containerColor = NetflixBlack,
                                titleContentColor = Color.White,
                            ),
                        )
                        }
                        }
                    }
                },
                bottomBar = {
                    if (showNavigationChrome) {
                        Column {
                            if (!isTv) {
                                DownloadedNowCastingBar(
                                    controller = castController,
                                    theme = castTheme,
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                )
                            }
                            if (!useSideRail && !isTheaterMode) {
                                HorizontalDivider(color = Color(0xFF1A1A22), thickness = 1.dp)
                                NavigationBar(
                                    containerColor = Color(0xFF0A0A0D),
                                    contentColor = Color.White,
                                    tonalElevation = 0.dp,
                                ) {
                                    MoviesNavTab.entries.forEach { navItem ->
                                        val isSelected = selectedTab == navItem
                                        NavigationBarItem(
                                            selected = isSelected,
                                            onClick = { selectedTab = navItem },
                                            icon = {
                                                Icon(
                                                    imageVector = navItem.icon,
                                                    contentDescription = null,
                                                    modifier = Modifier.size(23.dp),
                                                )
                                            },
                                            label = {
                                                Text(
                                                    text = navItem.title,
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isSelected) FontWeight.ExtraBold else FontWeight.Medium,
                                                )
                                            },
                                            colors = NavigationBarItemDefaults.colors(
                                                selectedIconColor = NetflixRed,
                                                selectedTextColor = NetflixRed,
                                                indicatorColor = NetflixRed.copy(alpha = 0.16f),
                                                unselectedIconColor = Color(0xFFD5D7DF),
                                                unselectedTextColor = Color(0xFFD5D7DF),
                                            ),
                                        )
                                    }
                                }
                            }
                        }
                    }
                },
            ) { paddingValues ->
            val miniplayerScrollPadding = if (!isTv && playback != null && isPlayerMinimized) 88.dp else 0.dp
            CompositionLocalProvider(LocalNanamiMiniplayerBottomPadding provides miniplayerScrollPadding) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .consumeWindowInsets(paddingValues),
            ) {
                AnimatedContent(
                    targetState = currentRoute,
                    transitionSpec = {
                        when {
                            targetState.depth > initialState.depth -> {
                                (slideInHorizontally(tween(240)) { it / 5 } + fadeIn(tween(190))) togetherWith
                                    (slideOutHorizontally(tween(210)) { -it / 10 } + fadeOut(tween(150)))
                            }
                            targetState.depth < initialState.depth -> {
                                (slideInHorizontally(tween(220)) { -it / 10 } + fadeIn(tween(170))) togetherWith
                                    (slideOutHorizontally(tween(220)) { it / 5 } + fadeOut(tween(150)))
                            }
                            else -> {
                                (fadeIn(tween(180)) + scaleIn(tween(180), initialScale = 0.985f)) togetherWith
                                    fadeOut(tween(130))
                            }
                        }.using(SizeTransform(clip = false))
                    },
                    label = "movies_route_transition",
                ) { route ->
                    val castOfflineMovie: (MovieDownload) -> Unit = { item ->
                        val file = vault.completedFile(activity, item)
                        if (file == null) {
                            scope.launch {
                                vault.markMissing(activity, item)
                                snackbar.showSnackbar("Saved file missing; tap Retry to download again.")
                            }
                        } else {
                            castTargets[item.key] = item.title to item.episode
                            val startPos = if (rememberPosition) {
                                library.resumePositionFor(item.title.ref, item.episode)
                            } else 0L
                            castController.requestCast(
                                DownloadedCastMedia(
                                    key = item.key,
                                    title = if (item.episode != null) "${item.title.title} • ${item.label}" else item.title.title,
                                    seriesTitle = if (item.episode != null) item.title.title else null,
                                    subtitle = if (item.episode != null) item.title.title else "Downloaded Movie",
                                    seasonNumber = item.episode?.season,
                                    episodeNumber = item.episode?.episode,
                                    artworkUrl = item.segmentThumbnail ?: item.episode?.thumbnail ?: item.title.poster ?: item.title.backdrop,
                                    file = file,
                                    startPositionMs = startPos,
                                    isMovie = item.title.kind == MovieKind.MOVIE,
                                ),
                            )
                        }
                    }
                    val currentActiveCastKey = (castController.activeMedia ?: castController.pendingMedia)?.key
                    when (route) {
                        is MoviesRoute.Detail -> routeStateHolder.SaveableStateProvider(route.stateKey) {
                            MovieDetails(
                                preview = route.title,
                                catalog = catalog,
                                library = library,
                                saved = route.title.ref in saved || route.title.ref in remote,
                                onSave = { if (!isExpandedPlayer) toggleSaved(route.title) },
                                onBack = { if (!isExpandedPlayer) closeDetail(route) },
                                onPlay = { item, episode -> if (!isExpandedPlayer) startPlayback(item, episode) },
                                hideMature = hideMature,
                                onDownload = ::queueDownloads,
                                onWatched = ::markWatched,
                                onOpenRelated = { if (!isExpandedPlayer && route == currentRoute) openDetail(it) },
                                history = combinedHistory,
                                slotResumes = slotResumes,
                                onClearSlotResume = { t, ep ->
                                    library.clearSlotResume(t.ref, ep)
                                    refreshProgress()
                                },
                                rating = ratings[route.title.ref] ?: 0,
                                onRate = ::rate,
                                watchStatus = tracking[route.title.ref],
                                onWatchStatus = ::track,
                                isDownloaded = { item, episode -> downloads.isNotEmpty() && vault.completedFile(activity, item, episode) != null },
                                onCastOffline = castOfflineMovie,
                                activeCastKey = currentActiveCastKey,
                                onDeleteDownload = { item ->
                                    scope.launch {
                                        runCatching { vault.delete(activity, item) }
                                            .onFailure { err ->
                                                snackbar.showSnackbar(err.message ?: "Couldn't remove this download.")
                                            }
                                    }
                                },
                                onCancelDownload = { item ->
                                    scope.launch { runCatching { vault.cancel(activity, item.key) } }
                                },
                                onRetryDownload = { item ->
                                    scope.launch { runCatching { vault.retry(activity, item) } }
                                },
                                onResumeDownload = { item ->
                                    scope.launch { runCatching { vault.resume(activity, item.key) } }
                                },
                            )
                        }
                        is MoviesRoute.Tab -> routeStateHolder.SaveableStateProvider(route.stateKey) {
                            when (route.tab) {
                                MoviesNavTab.HOME -> MoviesHomeScreen(
                                    catalog = catalog,
                                    saved = saved + remote,
                                    recent = recent,
                                    ratings = ratings,
                                    history = combinedHistory,
                                    hideMature = hideMature,
                                    open = { openDetail(it) },
                                    resume = { item, entry ->
                                        if (isExpandedPlayer) return@MoviesHomeScreen
                                        val episode = item.episodes.firstOrNull { it.season == entry.season && it.episode == entry.episode && it.available }
                                        if (item.kind == MovieKind.MOVIE || episode != null) startPlayback(item, episode)
                                        else openDetail(item)
                                    },
                                    playFeatured = { item, episode -> if (!isExpandedPlayer) startPlayback(item, episode) },
                                    toggleSaved = ::toggleSaved,
                                )
                                MoviesNavTab.LIST -> MoviesMyListScreen(
                                    saved = saved + remote,
                                    catalog = catalog,
                                    recent = recent,
                                    history = combinedHistory,
                                    savedOrder = savedOrder,
                                    ratings = ratings,
                                    tracking = tracking,
                                    hideMature = hideMature,
                                    isLoggedIn = accountKey != null,
                                    pendingSyncCount = pendingSyncCount,
                                    isSyncingQueue = isSyncingQueue,
                                    onConnectClick = { openSimklWebAuth(clearCookies = false) },
                                    open = { openDetail(it) },
                                    resume = { item, entry ->
                                        if (isExpandedPlayer) return@MoviesMyListScreen
                                        val episode = item.episodes.firstOrNull { it.season == entry.season && it.episode == entry.episode && it.available }
                                        if (item.kind == MovieKind.MOVIE || episode != null) startPlayback(item, episode)
                                        else openDetail(item)
                                    },
                                    playOffline = { item, episode, file -> if (!isExpandedPlayer) startPlayback(item, episode, file) },
                                    onCastOffline = castOfflineMovie,
                                    activeCastKey = currentActiveCastKey,
                                )
                                MoviesNavTab.SEARCH -> MoviesSearchScreen(
                                    catalog = catalog,
                                    saved = saved + remote,
                                    recent = recent,
                                    ratings = ratings,
                                    watchedRefs = watchedMovieRefs,
                                    isLoggedIn = accountKey != null,
                                    username = activeSimklAccount?.username,
                                    hideMature = hideMature,
                                    onConnectClick = { openSimklWebAuth(clearCookies = false) },
                                    open = { openDetail(it) },
                                )
                                MoviesNavTab.ACCOUNT -> MoviesSettings(
                                    simkl = simkl,
                                    account = accountKey,
                                    activeAccount = activeSimklAccount,
                                    savedAccounts = savedSimklAccounts,
                                    pendingSyncCount = pendingSyncCount,
                                    isSyncingQueue = isSyncingQueue,
                                    syncMessage = syncMessage,
                                    onAccountChanged = ::refreshAccountModels,
                                    onOpenWebAuth = ::openSimklWebAuth,
                                    onOpenQrAuth = { showSimklQrDialog = true },
                                    onSync = { syncSignal.trySend(Unit) },
                                    onOpenWhatsNew = { showWhatsNewDialog = true },
                                    hideMature = hideMature,
                                    onHideMature = { hideMature = it; MoviesPreferences.setHideMature(activity, it) },
                                    doNotTrackMature = doNotTrackMature,
                                    onDoNotTrackMature = { doNotTrackMature = it; MoviesPreferences.setDoNotTrackMature(activity, it) },
                                    reportProgress = reportProgress,
                                    onReportProgress = { reportProgress = it; MoviesPreferences.setReportProgress(activity, it) },
                                    rememberPosition = rememberPosition,
                                    onRememberPosition = { rememberPosition = it; MoviesPreferences.setRememberPosition(activity, it) },
                                    preferredQuality = preferredQuality,
                                    onPreferredQuality = { preferredQuality = it; MoviesPreferences.setPreferredQuality(activity, it) },
                                )
                            }
                        }
                    }
                }
            }
            }
            }
        }

        if (!isTv) {
            DownloadedCastRemoteDialog(
                controller = castController,
                theme = castTheme,
                onDismiss = { castController.isRemoteSheetOpen = false },
            )
        }

        if (showSimklQrDialog) {
            NanamiQrAuthDialog(
                providerId = "simkl",
                providerLabel = "SIMKL",
                accentColor = NetflixRed,
                accentOnColor = Color.White,
                surfaceColor = NetflixSurface,
                borderColor = NetflixBorder,
                mutedTextColor = NetflixTextMuted,
                onTokenReceived = {},
                onAuthComplete = { complete ->
                    showSimklQrDialog = false
                    scope.launch {
                        try {
                            val account = simkl.connectWithToken(
                                accessToken = complete.accessToken,
                                refreshToken = complete.refreshToken.orEmpty(),
                                expiresInSeconds = complete.expiresInSeconds,
                                scope = complete.scope ?: "media:read media:write",
                            )
                            refreshAccountModels()
                            syncSignal.trySend(Unit)
                            Toast.makeText(activity, "Connected to SIMKL as ${account.label}", Toast.LENGTH_SHORT).show()
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            Toast.makeText(activity, e.message ?: "Couldn't complete SIMKL QR sign-in.", Toast.LENGTH_LONG).show()
                        }
                    }
                },
                onOpenBrowserOnThisDevice = { qrUrl ->
                    if (isTv) {
                        val target = qrUrl?.takeIf { it.isNotBlank() } ?: "https://maruchan.pages.dev/tv-auth"
                        val opened = runCatching {
                            activity.startActivity(
                                Intent(Intent.ACTION_VIEW, Uri.parse(target)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        }.isSuccess
                        if (!opened) {
                            Toast.makeText(activity, "No browser found on this TV. Scan the QR code with your phone instead.", Toast.LENGTH_LONG).show()
                        }
                    } else {
                        showSimklQrDialog = false
                        launchSimklBrowserAuth(simklAuthClearCookies)
                    }
                },
                onDismiss = { showSimklQrDialog = false },
            )
        }

        // Root-level YouTube-style Watch Overlay & Draggable Miniplayer (persists across ALL app navigation!)
        val request = playback
        if (request != null) {
            val isCastBarVisible = !isTv &&
                showNavigationChrome &&
                (castController.activeMedia != null || castController.pendingMedia != null)
            val miniBottomClearance = when {
                !useSideRail && showNavigationChrome && isCastBarVisible -> 150.dp
                !useSideRail && showNavigationChrome -> 88.dp
                useSideRail && showNavigationChrome && isCastBarVisible -> 76.dp
                else -> 12.dp
            }
            val watchedEpisodeKeys = remember(combinedHistory, request.title.ref) {
                combinedHistory
                    .filter { it.title == request.title.ref && it.completed && it.season != null && it.episode != null }
                    .mapTo(mutableSetOf()) { "${it.season}:${it.episode}" }
            }
            val downloadedKeys = remember(downloads, request.title.ref) {
                downloads
                    .filter { it.title.ref == request.title.ref && it.state == MovieDownloadState.COMPLETE }
                    .mapTo(mutableSetOf()) { it.key }
            }
            val episodes = request.title.episodes.filter { it.available && (it.season > 0 || request.episode?.season == 0) }
            val index = episodes.indexOfFirst { it.id == request.episode?.id }
            val next = episodes.getOrNull(index + 1).takeIf { index >= 0 }
            val previous = episodes.getOrNull(index - 1)
            MoviesPlayback(
                title = request.title,
                episode = request.episode,
                startPosition = request.position,
                offlineFile = request.offlineFile,
                preferredQuality = preferredQuality,
                catalog = catalog,
                saved = request.title.ref in saved || request.title.ref in remote,
                onToggleSaved = { toggleSaved(request.title) },
                isMinimized = isPlayerMinimized,
                onMinimizedChange = { isPlayerMinimized = it },
                bottomNavClearance = miniBottomClearance,
                onOpenTitleDetail = { targetTitle ->
                    isPlayerMinimized = true
                    openDetail(targetTitle, allowWhileExpanded = true)
                },
                onTitleHydrated = { hydrated ->
                    playback = playback?.let { cur ->
                        if (cur.title.ref == hydrated.ref) cur.copy(title = hydrated) else cur
                    }
                },
                onDownloadInstead = { targetTitle, targetEp ->
                    queueDownloads(targetTitle, listOf(targetEp))
                },
                watchedEpisodeKeys = watchedEpisodeKeys,
                downloadedKeys = downloadedKeys,
                onSelectEpisode = { episode -> startPlayback(request.title, episode) },
                onProgress = { position, duration, coveredMultiEpisodes ->
                    if (doNotTrackMature && request.title.isMature) return@MoviesPlayback
                    if (!reportProgress && !rememberPosition) return@MoviesPlayback
                    val completionThreshold = MoviesPreferences.completion(activity).coerceIn(10, 100)
                    val reachedCompletion = duration > 0L && position >= duration * completionThreshold / 100.0

                    if (coveredMultiEpisodes.isEmpty()) {
                        val progress = library.record(
                            title = request.title.ref,
                            episode = request.episode,
                            position = position,
                            duration = duration,
                            completion = completionThreshold,
                            allowCompletion = reportProgress,
                        )
                        if (reportProgress && progress?.completed == true) {
                            accountKey?.let { key ->
                                if (library.queueWatch(key, progress, true)) {
                                    pendingSyncCount = computePendingCount(key)
                                    syncSignal.trySend(Unit)
                                }
                            }
                        }
                        if (progress != null) refreshProgress()
                    } else if (!reachedCompletion) {
                        // Store remapped set resume strictly in slot_resume so we NEVER collide with
                        // Cinemeta episode watched status (e.g. Set 10 anchor E17 vs Set 6 real E17!).
                        if (rememberPosition) {
                            val slotProg = library.recordSlotResume(
                                title = request.title.ref,
                                episode = request.episode,
                                position = position,
                                duration = duration,
                            )
                            if (slotProg != null) refreshProgress()
                        }
                    } else {
                        // Mark ALL real Cinemeta episodes inside this set watched ONLY on full completion,
                        // and clear the file-slot resume marker without touching any unrelated anchor episode!
                        var shouldSync = false
                        if (reportProgress) {
                            for (coveredEp in coveredMultiEpisodes) {
                                if (library.progress(request.title.ref, coveredEp)?.completed != true) {
                                    val extraProg = library.markWatched(request.title.ref, coveredEp, true)
                                    accountKey?.let { key ->
                                        if (library.queueWatch(key, extraProg, true)) {
                                            shouldSync = true
                                        }
                                    }
                                }
                            }
                        }
                        library.clearSlotResume(request.title.ref, request.episode)
                        refreshProgress()
                        if (shouldSync) {
                            accountKey?.let { key ->
                                pendingSyncCount = computePendingCount(key)
                            }
                            syncSignal.trySend(Unit)
                        }
                    }
                },
                onBack = {
                    playback = null
                    isPlayerMinimized = false
                },
                onNextEpisode = next?.let { episode -> { startPlayback(request.title, episode) } },
                onPreviousEpisode = previous?.let { episode -> { startPlayback(request.title, episode) } },
            )
        }

        if (showSimklAuthDialog || completingSimklCallback) {
            SimklConnectDialog(
                simkl = simkl,
                completingCallback = completingSimklCallback,
                onReopenBrowser = { openSimklWebAuth(false) },
                onConnected = {
                    refreshAccountModels()
                    showSimklAuthDialog = false
                    syncSignal.trySend(Unit)
                },
                onClose = {
                    if (!completingSimklCallback) showSimklAuthDialog = false
                },
            )
        }

        NanamiTheaterConfirmBanner(
            accentColor = NetflixRed,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = if (!isTv && playback != null && isPlayerMinimized) 96.dp else 24.dp),
        )

        // Modal priority: Force Update > What's New > Soft Update / Announcement (never stack two modals)
        val remoteNotice = activeRemoteNotice
        val launchRemoteUpdate: () -> Unit = {
            if (!isRemoteUpdating) {
                scope.launch {
                    isRemoteUpdating = true
                    remoteUpdateStatus = "Checking latest release…"
                    try {
                        val release = MoviesUpdater.checkUpdate(activity)
                        if (release == null || release.code <= installedVersionCode) {
                            remoteUpdateStatus = "No newer APK published yet. You can check the Releases page."
                        } else {
                            val releaseLabel = formatMoviesVersionLabel(release.name)
                            remoteUpdateStatus = "Downloading $releaseLabel…"
                            val apk = MoviesUpdater.download(activity, release)
                            remoteUpdateStatus = "Opening Android installer…"
                            if (!MoviesUpdater.install(activity, apk)) {
                                remoteUpdateStatus = "Allow unknown app installs, then tap Update again."
                            } else {
                                remoteUpdateStatus = "Installer opened for $releaseLabel."
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        remoteUpdateStatus = e.message ?: "Update failed. You can open the Releases page."
                    } finally {
                        isRemoteUpdating = false
                    }
                }
            }
        }
        val dismissRemoteNotice: () -> Unit = {
            val current = activeRemoteNotice
            if (current != null && current.dismissible) {
                activeRemoteNotice = null
                remoteUpdateStatus = null
                if (current.showOnce) {
                    MoviesPreferences.markNoticeDismissed(activity, current.id)
                }
            }
        }

        when {
            remoteNotice != null && remoteNotice.isForceUpdate -> {
                MoviesRemoteNoticeDialog(
                    notice = remoteNotice,
                    isUpdating = isRemoteUpdating,
                    updateStatus = remoteUpdateStatus,
                    onTriggerUpdate = launchRemoteUpdate,
                    onOpenUrl = { url -> MoviesRemoteNoticeManager.openSafeHttpsUrl(activity, url) },
                    onDismiss = dismissRemoteNotice,
                )
            }
            showWhatsNewDialog -> {
                MoviesWhatsNewDialog(
                    versionName = installedVersionName,
                    onDismiss = {
                        showWhatsNewDialog = false
                        if (installedVersionCode > 0L) {
                            MoviesPreferences.setLastSeenVersionCode(activity, installedVersionCode)
                        }
                    },
                )
            }
            remoteNotice != null -> {
                MoviesRemoteNoticeDialog(
                    notice = remoteNotice,
                    isUpdating = isRemoteUpdating,
                    updateStatus = remoteUpdateStatus,
                    onTriggerUpdate = launchRemoteUpdate,
                    onOpenUrl = { url -> MoviesRemoteNoticeManager.openSafeHttpsUrl(activity, url) },
                    onDismiss = dismissRemoteNotice,
                )
            }
        }
    }
}

@Composable
private fun SimklConnectDialog(
    simkl: Simkl,
    completingCallback: Boolean,
    onReopenBrowser: () -> Unit,
    onConnected: () -> Unit,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var deviceSignIn by remember { mutableStateOf<SimklSignIn?>(null) }
    var loadingCode by remember { mutableStateOf(false) }
    var codeError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(deviceSignIn) {
        val active = deviceSignIn ?: return@LaunchedEffect
        try {
            simkl.awaitSignIn(active)
            val label = simkl.activeAccount()?.label ?: "SIMKL"
            Toast.makeText(context, "Connected to SIMKL as $label", Toast.LENGTH_SHORT).show()
            onConnected()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            codeError = e.message ?: "Sign-in code expired. Try again."
            deviceSignIn = null
        }
    }

    Dialog(onDismissRequest = onClose) {
        NetflixCard(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            background = NetflixSurface,
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (completingCallback) {
                    CircularProgressIndicator(color = NetflixRed, strokeWidth = 3.dp)
                    Text(
                        text = "Linking your SIMKL account…",
                        color = Color.White,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp,
                    )
                } else if (deviceSignIn != null) {
                    val active = deviceSignIn!!
                    Text(
                        text = "Enter Code on SIMKL",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 18.sp,
                    )
                    Text(
                        text = "Approve this code in your browser and Nanami Movies will connect automatically:",
                        color = NetflixTextMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp,
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = NetflixBlack,
                        border = BorderStroke(1.dp, NetflixRed),
                        onClick = {
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText("SIMKL Code", active.userCode))
                            Toast.makeText(context, "Copied code ${active.userCode}", Toast.LENGTH_SHORT).show()
                        },
                    ) {
                        Text(
                            text = active.userCode,
                            color = Color.White,
                            fontWeight = FontWeight.Black,
                            fontSize = 26.sp,
                            letterSpacing = 2.5.sp,
                            modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp),
                        )
                    }
                    Button(
                        onClick = { openCinemaCustomTab(context, active.verificationUrl) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text("Open simkl.com/pin", fontWeight = FontWeight.ExtraBold)
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        CircularProgressIndicator(color = NetflixRed, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                        Text("Waiting for approval…", color = NetflixTextMuted, fontSize = 12.sp)
                    }
                    TextButton(onClick = onClose) {
                        Text("Cancel", color = NetflixTextMuted)
                    }
                } else {
                    Icon(
                        Icons.Default.AccountCircle,
                        contentDescription = null,
                        tint = NetflixRed,
                        modifier = Modifier.size(42.dp),
                    )
                    Text(
                        text = "Approve in Browser",
                        color = Color.White,
                        fontWeight = FontWeight.ExtraBold,
                        fontSize = 18.sp,
                    )
                    Text(
                        text = "Tap Approve on the SIMKL page that opened and you will return right back to Nanami Movies automatically.",
                        color = NetflixTextMuted,
                        fontSize = 13.sp,
                        textAlign = TextAlign.Center,
                        lineHeight = 18.sp,
                    )
                    codeError?.let {
                        Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, textAlign = TextAlign.Center)
                    }
                    Button(
                        onClick = onReopenBrowser,
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.buttonColors(containerColor = NetflixRed, contentColor = Color.White),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text("Reopen SIMKL Sign-In", fontWeight = FontWeight.ExtraBold)
                    }
                    OutlinedButton(
                        enabled = !loadingCode,
                        onClick = {
                            scope.launch {
                                loadingCode = true
                                codeError = null
                                try {
                                    val started = simkl.beginSignIn()
                                    deviceSignIn = started
                                    openCinemaCustomTab(context, started.verificationUrl)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    codeError = e.message ?: "Couldn't start code sign-in."
                                } finally {
                                    loadingCode = false
                                }
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                        border = BorderStroke(1.dp, NetflixBorder),
                        shape = RoundedCornerShape(6.dp),
                    ) {
                        Text(
                            text = if (loadingCode) "Generating code…" else "Use 8-Character Code Instead",
                            color = Color.White,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 12.5.sp,
                        )
                    }
                    TextButton(onClick = onClose) {
                        Text("Cancel", color = NetflixTextMuted)
                    }
                }
            }
        }
    }
}

private fun combinedHistoryValue(
    history: List<WatchProgress>,
    remoteHistory: List<WatchProgress>,
    ref: TitleRef,
): Boolean = (history + remoteHistory).any {
    it.title == ref && it.season == null && it.episode == null && it.completed
}
