package io.maru.cam.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.SaveAlt
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import io.maru.cam.recorder.RecordedClip
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ClipPlayerDialog(
    clip: RecordedClip,
    onDismiss: () -> Unit,
    onToggleProtect: () -> Unit,
    onExportGallery: () -> Unit,
    onDelete: () -> Unit
) {
    val context = LocalContext.current
    var speed by remember { mutableFloatStateOf(1f) }

    val player = remember(clip.id) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.fromUri(Uri.fromFile(clip.videoFile)))
            repeatMode = ExoPlayer.REPEAT_MODE_ONE
            prepare()
            playWhenReady = true
        }
    }

    DisposableEffect(player) {
        onDispose { player.release() }
    }

    val dateStr = remember(clip.createdAtMs) {
        SimpleDateFormat("MMM d, yyyy · hh:mm:ss a", Locale.US).format(Date(clip.createdAtMs))
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.94f)
                .padding(10.dp),
            shape = CamColors.SquareShape,
            color = CamColors.PanelSolid,
            border = BorderStroke(1.dp, CamColors.BorderStrong)
        ) {
            Column {
                // 3dp Maru Study sapphire top bar
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .background(CamColors.Accent)
                )

                // Header
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(CamColors.PanelDeep)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        val camPrefix = if (clip.cameraName.isNotBlank()) "${clip.cameraName.uppercase()} · " else ""
                        Text(
                            text = if (clip.triggerType == "MOTION") {
                                "${camPrefix}MOTION EVENT · ${String.format(Locale.US, "%.1f", clip.peakMotionPercent)}% PEAK"
                            } else {
                                "${camPrefix}MANUAL RECORDING"
                            },
                            color = CamColors.Accent,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = 1.1.sp
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = "$dateStr · ${formatDuration(clip.durationMs)} · ${formatSize(clip.sizeBytes)}",
                            color = CamColors.TextSecondary,
                            fontSize = 12.sp
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .background(CamColors.PanelSolid)
                            .border(1.dp, CamColors.BorderSoft)
                            .clickable(onClick = onDismiss),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "Close",
                            tint = CamColors.TextPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Box(Modifier.fillMaxWidth().height(1.dp).background(CamColors.BorderSoft))

                Column(
                    modifier = Modifier.padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(4f / 3f)
                            .background(Color.Black)
                            .border(1.dp, CamColors.BorderSoft)
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    this.player = player
                                    useController = true
                                    controllerAutoShow = true
                                }
                            },
                            modifier = Modifier.matchParentSize()
                        )
                    }

                    // Maru Study SegmentedRow for playback speed
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(CamColors.PanelDeep)
                            .border(1.dp, CamColors.BorderSoft)
                            .padding(3.dp),
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        listOf(1f, 2f, 4f).forEach { s ->
                            val active = speed == s
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .background(if (active) CamColors.AccentDeep else Color.Transparent)
                                    .clickable {
                                        speed = s
                                        player.playbackParameters = PlaybackParameters(s)
                                    }
                                    .padding(vertical = 8.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${s.toInt()}X SPEED",
                                    color = if (active) Color.White else CamColors.TextSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    letterSpacing = 0.8.sp
                                )
                            }
                        }
                    }

                    // Square action row
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Button(
                            onClick = onExportGallery,
                            shape = CamColors.SquareShape,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = CamColors.AccentDeep,
                                contentColor = Color.White
                            ),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Gallery", fontWeight = FontWeight.Bold, fontSize = 12.sp)
                        }

                        OutlinedButton(
                            onClick = {
                                try {
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.fileprovider",
                                        clip.videoFile
                                    )
                                    val share = Intent(Intent.ACTION_SEND).apply {
                                        type = "video/mp4"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(share, "Share Clip"))
                                } catch (_: Exception) {
                                }
                            },
                            shape = CamColors.SquareShape,
                            border = BorderStroke(1.dp, CamColors.BorderSoft),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = CamColors.TextPrimary),
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Share", fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                        }

                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .background(CamColors.PanelDeep)
                                .border(1.dp, if (clip.protectedClip) CamColors.Amber else CamColors.BorderSoft)
                                .clickable(onClick = onToggleProtect),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = if (clip.protectedClip) Icons.Default.Lock else Icons.Default.LockOpen,
                                contentDescription = "Protect",
                                tint = if (clip.protectedClip) CamColors.Amber else CamColors.TextSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .background(CamColors.PanelDeep)
                                .border(1.dp, CamColors.DangerBorder)
                                .clickable {
                                    onDelete()
                                    onDismiss()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.Default.Delete,
                                contentDescription = "Delete",
                                tint = CamColors.Danger,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun formatDuration(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(1L)
    val m = totalSec / 60L
    val s = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", m, s)
}

internal fun formatSize(bytes: Long): String {
    val kb = bytes / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.0f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    return String.format(Locale.US, "%.2f GB", mb / 1024.0)
}
