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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.VideoLibrary
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.window.Dialog
import io.maru.cam.data.CameraSettings
import io.maru.cam.recorder.RecordedClip
import io.maru.cam.service.CameraController
import io.maru.cam.service.CameraFeedState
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
fun MaruCamAppUi(
    controller: CameraController,
    onRequestBatteryExemption: () -> Unit
) {
    val uiState by controller.uiState.collectAsState()
    val settings by controller.settings.collectAsState()
    val latestBitmaps by controller.latestBitmaps.collectAsState()

    var selectedTab by remember { mutableStateOf(CamTab.FEED) }
    var playingClipId by remember { mutableStateOf<String?>(null) }
    var pendingDeleteClip by remember { mutableStateOf<RecordedClip?>(null) }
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

    pendingDeleteClip?.let { clip ->
        DeleteConfirmDialog(
            clip = clip,
            onDismiss = { pendingDeleteClip = null },
            onConfirm = {
                controller.deleteClip(clip.id)
                pendingDeleteClip = null
            }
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

                // MaruTopBar (matches Maru Study)
                MaruCamTopBar(uiState = uiState)

                // Maru Study RibbonBar (Feed & Recordings only, zero sidebar, zero camera controls)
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
                            isWideScreen = isWideScreen,
                            uiState = uiState,
                            latestBitmaps = latestBitmaps,
                            onRequestBatteryExemption = onRequestBatteryExemption
                        )
                        CamTab.RECORDINGS -> RecordingsTabScreen(
                            isWideScreen = isWideScreen,
                            uiState = uiState,
                            settings = settings,
                            onOpenClip = { playingClipId = it.id },
                            onRequestDelete = { pendingDeleteClip = it }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MaruCamTopBar(uiState: MonitorUiState) {
    val liveCount = uiState.cameras.count { it.connectionState == ConnectionState.STREAMING }
    val subtitle = when {
        uiState.privacyMode -> "Privacy Mode active · paused by PC"
        uiState.cameras.size > 1 -> "$liveCount/${uiState.cameras.size} cameras live · background recording ready"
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
            if (uiState.cameras.size > 1) "$liveCount LIVE" else "LIVE",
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
    isWideScreen: Boolean,
    uiState: MonitorUiState,
    latestBitmaps: Map<String, Bitmap>,
    onRequestBatteryExemption: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // Slim sleep protection banner only when Doze exemption is not yet granted
        if (!uiState.ignoringBatteryOpt) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = CamColors.SquareShape,
                color = CamColors.Panel,
                border = BorderStroke(1.dp, CamColors.Amber.copy(alpha = 0.6f))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "SLEEP RECORDING PROTECTION",
                            color = CamColors.Amber,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.9.sp
                        )
                        Text(
                            text = "Allow unrestricted background battery so motion recording continues while phone sleeps.",
                            color = CamColors.TextSecondary,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .background(CamColors.AccentDeep)
                            .clickable(onClick = onRequestBatteryExemption)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Text(
                            text = "ALLOW",
                            color = Color.White,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp
                        )
                    }
                }
            }
        }

        val cams = uiState.cameras
        if (cams.size <= 1) {
            val single = cams.firstOrNull()
            SingleCameraFeedView(
                cam = single,
                uiState = uiState,
                bitmap = single?.let { latestBitmaps[it.did] },
                modifier = Modifier.weight(1f)
            )
        } else if (isWideScreen) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                items(cams, key = { it.did }) { cam ->
                    MultiCameraFeedCard(
                        cam = cam,
                        globalPrivacy = uiState.privacyMode,
                        bitmap = latestBitmaps[cam.did]
                    )
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                cams.forEach { cam ->
                    MultiCameraFeedCard(
                        cam = cam,
                        globalPrivacy = uiState.privacyMode,
                        bitmap = latestBitmaps[cam.did]
                    )
                }
            }
        }
    }
}

