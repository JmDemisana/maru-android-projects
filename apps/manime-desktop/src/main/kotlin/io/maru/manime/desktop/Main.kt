package io.maru.manime.desktop

import android.content.Context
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
import io.maru.manime.*
import io.maru.manime.auth.NanamiQrAuthDialog
import io.maru.manime.desktop.engine.DesktopGamepadInput
import io.maru.manime.desktop.engine.DesktopPlatform
import io.maru.manime.desktop.engine.DesktopStore
import io.maru.manime.desktop.engine.DeviceVolumeState
import io.maru.manime.desktop.engine.GamepadAction
import io.maru.manime.desktop.engine.LibMpvPlayer
import io.maru.manime.desktop.ui.*
import io.maru.manime.player.LocalNanamiMiniplayerBottomPadding
import io.maru.manime.screens.*
import io.maru.manime.torrent.TorrentStreamService
import io.maru.manime.tv.DesktopNavFocusState
import io.maru.manime.tv.LocalTheaterContentEntryBridge
import io.maru.manime.tv.LocalTheaterTopBarActiveRequester
import io.maru.manime.tv.NanamiTheaterConfirmBanner
import io.maru.manime.tv.NanamiTheaterModeState
import io.maru.manime.tv.TheaterContentEntryBridge
import io.maru.manime.tv.TheaterNavAction
import io.maru.manime.tv.rememberIsTheaterMode
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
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
    val depth: Int
    data class Tab(val tab: MainTab) : DesktopScreenRoute {
        override val depth: Int = 0
    }
    data class Anime(val media: AnimeMedia, override val depth: Int, val navId: Long) : DesktopScreenRoute
    data class User(val username: String, override val depth: Int, val navId: Long) : DesktopScreenRoute
}

private object DesktopCrashLogger {
    private val lock = Any()

