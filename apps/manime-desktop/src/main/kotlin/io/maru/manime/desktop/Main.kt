package io.maru.manime.desktop

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.input.key.*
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
import io.maru.manime.desktop.engine.*
import io.maru.manime.desktop.ui.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.jetbrains.skia.Image as SkiaImage
import java.awt.AWTEvent
import java.awt.Toolkit
import java.awt.event.AWTEventListener
import java.awt.event.MouseEvent

fun main() {
    if (!DesktopPlatform.acquireSingleInstanceLock()) {
        return
    }

    SingletonImageLoader.setSafe { ctx ->
        ImageLoader.Builder(ctx)
            .components { add(OkHttpNetworkFetcherFactory()) }
            .crossfade(true)
            .build()
    }

    DesktopStore.load()
    DesktopTorrentEngine.start()

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val mpvPlayer = LibMpvPlayer().also { it.initialize() }
    val controller = NanamiDesktopController(mpvPlayer, appScope).also { it.boot() }

    val brandIcon: ImageBitmap? = runCatching {
        val bytes = NanamiDesktopController::class.java.classLoader
            ?.getResourceAsStream("icon.png")?.use { it.readBytes() }
        bytes?.let { SkiaImage.makeFromEncoded(it).toComposeImageBitmap() }
    }.getOrNull()

    // Global Windows Media Keys (Bluetooth earbuds + keyboard Play/Pause/Next/Prev)
    DesktopPlatform.startMediaKeyListener(
        isActive = { controller.watchSession.value != null },
        onPlayPause = { mpvPlayer.togglePlayPause() },
        onNext = { controller.playNextEpisode() },
        onPrev = { controller.playPreviousEpisode() }
    )

    // Global Mouse Back Button (XButton1 / button 4) maps straight to controller.navigateBack()!
    val mouseBackListener = AWTEventListener { ev ->
        if (ev is MouseEvent && ev.id == MouseEvent.MOUSE_PRESSED && ev.button == 4) {
            controller.navigateBack()
        }
    }
    runCatching { Toolkit.getDefaultToolkit().addAWTEventListener(mouseBackListener, AWTEvent.MOUSE_EVENT_MASK) }

    application {
        fun cleanExit() {
            controller.saveCurrentResume()
            runCatching { Toolkit.getDefaultToolkit().removeAWTEventListener(mouseBackListener) }
            DesktopPlatform.stopMediaKeyListener()
            DesktopPlatform.cancelAniListOAuth()
            DesktopTorrentEngine.shutdown()
            mpvPlayer.close()
            appScope.cancel()
            DesktopPlatform.releaseSingleInstanceLock()
            exitApplication()
        }

        val watchSession by controller.watchSession.collectAsState()
        val isFullscreen = watchSession != null && !watchSession!!.isMinimized && watchSession!!.isFullscreen
        val isPip = watchSession != null && watchSession!!.isPip

        val mainWindowState = rememberWindowState(
            placement = WindowPlacement.Floating,
            size = DpSize(1340.dp, 820.dp),
            position = WindowPosition(Alignment.Center)
        )

        LaunchedEffect(isFullscreen) {
            mainWindowState.placement = if (isFullscreen) WindowPlacement.Fullscreen else WindowPlacement.Floating
        }

        val searchFocusRequester = remember { FocusRequester() }

        Window(
            onCloseRequest = ::cleanExit,
            state = mainWindowState,
            title = "Nanami Anime",
            icon = brandIcon?.let { BitmapPainter(it) },
            onPreviewKeyEvent = { keyEvent ->
                handleGlobalKeyEvent(keyEvent, controller, searchFocusRequester)
            }
        ) {
            MaruDesktopTheme {
                NanamiDesktopAppRoot(
                    controller = controller,
                    brandIcon = brandIcon,
                    searchFocusRequester = searchFocusRequester,
                    onExitApp = ::cleanExit
                )
            }
        }

        // Native Compose Borderless Always-on-Top PiP Window!
        val pipSession = watchSession
        if (isPip && pipSession != null) {
            val pipState = rememberWindowState(
                size = DpSize(480.dp, 270.dp),
                position = WindowPosition(Alignment.BottomEnd)
            )
            Window(
                onCloseRequest = { controller.togglePip() },
                state = pipState,
                title = "${pipSession.media.title} • PiP",
                icon = brandIcon?.let { BitmapPainter(it) },
                undecorated = true,
                alwaysOnTop = true,
                resizable = true
            ) {
                MaruDesktopTheme {
                    PipPlayerContent(controller = controller, session = pipSession)
                }
            }
        }
    }
}

