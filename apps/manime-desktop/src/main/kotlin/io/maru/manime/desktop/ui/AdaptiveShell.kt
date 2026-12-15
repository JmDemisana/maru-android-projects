package io.maru.manime.desktop.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.manime.*
import io.maru.manime.desktop.engine.SavedAniListAccount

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
 * Reusable Widescreen Adaptive NavigationRail modeled 1:1 on the Nanami Anime Tauri app
 * and ready to power Desktop, Tablets, and Android TV.
 *
 * When [showDesktopPhoneDock] is true (Desktop), renders the bottom Phone-Simulated Sidebar Dock
 * with Hardware Volume Rocker (+ / -) and Android 3-button Nav Stack (Back / PiP / Exit),
 * plus [phoneFocusMode] which hides tab icons while focused on Details or Watch screens.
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
            .background(CrunchyRailBg)
            .padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // Brand icon button (Chibi Nami)
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(12.dp))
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

        // Main Navigation Tabs (hidden in phone-focus mode on Details/Watch just like Tauri!)
        if (!phoneFocusMode) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MainTab.entries.forEach { tab ->
                    val selected = tab == activeTab
                    RailTabItem(
                        tab = tab,
                        selected = selected,
                        badgeCount = if (tab == MainTab.LISTS) activeDownloadCount else 0,
                        onClick = { onSelectTab(tab) }
                    )
                }
            }
        }

        Spacer(Modifier.weight(1f))

        // Desktop-Only Phone-Simulated Sidebar Dock (Volume Rocker + Android 3-Button Nav Stack)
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
            .background(Color.White.copy(alpha = 0.06f))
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
    val pillBg = when {
        selected -> CrunchyOrange.copy(alpha = 0.16f)
        hovered -> Color.White.copy(alpha = 0.08f)
        else -> Color.Transparent
    }
    val tint = when {
        selected -> CrunchyOrange
        hovered -> Color.White
        else -> Color(0xFFD5D7DF)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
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
                modifier = Modifier.size(22.dp)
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
        // Hardware System Volume Rocker (+ / -)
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
            Box(
                modifier = Modifier
                    .width(24.dp)
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.12f))
            )
            PhoneDockIconButton(
                icon = Icons.Filled.Remove,
                contentDescription = "System Volume Down",
                hoverBg = Color.White.copy(alpha = 0.12f),
                hoverTint = Color.White,
                modifier = Modifier.fillMaxWidth().height(40.dp),
                onClick = onVolumeDown
            )
        }

        // Divider + Android 3-button Nav Stack (Back / PiP / Exit)
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(1.dp)
                    .background(Color.White.copy(alpha = 0.07f))
            )
            Spacer(Modifier.height(4.dp))

            PhoneDockIconButton(
                icon = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "Back (Esc)",
                hoverBg = Color.White.copy(alpha = 0.12f),
                hoverTint = Color.White,
                modifier = Modifier.width(52.dp).height(40.dp).clip(RoundedCornerShape(20.dp)),
                onClick = onBack
            )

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

            PhoneDockIconButton(
                icon = if (exitTooltipIsFullscreen) Icons.Filled.FullscreenExit else Icons.Filled.Close,
                contentDescription = if (exitTooltipIsFullscreen) "Exit Fullscreen" else "Exit Nanami Anime",
                hoverBg = MaruDanger.copy(alpha = 0.20f),
                hoverTint = Color(0xFFFF7B7B),
                modifier = Modifier.width(52.dp).height(40.dp).clip(RoundedCornerShape(20.dp)),
                onClick = onExit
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
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    Box(
        modifier = modifier
            .background(if (hovered) hoverBg else Color.Transparent)
            .clickable(interactionSource = interaction, indication = null, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (hovered) hoverTint else Color(0xFFD5D8E4),
            modifier = Modifier.size(20.dp)
        )
    }
}

/**
 * Translucent 78dp left rail overlay shown in Fullscreen Theater mode when mouse controls are visible.
 */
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
        enter = fadeIn(),
        exit = fadeOut(),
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
                Image(
                    bitmap = brandIcon,
                    contentDescription = "Nanami Anime",
                    modifier = Modifier.size(34.dp)
                )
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

@Composable
fun NanamiTopBar(
    activeTab: MainTab,
    activeAccount: SavedAniListAccount?,
    accounts: List<SavedAniListAccount>,
    onBrandClick: () -> Unit,
    onSignInClick: () -> Unit,
    onSwitchAccount: (Int) -> Unit,
    onManageAccount: () -> Unit,
    onUseGuest: () -> Unit
) {
    var menuExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(60.dp)
            .background(CrunchyBgBlack)
            .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        if (activeTab == MainTab.HOME) {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(color = CrunchyOrange, fontWeight = FontWeight.Black)) { append("nanami") }
                    withStyle(SpanStyle(color = Color.White, fontWeight = FontWeight.Bold)) { append("anime") }
                },
                fontSize = 20.sp,
                modifier = Modifier.clickable(onClick = onBrandClick)
            )
        } else {
            Text(
                text = when (activeTab) {
                    MainTab.LISTS -> "My Lists & Downloads"
                    MainTab.SEARCH -> "Search & Browse"
                    MainTab.SOCIAL -> "AniList Social"
                    MainTab.ACCOUNT -> "Account & Settings"
                    else -> "Nanami Anime"
                },
                fontSize = 21.sp,
                fontWeight = FontWeight.ExtraBold,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Box {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = CrunchyCardBg,
                border = BorderStroke(
                    1.dp,
                    if (activeAccount != null) CrunchyOrange.copy(alpha = 0.85f) else Color.White.copy(alpha = 0.10f)
                ),
                modifier = Modifier.clickable {
                    if (activeAccount == null && accounts.isEmpty()) onSignInClick()
                    else menuExpanded = true
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 11.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    if (activeAccount?.avatarUrl != null) {
                        CrossfadeImage(
                            model = activeAccount.avatarUrl,
                            contentDescription = activeAccount.username,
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
                        text = activeAccount?.username ?: "Sign In",
                        color = Color.White,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold
                    )
                    if (activeAccount != null || accounts.isNotEmpty()) {
                        Icon(
                            imageVector = Icons.Filled.ArrowDropDown,
                            contentDescription = null,
                            tint = MaruTextMuted,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }

            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier = Modifier.background(CrunchySurface).widthIn(min = 210.dp)
            ) {
                accounts.forEach { acc ->
                    val isActive = acc.userId == activeAccount?.userId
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
                            onSwitchAccount(acc.userId)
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
                if (activeAccount != null) {
                    DropdownMenuItem(
                        text = { Text("Switch to Guest Mode", color = MaruTextMuted, fontSize = 13.sp) },
                        onClick = {
                            menuExpanded = false
                            onUseGuest()
                        }
                    )
                }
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