    fun record(source: String, throwable: Throwable) {
        synchronized(lock) {
            runCatching {
                val sw = StringWriter()
                throwable.printStackTrace(PrintWriter(sw))
                val logFile = File(DesktopStore.appDataDir(), "crash.log")
                if (logFile.isFile && logFile.length() > 512 * 1024) {
                    logFile.writeText("")
                }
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
    if (!DesktopPlatform.acquireSingleInstanceLock()) return

    Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
        DesktopCrashLogger.record("Thread:${thread.name}", throwable)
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
    val prefs = MAnimePrefs(desktopContext)
    val coroutineErrors = CoroutineExceptionHandler { _, throwable ->
        if (throwable is CancellationException) return@CoroutineExceptionHandler
        DesktopCrashLogger.record("Coroutine", throwable)
        val detail = throwable.message?.takeIf { it.isNotBlank() } ?: throwable.javaClass.simpleName
        DesktopToastBus.emit("Action failed: $detail")
    }
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + coroutineErrors)

    // Trigger initial loads for Android's real LocalLibraryStore, KnownDubRegistry, and OfflineVault
    appScope.launch(Dispatchers.IO) {
        KnownDubRegistry.ensureLoaded(desktopContext)
        LocalLibraryStore.ensureLoaded(desktopContext)
        TorrentStreamService.loadOfflineVault(desktopContext)
    }

    application {
        // Initialize libmpv + Chibi Nami icon INSIDE application {} so Skiko native libs are ready!
        val mpvPlayer = remember { LibMpvPlayer().also { it.initialize() } }
        val brandIcon: ImageBitmap? = remember {
            runCatching {
                DesktopPlaybackController::class.java.classLoader
                    ?.getResourceAsStream("icon.png")
                    ?.use { stream -> ImageIO.read(stream)?.toComposeImageBitmap() }
            }.getOrNull()
        }
        val windowExceptionFactory = remember {
            WindowExceptionHandlerFactory { _ ->
                WindowExceptionHandler { throwable ->
                    DesktopCrashLogger.record("ComposeWindow", throwable)
                    val cls = throwable.javaClass.simpleName
                    val msg = throwable.message?.takeIf { it.isNotBlank() } ?: "logged to crash.log"
                    DesktopToastBus.emit("Recovered from $cls: $msg")
                }
            }
        }

        val navBackInvoker = remember { mutableStateOf<() -> Boolean>({ false }) }
        val tabSelectInvoker = remember { mutableStateOf<(MainTab) -> Unit>({}) }
        val tabCycleInvoker = remember { mutableStateOf<(Int) -> Unit>({}) }
        val refreshInvoker = remember { mutableStateOf<() -> Unit>({}) }
        val isTextInputRouteRef = remember { mutableStateOf(false) }
        val focusManagerRef = remember { mutableStateOf<FocusManager?>(null) }
        val awtWindowRef = remember { mutableStateOf<java.awt.Window?>(null) }
        var rootHasFocus by remember { mutableStateOf(false) }
        val lastEscHandledMs = remember { java.util.concurrent.atomic.AtomicLong(0L) }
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
            DesktopGamepadInput.stop()
            DesktopPlatform.stopMediaKeyListener()
            DesktopPlatform.cancelAniListOAuth()
            TorrentStreamService.shutdown()
            mpvPlayer.close()
            appScope.cancel()
            DesktopPlatform.releaseSingleInstanceLock()
            exitApplication()
        }

        fun moveNavFocus(dir: FocusDirection): Boolean {
            val fm = focusManagerRef.value ?: return false
            DesktopNavFocusState.enterNavMode()
            if (!rootHasFocus) {
                // Entering keyboard/gamepad navigation from mouse/idle: land on the first logical item
                fm.moveFocus(FocusDirection.Next)
                return true
            }
            // Already focused: strictly move in the requested direction (never teleport to Next at boundaries!)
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
                // Moving the mouse must NEVER exit Theater Mode; only a mouse click exits!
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
                // Clear stale keyboard focus so later arrow presses don't yank scroll back to an off-screen item
                appScope.launch { focusManagerRef.value?.clearFocus(force = true) }
            }
        }

        fun dispatchSyntheticEnter() {
            val win = awtWindowRef.value ?: return
            val target: Component = win.mostRecentFocusOwner ?: win
            val now = System.currentTimeMillis()
            runCatching {
                target.dispatchEvent(
                    AwtKeyEvent(target, AwtKeyEvent.KEY_PRESSED, now, 0, AwtKeyEvent.VK_ENTER, '\n')
                )
                target.dispatchEvent(
                    AwtKeyEvent(target, AwtKeyEvent.KEY_RELEASED, now + 10L, 0, AwtKeyEvent.VK_ENTER, '\n')
                )
            }
        }

        var volumeHudState by remember { mutableStateOf<DeviceVolumeState?>(null) }
        var volumeHudTick by remember { mutableStateOf(0L) }

        fun adjustDeviceVolume(up: Boolean) {
            appScope.launch(Dispatchers.IO) {
                val updated = DesktopPlatform.stepSystemVolume(up = up)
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
                val updated = DesktopPlatform.setSystemVolumePercent(pct)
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
                val updated = DesktopPlatform.toggleSystemMute()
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

        // Global Windows Media Keys (Bluetooth earbuds + keyboard Play/Pause/Next/Prev),
        // Mouse Back (XButton1), Pointer Auto-Exit of Focus Ring, and XInput Gamepad support
        DisposableEffect(Unit) {
            DesktopPlatform.startMediaKeyListener(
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
                            if (ev.button == 4) {
                                appScope.launch { navBackInvoker.value.invoke() }
                            }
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
                    // Universal Esc fallback when main window is active even if no Compose node holds focus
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
                        GamepadAction.TOGGLE_DRAWER -> if (activeVideoStage) {
                            val cur = prefs.desktopDrawerOpen.first()
                            prefs.setDesktopDrawerOpen(!cur)
                        }
                        GamepadAction.TOGGLE_FULLSCREEN -> {
                            if (activeVideoStage) {
                                playbackController.toggleVideoFullscreen()
                            } else {
                                DesktopNavFocusState.enterNavMode()
                                tabSelectInvoker.value.invoke(MainTab.SEARCH)
                            }
                        }
                    }
                }
            }
            onDispose {
                DesktopGamepadInput.stop()
                runCatching { Toolkit.getDefaultToolkit().removeAWTEventListener(mouseListener) }
                DesktopPlatform.stopMediaKeyListener()
            }
        }

        val watchSession by playbackController.session.collectAsState()
        val isPip = watchSession != null && watchSession!!.isPip
        var hideMainCursor by remember { mutableStateOf(false) }

        // TRUE BORDERLESS WINDOWED FULLSCREEN (never auto-minimizes when opening Snipping Tool / PrtScn / other apps!)
        val monitorBounds = remember {
            runCatching {
                GraphicsEnvironment.getLocalGraphicsEnvironment()
                    .defaultScreenDevice.defaultConfiguration.bounds
            }.getOrElse { Rectangle(0, 0, 1920, 1080) }
        }
        val invisibleCursor = remember {
            runCatching {
                val img = BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB)
                Toolkit.getDefaultToolkit().createCustomCursor(img, Point(0, 0), "nanami_blank")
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
                title = "Nanami Anime",
                icon = brandIcon?.let { BitmapPainter(it) },
                undecorated = true,
                resizable = false,
                onPreviewKeyEvent = { keyEvent ->
                    if (keyEvent.type == KeyEventType.KeyDown && (keyEvent.key == Key.Escape || keyEvent.key == Key.Back)) {
                        lastEscHandledMs.set(System.currentTimeMillis())
                        navBackInvoker.value.invoke()
                        true
                    } else handleGlobalKeyEvent(
                        event = keyEvent,
                        controller = playbackController,
                        prefs = prefs,
                        scope = appScope,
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
                        .background(CrunchyBgBlack)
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
                        MaterialTheme(colorScheme = NanamiColors) {
                            NanamiRealAndroidDesktopApp(
                                context = desktopContext,
                                prefs = prefs,
                                playbackController = playbackController,
                                brandIcon = brandIcon,
                                mediaRefreshTrigger = mediaRefreshTrigger,
                                volumeHudState = volumeHudState,
                                onSystemVolumeUp = { adjustDeviceVolume(up = true) },
                                onSystemVolumeDown = { adjustDeviceVolume(up = false) },
                                onSetSystemVolumePercent = ::setDeviceVolumePercent,
                                onToggleSystemMute = ::toggleDeviceMute,
                                onRegisterBackHandler = { navBackInvoker.value = it },
                                onRegisterTabHandlers = { selectFn, cycleFn ->
                                    tabSelectInvoker.value = selectFn
                                    tabCycleInvoker.value = cycleFn
                                },
                                onRegisterRefreshHandler = { refreshInvoker.value = it },
                                onTextInputActiveChanged = { isTextInputRouteRef.value = it },
                                onHideCursorChanged = { hideMainCursor = it },
                                onExitApp = ::cleanExit
                            )
                        }
                    }
                }
            }

            // Borderless Always-On-Top Draggable & Resizable PiP Window
            val pipSession = watchSession
            if (isPip && pipSession != null) {
                val initX = (monitorBounds.x + monitorBounds.width - 504).coerceAtLeast(monitorBounds.x + 16)
                val initY = (monitorBounds.y + monitorBounds.height - 320).coerceAtLeast(monitorBounds.y + 16)
                val pipState = rememberWindowState(
                    size = DpSize(480.dp, 270.dp),
                    position = WindowPosition(initX.dp, initY.dp)
                )
                Window(
                    onCloseRequest = { playbackController.togglePip() },
                    state = pipState,
                    title = "${pipSession.playback.media.title} • PiP",
                    icon = brandIcon?.let { BitmapPainter(it) },
                    undecorated = true,
                    alwaysOnTop = true,
                    resizable = true,
                    onPreviewKeyEvent = { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyDown && (keyEvent.key == Key.Escape || keyEvent.key == Key.Back)) {
                            lastEscHandledMs.set(System.currentTimeMillis())
                            playbackController.togglePip()
                            true
                        } else false
                    }
                ) {
                    MaterialTheme(colorScheme = NanamiColors) {
                        PipPlayerContent(
                            controller = playbackController,
                            session = pipSession,
                            getWindowBounds = { Rectangle(window.x, window.y, window.width, window.height) },
                            onMoveWindow = { x, y ->
                                window.setLocation(x, y)
                                pipState.position = WindowPosition(x.dp, y.dp)
                            },
                            onResizeWindow = { w, h ->
                                window.setSize(w, h)
                                pipState.size = DpSize(w.dp, h.dp)
                            }
                        )
                    }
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
    volumeHudState: DeviceVolumeState?,
    onSystemVolumeUp: () -> Unit,
    onSystemVolumeDown: () -> Unit,
    onSetSystemVolumePercent: (Int) -> Unit,
    onToggleSystemMute: () -> Unit,
    onRegisterBackHandler: (() -> Boolean) -> Unit,
    onRegisterTabHandlers: ((MainTab) -> Unit, (Int) -> Unit) -> Unit,
    onRegisterRefreshHandler: (() -> Unit) -> Unit,
    onTextInputActiveChanged: (Boolean) -> Unit,
    onHideCursorChanged: (Boolean) -> Unit,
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
    var nextNavId by remember { mutableStateOf(1L) }
    val currentRoute = routeStack.lastOrNull() ?: DesktopScreenRoute.Tab(MainTab.HOME)
    val activeTab = (currentRoute as? DesktopScreenRoute.Tab)?.tab ?: MainTab.HOME
    val composerHost = remember { AniListComposerHost() }

    // Shared Data States fed into Android's REAL DashboardScreen, ProfileScreen, SearchScreen, SettingsScreen
    var viewer by remember { mutableStateOf<AniListUser?>(null) }
    var remoteLists by remember { mutableStateOf<Map<String, List<AnimeMedia>>>(emptyMap()) }
    var listsLoading by remember { mutableStateOf(false) }
    var listsLoadFailed by remember { mutableStateOf(false) }
    var trendingList by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var simulcastList by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var homeLoading by remember { mutableStateOf(true) }
    var homeLoadFailed by remember { mutableStateOf(false) }
    var selectedBrowseCategory by remember { mutableStateOf("For You") }
    var browseItems by remember { mutableStateOf<List<AnimeMedia>>(emptyList()) }
    var browseLoading by remember { mutableStateOf(false) }
    var browseLoadFailed by remember { mutableStateOf(false) }
    var isSyncingQueue by remember { mutableStateOf(false) }
    var signInBusy by remember { mutableStateOf(false) }
    var showQrAuthDialog by remember { mutableStateOf(false) }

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
            delay(3_200L)
            if (toastMsg == msg) toastMsg = null
        }
    }

