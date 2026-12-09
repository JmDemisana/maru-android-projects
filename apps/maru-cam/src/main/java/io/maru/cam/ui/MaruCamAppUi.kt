package io.maru.cam.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.maru.cam.data.CameraSettings
import io.maru.cam.recorder.RecordedClip
import io.maru.cam.service.CameraController
import io.maru.cam.service.ConnectionState
import io.maru.cam.service.MonitorUiState
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class CamTab(val label: String, val icon: ImageVector) {
    FEED("Feed", Icons.Outlined.Videocam),
    RECORDINGS("Recordings", Icons.Outlined.VideoLibrary)
}

@Composable
fun MaruCamAppUi(controller: CameraController) {
    val uiState by controller.uiState.collectAsState()
    val settings by controller.settings.collectAsState()
    val latestBitmap by controller.latestBitmap.collectAsState()

    var selectedTab by remember { mutableStateOf(CamTab.FEED) }
    var playingClipId by remember { mutableStateOf<String?>(null) }
    val snackbarHost = remember { SnackbarHostState() }

    LaunchedEffect(uiState.toastMessage) {
        val msg = uiState.toastMessage
        if (msg != null) {
            snackbarHost.showSnackbar(msg)
            controller.clearToast()
        }
    }

    val playingClip = remember(playingClipId, uiState.clips) {
        playingClipId?.let { id -> uiState.clips.firstOrNull { it.id == id } }
    }
    if (playingClip != null) {
        ClipPlayerDialog(
            clip = playingClip,
            onDismiss = { playingClipId = null },
            onToggleProtect = { controller.toggleProtectClip(playingClip.id) },
            onExportGallery = { controller.exportClipToGallery(playingClip) },
            onDelete = { controller.deleteClip(playingClip.id) }
        )
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    0f to CamColors.PageTop,
                    0.55f to CamColors.PageMid,
                    1f to CamColors.PageBottom
                )
            )
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(snackbarHost) }
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .navigationBarsPadding()
            ) {
                // 3dp Maru Study top sapphire accent bar
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(CamColors.PanelDeep)
                        .statusBarsPadding()
                ) {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .background(CamColors.Accent)
                    )
                }

                // MaruTopBar (matches Maru Study MainActivity.kt)
                MaruCamTopBar(uiState = uiState)

                // Maru Study RibbonBar (Feed & Recordings only, zero sidebar, zero mobile controls)
                MaruCamRibbonBar(
                    selected = selectedTab,
                    clipCount = uiState.clips.size,
                    onSelect = { selectedTab = it }
                )

                // Responsive body for both phones & Huawei MatePad tablets
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                ) {
                    val isWideScreen = maxWidth >= 680.dp
                    when (selectedTab) {
                        CamTab.FEED -> FeedTabScreen(
                            uiState = uiState,
                            latestBitmap = latestBitmap
                        )
                        CamTab.RECORDINGS -> RecordingsTabScreen(
                            isWideScreen = isWideScreen,
                            uiState = uiState,
                            settings = settings,
                            onOpenClip = { playingClipId = it.id }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MaruCamTopBar(uiState: MonitorUiState) {
    val subtitle = when {
        uiState.privacyMode -> "Privacy Mode active · paused by PC"
        uiState.connectionState == ConnectionState.STREAMING -> {
            val fpsText = "${String.format(Locale.US, "%.0f", uiState.fps)} FPS"
            val batText = uiState.batteryPercent?.let { " · $it%" } ?: ""
            "${uiState.cameraIp} · $fpsText$batText"
        }
        else -> uiState.statusMessage
    }

    val (tagText, tagColor, tagBorder) = when {
        uiState.privacyMode -> Triple("PRIVACY OFF", CamColors.TextFaint, CamColors.BorderSoft)
        uiState.isRecording -> Triple(
            "REC ${formatDuration(uiState.recordingDurationSec * 1000L)}",
            CamColors.Danger,
            CamColors.DangerBorder
        )
        uiState.connectionState == ConnectionState.STREAMING -> Triple(
            "LIVE",
            CamColors.Success,
            CamColors.Success.copy(alpha = 0.55f)
        )
        else -> Triple(uiState.connectionState.name, CamColors.Amber, CamColors.Amber.copy(alpha = 0.5f))
    }

    Column(Modifier.fillMaxWidth().background(CamColors.PanelDeep)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Surveillance Camera",
                    color = CamColors.TextPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = subtitle,
                    color = CamColors.TextFaint,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.width(10.dp))
            MaruTag(text = tagText, color = tagColor, borderColor = tagBorder)
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(CamColors.BorderSoft))
    }
}

@Composable
private fun MaruCamRibbonBar(
    selected: CamTab,
    clipCount: Int,
    onSelect: (CamTab) -> Unit
) {
    Column(Modifier.fillMaxWidth().background(CamColors.PanelDeep)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            MaruRibbonButton(
                icon = CamTab.FEED.icon,
                label = CamTab.FEED.label,
                active = selected == CamTab.FEED,
                onClick = { onSelect(CamTab.FEED) }
            )
            Box(
                Modifier
                    .padding(horizontal = 4.dp)
                    .width(1.dp)
                    .height(20.dp)
                    .background(CamColors.BorderSoft)
            )
            MaruRibbonButton(
                icon = CamTab.RECORDINGS.icon,
                label = if (clipCount > 0) "Recordings ($clipCount)" else "Recordings",
                active = selected == CamTab.RECORDINGS,
                onClick = { onSelect(CamTab.RECORDINGS) }
            )
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(CamColors.BorderSoft))
    }
}

