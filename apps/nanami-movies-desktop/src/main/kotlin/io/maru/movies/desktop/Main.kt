package io.maru.movies.desktop

import android.content.Context
import android.content.SharedPreferences
import android.widget.DesktopToastBus
import androidx.activity.compose.DesktopBackDispatcher
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.DesktopConfiguration
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.*
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import io.maru.manime.auth.NanamiQrAuthDialog
import io.maru.manime.desktop.engine.DesktopGamepadInput
import io.maru.manime.desktop.engine.GamepadAction
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.tv.DesktopNavFocusState
import io.maru.manime.tv.LocalTheaterContentEntryBridge
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.NanamiTheaterConfirmBanner
import io.maru.manime.tv.NanamiTheaterModeState
import io.maru.manime.tv.TheaterContentEntryBridge
import io.maru.manime.tv.TheaterNavAction
import io.maru.manime.tv.rememberIsTheaterMode
import io.maru.movies.*
import io.maru.movies.desktop.engine.MoviesDesktopPlatform
import io.maru.movies.desktop.engine.MoviesDesktopStore
import io.maru.movies.desktop.engine.MoviesDeviceVolumeState
import io.maru.movies.desktop.ui.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import java.awt.AWTEvent
import java.awt.Component
import java.awt.Cursor
import java.awt.GraphicsEnvironment
import java.awt.Point
import java.awt.Rectangle
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.KeyEvent as AwtKeyEvent
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.math.abs

private sealed interface MoviesDesktopRoute {
    val depth: Int
    data class Tab(val tab: MoviesDesktopTab) : MoviesDesktopRoute {
        override val depth: Int = 0
    }
    data class Detail(val title: MovieTitle, override val depth: Int, val navId: Long) : MoviesDesktopRoute
}

private object MoviesCrashLogger {
    private val lock = Any()

    fun record(source: String, throwable: Throwable) {
        synchronized(lock) {
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val logFile = File(MoviesDesktopStore.appDataDir(), "crash.log")
                if (logFile.isFile && logFile.length() > 512 * 1024) logFile.writeText("")
                logFile.appendText(
                    "\n=== ${Instant.now()} [$source] ===\n" +
                        "${throwable.javaClass.name}: ${throwable.message}\n" +
                        sw.toString() + "\n"
                )
            }
            System.err.println("[$source] ${throwable.javaClass.name}: ${throwable.message}")
            throwable.printStackTrace(System.err)
        }
    }
}