@Composable
private fun SingleCameraFeedView(
    cam: CameraFeedState?,
    uiState: MonitorUiState,
    bitmap: Bitmap?,
    modifier: Modifier = Modifier
) {
    val isPaused = uiState.privacyMode || (cam?.paused == true)
    val isRec = !isPaused && (cam?.isRecording == true)
    val isMotion = !isPaused && (cam?.isMotionActive == true)
    val motionPct = if (isPaused) 0f else (cam?.motionPercent ?: uiState.motionPercent)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            shape = CamColors.SquareShape,
            color = Color.Black,
            border = BorderStroke(
                1.dp,
                if (isRec) CamColors.DangerBorder else CamColors.BorderSoft
            )
        ) {
            CameraViewportBox(
                isPaused = isPaused,
                bitmap = bitmap,
                statusMessage = cam?.statusMessage ?: uiState.statusMessage,
                cameraLabel = cam?.name,
                ipLabel = cam?.ip
            )
        }

        // Read-only telemetry GlassCard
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
                            isPaused -> "PAUSED BY PC"
                            isMotion -> "MOTION DETECTED · RECORDING"
                            else -> "MOTION SENSOR"
                        },
                        color = if (isMotion) CamColors.Danger else CamColors.Accent,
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

                MotionMeterBar(motionPct = motionPct, isMotion = isMotion)
            }
        }
    }
}

@Composable
private fun MultiCameraFeedCard(
    cam: CameraFeedState,
    globalPrivacy: Boolean,
    bitmap: Bitmap?
) {
    val isPaused = globalPrivacy || cam.paused
    val (tagText, tagColor, tagBorder) = when {
        isPaused -> Triple("PAUSED", CamColors.TextFaint, CamColors.BorderSoft)
        cam.isRecording -> Triple(
            "REC ${formatDuration(cam.recordingDurationSec * 1000L)}",
            CamColors.Danger,
            CamColors.DangerBorder
        )
        cam.connectionState == ConnectionState.STREAMING -> Triple(
            "LIVE ${String.format(Locale.US, "%.0f", cam.fps)} FPS",
            CamColors.Success,
            CamColors.Success.copy(alpha = 0.55f)
        )
        else -> Triple(cam.connectionState.name, CamColors.Amber, CamColors.Amber.copy(alpha = 0.5f))
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CamColors.SquareShape,
        color = CamColors.Panel,
        border = BorderStroke(1.dp, if (cam.isRecording && !isPaused) CamColors.DangerBorder else CamColors.BorderSoft)
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CamColors.PanelDeep)
                    .padding(horizontal = 12.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = cam.name,
                        color = CamColors.TextPrimary,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val bat = cam.batteryPercent?.let { " · BAT $it%" } ?: ""
                    Text(
                        text = "${cam.ip}$bat",
                        color = CamColors.TextFaint,
                        fontSize = 10.5.sp
                    )
                }
                MaruTag(text = tagText, color = tagColor, borderColor = tagBorder)
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(CamColors.BorderSoft))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .aspectRatio(4f / 3f)
                    .background(Color.Black)
            ) {
                CameraViewportBox(
                    isPaused = isPaused,
                    bitmap = bitmap,
                    statusMessage = cam.statusMessage,
                    cameraLabel = null,
                    ipLabel = null
                )
            }

            Box(Modifier.fillMaxWidth().height(1.dp).background(CamColors.BorderSoft))

            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                Text(
                    text = when {
                        isPaused -> "PAUSED BY PC"
                        cam.isMotionActive -> "MOTION DETECTED · RECORDING"
                        else -> "MOTION SENSOR"
                    },
                    color = if (cam.isMotionActive && !isPaused) CamColors.Danger else CamColors.TextFaint,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 0.9.sp
                )
                MotionMeterBar(
                    motionPct = if (isPaused) 0f else cam.motionPercent,
                    isMotion = !isPaused && cam.isMotionActive
                )
            }
        }
    }
}

@Composable
private fun CameraViewportBox(
    isPaused: Boolean,
    bitmap: Bitmap?,
    statusMessage: String,
    cameraLabel: String?,
    ipLabel: String?
) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        when {
            isPaused -> {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(24.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(52.dp)
                            .background(CamColors.PanelDeep)
                            .border(1.dp, CamColors.BorderSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Outlined.VideocamOff,
                            contentDescription = null,
                            tint = CamColors.TextFaint,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = "PRIVACY MODE ACTIVE",
                        color = CamColors.Accent,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.2.sp
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Feed and motion recording paused from PC",
                        color = CamColors.TextSecondary,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }

            bitmap != null -> {
                Image(
                    bitmap = bitmap.asImageBitmap(),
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
                            .size(52.dp)
                            .background(CamColors.PanelDeep)
                            .border(1.dp, CamColors.BorderSoft),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Outlined.Videocam,
                            contentDescription = null,
                            tint = CamColors.Accent,
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Text(
                        text = statusMessage,
                        color = CamColors.TextSecondary,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }

        if (!cameraLabel.isNullOrBlank()) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(10.dp)
            ) {
                MaruTag(
                    text = if (!ipLabel.isNullOrBlank()) "$cameraLabel · $ipLabel" else cameraLabel,
                    color = CamColors.TextPrimary
                )
            }
        }
    }
}

@Composable
private fun MotionMeterBar(motionPct: Float, isMotion: Boolean) {
    val frac = (motionPct / 20f).coerceIn(0f, 1f)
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
                .background(if (isMotion) CamColors.Danger else CamColors.Accent)
        )
    }
}