    val isLoggedIn = session.token.isNotBlank()
    val canShowNsfwContent = isLoggedIn && viewer?.contentOptions?.displayAdultContent == true
    val effectiveHideNsfw = hideNsfwContent || !canShowNsfwContent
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
    val watchingList = remember(mergedLists) { mergedLists["Watching"].orEmpty().ifEmpty { mergedLists["CURRENT"].orEmpty() } }
    val librarySeeds = remember(mergedLists) {
        mergedLists.values.asSequence().flatten().map { it.mediaId }.distinct().take(12).toList()
    }
    val completedOffline = remember(offlineEpisodes) { offlineEpisodes.filter { it.isCompleted } }
    val offlineTotalBytes = remember(completedOffline) { completedOffline.sumOf { it.sizeBytes } }
    val activeDownloadCount = remember(offlineEpisodes) { offlineEpisodes.count { !it.isCompleted } }

    fun openAnime(media: AnimeMedia) {
        if (watchSession != null && !watchSession!!.isMinimized) {
            if (NanamiTheaterModeState.isTheaterMode.value) playbackController.closeSession() else playbackController.minimize()
        }
        routeStack = routeStack + DesktopScreenRoute.Anime(media, depth = routeStack.size, navId = nextNavId++)
    }

    fun openUser(username: String) {
        if (watchSession != null && !watchSession!!.isMinimized) {
            if (NanamiTheaterModeState.isTheaterMode.value) playbackController.closeSession() else playbackController.minimize()
        }
        routeStack = routeStack + DesktopScreenRoute.User(username, depth = routeStack.size, navId = nextNavId++)
    }