@Composable
private fun MaruRibbonButton(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val bg by animateColorAsState(
        targetValue = if (active) CamColors.AccentSoft else Color.Transparent,
        animationSpec = tween(160),
        label = "ribbon-bg"
    )
    val tint by animateColorAsState(
        targetValue = if (active) CamColors.Accent else CamColors.TextSecondary,
        animationSpec = tween(160),
        label = "ribbon-tint"
    )
    Row(
        modifier = Modifier
            .height(36.dp)
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(17.dp))
        Spacer(Modifier.width(7.dp))
        Text(
            text = label,
            color = tint,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1
        )
    }
}

@Composable
private fun FeedTabScreen(
    uiState: MonitorUiState,
    latestBitmap: Bitmap?
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Sharp 0dp Maru Study GlassCard holding the live viewport
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = CamColors.SquareShape,
            color = Color.Black,
            border = BorderStroke(
                1.dp,
                if (uiState.isRecording) CamColors.DangerBorder else CamColors.BorderSoft
            )
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                when {
                    uiState.privacyMode -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .background(CamColors.PanelDeep)
                                    .border(1.dp, CamColors.BorderSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Outlined.VideocamOff,
                                    contentDescription = null,
                                    tint = CamColors.TextFaint,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            Spacer(Modifier.height(14.dp))
                            Text(
                                text = "PRIVACY MODE ACTIVE",
                                color = CamColors.Accent,
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.2.sp
                            )
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = "Camera feed and motion recording are paused from PC",
                                color = CamColors.TextSecondary,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }

                    latestBitmap != null -> {
                        Image(
                            bitmap = latestBitmap.asImageBitmap(),
                            contentDescription = "Live surveillance feed",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    else -> {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(24.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(56.dp)
                                    .background(CamColors.PanelDeep)
                                    .border(1.dp, CamColors.BorderSoft),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Outlined.Videocam,
                                    contentDescription = null,
                                    tint = CamColors.Accent,
                                    modifier = Modifier.size(28.dp)
                                )
                            }
                            Spacer(Modifier.height(12.dp))
                            Text(
                                text = uiState.statusMessage,
                                color = CamColors.TextSecondary,
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }

        // Sharp 0dp Maru Study telemetry GlassCard (read-only)
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = CamColors.SquareShape,
            color = CamColors.Panel,
            border = BorderStroke(1.dp, CamColors.BorderSoft)
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = when {
                            uiState.privacyMode -> "PAUSED BY PC"
                            uiState.isMotionActive -> "MOTION DETECTED · RECORDING"
                            else -> "MOTION SENSOR"
                        },
                        color = if (uiState.isMotionActive) CamColors.Danger else CamColors.Accent,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp
                    )
                    Text(
                        text = if (uiState.encodingCount > 0) {
                            "SAVING CLIP..."
                        } else {
                            "${uiState.clipsToday} TODAY · ${formatSize(uiState.totalStorageBytes)}"
                        },
                        color = CamColors.TextFaint,
                        fontSize = 10.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.6.sp
                    )
                }

                // Crisp 0dp linear meter
                val frac = if (uiState.privacyMode) 0f else (uiState.motionPercent / 20f).coerceIn(0f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .background(CamColors.PanelDeep)
                        .border(1.dp, CamColors.BorderSoft)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(frac)
                            .height(5.dp)
                            .background(if (uiState.isMotionActive) CamColors.Danger else CamColors.Accent)
                    )
                }
            }
        }
    }
}