@OptIn(ExperimentalComposeUiApi::class)
fun main() {
    if (!MoviesDesktopPlatform.acquireSingleInstanceLock()) return

    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        MoviesCrashLogger.record("Thread:${thread.name}", throwable)
    }

    SingletonImageLoader.setSafe { ctx ->
        val imgHttp = okhttp3.OkHttpClient.Builder()
            .dispatcher(okhttp3.Dispatcher().apply {
                maxRequests = 64
                maxRequestsPerHost = 16
            })
            .connectTimeout(12, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .addInterceptor { chain ->
                val req = chain.request().newBuilder()
                    .header("User-Agent", io.maru.manime.extensions.StremioAddonClient.BROWSER_UA)
                    .build()
                chain.proceed(req)
            }
            .build()
        ImageLoader.Builder(ctx)
            .components { add(OkHttpNetworkFetcherFactory(callFactory = { imgHttp })) }
            .crossfade(true)
            .build()
    }

    val desktopContext = Context()
    val catalog = MoviesCatalog()
    val library = MovieLibrary(desktopContext)
    val simkl = Simkl(desktopContext)

    val coroutineErrors = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        MoviesCrashLogger.record("Coroutine", throwable)
        val detail = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
        DesktopToastBus.emit("Action failed: $detail")
    }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + coroutineErrors)

    appScope.launch(Dispatchers.IO) {
        MoviesSeasonPairingResolver.init(desktopContext)
        MoviesDownloadVault.load(desktopContext)
    }

    application {
        val mpvPlayer = remember { LibMpvPlayer().also { it.initialize() } }
        val brandIcon: ImageBitmap? = remember {
            runCatching {
                MoviesDesktopPlaybackController::class.java.classLoader
                    ?.getResourceAsStream("icon.png")
                    ?.use { stream -> ImageIO.read(stream)?.toComposeImageBitmap() }
            }.getOrNull()
        }
        val windowExceptionFactory = remember {
            WindowExceptionHandlerFactory { _ ->
                WindowExceptionHandler { throwable ->
                    MoviesCrashLogger.record("ComposeWindow", throwable)
                    val cls = throwable.javaClass.simpleName
                    val msg = throwable.message?.takeIf { it.isNotBlank() } ?: "logged to crash.log"
                    DesktopToastBus.emit("Recovered from $cls: $msg")
                }
            }
        }

        val navBackInvoker = remember { mutableStateOf<() -> Boolean>({ false }) }
        val lastEscHandledMs = remember { java.util.concurrent.atomic.AtomicLong(0L) }
        val tabSelectInvoker = remember { mutableStateOf<(MoviesDesktopTab) -> Unit>({}) }
        val tabCycleInvoker = remember { mutableStateOf<(Int) -> Unit>({}) }
        val refreshInvoker = remember { mutableStateOf<() -> Unit>({}) }
        val progressSyncInvoker = remember { mutableStateOf<(WatchProgress, Boolean) -> Unit>({ _, _ -> }) }
        val isTextInputRouteRef = remember { mutableStateOf(false) }
        val focusManagerRef = remember { mutableStateOf<FocusManager?>(null) }
        val awtWindowRef = remember { mutableStateOf<java.awt.Window?>(null) }
        var rootHasFocus by remember { mutableStateOf(false) }

        val playbackController = remember {
            MoviesDesktopPlaybackController(
                context = desktopContext,
                library = library,
                mpv = mpvPlayer,
                scope = appScope,
                onProgressRecorded = { prog, queueSimkl -> progressSyncInvoker.value.invoke(prog, queueSimkl) }
            )
        }

        var volumeHudState by remember { mutableStateOf<MoviesDeviceVolumeState?>(null) }
        var volumeHudTick by remember { mutableStateOf(0L) }

        fun adjustDeviceVolume(up: Boolean) {
            appScope.launch(Dispatchers.IO) {
                val updated = MoviesDesktopPlatform.stepSystemVolume(up = up)
                withContext(Dispatchers.Main) {
                    if (updated != null) {
                        volumeHudState = updated
                        volumeHudTick = System.currentTimeMillis()
                    }
                }
            }
        }

        fun setDeviceVolumePercent(pct: Int) {
            appScope.launch(Dispatchers.IO) {
                val updated = MoviesDesktopPlatform.setSystemVolumePercent(pct)
                withContext(Dispatchers.Main) {
                    if (updated != null) {
                        volumeHudState = updated
                        volumeHudTick = System.currentTimeMillis()
                    }
                }
            }
        }

        fun toggleDeviceMute() {
            appScope.launch(Dispatchers.IO) {
                val updated = MoviesDesktopPlatform.toggleSystemMute()
                withContext(Dispatchers.Main) {
                    if (updated != null) {
                        volumeHudState = updated
                        volumeHudTick = System.currentTimeMillis()
                    }
                }
            }
        }

        LaunchedEffect(volumeHudTick) {
            if (volumeHudTick == 0L) return@LaunchedEffect
            delay(1_850L)
            volumeHudState = null
        }

        fun cleanExit() {
            playbackController.shutdown()
            DesktopGamepadInput.stop()
            MoviesDesktopPlatform.stopMediaKeyListener()
            MoviesDownloadVault.shutdown()
            mpvPlayer.close()
            appScope.cancel()
            MoviesDesktopPlatform.releaseSingleInstanceLock()
            exitApplication()
        }

        fun moveNavFocus(dir: FocusDirection): Boolean {
            val fm = focusManagerRef.value ?: return false
            DesktopNavFocusState.enterNavMode()
            if (!rootHasFocus) {
                fm.moveFocus(FocusDirection.Next)
                return true
            }
            fm.moveFocus(dir)
            return true
        }

        fun handleNavKeyForTheater(dir: FocusDirection, keyId: String, keyLabel: String): Boolean {
            val ws = playbackController.session.value
            val inExpandedPlayer = ws != null && !ws.isMinimized && !ws.isPip
            if (inExpandedPlayer || NanamiTheaterModeState.isTheaterMode.value) {
                return moveNavFocus(dir)
            }
            return when (NanamiTheaterModeState.onNavigationKeyPressed(keyId, keyLabel)) {
                TheaterNavAction.ALREADY_IN_THEATER -> moveNavFocus(dir)
                TheaterNavAction.ARMED_PROMPT -> true
                TheaterNavAction.ENTERED_THEATER -> {
                    DesktopToastBus.emit("Theater Mode • Click anywhere to return to Desktop")
                    appScope.launch {
                        delay(100L)
                        moveNavFocus(FocusDirection.Next)
                    }
                    true
                }
            }
        }

        fun exitNavModeFromPointer(isMouseClick: Boolean) {
            if (!isMouseClick && NanamiTheaterModeState.isTheaterMode.value) {
                return
            }
            val wasTheater = NanamiTheaterModeState.isTheaterMode.value
            val wasNav = DesktopNavFocusState.isNavMode.value
            if (isMouseClick) {
                NanamiTheaterModeState.exitTheaterMode()
            } else {
                DesktopNavFocusState.exitNavMode()
            }
            if ((wasNav || wasTheater) && !isTextInputRouteRef.value) {
                appScope.launch { focusManagerRef.value?.clearFocus(force = true) }
            }
        }

        fun dispatchSyntheticEnter() {
            val win = awtWindowRef.value ?: return
            val target: Component = win.mostRecentFocusOwner ?: win
            val now = System.currentTimeMillis()
            runCatching {
                target.dispatchEvent(AwtKeyEvent(target, AwtKeyEvent.KEY_PRESSED, now, 0, AwtKeyEvent.VK_ENTER, '\n'))
                target.dispatchEvent(AwtKeyEvent(target, AwtKeyEvent.KEY_RELEASED, now + 10L, 0, AwtKeyEvent.VK_ENTER, '\n'))
            }
        }

        DisposableEffect(Unit) {
            MoviesDesktopPlatform.startMediaKeyListener(
                isActive = { playbackController.session.value != null },
                onPlayPause = { mpvPlayer.togglePlayPause() },
                onNext = { playbackController.playNextEpisode() },
                onPrev = { playbackController.playPreviousEpisode() }
            )
            var lastMouseX = Int.MIN_VALUE
            var lastMouseY = Int.MIN_VALUE
            val mouseListener = AWTEventListener { ev ->
                if (ev is MouseEvent) {
                    when (ev.id) {
                        MouseEvent.MOUSE_PRESSED -> {
                            exitNavModeFromPointer(isMouseClick = true)
                            if (ev.button == 4) appScope.launch { navBackInvoker.value.invoke() }
                        }
                        MouseEvent.MOUSE_MOVED, MouseEvent.MOUSE_DRAGGED -> {
                            val x = ev.xOnScreen
                            val y = ev.yOnScreen
                            if (lastMouseX == Int.MIN_VALUE || abs(x - lastMouseX) + abs(y - lastMouseY) > 6) {
                                lastMouseX = x
                                lastMouseY = y
                                exitNavModeFromPointer(isMouseClick = false)
                            }
                        }
                    }
                } else if (ev is AwtKeyEvent && ev.id == AwtKeyEvent.KEY_PRESSED && ev.keyCode == AwtKeyEvent.VK_ESCAPE) {
                    if (awtWindowRef.value?.isActive == true) {
                        javax.swing.SwingUtilities.invokeLater {
                            val now = System.currentTimeMillis()
                            if (now - lastEscHandledMs.get() > 120L) {
                                lastEscHandledMs.set(now)
                                appScope.launch { navBackInvoker.value.invoke() }
                            }
                        }
                    }
                }
            }
            runCatching {
                Toolkit.getDefaultToolkit().addAWTEventListener(
                    mouseListener,
                    AWTEvent.MOUSE_EVENT_MASK or AWTEvent.MOUSE_MOTION_EVENT_MASK or AWTEvent.KEY_EVENT_MASK
                )
            }
            DesktopGamepadInput.start { action ->
                appScope.launch {
                    val ws = playbackController.session.value
                    val activeVideoStage = ws != null && !ws.isMinimized && !ws.isPip && !ws.clipStudioOpen && !ws.settingsSheetOpen && !ws.theaterEpisodesOpen
                    val fsHidden = activeVideoStage && ws!!.isVideoFullscreen && !ws.fullscreenControlsVisible
                    if (activeVideoStage && ws!!.isVideoFullscreen && ws.fullscreenControlsVisible) {
                        playbackController.pingFullscreenControls()
                    }
                    when (action) {
                        GamepadAction.UP -> {
                            if (fsHidden) {
                                DesktopNavFocusState.enterNavMode()
                                playbackController.showFullscreenControls()
                            } else handleNavKeyForTheater(FocusDirection.Up, "GP_UP", "Up")
                        }
                        GamepadAction.DOWN -> {
                            if (fsHidden) {
                                DesktopNavFocusState.enterNavMode()
                                playbackController.showFullscreenControls()
                            } else handleNavKeyForTheater(FocusDirection.Down, "GP_DOWN", "Down")
                        }
                        GamepadAction.LEFT -> {
                            if (fsHidden) {
                                DesktopNavFocusState.enterNavMode()
                                mpvPlayer.seekRelative(-10.0)
                                playbackController.showFullscreenControls()
                            } else handleNavKeyForTheater(FocusDirection.Left, "GP_LEFT", "Left")
                        }
                        GamepadAction.RIGHT -> {
                            if (fsHidden) {
                                DesktopNavFocusState.enterNavMode()
                                mpvPlayer.seekRelative(10.0)
                                playbackController.showFullscreenControls()
                            } else handleNavKeyForTheater(FocusDirection.Right, "GP_RIGHT", "Right")
                        }
                        GamepadAction.CONFIRM -> {
                            if (fsHidden) {
                                DesktopNavFocusState.enterNavMode()
                                playbackController.showFullscreenControls()
                            } else if (!NanamiTheaterModeState.isTheaterMode.value && !activeVideoStage) {
                                handleNavKeyForTheater(FocusDirection.Next, "GP_A", "A")
                            } else if (!rootHasFocus) {
                                moveNavFocus(FocusDirection.Next)
                            } else {
                                DesktopNavFocusState.enterNavMode()
                                dispatchSyntheticEnter()
                            }
                        }
                        GamepadAction.BACK -> navBackInvoker.value.invoke()
                        GamepadAction.PREV_TAB_OR_REWIND -> {
                            if (activeVideoStage) mpvPlayer.seekRelative(-10.0) else tabCycleInvoker.value.invoke(-1)
                        }
                        GamepadAction.NEXT_TAB_OR_FORWARD -> {
                            if (activeVideoStage) mpvPlayer.seekRelative(10.0) else tabCycleInvoker.value.invoke(+1)
                        }
                        GamepadAction.PLAY_PAUSE -> if (ws != null) mpvPlayer.togglePlayPause()
                        GamepadAction.SKIP_INTRO -> if (activeVideoStage) mpvPlayer.seekRelative(85.0)
                        GamepadAction.TOGGLE_DRAWER -> if (activeVideoStage) playbackController.toggleDrawer()
                        GamepadAction.TOGGLE_FULLSCREEN -> {
                            if (activeVideoStage) playbackController.toggleVideoFullscreen()
                            else {
                                DesktopNavFocusState.enterNavMode()
                                tabSelectInvoker.value.invoke(MoviesDesktopTab.SEARCH)
                            }
                        }
                    }
                }
            }
            onDispose {
                DesktopGamepadInput.stop()
                runCatching { Toolkit.getDefaultToolkit().removeAWTEventListener(mouseListener) }
                MoviesDesktopPlatform.stopMediaKeyListener()
            }
        }

        val watchSession by playbackController.session.collectAsState()
        val isPip = watchSession != null && watchSession!!.isPip
        var hideMainCursor by remember { mutableStateOf(false) }

        val monitorBounds = remember {
            runCatching {
                GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .defaultScreenDevice.defaultConfiguration.bounds
            }.getOrElse { Rectangle(0, 0, 1920, 1080) }
        }
        val invisibleCursor = remember {
            runCatching {
                val img = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
                Toolkit.getDefaultToolkit().createCustomCursor(img, Point(0, 0), "nanami_movies_blank")
            }.getOrNull()
        }
        val mainWindowState = rememberWindowState(
            placement = WindowPlacement.Floating,
            position = WindowPosition(monitorBounds.x.dp, monitorBounds.y.dp),
            size = DpSize(monitorBounds.width.dp, monitorBounds.height.dp)
        )

        CompositionLocalProvider(LocalWindowExceptionHandlerFactory provides windowExceptionFactory) {
            Window(
                onCloseRequest = ::cleanExit,
                state = mainWindowState,
                visible = !isPip,
                title = "Nanami Movies",
                icon = brandIcon?.let { BitmapPainter(it) },
                undecorated = true,
                resizable = false,
                onPreviewKeyEvent = { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown && (keyEvent.key == Key.Escape || keyEvent.key == Key.Back)) {
                        lastEscHandledMs.set(System.currentTimeMillis())
                        navBackInvoker.value.invoke()
                        true
                    } else handleMoviesGlobalKeyEvent(
                        event = keyEvent,
                        controller = playbackController,
                        rootHasFocus = rootHasFocus,
                        isTextInputRoute = isTextInputRouteRef.value,
                        onBack = navBackInvoker.value,
                        onSelectTab = tabSelectInvoker.value,
                        onRefresh = refreshInvoker.value,
                        onToggleDeviceMute = ::toggleDeviceMute,
                        onNavKey = { dir, keyId, label -> handleNavKeyForTheater(dir, keyId, label) }
                    )
                }
            ) {
                val rootFocusManager = LocalFocusManager.current
                LaunchedEffect(isPip) {
                    if (!isPip) {
                        val b = runCatching { window.graphicsConfiguration?.bounds }.getOrNull() ?: monitorBounds
                        window.setBounds(b.x, b.y, b.width, b.height)
                    }
                }
                LaunchedEffect(hideMainCursor) {
                    window.cursor = if (hideMainCursor) invisibleCursor ?: Cursor.getDefaultCursor() else Cursor.getDefaultCursor()
                }
                SideEffect {
                    focusManagerRef.value = rootFocusManager
                    awtWindowRef.value = window
                }
                BoxWithConstraints(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(NetflixBlack)
                        .onFocusChanged { rootHasFocus = it.hasFocus }
                        .focusGroup()
                        .onKeyEvent { keyEvent ->
                            if (keyEvent.type != KeyEventType.KeyDown) return@onKeyEvent false
                            when (keyEvent.key) {
                                Key.DirectionUp -> handleNavKeyForTheater(FocusDirection.Up, "KEY_UP", "↑")
                                Key.DirectionDown -> handleNavKeyForTheater(FocusDirection.Down, "KEY_DOWN", "↓")
                                Key.DirectionLeft -> handleNavKeyForTheater(FocusDirection.Left, "KEY_LEFT", "←")
                                Key.DirectionRight -> handleNavKeyForTheater(FocusDirection.Right, "KEY_RIGHT", "→")
                                else -> false
                            }
                        }
                ) {
                    val widthDp = maxWidth.value.toInt().takeIf { it > 320 } ?: 1440
                    val heightDp = maxHeight.value.toInt().takeIf { it > 240 } ?: 900
                    CompositionLocalProvider(
                        LocalContext provides desktopContext,
                        LocalMinimumInteractiveComponentSize provides Dp.Unspecified,
                        LocalConfiguration provides DesktopConfiguration(
                            screenWidthDp = widthDp,
                            screenHeightDp = heightDp,
                            smallestScreenWidthDp = minOf(widthDp, heightDp)
                        )
                    ) {
                        MaterialTheme(colorScheme = NanamiMoviesColorScheme) {
                            NanamiMoviesDesktopApp(
                                context = desktopContext,
                                catalog = catalog,
                                library = library,
                                simkl = simkl,
                                playbackController = playbackController,
                                brandIcon = brandIcon,
                                volumeHudState = volumeHudState,
                                onSystemVolumeUp = { adjustDeviceVolume(up = true) },
                                onSystemVolumeDown = { adjustDeviceVolume(up = false) },
                                onSetSystemVolumePercent = ::setDeviceVolumePercent,
                                onToggleSystemMute = ::toggleDeviceMute,
                                onRegisterBackHandler = { navBackInvoker.value = it },
                                onRegisterTabHandlers = { s, c ->
                                    tabSelectInvoker.value = s
                                    tabCycleInvoker.value = c
                                },
                                onRegisterRefreshHandler = { refreshInvoker.value = it },
                                onRegisterProgressSyncHandler = { progressSyncInvoker.value = it },
                                onTextInputActiveChanged = { isTextInputRouteRef.value = it },
                                onHideCursorChanged = { hideMainCursor = it },
                                onExitApp = ::cleanExit
                            )
                        }
                    }
                }
            }

            // Borderless Always-On-Top Draggable & 16:9 Resizable PiP Window
            val pipSession = watchSession
            if (isPip && pipSession != null) {
                val initX = (monitorBounds.x + monitorBounds.width - 504).coerceAtLeast(monitorBounds.x + 16)
                val initY = (monitorBounds.y + monitorBounds.height - 320).coerceAtLeast(monitorBounds.y + 16)
                val pipState = rememberWindowState(
                    width = 480.dp,
                    height = 270.dp,
                    position = WindowPosition(initX.dp, initY.dp)
                )
                Window(
                    onCloseRequest = { playbackController.togglePip() },
                    state = pipState,
                    title = "Nanami Movies • PiP",
                    icon = brandIcon?.let { BitmapPainter(it) },
                    alwaysOnTop = true,
                    undecorated = true,
                    resizable = false,
                    onPreviewKeyEvent = { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyDown && (keyEvent.key == Key.Escape || keyEvent.key == Key.Back)) {
                            lastEscHandledMs.set(System.currentTimeMillis())
                            playbackController.togglePip()
                            true
                        } else false
                    }
                ) {
                    MaterialTheme(colorScheme = NanamiMoviesColorScheme) {
                        MoviesPipPlayerContent(
                            controller = playbackController,
                            session = pipSession,
                            getWindowBounds = { window.bounds },
                            onMoveWindow = { nx, ny -> window.setLocation(nx, ny) },
                            onResizeWindow = { nw, nh -> window.setSize(nw, nh) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NanamiMoviesDesktopApp(
    context: Context,
    catalog: MoviesCatalog,
    library: MovieLibrary,
    simkl: Simkl,
    playbackController: MoviesDesktopPlaybackController,
    brandIcon: ImageBitmap?,
    volumeHudState: MoviesDeviceVolumeState?,
    onSystemVolumeUp: () -> Unit,
    onSystemVolumeDown: () -> Unit,
    onSetSystemVolumePercent: (Int) -> Unit,
    onToggleSystemMute: () -> Unit,
    onRegisterBackHandler: (() -> Boolean) -> Unit,
    onRegisterTabHandlers: ((MoviesDesktopTab) -> Unit, (Int) -> Unit) -> Unit,
    onRegisterRefreshHandler: (() -> Unit) -> Unit,
    onRegisterProgressSyncHandler: ((WatchProgress, Boolean) -> Unit) -> Unit,
    onTextInputActiveChanged: (Boolean) -> Unit,
    onHideCursorChanged: (Boolean) -> Unit,
    onExitApp: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val vault = MoviesDownloadVault
    val downloads by vault.items.collectAsState()
    val watchSession by playbackController.session.collectAsState()
    val playerPrefs = remember(context) { MoviesPreferences.player(context) }

    var persistentBar by remember { mutableStateOf(playerPrefs.getBoolean("persistent_progress", false)) }
    DisposableEffect(playerPrefs) {
        val l = SharedPreferences.OnSharedPreferenceChangeListener { p, k ->
            if (k == "persistent_progress" || k == null) persistentBar = p.getBoolean("persistent_progress", false)
        }
        playerPrefs.registerOnSharedPreferenceChangeListener(l)
        onDispose { playerPrefs.unregisterOnSharedPreferenceChangeListener(l) }
    }

    var routeStack by remember { mutableStateOf<List<MoviesDesktopRoute>>(listOf(MoviesDesktopRoute.Tab(MoviesDesktopTab.HOME))) }
    var nextNavId by remember { mutableStateOf(1L) }
    val currentRoute = routeStack.lastOrNull() ?: MoviesDesktopRoute.Tab(MoviesDesktopTab.HOME)
    val activeTab = (currentRoute as? MoviesDesktopRoute.Tab)?.tab ?: MoviesDesktopTab.HOME

    var hideMature by remember { mutableStateOf(MoviesPreferences.hideMature(context)) }
    var doNotTrackMature by remember { mutableStateOf(MoviesPreferences.doNotTrackMature(context)) }
    var reportProgress by remember { mutableStateOf(MoviesPreferences.reportProgress(context)) }
    var rememberPosition by remember { mutableStateOf(MoviesPreferences.rememberPosition(context)) }
    var preferredQuality by remember { mutableStateOf(MoviesPreferences.preferredQuality(context)) }

    var saved by remember { mutableStateOf(library.saved()) }
    var savedOrder by remember { mutableStateOf(library.savedOrder()) }
    var recent by remember { mutableStateOf(library.recent()) }
    var history by remember { mutableStateOf(library.history()) }
    var slotResumes by remember { mutableStateOf(library.slotResumes()) }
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

    var showQrAuthDialog by remember { mutableStateOf(false) }
    var showWhatsNew by remember { mutableStateOf(false) }
    var activeRemoteNotice by remember { mutableStateOf<MoviesRemoteNotice?>(null) }
    var noticeUpdating by remember { mutableStateOf(false) }
    var noticeUpdateStatus by remember { mutableStateOf<String?>(null) }
    var refreshNonce by remember { mutableIntStateOf(0) }

    val syncSignal = remember { Channel<Unit>(Channel.CONFLATED) }

    var toastMsg by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        DesktopToastBus.messages.collect { msg ->
            toastMsg = msg
            delay(3_200L)
            if (toastMsg == msg) toastMsg = null
        }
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

    LaunchedEffect(Unit) {
        val seen = MoviesPreferences.lastSeenVersionCode(context)
        if (seen < MoviesDesktopBuildInfo.VERSION_CODE) {
            showWhatsNew = true
        }
        val dismissed = MoviesPreferences.dismissedNoticeIds(context)
        val fetched = MoviesRemoteNoticeManager.fetchActiveNotice(context, dismissed)
        if (fetched != null) activeRemoteNotice = fetched
    }

    // SIMKL Sync Loop matching Mobile MainActivity 1:1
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
                syncMessage = "Syncing with SIMKL..."
                for (pending in library.pendingList(key)) {
                    val ref = pending.title
                    try { simkl.setWatchlisted(ref.imdbId, ref.kind == MovieKind.SERIES, pending.listed, key) }
                    catch (_: SimklTitleUnavailable) {}
                    library.finishList(key, pending)
                }
                for (pending in library.pendingWatch(key)) {
                    val entry = pending.progress
                    try { simkl.markWatched(entry.title.imdbId, entry.season, entry.episode, pending.watched, key) }
                    catch (_: SimklTitleUnavailable) {}
                    library.finishWatch(key, pending)
                }
                for (rating in library.pendingRatings(key)) {
                    try { simkl.rate(rating.title, rating.score, key) }
                    catch (_: SimklTitleUnavailable) {}
                    library.finishRating(key, rating)
                }
                for (status in library.pendingStatuses(key)) {
                    try { simkl.track(status.title, status.status, key) }
                    catch (_: SimklTitleUnavailable) {}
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
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                refreshAccountModels()
                val pending = computePendingCount(key)
                pendingSyncCount = pending
                syncMessage = if (pending > 0) "$pending changes queued to sync when online" else "Couldn't refresh SIMKL right now"
                retry = pending > 0
            } finally {
                isSyncingQueue = false
            }
            if (retry) withTimeoutOrNull(30_000) { syncSignal.receive() } else syncSignal.receive()
        }
    }

    val combinedHistory = remember(history, remoteHistory) {
        (history + remoteHistory).distinctBy(WatchProgress::key).sortedByDescending(WatchProgress::updated)
    }
    val watchedMovieRefs = remember(combinedHistory) {
        combinedHistory.filter { it.completed && it.season == null && it.episode == null }.mapTo(mutableSetOf()) { it.title }
    }
    val activeDownloadCount = remember(downloads) { downloads.count { it.isInProgressOrWaiting } }

    fun openDetail(title: MovieTitle) {
        if (hideMature && title.isMature) return
        if (watchSession != null && !watchSession!!.isMinimized) {
            if (NanamiTheaterModeState.isTheaterMode.value) playbackController.closeSession() else playbackController.minimize()
        }
        if ((routeStack.lastOrNull() as? MoviesDesktopRoute.Detail)?.title?.ref == title.ref) return
        routeStack = routeStack + MoviesDesktopRoute.Detail(title, depth = routeStack.size, navId = nextNavId++)
    }

    fun selectTab(tab: MoviesDesktopTab) {
        if (watchSession != null && !watchSession!!.isMinimized) {
            if (NanamiTheaterModeState.isTheaterMode.value) playbackController.closeSession() else playbackController.minimize()
        }
        routeStack = listOf(MoviesDesktopRoute.Tab(tab))
    }

    fun cycleTab(delta: Int) {
        val tabs = MoviesDesktopTab.entries
        val curIdx = tabs.indexOf(activeTab).coerceAtLeast(0)
        selectTab(tabs[(curIdx + delta).mod(tabs.size)])
    }

    fun popRoute(): Boolean {
        if (routeStack.size > 1) {
            routeStack = routeStack.dropLast(1)
            return true
        }
        if (activeTab != MoviesDesktopTab.HOME) {
            routeStack = listOf(MoviesDesktopRoute.Tab(MoviesDesktopTab.HOME))
            return true
        }
        return false
    }

    fun handleBack(): Boolean {
        val ws = playbackController.session.value
        if (ws != null && !ws.isMinimized && !ws.isPip) {
            if (ws.settingsSheetOpen) {
                playbackController.toggleSettingsSheet()
                return true
            }
            if (ws.theaterEpisodesOpen) {
                playbackController.closeTheaterEpisodes()
                return true
            }
            if (ws.clipStudioOpen) {
                playbackController.closeClipStudio()
                return true
            }
            if (NanamiTheaterModeState.isTheaterMode.value) {
                playbackController.closeSession()
                return true
            }
            if (ws.isVideoFullscreen) {
                playbackController.toggleVideoFullscreen()
                return true
            }
            playbackController.minimize()
            return true
        }
        if (showWhatsNew) {
            showWhatsNew = false
            return true
        }
        val notice = activeRemoteNotice
        if (notice != null && notice.dismissible) {
            activeRemoteNotice = null
            if (notice.showOnce) MoviesPreferences.markNoticeDismissed(context, notice.id)
            return true
        }
        if (showQrAuthDialog) {
            showQrAuthDialog = false
            return true
        }
        if (DesktopBackDispatcher.dispatchBack()) return true
        return popRoute()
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
            library.track(ref, MovieWatchStatus.PLAN.takeIf { adding }, null)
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
            if (title.kind == MovieKind.MOVIE) markWatched(title, null, false)
            if (key != null) {
                remote = remote - ref
                library.queueList(key, ref, false)
                pendingSyncCount = computePendingCount(key)
                syncSignal.trySend(Unit)
            }
            return
        }
        val wasCompleted = tracking[ref] == MovieWatchStatus.COMPLETED ||
            (title.kind == MovieKind.MOVIE && combinedHistory.any { it.title == ref && it.completed && it.season == null })
        library.track(ref, status, key)
        tracking = tracking + (ref to status)
        if (title.kind == MovieKind.MOVIE) {
            if (status == MovieWatchStatus.COMPLETED) markWatched(title, null, true)
            else if (wasCompleted) markWatched(title, null, false)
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
        scope.launch {
            runCatching {
                val count = vault.enqueue(context, title, episodes)
                DesktopToastBus.emit(
                    when (count) {
                        0 -> "Already in Downloads."
                        1 -> "Added to Downloads."
                        else -> "$count episodes added to Downloads."
                    }
                )
            }.onFailure { err ->
                DesktopToastBus.emit(err.message ?: "Couldn't start download.")
            }
        }
    }

    val routeFocusManager = LocalFocusManager.current
    val isTheaterMode = rememberIsTheaterMode()
    val theaterTopActiveRequester = remember { FocusRequester() }
    val theaterContentEntryBridge = remember { TheaterContentEntryBridge() }
    var shellHasFocus by remember { mutableStateOf(false) }
    LaunchedEffect(currentRoute) {
        if (DesktopNavFocusState.isNavMode.value) {
            delay(60L)
            if (DesktopNavFocusState.isNavMode.value) {
                if (currentRoute is MoviesDesktopRoute.Tab) {
                    if (!shellHasFocus) {
                        if (isTheaterMode) {
                            runCatching { theaterTopActiveRequester.requestFocus() }
                        } else {
                            routeFocusManager.moveFocus(FocusDirection.Next)
                        }
                    }
                } else {
                    routeFocusManager.moveFocus(FocusDirection.Next)
                }
            }
        }
    }

    SideEffect {
        onRegisterBackHandler(::handleBack)
        onRegisterTabHandlers(::selectTab, ::cycleTab)
        onRegisterRefreshHandler {
            refreshNonce++
            syncSignal.trySend(Unit)
            DesktopToastBus.emit("Refreshing...")
        }
        onRegisterProgressSyncHandler { prog, queueSimkl ->
            if (queueSimkl) {
                accountKey?.let { key ->
                    if (library.queueWatch(key, prog, true)) syncSignal.trySend(Unit)
                }
            }
            refreshProgress()
        }
        onTextInputActiveChanged(currentRoute is MoviesDesktopRoute.Tab && activeTab == MoviesDesktopTab.SEARCH)
    }

    LaunchedEffect(isTheaterMode, watchSession?.isMinimized) {
        if (isTheaterMode && watchSession?.isMinimized == true) {
            playbackController.closeSession()
        }
    }
    val mpvState by playbackController.mpvState.collectAsState()
    val isExpandedWatch = watchSession != null && !watchSession!!.isMinimized && !watchSession!!.isPip
    val isVideoFs = isExpandedWatch && watchSession!!.isVideoFullscreen
    val showMiniplayer = !isTheaterMode && watchSession != null && watchSession!!.isMinimized && !watchSession!!.isPip
    val isSubScreen = currentRoute !is MoviesDesktopRoute.Tab
    val miniPad = if (showMiniplayer) 88.dp else 0.dp
    var fullscreenControlsShown by remember { mutableStateOf(true) }

    LaunchedEffect(isVideoFs, fullscreenControlsShown) {
        onHideCursorChanged(isVideoFs && !fullscreenControlsShown)
    }

    CompositionLocalProvider(
        LocalNanamiMiniplayerBottomPadding provides miniPad,
        LocalTheaterTopBarActiveRequester provides if (isTheaterMode) theaterTopActiveRequester else null,
        LocalTheaterContentEntryBridge provides if (isTheaterMode) theaterContentEntryBridge else null
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(NetflixBlack)
                .onFocusChanged { shellHasFocus = it.hasFocus }
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                AnimatedVisibility(
                    visible = !isVideoFs && !isTheaterMode,
                    enter = slideInHorizontally(tween(240)) { -it } + expandHorizontally(tween(240)) + fadeIn(tween(180)),
                    exit = slideOutHorizontally(tween(220)) { -it } + shrinkHorizontally(tween(220)) + fadeOut(tween(150))
                ) {
                    MoviesAdaptiveNavigationRail(
                        activeTab = activeTab,
                        onSelectTab = ::selectTab,
                        onBrandClick = { selectTab(MoviesDesktopTab.HOME) },
                        activeDownloadCount = activeDownloadCount,
                        phoneFocusMode = isSubScreen || isExpandedWatch,
                        showDesktopPhoneDock = true,
                        canEnterPip = watchSession != null,
                        onSystemVolumeUp = onSystemVolumeUp,
                        onSystemVolumeDown = onSystemVolumeDown,
                        onBackClick = { handleBack() },
                        onPipClick = { playbackController.togglePip() },
                        onExitClick = onExitApp,
                        brandIcon = brandIcon
                    )
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight().background(NetflixBlack)) {
                    Column(modifier = Modifier.fillMaxSize().background(NetflixBlack)) {
                        AnimatedVisibility(
                            visible = !isSubScreen || isTheaterMode,
                            enter = expandVertically(tween(220)) + fadeIn(tween(180)),
                            exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
                        ) {
                            AnimatedContent(
                                targetState = isTheaterMode,
                                transitionSpec = {
                                    (slideInVertically(tween(240)) { -it / 3 } + fadeIn(tween(200))) togetherWith
                                        (slideOutVertically(tween(180)) { -it / 3 } + fadeOut(tween(140)))
                                },
                                label = "movies_desktop_topbar_mode"
                            ) { theater ->
                                val refreshAction: (() -> Unit)? = if (activeTab == MoviesDesktopTab.HOME || activeTab == MoviesDesktopTab.LIST) {
                                    {
                                        refreshNonce++
                                        syncSignal.trySend(Unit)
                                        DesktopToastBus.emit("Refreshing...")
                                    }
                                } else null
                                if (theater) {
                                    MoviesTheaterTopBar(
                                        activeTab = activeTab,
                                        isSubScreen = isSubScreen,
                                        onSelectTab = ::selectTab,
                                        activeDownloadCount = activeDownloadCount,
                                        nowPlayingLabel = null,
                                        nowPlayingPaused = mpvState.paused,
                                        onExpandNowPlaying = { playbackController.expand() },
                                        activeAccount = activeSimklAccount,
                                        isLoggedIn = accountKey != null,
                                        savedAccounts = savedSimklAccounts,
                                        isRefreshing = isSyncingQueue,
                                        onRefreshClick = refreshAction,
                                        onSignInClick = { showQrAuthDialog = true },
                                        onSwitchAccount = { acc ->
                                            scope.launch {
                                                runCatching { simkl.selectAccount(acc.id) }
                                                refreshAccountModels()
                                            }
                                        },
                                        onUseGuest = {
                                            scope.launch {
                                                runCatching { simkl.selectAccount(null) }
                                                refreshAccountModels()
                                            }
                                        },
                                        canEnterPip = watchSession != null,
                                        onSystemVolumeUp = onSystemVolumeUp,
                                        onSystemVolumeDown = onSystemVolumeDown,
                                        onBackClick = { handleBack() },
                                        onHomeClick = { selectTab(MoviesDesktopTab.HOME) },
                                        onPipClick = { playbackController.togglePip() },
                                        onExitClick = onExitApp,
                                        brandIcon = brandIcon,
                                        activeFocusRequester = theaterTopActiveRequester
                                    )
                                } else if (!isSubScreen) {
                                    MoviesTopBar(
                                        activeTab = activeTab,
                                        activeAccount = activeSimklAccount,
                                        isLoggedIn = accountKey != null,
                                        savedAccounts = savedSimklAccounts,
                                        isRefreshing = isSyncingQueue,
                                        onRefreshClick = refreshAction,
                                        onBrandClick = { selectTab(MoviesDesktopTab.HOME) },
                                        onSignInClick = { showQrAuthDialog = true },
                                        onSwitchAccount = { acc ->
                                            scope.launch {
                                                runCatching { simkl.selectAccount(acc.id) }
                                                refreshAccountModels()
                                            }
                                        },
                                        onManageAccount = { selectTab(MoviesDesktopTab.ACCOUNT) },
                                        onUseGuest = {
                                            scope.launch {
                                                runCatching { simkl.selectAccount(null) }
                                                refreshAccountModels()
                                            }
                                        }
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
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
                                label = "Movies desktop screen transition"
                            ) { r ->
                                when (r) {
                                    is MoviesDesktopRoute.Detail -> {
                                        MovieDetails(
                                            preview = r.title,
                                            catalog = catalog,
                                            library = library,
                                            saved = r.title.ref in saved || r.title.ref in remote,
                                            onSave = { if (!isExpandedWatch) toggleSaved(r.title) },
                                            onBack = { if (!isExpandedWatch) popRoute() },
                                            onPlay = { item, ep -> if (!isExpandedWatch) playbackController.startPlayback(item, ep) },
                                            hideMature = hideMature,
                                            onDownload = ::queueDownloads,
                                            onWatched = ::markWatched,
                                            onOpenRelated = { if (!isExpandedWatch) openDetail(it) },
                                            history = combinedHistory,
                                            slotResumes = slotResumes,
                                            onClearSlotResume = { t, ep ->
                                                library.clearSlotResume(t.ref, ep)
                                                refreshProgress()
                                            },
                                            rating = ratings[r.title.ref] ?: 0,
                                            onRate = ::rate,
                                            watchStatus = tracking[r.title.ref],
                                            onWatchStatus = ::track,
                                            isDownloaded = { item, ep -> downloads.isNotEmpty() && vault.completedFile(context, item, ep) != null },
                                            onCastOffline = null,
                                            activeCastKey = null,
                                            onDeleteDownload = { item -> scope.launch { runCatching { vault.delete(context, item) } } },
                                            onCancelDownload = { item -> scope.launch { runCatching { vault.cancel(context, item.key) } } },
                                            onRetryDownload = { item -> scope.launch { runCatching { vault.retry(context, item) } } },
                                            onResumeDownload = { item -> scope.launch { runCatching { vault.resume(context, item.key) } } }
                                        )
                                    }

                                    is MoviesDesktopRoute.Tab -> when (r.tab) {
                                        MoviesDesktopTab.HOME -> key(refreshNonce) {
                                            MoviesHomeScreen(
                                                catalog = catalog,
                                                saved = saved + remote,
                                                recent = recent,
                                                ratings = ratings,
                                                history = combinedHistory,
                                                hideMature = hideMature,
                                                open = ::openDetail,
                                                resume = { item, entry ->
                                                    if (isExpandedWatch) return@MoviesHomeScreen
                                                    val ep = item.episodes.firstOrNull { it.season == entry.season && it.episode == entry.episode && it.available }
                                                    if (item.kind == MovieKind.MOVIE || ep != null) playbackController.startPlayback(item, ep)
                                                    else openDetail(item)
                                                },
                                                playFeatured = { item, ep -> if (!isExpandedWatch) playbackController.startPlayback(item, ep) },
                                                toggleSaved = ::toggleSaved
                                            )
                                        }

                                        MoviesDesktopTab.LIST -> MoviesMyListScreen(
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
                                            onConnectClick = { showQrAuthDialog = true },
                                            open = ::openDetail,
                                            resume = { item, entry ->
                                                if (isExpandedWatch) return@MoviesMyListScreen
                                                val ep = item.episodes.firstOrNull { it.season == entry.season && it.episode == entry.episode && it.available }
                                                if (item.kind == MovieKind.MOVIE || ep != null) playbackController.startPlayback(item, ep)
                                                else openDetail(item)
                                            },
                                            playOffline = { item, ep, file -> if (!isExpandedWatch) playbackController.startPlayback(item, ep, file) },
                                            onCastOffline = {},
                                            activeCastKey = null
                                        )

                                        MoviesDesktopTab.SEARCH -> MoviesSearchScreen(
                                            catalog = catalog,
                                            saved = saved + remote,
                                            recent = recent,
                                            ratings = ratings,
                                            watchedRefs = watchedMovieRefs,
                                            isLoggedIn = accountKey != null,
                                            username = activeSimklAccount?.username,
                                            hideMature = hideMature,
                                            onConnectClick = { showQrAuthDialog = true },
                                            open = ::openDetail
                                        )

                                        MoviesDesktopTab.ACCOUNT -> MoviesSettings(
                                            simkl = simkl,
                                            account = accountKey,
                                            activeAccount = activeSimklAccount,
                                            savedAccounts = savedSimklAccounts,
                                            pendingSyncCount = pendingSyncCount,
                                            isSyncingQueue = isSyncingQueue,
                                            syncMessage = syncMessage,
                                            onAccountChanged = ::refreshAccountModels,
                                            onOpenWebAuth = { showQrAuthDialog = true },
                                            onOpenQrAuth = { showQrAuthDialog = true },
                                            onSync = { syncSignal.trySend(Unit) },
                                            onOpenWhatsNew = { showWhatsNew = true },
                                            hideMature = hideMature,
                                            onHideMature = { hideMature = it; MoviesPreferences.setHideMature(context, it) },
                                            doNotTrackMature = doNotTrackMature,
                                            onDoNotTrackMature = { doNotTrackMature = it; MoviesPreferences.setDoNotTrackMature(context, it) },
                                            reportProgress = reportProgress,
                                            onReportProgress = { reportProgress = it; MoviesPreferences.setReportProgress(context, it) },
                                            rememberPosition = rememberPosition,
                                            onRememberPosition = { rememberPosition = it; MoviesPreferences.setRememberPosition(context, it) },
                                            preferredQuality = preferredQuality,
                                            onPreferredQuality = { preferredQuality = it; MoviesPreferences.setPreferredQuality(context, it) }
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Smooth Animated Theater Watch Overlay
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isExpandedWatch && watchSession != null,
                        enter = slideInVertically(tween(260)) { it / 6 } + fadeIn(tween(200)),
                        exit = slideOutVertically(tween(220)) { it / 6 } + fadeOut(tween(160)),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        watchSession?.let { activeSession ->
                            MoviesTheaterWatchView(
                                controller = playbackController,
                                session = activeSession,
                                brandIcon = brandIcon,
                                showDesktopPhoneDock = !isTheaterMode,
                                persistentDurationLine = persistentBar,
                                onFullscreenControlsVisibilityChanged = { fullscreenControlsShown = it },
                                onOpenTitleDetail = ::openDetail,
                                onBackClick = { handleBack() },
                                onSystemVolumeUp = onSystemVolumeUp,
                                onSystemVolumeDown = onSystemVolumeDown
                            )
                        }
                    }

                    // Spring Floating Miniplayer
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showMiniplayer && watchSession != null,
                        enter = slideInVertically(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(tween(180)),
                        exit = slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 22.dp, bottom = 18.dp)
                    ) {
                        watchSession?.let { mini ->
                            MoviesFloatingMiniplayerCard(controller = playbackController, session = mini)
                        }
                    }
                }
            }

            // Phone-Style Floating Device Volume HUD (beside sidebar in Desktop mode, under top bar in Theater Mode!)
            AnimatedVisibility(
                visible = volumeHudState != null,
                enter = fadeIn(tween(150)) + slideInVertically(tween(170)) { if (isTheaterMode) -it / 2 else it / 2 },
                exit = fadeOut(tween(140)) + slideOutVertically(tween(160)) { if (isTheaterMode) -it / 2 else it / 2 },
                modifier = Modifier
                    .align(if (isTheaterMode) Alignment.TopEnd else Alignment.BottomStart)
                    .padding(
                        start = if (isTheaterMode) 0.dp else 94.dp,
                        bottom = if (isTheaterMode) 0.dp else 112.dp,
                        top = if (isTheaterMode) 74.dp else 0.dp,
                        end = if (isTheaterMode) 24.dp else 0.dp
                    )
            ) {
                volumeHudState?.let { vol ->
                    MoviesDeviceVolumeHud(
                        volume = vol,
                        onSetPercent = onSetSystemVolumePercent,
                        onToggleMute = onToggleSystemMute
                    )
                }
            }

            // Theater Mode confirmation toast pill
            NanamiTheaterConfirmBanner(
                accentColor = NetflixRed,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = if (showMiniplayer) 104.dp else 28.dp)
            )

            // Smooth Animated Toast Overlay
            AnimatedVisibility(
                visible = !toastMsg.isNullOrBlank(),
                enter = slideInVertically(tween(180)) { it / 2 } + fadeIn(tween(160)),
                exit = slideOutVertically(tween(160)) { it / 2 } + fadeOut(tween(140)),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 24.dp, bottom = if (showMiniplayer) 102.dp else 24.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = Color(0xF0181820),
                    border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
                    shadowElevation = 16.dp
                ) {
                    Text(
                        text = toastMsg.orEmpty(),
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
    }

    // Unified SIMKL QR Code + Same-Device Browser Sign-In Dialog
    if (showQrAuthDialog) {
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
                showQrAuthDialog = false
                scope.launch {
                    try {
                        val acc = simkl.connectWithToken(
                            accessToken = complete.accessToken,
                            refreshToken = complete.refreshToken.orEmpty(),
                            expiresInSeconds = complete.expiresInSeconds,
                            scope = complete.scope ?: "media:read media:write"
                        )
                        refreshAccountModels()
                        syncSignal.trySend(Unit)
                        DesktopToastBus.emit("Connected to SIMKL as ${acc.label}!")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        DesktopToastBus.emit(e.message ?: "Couldn't complete SIMKL sign-in.")
                    }
                }
            },
            onOpenBrowserOnThisDevice = { qrUrl ->
                val target = qrUrl?.takeIf { it.isNotBlank() } ?: "https://maruchan.pages.dev/tv-auth"
                MoviesDesktopPlatform.openExternalUrl(target)
                DesktopToastBus.emit("Approve SIMKL in your browser; Nanami Movies will connect automatically!")
            },
            onDismiss = { showQrAuthDialog = false }
        )
    }

    if (showWhatsNew && activeRemoteNotice == null) {
        MoviesWhatsNewDialog(
            versionName = MoviesDesktopBuildInfo.VERSION_NAME,
            headline = "Unified Multiplatform Desktop Edition",
            highlights = listOf(
                "Shares the exact same cinema screens, OLED Netflix Red theme, SIMKL tracking, and watch features as Nanami Movies on mobile.",
                "True borderless fullscreen shell with Phone-Simulated Sidebar Dock (+ / - Device Volume HUD, Back, PiP, and Exit) and smooth drag-to-scroll.",
                "Responsive 2-column widescreen Details layout with full 6-button TV remote, gamepad, and keyboard navigation.",
                "1:1 Mobile Playback Settings (subtitle fill, size, sync, speed, Fit/Crop/Stretch), IntroDB skip, Clip Studio, and resilient offline downloads."
            ),
            onDismiss = {
                showWhatsNew = false
                MoviesPreferences.setLastSeenVersionCode(context, MoviesDesktopBuildInfo.VERSION_CODE)
            }
        )
    }

    activeRemoteNotice?.let { notice ->
        MoviesRemoteNoticeDialog(
            notice = notice,
            isUpdating = noticeUpdating,
            updateStatus = noticeUpdateStatus,
            onTriggerUpdate = {
                if (noticeUpdating) return@MoviesRemoteNoticeDialog
                noticeUpdating = true
                noticeUpdateStatus = "Checking for update..."
                scope.launch {
                    val rel = runCatching { MoviesUpdater.checkUpdate(context) }.getOrNull()
                    if (rel == null) {
                        noticeUpdating = false
                        noticeUpdateStatus = "No newer installer found yet."
                    } else {
                        noticeUpdateStatus = "Downloading ${formatMoviesVersionLabel(rel.name)}..."
                        runCatching { MoviesUpdater.download(context, rel) }
                            .onSuccess { onExitApp() }
                            .onFailure {
                                noticeUpdating = false
                                noticeUpdateStatus = "Update failed: ${it.message}"
                            }
                    }
                }
            },
            onOpenUrl = { url -> MoviesDesktopPlatform.openExternalUrl(url) },
            onDismiss = {
                if (notice.dismissible) {
                    activeRemoteNotice = null
                    if (notice.showOnce) MoviesPreferences.markNoticeDismissed(context, notice.id)
                }
            }
        )
    }
}

private fun handleMoviesGlobalKeyEvent(
    event: KeyEvent,
    controller: MoviesDesktopPlaybackController,
    rootHasFocus: Boolean,
    isTextInputRoute: Boolean,
    onBack: () -> Boolean,
    onSelectTab: (MoviesDesktopTab) -> Unit,
    onRefresh: () -> Unit,
    onToggleDeviceMute: () -> Unit,
    onNavKey: (FocusDirection, String, String) -> Boolean
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false
    if (event.key == Key.Escape || event.key == Key.Back) return onBack()

    if (event.key == Key.F5 || (event.isCtrlPressed && event.key == Key.R)) {
        onRefresh()
        return true
    }

    val watch = controller.session.value
    val activeWatch = watch != null && !watch.isMinimized && !watch.isPip && !watch.clipStudioOpen && !watch.settingsSheetOpen && !watch.theaterEpisodesOpen

    if (event.key == Key.Tab) {
        if (!activeWatch && !NanamiTheaterModeState.isTheaterMode.value) {
            return onNavKey(FocusDirection.Next, "KEY_TAB", "Tab")
        }
        DesktopNavFocusState.enterNavMode()
        return false
    }

    if (event.isAltPressed) {
        val tab = when (event.key) {
            Key.One -> MoviesDesktopTab.HOME
            Key.Two -> MoviesDesktopTab.LIST
            Key.Three -> MoviesDesktopTab.SEARCH
            Key.Four -> MoviesDesktopTab.ACCOUNT
            else -> null
        }
        if (tab != null) {
            onSelectTab(tab)
            return true
        }
    }

    if (activeWatch && watch!!.isVideoFullscreen) {
        val isDirOrOk = event.key in setOf(
            Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight, Key.Enter, Key.NumPadEnter
        )
        if (!watch.fullscreenControlsVisible && isDirOrOk) {
            DesktopNavFocusState.enterNavMode()
            if (event.key == Key.DirectionLeft) controller.mpv.seekRelative(-10.0)
            else if (event.key == Key.DirectionRight) controller.mpv.seekRelative(10.0)
            controller.showFullscreenControls()
            return true
        } else if (watch.fullscreenControlsVisible && isDirOrOk) {
            controller.pingFullscreenControls()
        }
    }

    val navTriple = when (event.key) {
        Key.DirectionUp -> Triple(FocusDirection.Up, "KEY_UP", "↑")
        Key.DirectionDown -> Triple(FocusDirection.Down, "KEY_DOWN", "↓")
        Key.DirectionLeft -> Triple(FocusDirection.Left, "KEY_LEFT", "←")
        Key.DirectionRight -> Triple(FocusDirection.Right, "KEY_RIGHT", "→")
        else -> null
    }
    if (navTriple != null && !activeWatch) {
        val inTheater = NanamiTheaterModeState.isTheaterMode.value
        val isHoriz = event.key == Key.DirectionLeft || event.key == Key.DirectionRight
        if (!inTheater && !(isTextInputRoute && isHoriz)) {
            return onNavKey(navTriple.first, navTriple.second, navTriple.third)
        }
        if (inTheater && !rootHasFocus) {
            return onNavKey(navTriple.first, navTriple.second, navTriple.third)
        }
    } else if (navTriple != null && !rootHasFocus) {
        return onNavKey(navTriple.first, navTriple.second, navTriple.third)
    }

    if (!activeWatch) return false

    return when (event.key) {
        Key.Spacebar, Key.K -> {
            controller.mpv.togglePlayPause()
            true
        }
        Key.J -> {
            controller.mpv.seekRelative(-10.0)
            true
        }
        Key.L -> {
            controller.mpv.seekRelative(10.0)
            true
        }
        Key.F -> {
            controller.toggleVideoFullscreen()
            true
        }
        Key.D -> {
            controller.toggleDrawer()
            true
        }
        Key.M -> {
            onToggleDeviceMute()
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