    fun selectTab(tab: MainTab) {
        if (watchSession != null && !watchSession!!.isMinimized) {
            if (NanamiTheaterModeState.isTheaterMode.value) playbackController.closeSession() else playbackController.minimize()
        }
        routeStack = listOf(DesktopScreenRoute.Tab(tab))
    }

    fun cycleTab(delta: Int) {
        val tabs = MainTab.entries
        val curIdx = tabs.indexOf(activeTab).coerceAtLeast(0)
        val nextIdx = (curIdx + delta).mod(tabs.size)
        selectTab(tabs[nextIdx])
    }

    fun popRoute(): Boolean {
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
            if (notice.showOnce) scope.launch { prefs.dismissNoticeId(notice.id) }
            return true
        }
        if (showQrAuthDialog) {
            showQrAuthDialog = false
            return true
        }
        if (composerHost.activeRequest != null) {
            composerHost.activeRequest?.onDismiss?.invoke()
            composerHost.activeRequest = null
            return true
        }
        // Let real Android screens' BackHandler run first (modals, edit sheets, voice actor popup, home collection!)
        if (DesktopBackDispatcher.dispatchBack()) return true
        return popRoute()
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
                if (currentRoute is DesktopScreenRoute.Tab) {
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
        onTextInputActiveChanged(
            composerHost.activeRequest != null ||
                (currentRoute is DesktopScreenRoute.Tab && activeTab == MainTab.SEARCH)
        )
    }

