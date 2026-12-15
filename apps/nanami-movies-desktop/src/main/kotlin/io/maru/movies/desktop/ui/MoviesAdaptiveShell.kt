package io.maru.movies.desktop.ui

import android.widget.DesktopToastBus
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.tv.nanamiFocusHighlight
import io.maru.movies.*
import io.maru.movies.desktop.engine.MoviesDeviceVolumeState
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

enum class MoviesDesktopTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("Home", Icons.Filled.Home, Icons.Outlined.Home),
    LIST("My List", Icons.Filled.Bookmark, Icons.Outlined.BookmarkBorder),
    SEARCH("Search", Icons.Filled.Search, Icons.Outlined.Search),
    ACCOUNT("Account", Icons.Filled.Person, Icons.Outlined.PersonOutline)
}

@Composable
internal fun MoviesAdaptiveNavigationRail(
    activeTab: MoviesDesktopTab,
    onSelectTab: (MoviesDesktopTab) -> Unit,
    onBrandClick: () -> Unit,
    activeDownloadCount: Int,
    phoneFocusMode: Boolean,
    showDesktopPhoneDock: Boolean,
    canEnterPip: Boolean,
    onSystemVolumeUp: () -> Unit,
    onSystemVolumeDown: () -> Unit,
    onBackClick: () -> Unit,
    onPipClick: () -> Unit,
    onExitClick: () -> Unit,
    brandIcon: ImageBitmap?,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .width(84.dp)
            .fillMaxHeight()
            .background(Color(0xFF0A0A0D))
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .nanamiFocusHighlight(NetflixRed, cornerRadius = 12.dp)
                .clickable(onClick = onBrandClick),
            contentAlignment = Alignment.Center
        ) {
            if (brandIcon != null) {
                Image(
                    bitmap = brandIcon,
                    contentDescription = "Nanami Movies",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(38.dp)
                )
            } else {
                Surface(
                    shape = CircleShape,
                    color = NetflixRed.copy(alpha = 0.22f),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("M", color = NetflixRed, fontWeight = FontWeight.Black, fontSize = 18.sp)
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        AnimatedVisibility(
            visible = !phoneFocusMode,
            enter = expandVertically(tween(200)) + fadeIn(tween(180)),
            exit = shrinkVertically(tween(180)) + fadeOut(tween(140))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .focusGroup(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MoviesDesktopTab.entries.forEach { tab ->
                    MoviesRailTabItem(
                        tab = tab,
                        selected = tab == activeTab,
                        badgeCount = if (tab == MoviesDesktopTab.LIST) activeDownloadCount else 0,
                        onClick = { onSelectTab(tab) }
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))

        if (showDesktopPhoneDock) {
            MoviesPhoneDockControls(
                canEnterPip = canEnterPip,
                onVolumeUp = onSystemVolumeUp,
                onVolumeDown = onSystemVolumeDown,
                onBack = onBackClick,
                onPip = onPipClick,
                onExit = onExitClick
            )
        }
    }
    Box(
        modifier = Modifier
            .width(1.dp)
            .fillMaxHeight()
            .background(Color(0xFF1A1A22))
    )
}

@Composable
private fun MoviesRailTabItem(
    tab: MoviesDesktopTab,
    selected: Boolean,
    badgeCount: Int,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pillBg by animateColorAsState(
        targetValue = when {
            selected -> NetflixRed.copy(alpha = 0.16f)
            hovered -> Color.White.copy(alpha = 0.08f)
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "movies_rail_pill_bg"
    )
    val tint by animateColorAsState(
        targetValue = when {
            selected -> NetflixRed
            hovered -> Color.White
            else -> Color(0xFFD5D7DF)
        },
        animationSpec = tween(160),
        label = "movies_rail_tint"
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected || hovered) 1.07f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "movies_rail_scale"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .nanamiFocusHighlight(NetflixRed, cornerRadius = 12.dp)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick)
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Box(
            modifier = Modifier
                .width(56.dp)
                .height(32.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(pillBg),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                contentDescription = tab.label,
                tint = tint,
                modifier = Modifier.size(22.dp).graphicsLayer { scaleX = iconScale; scaleY = iconScale }
            )
            if (badgeCount > 0) {
                Surface(
                    shape = CircleShape,
                    color = NetflixRed,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-3).dp, y = 1.dp)
                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Text(
                            text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                            color = Color.White,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                }
            }
        }
        Text(
            text = tab.label,
            color = if (selected) NetflixRed else Color(0xFFD5D7DF),
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
internal fun MoviesPhoneDockControls(
    canEnterPip: Boolean,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onBack: () -> Unit,
    onPip: () -> Unit,
    onExit: () -> Unit,
    exitTooltipIsFullscreen: Boolean = false
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Column(
            modifier = Modifier
                .width(46.dp)
                .clip(RoundedCornerShape(23.dp))
                .background(Color.White.copy(alpha = 0.06f))
                .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(23.dp)),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            MoviesDockIconButton(
                icon = Icons.Filled.Add,
                contentDescription = "System Volume Up",
                hoverBg = Color.White.copy(alpha = 0.12f),
                hoverTint = Color.White,
                modifier = Modifier.fillMaxWidth().height(40.dp),
                onClick = onVolumeUp
            )
            Box(Modifier.width(24.dp).height(1.dp).background(Color.White.copy(alpha = 0.12f)))
            MoviesDockIconButton(
                icon = Icons.Filled.Remove,
                contentDescription = "System Volume Down",
                hoverBg = Color.White.copy(alpha = 0.12f),
                hoverTint = Color.White,
                modifier = Modifier.fillMaxWidth().height(40.dp),
                onClick = onVolumeDown
            )
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.07f)))
            Spacer(Modifier.height(4.dp))

            val backInteraction = remember { MutableInteractionSource() }
            val backHovered by backInteraction.collectIsHoveredAsState()
            Box(
                modifier = Modifier
                    .width(52.dp)
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .focusProperties { canFocus = false }
                    .background(if (backHovered) Color.White.copy(alpha = 0.12f) else Color.Transparent)
                    .clickable(interactionSource = backInteraction, indication = null, onClick = onBack),
                contentAlignment = Alignment.Center
            ) {
                val triTint = if (backHovered) Color.White else Color(0xFFD5D8E4)
                Canvas(modifier = Modifier.size(16.dp)) {
                    val w = size.width
                    val h = size.height
                    val path = Path().apply {
                        moveTo(w * 0.80f, h * 0.12f)
                        lineTo(w * 0.14f, h * 0.50f)
                        lineTo(w * 0.80f, h * 0.88f)
                        close()
                    }
                    drawPath(
                        path = path,
                        color = triTint,
                        style = Stroke(width = 1.9.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )
                }
            }

            if (canEnterPip) {
                MoviesDockIconButton(
                    icon = Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = "Picture-in-Picture",
                    hoverBg = NetflixRed.copy(alpha = 0.22f),
                    hoverTint = NetflixRed,
                    modifier = Modifier.width(52.dp).height(40.dp).clip(RoundedCornerShape(20.dp)),
                    onClick = onPip
                )
            }

            var exitArmed by remember(exitTooltipIsFullscreen) { mutableStateOf(false) }
            LaunchedEffect(exitArmed) {
                if (exitArmed) {
                    delay(3_000L)
                    exitArmed = false
                }
            }
            val exitBg by animateColorAsState(
                targetValue = if (exitArmed) NetflixRed else Color.Transparent,
                animationSpec = tween(160),
                label = "moviesExitArmBg"
            )
            MoviesDockIconButton(
                icon = if (exitTooltipIsFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Close,
                contentDescription = when {
                    exitTooltipIsFullscreen -> "Exit Video Fullscreen"
                    exitArmed -> "Press X again to close Nanami Movies"
                    else -> "Exit Nanami Movies"
                },
                hoverBg = if (exitArmed) NetflixRed else NetflixRed.copy(alpha = 0.26f),
                hoverTint = if (exitArmed) Color.White else Color(0xFFFF7A80),
                defaultTint = if (exitArmed) Color.White else Color(0xFFD5D8E4),
                modifier = Modifier
                    .width(52.dp)
                    .height(40.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(exitBg),
                onClick = {
                    if (exitTooltipIsFullscreen) {
                        onExit()
                    } else if (exitArmed) {
                        exitArmed = false
                        onExit()
                    } else {
                        exitArmed = true
                        DesktopToastBus.emit("Press X again to close the app")
                    }
                }
            )
        }
    }
}

@Composable
private fun MoviesDockIconButton(
    icon: ImageVector,
    contentDescription: String,
    hoverBg: Color,
    hoverTint: Color,
    defaultTint: Color = Color(0xFFD5D8E4),
    modifier: Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .focusProperties { canFocus = false }
            .background(if (hovered) hoverBg else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (hovered) hoverTint else defaultTint,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
internal fun MoviesFullscreenPhoneDockOverlay(
    visible: Boolean,
    brandIcon: ImageBitmap?,
    onVolumeUp: () -> Unit,
    onVolumeDown: () -> Unit,
    onBack: () -> Unit,
    onPip: () -> Unit,
    onExitFullscreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(initialOffsetX = { -it }) + fadeIn(),
        exit = slideOutHorizontally(targetOffsetX = { -it }) + fadeOut(),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .width(78.dp)
                .fillMaxHeight()
                .background(Color(0xD80A0A0E))
                .padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (brandIcon != null) {
                Image(
                    bitmap = brandIcon,
                    contentDescription = "Nanami Movies",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(34.dp)
                )
            }
            Spacer(Modifier.weight(1f))
            MoviesPhoneDockControls(
                canEnterPip = true,
                onVolumeUp = onVolumeUp,
                onVolumeDown = onVolumeDown,
                onBack = onBack,
                onPip = onPip,
                onExit = onExitFullscreen,
                exitTooltipIsFullscreen = true
            )
        }
    }
}

@Composable
internal fun MoviesTopBar(
    activeTab: MoviesDesktopTab,
    activeAccount: SimklAccount?,
    isLoggedIn: Boolean,
    savedAccounts: List<SimklAccount>,
    isRefreshing: Boolean = false,
    onRefreshClick: (() -> Unit)? = null,
    onBrandClick: () -> Unit,
    onSignInClick: () -> Unit,
    onSwitchAccount: (SimklAccount) -> Unit,
    onManageAccount: () -> Unit,
    onUseGuest: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .background(NetflixBlack)
            .focusGroup()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (activeTab == MoviesDesktopTab.HOME) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = NetflixRed, fontWeight = FontWeight.ExtraBold)) { append("nanami") }
                    withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)) { append("movies") }
                },
                fontSize = 19.sp,
                modifier = Modifier
                    .focusProperties { canFocus = false }
                    .clickable(onClick = onBrandClick)
            )
        } else {
            Text(
                text = activeTab.label,
                fontSize = 21.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (onRefreshClick != null) {
                Surface(
                    shape = CircleShape,
                    color = NetflixCardBg,
                    border = BorderStroke(1.dp, NetflixBorder),
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 16.dp, focusedScale = 1f)
                        .clickable(enabled = !isRefreshing, onClick = onRefreshClick)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                color = NetflixRed,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.Filled.Refresh,
                                contentDescription = "Refresh (F5)",
                                tint = Color(0xFFD5D8E4),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            if (activeTab != MoviesDesktopTab.ACCOUNT || isLoggedIn || savedAccounts.isNotEmpty()) {
                Box {
                    Surface(
                        shape = CircleShape,
                        color = NetflixCardBg,
                        border = BorderStroke(1.dp, if (isLoggedIn) NetflixRed else NetflixBorder),
                        modifier = Modifier
                            .clip(CircleShape)
                            .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1f)
                            .clickable {
                                if (!isLoggedIn && savedAccounts.isEmpty()) onSignInClick()
                                else menuExpanded = true
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (activeAccount?.avatarUrl != null && isLoggedIn) {
                                CrossfadeArtwork(
                                    model = activeAccount.avatarUrl,
                                    contentDescription = activeAccount.label,
                                    modifier = Modifier.size(20.dp).clip(CircleShape)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.AccountCircle,
                                    contentDescription = null,
                                    tint = NetflixRed,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = if (isLoggedIn) {
                                    activeAccount?.username ?: activeAccount?.label?.removePrefix("@") ?: "SIMKL"
                                } else if (savedAccounts.isNotEmpty()) "Guest" else "Sign In",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (isLoggedIn || savedAccounts.isNotEmpty()) {
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = NetflixTextMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.background(NetflixSurface).widthIn(min = 215.dp)
                    ) {
                        savedAccounts.forEach { acc ->
                            val isActive = isLoggedIn && activeAccount?.id == acc.id
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isActive) "${acc.label} (Active)" else acc.label,
                                        color = if (isActive) NetflixRed else Color.White,
                                        fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Medium,
                                        fontSize = 13.sp
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    if (!isActive) onSwitchAccount(acc)
                                }
                            )
                        }
                        HorizontalDivider(color = NetflixBorder)
                        DropdownMenuItem(
                            text = { Text("Add SIMKL Account", color = NetflixMatchGreen, fontSize = 13.sp, fontWeight = FontWeight.Bold) },
                            onClick = {
                                menuExpanded = false
                                onSignInClick()
                            }
                        )
                        if (isLoggedIn) {
                            DropdownMenuItem(
                                text = { Text("Switch to Guest Mode", color = NetflixTextMuted, fontSize = 13.sp) },
                                onClick = {
                                    menuExpanded = false
                                    onUseGuest()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun MoviesDeviceVolumeHud(
    volume: MoviesDeviceVolumeState,
    onSetPercent: (Int) -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fillFrac = if (volume.muted) 0f else (volume.percent / 100f).coerceIn(0f, 1f)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color(0xEC121218),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
        shadowElevation = 20.dp,
        modifier = modifier.width(52.dp)
    ) {
        Column(
            modifier = Modifier.padding(vertical = 12.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Text(
                text = if (volume.muted) "0%" else "${volume.percent}%",
                color = if (volume.muted) NetflixTextMuted else Color.White,
                fontSize = 11.sp,
                fontWeight = FontWeight.ExtraBold,
                maxLines = 1
            )
            Box(
                modifier = Modifier
                    .width(28.dp)
                    .height(132.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .pointerInput(Unit) {
                        detectTapGestures { offset ->
                            val frac = (1f - (offset.y / size.height.toFloat())).coerceIn(0f, 1f)
                            onSetPercent((frac * 100f).roundToInt())
                        }
                    }
                    .pointerInput(Unit) {
                        detectVerticalDragGestures { change, _ ->
                            change.consume()
                            val frac = (1f - (change.position.y / size.height.toFloat())).coerceIn(0f, 1f)
                            onSetPercent((frac * 100f).roundToInt())
                        }
                    },
                contentAlignment = Alignment.BottomCenter
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fillMaxHeight(fillFrac)
                        .background(NetflixRed)
                )
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 16.dp, focusedScale = 1.04f)
                    .background(if (volume.muted) NetflixRed.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onToggleMute),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (volume.muted || volume.percent == 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Toggle Device Mute",
                    tint = if (volume.muted) NetflixRed else Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}

/**
 * Netflix TV-inspired Top Navigation Bar for Theater Mode (Desktop + TV remote navigation).
 * Moves all tabs AND Desktop simulated controls (Vol -/+, Back, PiP, Exit) cleanly to the top bar,
 * plus adds a live focusable "Now Playing" pill whenever a miniplayer session is active.
 */
@Composable
internal fun MoviesTheaterTopBar(
    activeTab: MoviesDesktopTab,
    isSubScreen: Boolean,
    onSelectTab: (MoviesDesktopTab) -> Unit,
    activeDownloadCount: Int,
    nowPlayingLabel: String?,
    nowPlayingPaused: Boolean,
    onExpandNowPlaying: () -> Unit,
    activeAccount: SimklAccount?,
    isLoggedIn: Boolean,
    savedAccounts: List<SimklAccount>,
    isRefreshing: Boolean = false,
    onRefreshClick: (() -> Unit)? = null,
    onSignInClick: () -> Unit,
    onSwitchAccount: (SimklAccount) -> Unit,
    onUseGuest: () -> Unit,
    canEnterPip: Boolean,
    onSystemVolumeUp: () -> Unit,
    onSystemVolumeDown: () -> Unit,
    onBackClick: () -> Unit,
    onHomeClick: () -> Unit,
    onPipClick: () -> Unit,
    onExitClick: () -> Unit,
    brandIcon: ImageBitmap?,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var exitArmed by remember { mutableStateOf(false) }
    LaunchedEffect(exitArmed) {
        if (exitArmed) {
            delay(3_000L)
            exitArmed = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    0f to Color(0xFF120E12),
                    1f to NetflixBlack
                )
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (isSubScreen) 58.dp else 66.dp)
                .focusGroup()
                .padding(horizontal = 22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier
                    .clip(RoundedCornerShape(10.dp))
                    .nanamiFocusHighlight(NetflixRed, cornerRadius = 10.dp, focusedScale = 1.04f)
                    .clickable(onClick = onHomeClick)
                    .padding(horizontal = 6.dp, vertical = 4.dp)
            ) {
                if (brandIcon != null) {
                    Image(
                        bitmap = brandIcon,
                        contentDescription = "Nanami Movies",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Text(
                    text = buildAnnotatedString {
                        withStyle(SpanStyle(color = NetflixRed, fontWeight = FontWeight.ExtraBold)) { append("nanami") }
                        withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)) { append("movies") }
                    },
                    fontSize = 17.sp,
                    maxLines = 1
                )
            }

            if (isSubScreen) {
                MoviesTheaterTopActionPill(
                    label = "Back",
                    accentColor = NetflixRed,
                    onClick = onBackClick,
                    leadingIcon = { MoviesTheaterBackTriangleIcon(tint = Color.White) }
                )
                MoviesTheaterTopActionPill(
                    label = "Home",
                    accentColor = NetflixRed,
                    onClick = onHomeClick,
                    leadingIcon = { Icon(Icons.Filled.Home, contentDescription = null, tint = Color(0xFFDCE0EC), modifier = Modifier.size(16.dp)) }
                )
            } else {
                Row(
                    modifier = Modifier.focusGroup(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    MoviesDesktopTab.entries.forEach { tab ->
                        val selected = tab == activeTab
                        val pillBg by animateColorAsState(
                            targetValue = if (selected) NetflixRed.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.04f),
                            animationSpec = tween(180),
                            label = "movies_theater_tab_bg"
                        )
                        val contentTint by animateColorAsState(
                            targetValue = if (selected) NetflixRed else Color(0xFFE0E3EC),
                            animationSpec = tween(180),
                            label = "movies_theater_tab_tint"
                        )
                        val badge = if (tab == MoviesDesktopTab.LIST) activeDownloadCount else 0

                        Surface(
                            shape = RoundedCornerShape(999.dp),
                            color = pillBg,
                            border = BorderStroke(1.dp, if (selected) NetflixRed.copy(alpha = 0.78f) else Color.White.copy(alpha = 0.07f)),
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1.05f)
                                .clickable { onSelectTab(tab) }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp)
                            ) {
                                Icon(
                                    imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                    contentDescription = tab.label,
                                    tint = contentTint,
                                    modifier = Modifier.size(18.dp)
                                )
                                Text(
                                    text = tab.label,
                                    color = if (selected) Color.White else Color(0xFFD5D8E4),
                                    fontSize = 13.sp,
                                    fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.SemiBold,
                                    maxLines = 1
                                )
                                if (badge > 0) {
                                    Surface(shape = CircleShape, color = NetflixRed) {
                                        Text(
                                            text = if (badge > 99) "99+" else badge.toString(),
                                            color = Color.White,
                                            fontSize = 9.5.sp,
                                            fontWeight = FontWeight.Black,
                                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = !nowPlayingLabel.isNullOrBlank(),
                enter = fadeIn(tween(180)) + slideInHorizontally(tween(200)) { -it / 3 },
                exit = fadeOut(tween(140)) + slideOutHorizontally(tween(160)) { -it / 3 }
            ) {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = NetflixRed.copy(alpha = 0.18f),
                    border = BorderStroke(1.2.dp, NetflixRed.copy(alpha = 0.85f)),
                    modifier = Modifier
                        .widthIn(max = 240.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1.05f)
                        .clickable(onClick = onExpandNowPlaying)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (nowPlayingPaused) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription = "Open Now Playing",
                            tint = NetflixRed,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = nowPlayingLabel.orEmpty(),
                            color = Color.White,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.ExtraBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            Spacer(Modifier.weight(1f))

            Row(
                modifier = Modifier.focusGroup(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (!isSubScreen && onRefreshClick != null) {
                    MoviesTheaterTopIconButton(
                        contentDescription = "Refresh",
                        accentColor = NetflixRed,
                        enabled = !isRefreshing,
                        onClick = onRefreshClick
                    ) {
                        if (isRefreshing) {
                            CircularProgressIndicator(color = NetflixRed, strokeWidth = 2.dp, modifier = Modifier.size(15.dp))
                        } else {
                            Icon(Icons.Filled.Refresh, contentDescription = "Refresh", tint = Color(0xFFDCE0EC), modifier = Modifier.size(17.dp))
                        }
                    }
                }

                if (!isSubScreen && (activeTab != MoviesDesktopTab.ACCOUNT || isLoggedIn || savedAccounts.isNotEmpty())) {
                    Box {
                        Surface(
                            shape = CircleShape,
                            color = NetflixCardBg,
                            border = BorderStroke(1.dp, if (isLoggedIn) NetflixRed.copy(alpha = 0.8f) else NetflixBorder),
                            modifier = Modifier
                                .clip(CircleShape)
                                .nanamiFocusHighlight(NetflixRed, cornerRadius = 999.dp, focusedScale = 1.04f)
                                .clickable {
                                    if (!isLoggedIn && savedAccounts.isEmpty()) onSignInClick()
                                    else menuExpanded = true
                                }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (activeAccount?.avatarUrl != null && isLoggedIn) {
                                    CrossfadeArtwork(
                                        model = activeAccount.avatarUrl,
                                        contentDescription = activeAccount.label,
                                        modifier = Modifier.size(19.dp).clip(CircleShape)
                                    )
                                } else {
                                    Icon(Icons.Filled.AccountCircle, contentDescription = null, tint = NetflixRed, modifier = Modifier.size(18.dp))
                                }
                                Text(
                                    text = if (isLoggedIn) {
                                        activeAccount?.username ?: activeAccount?.label?.removePrefix("@") ?: "SIMKL"
                                    } else if (savedAccounts.isNotEmpty()) "Guest" else "Sign In",
                                    color = Color.White,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 1
                                )
                            }
                        }

                        DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            modifier = Modifier.background(NetflixSurface).widthIn(min = 215.dp)
                        ) {
                            savedAccounts.forEach { acc ->
                                val isActive = isLoggedIn && activeAccount?.id == acc.id
                                DropdownMenuItem(
                                    text = {
                                        Text(
                                            text = if (isActive) "${acc.label} (Active)" else acc.label,
                                            color = if (isActive) NetflixRed else Color.White,
                                            fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Medium,
                                            fontSize = 13.sp
                                        )
                                    },
                                    onClick = {
                                        menuExpanded = false
                                        if (!isActive) onSwitchAccount(acc)
                                    }
                                )
                            }
                            HorizontalDivider(color = NetflixBorder)
                            DropdownMenuItem(
                                text = { Text("Add SIMKL Account", color = NetflixMatchGreen, fontSize = 13.sp, fontWeight = FontWeight.Bold) },
                                onClick = {
                                    menuExpanded = false
                                    onSignInClick()
                                }
                            )
                            if (isLoggedIn) {
                                DropdownMenuItem(
                                    text = { Text("Switch to Guest Mode", color = NetflixTextMuted, fontSize = 13.sp) },
                                    onClick = {
                                        menuExpanded = false
                                        onUseGuest()
                                    }
                                )
                            }
                        }
                    }
                }

                Box(modifier = Modifier.width(1.dp).height(22.dp).background(Color.White.copy(alpha = 0.14f)))

                MoviesTheaterTopIconButton(
                    contentDescription = "Volume Down",
                    accentColor = NetflixRed,
                    onClick = onSystemVolumeDown
                ) {
                    Icon(Icons.Filled.Remove, contentDescription = "Volume Down", tint = Color(0xFFDCE0EC), modifier = Modifier.size(16.dp))
                }
                MoviesTheaterTopIconButton(
                    contentDescription = "Volume Up",
                    accentColor = NetflixRed,
                    onClick = onSystemVolumeUp
                ) {
                    Icon(Icons.Filled.Add, contentDescription = "Volume Up", tint = Color(0xFFDCE0EC), modifier = Modifier.size(16.dp))
                }
                if (!isSubScreen) {
                    MoviesTheaterTopIconButton(
                        contentDescription = "Back",
                        accentColor = NetflixRed,
                        onClick = onBackClick
                    ) {
                        MoviesTheaterBackTriangleIcon(tint = Color(0xFFDCE0EC))
                    }
                }
                if (canEnterPip) {
                    MoviesTheaterTopIconButton(
                        contentDescription = "Picture in Picture",
                        accentColor = NetflixMatchGreen,
                        onClick = onPipClick
                    ) {
                        Icon(Icons.Filled.PictureInPictureAlt, contentDescription = "Picture in Picture", tint = NetflixMatchGreen, modifier = Modifier.size(16.dp))
                    }
                }
                MoviesTheaterTopIconButton(
                    contentDescription = if (exitArmed) "Press X again to close" else "Close App",
                    accentColor = if (exitArmed) Color(0xFFFF6B6B) else NetflixRed,
                    highlighted = exitArmed,
                    onClick = {
                        if (exitArmed) {
                            exitArmed = false
                            onExitClick()
                        } else {
                            exitArmed = true
                            DesktopToastBus.emit("Press X again to close the app")
                        }
                    }
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Close App",
                        tint = if (exitArmed) Color(0xFFFF6B6B) else Color(0xFFDCE0EC),
                        modifier = Modifier.size(16.dp)
                    )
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
                        1f to Color.Transparent
                    )
                )
        )
    }
}

@Composable
private fun MoviesTheaterTopActionPill(
    label: String,
    accentColor: Color,
    onClick: () -> Unit,
    leadingIcon: @Composable () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .nanamiFocusHighlight(accentColor, cornerRadius = 999.dp, focusedScale = 1.05f)
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 13.dp, vertical = 7.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp)
        ) {
            leadingIcon()
            Text(label, color = Color.White, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
private fun MoviesTheaterTopIconButton(
    contentDescription: String,
    accentColor: Color,
    enabled: Boolean = true,
    highlighted: Boolean = false,
    onClick: () -> Unit,
    icon: @Composable () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = if (highlighted) accentColor.copy(alpha = 0.24f) else Color.White.copy(alpha = 0.06f),
        border = BorderStroke(1.dp, if (highlighted) accentColor else Color.White.copy(alpha = 0.10f)),
        modifier = Modifier
            .size(34.dp)
            .clip(CircleShape)
            .nanamiFocusHighlight(accentColor, cornerRadius = 17.dp, focusedScale = 1.06f)
            .clickable(enabled = enabled, onClick = onClick)
    ) {
        Box(contentAlignment = Alignment.Center) {
            icon()
        }
    }
}

@Composable
private fun MoviesTheaterBackTriangleIcon(tint: Color) {
    Canvas(modifier = Modifier.size(13.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.78f, h * 0.14f)
            lineTo(w * 0.18f, h * 0.50f)
            lineTo(w * 0.78f, h * 0.86f)
            close()
        }
        drawPath(
            path = path,
            color = tint,
            style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}
