package io.maru.cam.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BatteryStd
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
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

private enum class CamTab(val label: String) {
    FEED("Feed"),
    RECORDINGS("Recordings")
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

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(CamColors.Bg)
    ) {
        val isWideScreen = maxWidth >= 700.dp

        if (isWideScreen) {
            Scaffold(
                containerColor = CamColors.Bg,
                snackbarHost = { SnackbarHost(snackbarHost) }
            ) { innerPadding ->
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    NavigationRail(
                        containerColor = CamColors.Surface,
                        header = {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                modifier = Modifier.padding(vertical = 14.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(40.dp)
                                        .clip(CircleShape)
                                        .background(CamColors.AccentSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Default.Videocam,
                                        contentDescription = null,
                                        tint = CamColors.Accent
                                    )
                                }
                                Spacer(Modifier.height(4.dp))
                                Text(
                                    "MaruCam",
                                    color = CamColors.TextPrimary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }
                    ) {
                        CamTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) }
                            )
                        }
                    }

                    Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                        MainTabBody(
                            tab = selectedTab,
                            isWideScreen = true,
                            uiState = uiState,
                            settings = settings,
                            latestBitmap = latestBitmap,
                            onOpenClip = { playingClipId = it.id }
                        )
                    }
                }
            }
        } else {
            Scaffold(
                containerColor = CamColors.Bg,
                snackbarHost = { SnackbarHost(snackbarHost) },
                bottomBar = {
                    NavigationBar(containerColor = CamColors.Surface) {
                        CamTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = selectedTab == tab,
                                onClick = { selectedTab = tab },
                                icon = { TabIcon(tab) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            ) { innerPadding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    MainTabBody(
                        tab = selectedTab,
                        isWideScreen = false,
                        uiState = uiState,
                        settings = settings,
                        latestBitmap = latestBitmap,
                        onOpenClip = { playingClipId = it.id }
                    )
                }
            }
        }
    }
}

@Composable
private fun TabIcon(tab: CamTab) {
    when (tab) {
        CamTab.FEED -> Icon(Icons.Default.Videocam, contentDescription = tab.label)
        CamTab.RECORDINGS -> Icon(Icons.Default.VideoLibrary, contentDescription = tab.label)
    }
}

@Composable
private fun MainTabBody(
    tab: CamTab,
    isWideScreen: Boolean,
    uiState: MonitorUiState,
    settings: CameraSettings,
    latestBitmap: Bitmap?,
    onOpenClip: (RecordedClip) -> Unit
) {
    when (tab) {
        CamTab.FEED -> FeedOnlyScreen(uiState, settings, latestBitmap)
        CamTab.RECORDINGS -> RecordingsOnlyScreen(isWideScreen, uiState, settings, onOpenClip)
    }
}

@Composable
private fun FeedOnlyScreen(
    uiState: MonitorUiState,
    settings: CameraSettings,
    latestBitmap: Bitmap?
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Pure live feed frame (fills available space cleanly on both phones and tablets)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(18.dp))
                .background(Color.Black),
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
                                .size(64.dp)
                                .clip(CircleShape)
                                .background(CamColors.SurfaceElevated),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.VideocamOff,
                                contentDescription = null,
                                tint = CamColors.TextSecondary,
                                modifier = Modifier.size(32.dp)
                            )
                        }
                        Spacer(Modifier.height(14.dp))
                        Text(
                            text = "Privacy Mode Active",
                            color = CamColors.TextPrimary,
                            fontSize = 18.sp,
                            fontWeight = FontWeight.SemiBold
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
                        Icon(
                            Icons.Default.Videocam,
                            contentDescription = null,
                            tint = CamColors.TextSecondary,
                            modifier = Modifier.size(44.dp)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = uiState.statusMessage,
                            color = CamColors.TextSecondary,
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }

            // Minimal top-left live/rec pill
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                val pillColor = when {
                    uiState.privacyMode -> CamColors.TextSecondary
                    uiState.connectionState == ConnectionState.STREAMING -> CamColors.Accent
                    uiState.connectionState == ConnectionState.ERROR -> CamColors.RecRed
                    else -> CamColors.Amber
                }
                val label = when {
                    uiState.privacyMode -> "PRIVACY OFF"
                    uiState.connectionState == ConnectionState.STREAMING ->
                        "LIVE · ${String.format(Locale.US, "%.0f", uiState.fps)} FPS"
                    else -> uiState.connectionState.name
                }
                StatusBadge(text = label, dotColor = pillColor)

                if (uiState.isRecording) {
                    StatusBadge(
                        text = "REC ${formatDuration(uiState.recordingDurationSec * 1000L)}",
                        dotColor = CamColors.RecRed,
                        bg = CamColors.RecRedSoft
                    )
                }
            }

            // Minimal top-right telemetry pill
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (uiState.cameraIp.isNotBlank() && !uiState.privacyMode) {
                    StatusBadge(text = uiState.cameraIp, dotColor = null)
                }
                uiState.batteryPercent?.let { bat ->
                    StatusBadge(text = "$bat%", dotColor = null, showBatteryIcon = true)
                }
            }
        }

        // Read-only motion meter & clip counter strip (zero controls)
        Card(
            colors = CardDefaults.cardColors(containerColor = CamColors.Surface),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, CamColors.Border)
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = when {
                            uiState.privacyMode -> "Paused by PC"
                            uiState.isMotionActive -> "Motion detected · recording"
                            else -> "Motion sensor"
                        },
                        color = if (uiState.isMotionActive) CamColors.RecRed else CamColors.TextSecondary,
                        fontSize = 12.sp,
                        fontWeight = if (uiState.isMotionActive) FontWeight.Bold else FontWeight.Medium
                    )
                    Text(
                        text = if (uiState.encodingCount > 0) {
                            "Saving clip..."
                        } else {
                            "${uiState.clipsToday} today · ${formatSize(uiState.totalStorageBytes)}"
                        },
                        color = CamColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                Spacer(Modifier.height(6.dp))
                LinearProgressIndicator(
                    progress = {
                        if (uiState.privacyMode) 0f else (uiState.motionPercent / 20f).coerceIn(0f, 1f)
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(RoundedCornerShape(3.dp)),
                    color = if (uiState.isMotionActive) CamColors.RecRed else CamColors.Accent,
                    trackColor = CamColors.SurfaceElevated
                )
            }
        }
    }
}