@Composable
private fun RecordingsTabScreen(
    isWideScreen: Boolean,
    uiState: MonitorUiState,
    settings: CameraSettings,
    onOpenClip: (RecordedClip) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Maru Study StatTiles row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            MaruStatTile(
                label = "Clips Saved",
                value = uiState.clips.size.toString(),
                accent = CamColors.Accent,
                modifier = Modifier.weight(1f)
            )
            val usedLabel = if (settings.storageCapMb > 0L) {
                "${formatSize(uiState.totalStorageBytes)} / ${formatSize(settings.storageCapMb * 1024L * 1024L)}"
            } else {
                formatSize(uiState.totalStorageBytes)
            }
            MaruStatTile(
                label = "Storage Vault",
                value = usedLabel,
                accent = CamColors.TextSecondary,
                modifier = Modifier.weight(1.4f)
            )
        }

        // SectionLabel
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "OFFLOADED RECORDINGS",
                color = CamColors.Accent,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.2.sp,
                modifier = Modifier.weight(1f)
            )
            Text(
                text = "${uiState.clipsToday} today",
                color = CamColors.TextFaint,
                fontSize = 11.sp
            )
        }

        if (uiState.clips.isEmpty()) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = CamColors.SquareShape,
                color = CamColors.Panel,
                border = BorderStroke(1.dp, CamColors.Accent.copy(alpha = 0.28f))
            ) {
                Column(
                    modifier = Modifier.padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "No recordings yet",
                        color = CamColors.TextPrimary,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp
                    )
                    Text(
                        text = "Motion triggered clips captured from your local camera will appear here automatically.",
                        color = CamColors.TextSecondary,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp
                    )
                }
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isWideScreen) 3 else 2),
                contentPadding = PaddingValues(bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(uiState.clips, key = { it.id }) { clip ->
                    MaruClipCard(clip = clip, onClick = { onOpenClip(clip) })
                }
            }
        }
    }
}

@Composable
private fun MaruStatTile(
    label: String,
    value: String,
    accent: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = CamColors.SquareShape,
        color = CamColors.Panel,
        border = BorderStroke(1.dp, CamColors.BorderSoft)
    ) {
        Column(
            modifier = Modifier.padding(13.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Text(
                text = label.uppercase(),
                color = accent,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 0.9.sp
            )
            Text(
                text = value,
                color = CamColors.TextPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun MaruTag(
    text: String,
    color: Color = CamColors.TextSecondary,
    borderColor: Color = CamColors.BorderSoft
) {
    Box(
        modifier = Modifier
            .background(CamColors.PanelDeep)
            .border(1.dp, borderColor)
            .padding(horizontal = 7.dp, vertical = 3.dp)
    ) {
        Text(
            text = text.uppercase(),
            color = color,
            fontSize = 9.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 0.8.sp,
            maxLines = 1
        )
    }
}

@Composable
private fun MaruClipCard(
    clip: RecordedClip,
    onClick: () -> Unit
) {
    val thumbBmp = remember(clip.thumbFile.absolutePath, clip.thumbFile.lastModified()) {
        loadThumbnail(clip.thumbFile)
    }
    val timeLabel = remember(clip.createdAtMs) {
        SimpleDateFormat("MMM d · hh:mm a", Locale.US).format(Date(clip.createdAtMs))
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        shape = CamColors.SquareShape,
        color = CamColors.Panel,
        border = BorderStroke(1.dp, CamColors.BorderSoft)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .background(Color.Black),
                contentAlignment = Alignment.Center
            ) {
                if (thumbBmp != null) {
                    Image(
                        bitmap = thumbBmp.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = CamColors.TextFaint)
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                ) {
                    MaruTag(
                        text = if (clip.triggerType == "MOTION") {
                            "MOTION ${String.format(Locale.US, "%.0f", clip.peakMotionPercent)}%"
                        } else {
                            "MANUAL"
                        },
                        color = if (clip.triggerType == "MOTION") CamColors.Danger else CamColors.Accent,
                        borderColor = if (clip.triggerType == "MOTION") CamColors.DangerBorder else CamColors.AccentBorder
                    )
                }

                if (clip.protectedClip) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .background(CamColors.PanelDeep)
                            .border(1.dp, CamColors.Amber)
                            .padding(3.dp)
                    ) {
                        Icon(
                            Icons.Default.Lock,
                            contentDescription = "Locked",
                            tint = CamColors.Amber,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                ) {
                    MaruTag(text = formatDuration(clip.durationMs), color = CamColors.TextPrimary)
                }
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(CamColors.BorderSoft))

            Column(
                modifier = Modifier.padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = timeLabel,
                    color = CamColors.TextPrimary,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatSize(clip.sizeBytes),
                    color = CamColors.TextFaint,
                    fontSize = 11.sp
                )
            }
        }
    }
}

private fun loadThumbnail(file: File): Bitmap? {
    if (!file.exists()) return null
    return try {
        val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
        BitmapFactory.decodeFile(file.absolutePath, opts)
    } catch (_: Exception) {
        null
    }
}