@Composable
private fun RecordingsTabScreen(
    isWideScreen: Boolean,
    uiState: MonitorUiState,
    settings: CameraSettings,
    onOpenClip: (RecordedClip) -> Unit,
    onRequestDelete: (RecordedClip) -> Unit
) {
    var selectedCameraFilter by remember { mutableStateOf("ALL") }
    val cameraNames = remember(uiState.clips) {
        uiState.clips.map { it.cameraName.ifBlank { "Camera" } }.distinct().sorted()
    }
    val filteredClips = remember(uiState.clips, selectedCameraFilter) {
        if (selectedCameraFilter == "ALL") uiState.clips
        else uiState.clips.filter { it.cameraName.ifBlank { "Camera" } == selectedCameraFilter }
    }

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
                "${formatSize(uiState.totalStorageBytes)} (Unlimited)"
            }
            MaruStatTile(
                label = "Storage Used",
                value = usedLabel,
                accent = CamColors.TextSecondary,
                modifier = Modifier.weight(1.4f)
            )
        }

        if (cameraNames.size > 1) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(CamColors.PanelDeep)
                    .border(1.dp, CamColors.BorderSoft)
                    .padding(3.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                val options = listOf("ALL") + cameraNames
                options.forEach { opt ->
                    val active = selectedCameraFilter == opt
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .background(if (active) CamColors.AccentDeep else Color.Transparent)
                            .clickable { selectedCameraFilter = opt }
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = opt.uppercase(),
                            color = if (active) Color.White else CamColors.TextSecondary,
                            fontSize = 10.5.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 0.8.sp,
                            maxLines = 1
                        )
                    }
                }
            }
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

        if (filteredClips.isEmpty()) {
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
                        text = "Motion triggered clips captured from your local cameras will appear here automatically, even while sleeping.",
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
                items(filteredClips, key = { it.id }) { clip ->
                    MaruClipCard(
                        clip = clip,
                        onClick = { onOpenClip(clip) },
                        onDeleteClick = { onRequestDelete(clip) }
                    )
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
                fontSize = 17.sp,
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
    onClick: () -> Unit,
    onDeleteClick: () -> Unit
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

                if (clip.cameraName.isNotBlank()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .padding(6.dp)
                    ) {
                        MaruTag(text = clip.cameraName, color = CamColors.Accent, borderColor = CamColors.AccentBorder)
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

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Text(
                        text = timeLabel,
                        color = CamColors.TextPrimary,
                        fontSize = 12.sp,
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
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .background(CamColors.PanelDeep)
                        .border(1.dp, CamColors.DangerBorder)
                        .clickable(onClick = onDeleteClick),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Delete,
                        contentDescription = "Delete recording",
                        tint = CamColors.Danger,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun DeleteConfirmDialog(
    clip: RecordedClip,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val timeLabel = remember(clip.createdAtMs) {
        SimpleDateFormat("MMM d · hh:mm:ss a", Locale.US).format(Date(clip.createdAtMs))
    }
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = CamColors.SquareShape,
            color = CamColors.PanelSolid,
            border = BorderStroke(1.dp, CamColors.BorderStrong)
        ) {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(CamColors.Danger)
                )
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "DELETE RECORDING",
                        color = CamColors.Danger,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 1.1.sp
                    )
                    Text(
                        text = "Remove this recording from device storage?\n$timeLabel · ${formatSize(clip.sizeBytes)}",
                        color = CamColors.TextSecondary,
                        fontSize = 13.sp,
                        lineHeight = 18.sp
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = onDismiss,
                            shape = CamColors.SquareShape,
                            border = BorderStroke(1.dp, CamColors.BorderSoft),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CamColors.TextPrimary),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Cancel", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Button(
                            onClick = onConfirm,
                            shape = CamColors.SquareShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CamColors.Danger,
                                contentColor = Color.Black
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text("Delete", fontSize = 12.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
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
