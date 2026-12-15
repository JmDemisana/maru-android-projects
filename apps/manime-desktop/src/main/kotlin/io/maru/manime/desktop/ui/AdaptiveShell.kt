package io.maru.manime.desktop.ui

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
import io.maru.manime.*
import io.maru.manime.desktop.engine.DeviceVolumeState
import io.maru.manime.tv.nanamiFocusHighlight
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

enum class MainTab(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    HOME("Home", Icons.Filled.Home, Icons.Outlined.Home),
    LISTS("My Lists", Icons.Filled.Bookmark, Icons.Outlined.BookmarkBorder),
    SEARCH("Search", Icons.Filled.Search, Icons.Outlined.Search),
    SOCIAL("Social", Icons.Filled.Forum, Icons.Outlined.Forum),
    ACCOUNT("Account", Icons.Filled.Person, Icons.Outlined.PersonOutline)
}

/**
 * Exact 1:1 Android Tablet/TV Material 3 NavigationRail (#0D0E12) combined with the
 * Desktop-only Phone-Simulated Sidebar Dock (Hardware Volume Rocker + Android 3-button Nav Stack).
 * Reusable across Desktop (showDesktopPhoneDock = true) and Android Tablets / TV (false).
 */
@Composable
fun NanamiAdaptiveNavigationRail(
    activeTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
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
            .background(Color(0xFF0D0E12))
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Chibi Nami Brand Icon Button
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
                .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 12.dp)
                .clickable(onClick = onBrandClick),
            contentAlignment = Alignment.Center
        ) {
            if (brandIcon != null) {
                Image(
                    bitmap = brandIcon,
                    contentDescription = "Nanami Anime",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.size(38.dp)
                )
            } else {
                Surface(
                    shape = CircleShape,
                    color = CrunchyOrange.copy(alpha = 0.18f),
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text("N", color = CrunchyOrange, fontWeight = FontWeight.Black, fontSize = 18.sp)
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
                MainTab.entries.forEach { tab ->
                    RailTabItem(
                        tab = tab,
                        selected = tab == activeTab,
                        badgeCount = if (tab == MainTab.LISTS) activeDownloadCount else 0,
                        onClick = { onSelectTab(tab) }
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))

        if (showDesktopPhoneDock) {
            DesktopPhoneDockControls(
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
            .background(Color(0xFF1A1B20))
    )
}

@Composable
private fun RailTabItem(
    tab: MainTab,
    selected: Boolean,
    badgeCount: Int,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pillBg by animateColorAsState(
        targetValue = when {
            selected -> CrunchyOrange.copy(alpha = 0.15f)
            hovered -> Color.White.copy(alpha = 0.08f)
            else -> Color.Transparent
        },
        animationSpec = tween(160),
        label = "rail_pill_bg"
    )
    val tint by animateColorAsState(
        targetValue = when {
            selected -> CrunchyOrange
            hovered -> Color.White
            else -> Color(0xFFD5D7DF)
        },
        animationSpec = tween(160),
        label = "rail_tint"
    )
    val iconScale by animateFloatAsState(
        targetValue = if (selected || hovered) 1.07f else 1f,
        animationSpec = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMedium),
        label = "rail_scale"
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 12.dp)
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
                    color = CrunchyOrange,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .offset(x = (-3).dp, y = 1.dp)
                        .defaultMinSize(minWidth = 16.dp, minHeight = 16.dp)
                ) {
                    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(horizontal = 4.dp)) {
                        Text(
                            text = if (badgeCount > 99) "99+" else badgeCount.toString(),
                            color = Color.Black,
                            fontSize = 9.5.sp,
                            fontWeight = FontWeight.Black
                        )
                    }
                }
            }
        }
        Text(
            text = tab.label,
            color = if (selected) CrunchyOrange else Color(0xFFD5D7DF),
            fontSize = 11.sp,
            fontWeight = if (selected) FontWeight.ExtraBold else FontWeight.Medium,
            maxLines = 1
        )
    }
}