@Composable
private fun RecordingsOnlyScreen(
    isWideScreen: Boolean,
    uiState: MonitorUiState,
    settings: CameraSettings,
    onOpenClip: (RecordedClip) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = CamColors.Surface),
            shape = RoundedCornerShape(14.dp),
            border = BorderStroke(1.dp, CamColors.Border)
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "Recordings",
                        color = CamColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 16.sp
                    )
                    val capText = if (settings.storageCapMb > 0L) {
                        "${formatSize(uiState.totalStorageBytes)} / ${formatSize(settings.storageCapMb * 1024L * 1024L)}"
                    } else {
                        formatSize(uiState.totalStorageBytes)
                    }
                    Text(
                        text = "${uiState.clips.size} clip(s) · $capText",
                        color = CamColors.TextSecondary,
                        fontSize = 12.sp
                    )
                }
                if (settings.storageCapMb > 0L) {
                    Spacer(Modifier.height(8.dp))
                    val ratio = (uiState.totalStorageBytes.toFloat() / (settings.storageCapMb * 1024f * 1024f))
                        .coerceIn(0f, 1f)
                    LinearProgressIndicator(
                        progress = { ratio },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(6.dp)
                            .clip(RoundedCornerShape(3.dp)),
                        color = if (ratio > 0.85f) CamColors.Amber else CamColors.Accent,
                        trackColor = CamColors.SurfaceElevated
                    )
                }
            }
        }

        if (uiState.clips.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "No motion recordings saved yet.",
                    color = CamColors.TextSecondary,
                    fontSize = 14.sp
                )
            }
        } else {
            LazyVerticalGrid(
                columns = GridCells.Fixed(if (isWideScreen) 3 else 2),
                contentPadding = PaddingValues(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(uiState.clips, key = { it.id }) { clip ->
                    ClipCard(clip = clip, onClick = { onOpenClip(clip) })
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(
    text: String,
    dotColor: Color?,
    bg: Color = Color(0xCC0A0C10),
    showBatteryIcon: Boolean = false
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (dotColor != null) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
        if (showBatteryIcon) {
            Icon(
                Icons.Default.BatteryStd,
                contentDescription = null,
                tint = CamColors.TextPrimary,
                modifier = Modifier.size(13.dp)
            )
        }
        Text(
            text = text,
            color = CamColors.TextPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold
        )
    }
}

@Composable
private fun ClipCard(
    clip: RecordedClip,
    onClick: () -> Unit
) {
    val thumbBmp = remember(clip.thumbFile.absolutePath, clip.thumbFile.lastModified()) {
        loadThumbnail(clip.thumbFile)
    }
    val timeLabel = remember(clip.createdAtMs) {
        SimpleDateFormat("MMM d · hh:mm a", Locale.US).format(Date(clip.createdAtMs))
    }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = CamColors.Surface),
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, CamColors.Border)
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
                    Icon(Icons.Default.PlayArrow, contentDescription = null, tint = CamColors.TextSecondary)
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(if (clip.triggerType == "MOTION") CamColors.RecRedSoft else CamColors.AccentSoft)
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = if (clip.triggerType == "MOTION") {
                            "MOTION ${String.format(Locale.US, "%.0f", clip.peakMotionPercent)}%"
                        } else {
                            "MANUAL"
                        },
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold
                    )
                }

                if (clip.protectedClip) {
                    Icon(
                        Icons.Default.Lock,
                        contentDescription = "Protected",
                        tint = CamColors.Amber,
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .size(16.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(6.dp)
                        .clip(RoundedCornerShape(6.dp))
                        .background(Color(0xCC000000))
                        .padding(horizontal = 6.dp, vertical = 2.dp)
                ) {
                    Text(
                        text = formatDuration(clip.durationMs),
                        color = Color.White,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }

            Column(modifier = Modifier.padding(10.dp)) {
                Text(
                    text = timeLabel,
                    color = CamColors.TextPrimary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = formatSize(clip.sizeBytes),
                    color = CamColors.TextSecondary,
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