@Composable
private fun NanamiDesktopAppRoot(
    controller: NanamiDesktopController,
    brandIcon: ImageBitmap?,
    searchFocusRequester: FocusRequester,
    onExitApp: () -> Unit
) {
    val route by controller.currentRoute.collectAsState()
    val watchSession by controller.watchSession.collectAsState()
    val prefs by controller.prefs.collectAsState()
    val downloads by controller.downloads.collectAsState()
    val undubbedPrompt by controller.undubbedPrompt.collectAsState()
    val showWhatsNew by controller.showWhatsNew.collectAsState()
    val remoteNotice by controller.remoteNotice.collectAsState()
    val updateState by controller.updateState.collectAsState()
    val toastMsg by controller.toastMessage.collectAsState()

    val isExpandedWatch = watchSession != null && !watchSession!!.isMinimized && !watchSession!!.isPip
    val isFullscreen = isExpandedWatch && watchSession!!.isFullscreen
    val showMiniplayer = watchSession != null && watchSession!!.isMinimized
    val isDetailRoute = route is DesktopRoute.SeriesDetail
    val activeTab = (route as? DesktopRoute.Tab)?.tab ?: MainTab.HOME
    val activeDlCount = remember(downloads) { downloads.count { !it.isCompleted } }

    Box(modifier = Modifier.fillMaxSize().background(CrunchyBgBlack)) {
        Row(modifier = Modifier.fillMaxSize()) {
            // Left NavigationRail + Desktop-Only Phone-Simulated Sidebar Dock (hidden in fullscreen because FullscreenPhoneDockOverlay takes over!)
            if (!isFullscreen) {
                NanamiAdaptiveNavigationRail(
                    activeTab = activeTab,
                    onSelectTab = { controller.selectTab(it) },
                    onBrandClick = { controller.selectTab(MainTab.HOME) },
                    activeDownloadCount = activeDlCount,
                    phoneFocusMode = isDetailRoute || isExpandedWatch,
                    showDesktopPhoneDock = true,
                    canEnterPip = watchSession != null,
                    onSystemVolumeUp = { DesktopPlatform.stepSystemVolume(up = true) },
                    onSystemVolumeDown = { DesktopPlatform.stepSystemVolume(up = false) },
                    onBackClick = { controller.navigateBack() },
                    onPipClick = { controller.togglePip() },
                    onExitClick = onExitApp,
                    brandIcon = brandIcon
                )
            }

            // Right Main Content Column
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                if (isExpandedWatch && watchSession != null) {
                    TheaterWatchView(
                        controller = controller,
                        session = watchSession!!,
                        brandIcon = brandIcon,
                        showDesktopPhoneDock = true,
                        onSystemVolumeUp = { DesktopPlatform.stepSystemVolume(up = true) },
                        onSystemVolumeDown = { DesktopPlatform.stepSystemVolume(up = false) }
                    )
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (!isDetailRoute) {
                            NanamiTopBar(
                                activeTab = activeTab,
                                activeAccount = prefs.activeAccount,
                                accounts = prefs.accounts,
                                onBrandClick = { controller.selectTab(MainTab.HOME) },
                                onSignInClick = { controller.signInWithAniListBrowser() },
                                onSwitchAccount = { uid ->
                                    DesktopStore.update { it.copy(activeAccountUserId = uid) }
                                    controller.refreshUserLists()
                                },
                                onManageAccount = { controller.selectTab(MainTab.ACCOUNT) },
                                onUseGuest = {
                                    DesktopStore.update { it.copy(activeAccountUserId = null) }
                                    controller.refreshUserLists()
                                }
                            )
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            when (route) {
                                is DesktopRoute.SeriesDetail -> SeriesDetailScreen(controller, showMiniplayer)
                                is DesktopRoute.Tab -> when ((route as DesktopRoute.Tab).tab) {
                                    MainTab.HOME -> HomeScreen(controller, showMiniplayer)
                                    MainTab.LISTS -> MyListsDownloadsScreen(controller, showMiniplayer)
                                    MainTab.SEARCH -> SearchScreen(controller, searchFocusRequester, showMiniplayer)
                                    MainTab.SOCIAL -> SocialScreen(controller, showMiniplayer)
                                    MainTab.ACCOUNT -> AccountSettingsScreen(controller, showMiniplayer, onExitApp)
                                }
                            }
                        }
                    }

                    // Bottom-Right Floating Miniplayer
                    if (showMiniplayer && watchSession != null) {
                        FloatingMiniplayerCard(
                            controller = controller,
                            session = watchSession!!,
                            modifier = Modifier
                                .align(Alignment.BottomEnd)
                                .padding(end = 22.dp, bottom = 18.dp)
                        )
                    }
                }
            }
        }

        // Toast Overlay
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

    // Undubbed Episode Fallback Prompt
    undubbedPrompt?.let { prompt ->
        UndubbedEpisodeDialog(
            prompt = prompt,
            onWatchSubtitled = { controller.confirmPlayUndubbedSubtitled() },
            onDismiss = { controller.dismissUndubbedPrompt() }
        )
    }

    // What's New Popup (Shared directly from Android ReleaseNotes.kt!)
    if (showWhatsNew && remoteNotice == null) {
        WhatsNewDialog(
            versionName = DesktopBuildInfo.VERSION_NAME,
            headline = "True Kotlin Multiplatform Desktop Edition: libmpv Skia rendering & 1:1 Android parity",
            highlights = listOf(
                "Rebuilt Nanami Anime Desktop in Kotlin Multiplatform + Compose Multiplatform sharing the exact Android stream resolvers, AniList engine, and libtorrent4j core.",
                "Eliminated fullscreen black-screen, double progress bars, and frozen-button bugs by rendering libmpv directly onto a native Compose Skia surface.",
                "Kept the Desktop-only Phone-Simulated Sidebar Dock (+ / - System Volume Rocker and Back / PiP / Exit stack), mouse Back button, and full widescreen Theater layout.",
                "Adult anime now includes HentaiCity & HentaiGasm concurrent mirrors plus cross-source Hstream & OpenSubtitles v3+ subtitles on torrents and offline files.",
                "Dual Sub + English Dub release countdowns, SUB ONLY badges, resilient offline downloads that pause on disconnect, and one-click Download Instead when buffering slows."
            ),
            onDismiss = { controller.dismissWhatsNew() }
        )
    }

    // Remote Notice / Force-Update Popup
    remoteNotice?.let { notice ->
        DesktopRemoteNoticeDialog(
            notice = notice,
            isUpdating = updateState.checking || updateState.installing,
            updateStatus = updateState.statusText,
            onTriggerUpdate = {
                if (updateState.availableRelease != null) {
                    controller.installAvailableUpdate(onExitApp)
                } else {
                    controller.checkForUpdates(rotatorChannel = DesktopBuildInfo.CHANNEL == "rotator")
                }
            },
            onOpenUrl = { url -> DesktopPlatform.openExternalUrl(url) },
            onDismiss = { controller.dismissRemoteNotice() }
        )
    }
}