@Composable
fun DesktopPhoneDockControls(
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
            PhoneDockIconButton(
                icon = Icons.Filled.Add,
                contentDescription = "System Volume Up",
                hoverBg = Color.White.copy(alpha = 0.12f),
                hoverTint = Color.White,
                modifier = Modifier.fillMaxWidth().height(40.dp),
                onClick = onVolumeUp
            )
            Box(Modifier.width(24.dp).height(1.dp).background(Color.White.copy(alpha = 0.12f)))
            PhoneDockIconButton(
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

            // Authentic Android Hollow Left-Pointing Back Triangle (◁) matching Tauri Phone Dock!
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
                PhoneDockIconButton(
                    icon = Icons.Outlined.RadioButtonUnchecked,
                    contentDescription = "Picture-in-Picture",
                    hoverBg = CrunchyOrange.copy(alpha = 0.18f),
                    hoverTint = CrunchyOrange,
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
                targetValue = if (exitArmed) MaruDanger else Color.Transparent,
                animationSpec = tween(160),
                label = "exitArmBg"
            )
            PhoneDockIconButton(
                icon = if (exitTooltipIsFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Close,
                contentDescription = when {
                    exitTooltipIsFullscreen -> "Exit Video Fullscreen"
                    exitArmed -> "Press X again to close Nanami Anime"
                    else -> "Exit Nanami Anime"
                },
                hoverBg = if (exitArmed) MaruDanger else MaruDanger.copy(alpha = 0.20f),
                hoverTint = if (exitArmed) Color.White else Color(0xFFFF7B7B),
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
private fun PhoneDockIconButton(
    icon: ImageVector,
    contentDescription: String,
    hoverBg: Color,
    hoverTint: Color,
    defaultTint: Color = Color(0xFFD5D8E4),
    modifier: Modifier = Modifier,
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
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
fun FullscreenPhoneDockOverlay(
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
        enter = slideInHorizontally(tween(220)) { -it } + fadeIn(tween(180)),
        exit = slideOutHorizontally(tween(200)) { -it } + fadeOut(tween(150)),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier
                .width(78.dp)
                .fillMaxHeight()
                .background(Color(0xD20C0D12))
                .border(BorderStroke(1.dp, Color.White.copy(alpha = 0.08f)))
                .padding(vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            if (brandIcon != null) {
                Image(bitmap = brandIcon, contentDescription = "Nanami Anime", modifier = Modifier.size(34.dp))
            }
            Spacer(Modifier.weight(1f))
            DesktopPhoneDockControls(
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

/**
 * Exact Android TopAppBar: pure OLED #000000, zero bottom border, nanami|anime lockup on Home.
 */
@Composable
fun NanamiTopBar(
    activeTab: MainTab,
    activeUsername: String,
    activeAvatarUrl: String?,
    isLoggedIn: Boolean,
    savedAccounts: List<SavedAniListAccount>,
    isRefreshing: Boolean = false,
    onRefreshClick: (() -> Unit)? = null,
    onBrandClick: () -> Unit,
    onSignInClick: () -> Unit,
    onSwitchAccount: (SavedAniListAccount) -> Unit,
    onManageAccount: () -> Unit,
    onUseGuest: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .background(CrunchyBgBlack)
            .focusGroup()
            .padding(horizontal = 20.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (activeTab == MainTab.HOME) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = CrunchyOrange, fontWeight = FontWeight.ExtraBold)) { append("nanami") }
                    withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)) { append("anime") }
                },
                fontSize = 19.sp,
                modifier = Modifier
                    .focusProperties { canFocus = false }
                    .clickable(onClick = onBrandClick)
            )
        } else {
            Text(
                text = when (activeTab) {
                    MainTab.LISTS -> "My Lists"
                    MainTab.SEARCH -> "Search"
                    MainTab.SOCIAL -> "Social"
                    MainTab.ACCOUNT -> "Account"
                    else -> "Nanami Anime"
                },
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
                    color = CrunchyCardBg,
                    border = BorderStroke(1.dp, CrunchyBorder),
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 16.dp, focusedScale = 1f)
                        .clickable(enabled = !isRefreshing, onClick = onRefreshClick)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        if (isRefreshing) {
                            CircularProgressIndicator(
                                color = CrunchyOrange,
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

            if (activeTab != MainTab.ACCOUNT || isLoggedIn || savedAccounts.isNotEmpty()) {
                Box {
                    Surface(
                        shape = CircleShape,
                        color = CrunchyCardBg,
                        border = BorderStroke(1.dp, if (isLoggedIn) CrunchyOrange else CrunchyBorder),
                        modifier = Modifier
                            .clip(CircleShape)
                            .nanamiFocusHighlight(CrunchyOrange, cornerRadius = 999.dp, focusedScale = 1f)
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
                            if (!activeAvatarUrl.isNullOrBlank()) {
                                CrossfadeImage(
                                    model = activeAvatarUrl,
                                    contentDescription = activeUsername,
                                    modifier = Modifier.size(20.dp).clip(CircleShape)
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.AccountCircle,
                                    contentDescription = null,
                                    tint = CrunchyOrange,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                            Text(
                                text = if (isLoggedIn && activeUsername.isNotBlank()) activeUsername else "Sign In",
                                color = Color.White,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
                            )
                            if (isLoggedIn || savedAccounts.isNotEmpty()) {
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = null, tint = MaruTextMuted, modifier = Modifier.size(16.dp))
                            }
                        }
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        modifier = Modifier.background(CrunchySurface).widthIn(min = 215.dp)
                    ) {
                        savedAccounts.forEach { acc ->
                            val isActive = isLoggedIn && acc.username.equals(activeUsername, ignoreCase = true)
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text = if (isActive) "${acc.username} (Active)" else acc.username,
                                        color = if (isActive) CrunchyOrange else Color.White,
                                        fontWeight = if (isActive) FontWeight.ExtraBold else FontWeight.Medium,
                                        fontSize = 13.sp
                                    )
                                },
                                onClick = {
                                    menuExpanded = false
                                    onSwitchAccount(acc)
                                }
                            )
                        }
                        HorizontalDivider(color = CrunchyBorder)
                        DropdownMenuItem(
                            text = { Text("Add AniList Account", color = CrunchyTeal, fontSize = 13.sp, fontWeight = FontWeight.Bold) },
                            onClick = {
                                menuExpanded = false
                                onSignInClick()
                            }
                        )
                        if (isLoggedIn) {
                            DropdownMenuItem(
                                text = { Text("Switch to Guest Mode", color = MaruTextMuted, fontSize = 13.sp) },
                                onClick = {
                                    menuExpanded = false
                                    onUseGuest()
                                }
                            )
                        }
                        if (activeTab != MainTab.ACCOUNT) {
                            DropdownMenuItem(
                                text = { Text("Account & Settings", color = Color.White, fontSize = 13.sp) },
                                onClick = {
                                    menuExpanded = false
                                    onManageAccount()
                                }
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Sleek Android-style floating vertical Device Volume HUD that appears beside the sidebar
 * hardware + / - rocker whenever Windows master volume changes (zero internal player volume!).
 */
@Composable
fun DeviceVolumeHud(
    volume: DeviceVolumeState,
    accentColor: Color = CrunchyOrange,
    onSetPercent: (Int) -> Unit,
    onToggleMute: () -> Unit,
    modifier: Modifier = Modifier
) {
    val fillFrac = if (volume.muted) 0f else (volume.percent / 100f).coerceIn(0f, 1f)
    Surface(
        shape = RoundedCornerShape(24.dp),
        color = Color(0xEC12141B),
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
                color = if (volume.muted) MaruTextMuted else Color.White,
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
                        .background(accentColor)
                )
            }

            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .background(if (volume.muted) accentColor.copy(alpha = 0.22f) else Color.White.copy(alpha = 0.08f))
                    .clickable(onClick = onToggleMute),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (volume.muted || volume.percent == 0) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "Toggle Device Mute",
                    tint = if (volume.muted) accentColor else Color.White,
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    }
}