    fun openSignInOptions() {
        showQrAuthDialog = true
    }

    fun startBrowserAniListSignIn() {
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
                if (t != null) trendingList = t
                if (s != null) simulcastList = s
            }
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
                    HENTAI_BROWSE_CATEGORY -> AniListClient.browseHentaiSuggestions(
                        seedMediaIds = emptyList(),
                        perPage = 36,
                        token = session.token.ifBlank { null }
                    )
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

    fun triggerManualRefresh() {
        AnimeHomeShelfCache.clear()
        DesktopToastBus.emit("Refreshing...")
        scope.launch { refreshDashboardAndLists() }
    }

    SideEffect { onRegisterRefreshHandler(::triggerManualRefresh) }

    LaunchedEffect(session.token, session.username, mediaRefreshTrigger) {
        refreshDashboardAndLists()
    }

    // Lazy-load Search browse category ONLY when Search tab is opened (prevents AniList 429 on boot!)
    val isSearchActive = currentRoute is DesktopScreenRoute.Tab && activeTab == MainTab.SEARCH
    LaunchedEffect(isSearchActive, selectedBrowseCategory, librarySeeds.size) {
        if (!isSearchActive) return@LaunchedEffect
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

    LaunchedEffect(isTheaterMode, watchSession?.isMinimized) {
        if (isTheaterMode && watchSession?.isMinimized == true) {
            playbackController.closeSession()
        }
    }
    val mpvState by playbackController.mpvState.collectAsState()
    val isExpandedWatch = watchSession != null && !watchSession!!.isMinimized && !watchSession!!.isPip
    val isVideoFs = isExpandedWatch && watchSession!!.isVideoFullscreen
    val showMiniplayer = !isTheaterMode && watchSession != null && watchSession!!.isMinimized && !watchSession!!.isPip
    val isSubScreen = currentRoute !is DesktopScreenRoute.Tab
    val miniPad = if (showMiniplayer) 88.dp else 0.dp
    var fullscreenControlsShown by remember { mutableStateOf(true) }

    LaunchedEffect(isVideoFs, fullscreenControlsShown) {
        onHideCursorChanged(isVideoFs && !fullscreenControlsShown)
    }

    CompositionLocalProvider(
        LocalNanamiMiniplayerBottomPadding provides miniPad,
        LocalAniListComposerHost provides composerHost,
        LocalTheaterTopBarActiveRequester provides if (isTheaterMode) theaterTopActiveRequester else null,
        LocalTheaterContentEntryBridge provides if (isTheaterMode) theaterContentEntryBridge else null
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(CrunchyBgBlack)
                .onFocusChanged { shellHasFocus = it.hasFocus }
        ) {
            Row(modifier = Modifier.fillMaxSize()) {
                // Left NavigationRail + Desktop-only Phone-Simulated Sidebar Dock (slides out in Video Fullscreen OR Theater Mode!)
                AnimatedVisibility(
                    visible = !isVideoFs && !isTheaterMode,
                    enter = slideInHorizontally(tween(240)) { -it } + expandHorizontally(tween(240)) + fadeIn(tween(180)),
                    exit = slideOutHorizontally(tween(220)) { -it } + shrinkHorizontally(tween(220)) + fadeOut(tween(150))
                ) {
                    NanamiAdaptiveNavigationRail(
                        activeTab = activeTab,
                        onSelectTab = ::selectTab,
                        onBrandClick = { selectTab(MainTab.HOME) },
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

                Box(modifier = Modifier.weight(1f).fillMaxHeight().background(CrunchyBgBlack)) {
                    // Main Browsing Shell (stays mounted beneath Theater Player for instant smooth animations!)
                    Column(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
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
                                label = "anime_desktop_topbar_mode"
                            ) { theater ->
                                if (theater) {
                                    NanamiTheaterTopBar(
                                        activeTab = activeTab,
                                        isSubScreen = isSubScreen,
                                        onSelectTab = ::selectTab,
                                        activeDownloadCount = activeDownloadCount,
                                        nowPlayingLabel = null,
                                        nowPlayingPaused = mpvState.paused,
                                        onExpandNowPlaying = { playbackController.expand() },
                                        activeUsername = session.username,
                                        activeAvatarUrl = session.avatarUrl,
                                        isLoggedIn = isLoggedIn,
                                        savedAccounts = savedAccounts,
                                        isRefreshing = homeLoading || listsLoading,
                                        onRefreshClick = if (activeTab == MainTab.HOME || activeTab == MainTab.LISTS) ::triggerManualRefresh else null,
                                        onSignInClick = ::openSignInOptions,
                                        onSwitchAccount = { acc -> scope.launch { prefs.switchAnilistAccount(acc) } },
                                        onUseGuest = { scope.launch { prefs.useGuestMode() } },
                                        canEnterPip = watchSession != null,
                                        onSystemVolumeUp = onSystemVolumeUp,
                                        onSystemVolumeDown = onSystemVolumeDown,
                                        onBackClick = { handleBack() },
                                        onHomeClick = { selectTab(MainTab.HOME) },
                                        onPipClick = { playbackController.togglePip() },
                                        onExitClick = onExitApp,
                                        brandIcon = brandIcon,
                                        activeFocusRequester = theaterTopActiveRequester
                                    )
                                } else if (!isSubScreen) {
                                    NanamiTopBar(
                                        activeTab = activeTab,
                                        activeUsername = session.username,
                                        activeAvatarUrl = session.avatarUrl,
                                        isLoggedIn = isLoggedIn,
                                        savedAccounts = savedAccounts,
                                        isRefreshing = homeLoading || listsLoading,
                                        onRefreshClick = if (activeTab == MainTab.HOME || activeTab == MainTab.LISTS) ::triggerManualRefresh else null,
                                        onBrandClick = { selectTab(MainTab.HOME) },
                                        onSignInClick = ::openSignInOptions,
                                        onSwitchAccount = { acc -> scope.launch { prefs.switchAnilistAccount(acc) } },
                                        onManageAccount = { selectTab(MainTab.ACCOUNT) },
                                        onUseGuest = { scope.launch { prefs.useGuestMode() } }
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            // Exact Android AnimatedContent transitions (slide push/pop for details, scale-fade for tabs!)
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
                                label = "Desktop screen transition"
                            ) { r ->
                                when (r) {
                                    is DesktopScreenRoute.Anime -> {
                                        AnimeDetailScreen(
                                            media = r.media,
                                            anilistToken = session.token,
                                            anilistUsername = session.username,
                                            prefs = prefs,
                                            isActive = !isExpandedWatch,
                                            hideNsfwContent = effectiveHideNsfw,
                                            onBack = { popRoute() },
                                            onMediaUpdated = { scope.launch { refreshDashboardAndLists() } },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser,
                                            onLoginClick = ::openSignInOptions,
                                            onStartPlayback = { playback -> playbackController.startPlayback(playback) }
                                        )
                                    }

                                    is DesktopScreenRoute.User -> {
                                        UserProfileScreen(
                                            username = r.username,
                                            anilistToken = session.token,
                                            viewerUsername = session.username,
                                            isActive = !isExpandedWatch,
                                            hideNsfwContent = effectiveHideNsfw,
                                            onBack = { popRoute() },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser
                                        )
                                    }

                                    is DesktopScreenRoute.Tab -> when (r.tab) {
                                        MainTab.HOME -> DashboardScreen(
                                            user = viewer,
                                            anilistToken = session.token,
                                            watchingList = watchingList,
                                            trendingList = trendingList.filterNsfw(effectiveHideNsfw),
                                            simulcastList = simulcastList.filterNsfw(effectiveHideNsfw),
                                            activitiesList = emptyList(),
                                            isLoading = homeLoading,
                                            onRefresh = { scope.launch { refreshDashboardAndLists() } },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser,
                                            onOpenSocial = { selectTab(MainTab.SOCIAL) },
                                            onActivityPosted = {},
                                            onActivityDeleted = {},
                                            loadFailed = homeLoadFailed,
                                            onLoginClick = ::openSignInOptions,
                                            hideNsfwContent = effectiveHideNsfw,
                                            librarySeeds = librarySeeds
                                        )

                                        MainTab.LISTS -> ProfileScreen(
                                            allLists = mergedLists.mapValues { (_, entries) -> entries.filterNsfw(effectiveHideNsfw) },
                                            anilistToken = session.token,
                                            prefs = prefs,
                                            hideNsfwContent = effectiveHideNsfw,
                                            pendingSyncCount = pendingQueue.size,
                                            isSyncingQueue = isSyncingQueue,
                                            isLoading = listsLoading,
                                            loadFailed = listsLoadFailed,
                                            onRetry = { scope.launch { refreshDashboardAndLists() } },
                                            onLoginClick = ::openSignInOptions,
                                            onAnimeClick = ::openAnime,
                                            onMediaUpdated = { scope.launch { refreshDashboardAndLists() } },
                                            onStartPlayback = { playback -> playbackController.startPlayback(playback) }
                                        )

                                        MainTab.SEARCH -> SearchScreen(
                                            anilistToken = session.token,
                                            browseItems = browseItems.filterNsfw(effectiveHideNsfw),
                                            hideNsfwContent = effectiveHideNsfw,
                                            nsfwEnabled = !effectiveHideNsfw,
                                            isBrowseLoading = browseLoading,
                                            browseLoadFailed = browseLoadFailed,
                                            onRetryBrowse = { scope.launch { loadBrowseCategory(selectedBrowseCategory) } },
                                            isLoggedIn = isLoggedIn,
                                            hasLocalSeeds = librarySeeds.isNotEmpty(),
                                            username = session.username.ifBlank { "Guest" },
                                            selectedBrowseCategory = selectedBrowseCategory,
                                            onSelectBrowseCategory = { selectedBrowseCategory = it },
                                            onLoginClick = ::openSignInOptions,
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser
                                        )

                                        MainTab.SOCIAL -> AniListSocialScreen(
                                            user = viewer,
                                            anilistToken = session.token,
                                            hideNsfwContent = effectiveHideNsfw,
                                            isTabMode = true,
                                            onLoginClick = ::openSignInOptions,
                                            onBack = { popRoute() },
                                            onAnimeClick = ::openAnime,
                                            onUserClick = ::openUser,
                                            onActivityPosted = {},
                                            onActivityDeleted = {}
                                        )

                                        MainTab.ACCOUNT -> SettingsScreen(
                                            user = viewer,
                                            anilistUsername = session.username,
                                            isLoggedIn = isLoggedIn,
                                            savedAccounts = savedAccounts,
                                            hideNsfwContent = effectiveHideNsfw,
                                            canShowNsfwContent = canShowNsfwContent,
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
                                            onLoginClick = ::openSignInOptions,
                                            onOpenQrAuth = ::openSignInOptions,
                                            onAddAccountClick = ::openSignInOptions,
                                            onSwitchAccount = { acc -> scope.launch { prefs.switchAnilistAccount(acc) } },
                                            onRemoveAccount = { acc -> scope.launch { prefs.removeAnilistAccount(acc.username) } },
                                            onGuestModeClick = { scope.launch { prefs.useGuestMode() } },
                                            onLogoutClick = { scope.launch { prefs.clearAnilistSession(removeSavedAccount = true) } }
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
                            TheaterWatchView(
                                controller = playbackController,
                                session = activeSession,
                                brandIcon = brandIcon,
                                showDesktopPhoneDock = !isTheaterMode,
                                persistentDurationLine = persistentDurationLine,
                                onFullscreenControlsVisibilityChanged = { fullscreenControlsShown = it },
                                onOpenSeriesDetail = ::openAnime,
                                onBackClick = { handleBack() },
                                onSystemVolumeUp = onSystemVolumeUp,
                                onSystemVolumeDown = onSystemVolumeDown
                            )
                        }
                    }

                    // Smooth Spring Floating Miniplayer
                    androidx.compose.animation.AnimatedVisibility(
                        visible = showMiniplayer && watchSession != null,
                        enter = slideInVertically(spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)) { it } + fadeIn(tween(180)),
                        exit = slideOutVertically(tween(180)) { it } + fadeOut(tween(140)),
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 22.dp, bottom = 18.dp)
                    ) {
                        watchSession?.let { miniSession ->
                            FloatingMiniplayerCard(
                                controller = playbackController,
                                session = miniSession
                            )
                        }
                    }
                }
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
                    DeviceVolumeHud(
                        volume = vol,
                        accentColor = CrunchyOrange,
                        onSetPercent = onSetSystemVolumePercent,
                        onToggleMute = onToggleSystemMute
                    )
                }
            }

            // Theater Mode confirmation toast pill (Press same nav key again to enter Theater Mode)
            NanamiTheaterConfirmBanner(
                accentColor = CrunchyOrange,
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
                    color = Color(0xF0181A22),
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

    // Unified QR Code + Same-Device Browser Sign-In Dialog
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
                    val fetchedViewer = runCatching {
                        withContext(Dispatchers.IO) { AniListClient.getViewer(token) }
                    }.getOrNull()
                    if (fetchedViewer != null) {
                        prefs.setAnilistSession(token, fetchedViewer)
                        viewer = fetchedViewer
                        DesktopToastBus.emit("Signed in as ${fetchedViewer.name}!")
                    } else {
                        DesktopToastBus.emit("Couldn't verify AniList account. Please try again.")
                    }
                }
            },
            onOpenBrowserOnThisDevice = {
                showQrAuthDialog = false
                startBrowserAniListSignIn()
            },
            onDismiss = { showQrAuthDialog = false }
        )
    }

    // Real Android What's New Dialog
    if (showWhatsNew && activeRemoteNotice == null) {
        WhatsNewDialog(
            versionName = DesktopBuildInfo.VERSION_NAME,
            headline = "Unified Multiplatform Desktop Edition",
            highlights = listOf(
                "Shares the exact same screens, OLED theme, AniList social feed, and watch features as Nanami Anime on mobile.",
                "True borderless fullscreen shell with Phone-Simulated Sidebar Dock (+ / - Volume, Back, PiP, and Exit) and smooth drag-to-scroll.",
                "Responsive 2-column widescreen Series Details layout with seamless keyboard, TV remote, and gamepad navigation.",
                "Smooth seekbar scrubbing, clean source switching, expanded subtitle support, and resilient offline downloads."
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
                        noticeUpdateStatus = "Downloading ${formatNanamiVersionLabel(rel.version)}..."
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
    prefs: MAnimePrefs,
    scope: CoroutineScope,
    rootHasFocus: Boolean,
    isTextInputRoute: Boolean,
    onBack: () -> Boolean,
    onSelectTab: (MainTab) -> Unit,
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
            Key.One -> MainTab.HOME
            Key.Two -> MainTab.LISTS
            Key.Three -> MainTab.SEARCH
            Key.Four -> MainTab.SOCIAL
            Key.Five -> MainTab.ACCOUNT
            else -> null
        }
        if (tab != null) {
            onSelectTab(tab)
            return true
        }
    }

    // Full 6-button Android TV remote navigation in Player:
    // - If fullscreen HUD is HIDDEN, Up/Down/Enter wakes HUD & focuses Play/Pause; Left/Right seeks ±10s + wakes HUD.
    // - If controls ARE visible (Theater OR Fullscreen with HUD shown), NEVER swallow Arrow keys so D-Pad/Arrow keys
    //   navigate every button, seekbar, episode drawer, and settings sheet cleanly (while resetting the HUD auto-hide timer!).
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
            scope.launch {
                val cur = prefs.desktopDrawerOpen.first()
                prefs.setDesktopDrawerOpen(!cur)
            }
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