private fun handleGlobalKeyEvent(
    event: KeyEvent,
    controller: NanamiDesktopController,
    searchFocusRequester: FocusRequester
): Boolean {
    if (event.type != KeyEventType.KeyDown) return false

    // Ctrl+K jumps straight to Search
    if (event.isCtrlPressed && event.key == Key.K) {
        controller.selectTab(MainTab.SEARCH)
        runCatching { searchFocusRequester.requestFocus() }
        return true
    }

    // Escape navigates back / exits fullscreen / minimizes player
    if (event.key == Key.Escape) {
        return controller.navigateBack()
    }

    val watch = controller.watchSession.value
    val activeWatch = watch != null && !watch.isMinimized && !watch.clipStudioOpen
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
        Key.DirectionUp -> {
            val next = (controller.mpvState.value.volume + 5).coerceIn(0, 150)
            DesktopStore.update { it.copy(volume = next, muted = false) }
            controller.mpv.setMuted(false)
            controller.mpv.setVolume(next)
            true
        }
        Key.DirectionDown -> {
            val next = (controller.mpvState.value.volume - 5).coerceIn(0, 150)
            DesktopStore.update { it.copy(volume = next, muted = false) }
            controller.mpv.setMuted(false)
            controller.mpv.setVolume(next)
            true
        }
        Key.F -> {
            controller.toggleFullscreen()
            true
        }
        Key.M -> {
            val nextMute = !controller.mpvState.value.muted
            DesktopStore.update { it.copy(muted = nextMute) }
            controller.mpv.setMuted(nextMute)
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

@Composable
private fun DesktopRemoteNoticeDialog(
    notice: DesktopRemoteNotice,
    isUpdating: Boolean,
    updateStatus: String?,
    onTriggerUpdate: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = { if (notice.dismissible) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = notice.dismissible,
            dismissOnClickOutside = notice.dismissible,
            usePlatformDefaultWidth = false
        )
    ) {
        val accent = if (notice.isForceUpdate) CrunchyOrange else CrunchyTeal
        Surface(
            modifier = Modifier.width(460.dp),
            shape = RoundedCornerShape(14.dp),
            color = CrunchySurface,
            border = BorderStroke(1.dp, accent.copy(alpha = 0.75f)),
            shadowElevation = 20.dp
        ) {
            Column(
                modifier = Modifier.padding(22.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Surface(shape = RoundedCornerShape(8.dp), color = accent.copy(alpha = 0.16f)) {
                        Icon(
                            imageVector = if (notice.isForceUpdate || notice.mode == "soft_update") Icons.Filled.SystemUpdate else Icons.Filled.Campaign,
                            contentDescription = null,
                            tint = accent,
                            modifier = Modifier.padding(8.dp).size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(notice.title, color = Color.White, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
                        if (notice.isForceUpdate) {
                            Text("Required Update", color = CrunchyOrange, fontSize = 11.5.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                if (notice.message.isNotBlank()) {
                    Text(notice.message, color = Color(0xFFDCE0EC), fontSize = 13.5.sp, lineHeight = 19.sp)
                }
                notice.bullets.forEach { bullet ->
                    Text("• $bullet", color = Color(0xFFCED2DF), fontSize = 13.sp, lineHeight = 18.sp)
                }
                if (!updateStatus.isNullOrBlank()) {
                    Text(updateStatus, color = CrunchyOrange, fontSize = 12.sp, fontWeight = FontWeight.Bold)
                }
                val primary = notice.primaryAction ?: DesktopRemoteNoticeAction(
                    label = if (notice.isForceUpdate) "Update Now" else "OK",
                    type = if (notice.isForceUpdate) "trigger_update" else "dismiss"
                )
                Button(
                    onClick = {
                        when (primary.type) {
                            "trigger_update" -> onTriggerUpdate()
                            "open_url" -> {
                                primary.url?.let(onOpenUrl)
                                if (notice.dismissible) onDismiss()
                            }
                            else -> if (notice.dismissible) onDismiss()
                        }
                    },
                    enabled = !isUpdating,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = CrunchyOrange, contentColor = Color.Black)
                ) {
                    Text(primary.label, fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                }
                if (notice.isForceUpdate) {
                    TextButton(
                        onClick = { onOpenUrl(DesktopRemoteNoticeManager.RELEASES_URL) },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Open Releases Page", color = MaruTextMuted, fontSize = 12.5.sp) }
                }
            }
        }
    }
}
