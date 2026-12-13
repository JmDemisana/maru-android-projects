package io.maru.movies

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Offline-first curated highlights displayed once when a user opens a newly installed update,
 * and always re-readable from Account -> About -> What's New.
 */
internal object MoviesReleaseNotes {
    const val HEADLINE = "Smoother player & gestures, earbuds controls, resilient downloads & docked Clip Studio"

    val HIGHLIGHTS: List<String> = listOf(
        "Fixed black status bar icons and edge-to-edge cutout styling so system bar icons stay crisp white across Light and Dark themes, Android 15/16, and fullscreen exits.",
        "Bluetooth earbuds & headset Play/Pause, Next, and Previous buttons now work reliably in foreground, miniplayer, PiP, and lockscreen.",
        "New +85s quick-skip button pinned in portrait and inside fullscreen media controls (hides cleanly when controls hide), plus silky flingable miniplayer gestures.",
        "Modern playback gestures: long-press for 2x speed, fullscreen horizontal drag-to-scrub, pinch-to-zoom Fit/Crop, and accumulating double-tap seeks.",
        "Upgraded docked Clip Studio right over the live player in both Portrait & Fullscreen, saving clean MP4 clips into Movies/Nanami Movies.",
        "Offline downloads now pause cleanly on disconnects and automatically resume with progress intact when you reconnect, with a full Active & Queued manager in Downloads.",
        "Slow buffering detection now recommends downloading the movie or episode instead with one tap, and flips to Play Offline Copy when ready.",
        "Major performance & reliability upgrades: eliminated permanent 120Hz poster shimmer drain, fixed offline Search freeze, Details offline tabs, and external subtitle crash recovery.",
    )
}

@Composable
internal fun MoviesWhatsNewDialog(
    versionName: String,
    headline: String = MoviesReleaseNotes.HEADLINE,
    highlights: List<String> = MoviesReleaseNotes.HIGHLIGHTS,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(12.dp),
            color = NetflixSurface,
            border = BorderStroke(1.dp, NetflixRed.copy(alpha = 0.70f)),
            shadowElevation = 18.dp,
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = NetflixRed.copy(alpha = 0.16f),
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = NetflixRed,
                            modifier = Modifier.padding(8.dp).size(22.dp),
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "What's New in This Update",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold,
                        )
                        if (versionName.isNotBlank()) {
                            Text(
                                text = "Nanami Movies v$versionName",
                                color = NetflixRed,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }

                if (headline.isNotBlank()) {
                    Text(
                        text = headline,
                        color = Color(0xFFE3E6F0),
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 19.sp,
                    )
                }

                HorizontalDivider(color = NetflixBorder)

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    highlights.forEach { item ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = NetflixMatchGreen,
                                modifier = Modifier.padding(top = 2.dp).size(16.dp),
                            )
                            Text(
                                text = item,
                                color = Color(0xFFD5D8E4),
                                fontSize = 13.sp,
                                lineHeight = 18.5.sp,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = NetflixRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Got it", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                }
            }
        }
    }
}
