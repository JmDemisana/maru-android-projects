package io.maru.manime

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
 * and always re-readable from Settings -> About -> What's New.
 */
internal object NanamiReleaseNotes {
    const val HEADLINE = "Smoother playback, earbuds controls, resilient downloads & dual Sub/Dub timers"

    val HIGHLIGHTS: List<String> = listOf(
        "Fixed black status bar icons and cutout styling so system bar icons stay crisp white across Light and Dark themes, Android 15/16, and fullscreen exits.",
        "Bluetooth earbuds & headset Play/Pause, Next, and Previous buttons now work reliably in foreground, miniplayer, PiP, and lockscreen.",
        "Always-accessible +85s OP skip button in portrait and fullscreen controls (fading cleanly with media controls), plus silky flingable miniplayer gestures.",
        "New modern gestures: long-press for 2x speed, horizontal drag to scrub, and pinch-to-zoom Fit/Crop.",
        "Offline downloads now pause cleanly on disconnects and automatically resume with progress intact when you reconnect, plus full queue controls in Downloads.",
        "Slow buffering detection now recommends downloading the episode instead with one tap.",
        "Dual Sub + English Dub release countdowns on anime pages, SUB ONLY badges, and a friendly prompt before falling back on undubbed episodes.",
        "Upgraded adult anime fallback with working direct MP4 offline downloads, 1080p streaming, and faster Asian CDN mirrors."
    )
}

@Composable
internal fun WhatsNewDialog(
    versionName: String,
    headline: String = NanamiReleaseNotes.HEADLINE,
    highlights: List<String> = NanamiReleaseNotes.HIGHLIGHTS,
    onDismiss: () -> Unit
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .widthIn(max = 460.dp),
            shape = RoundedCornerShape(12.dp),
            color = CrunchySurface,
            border = BorderStroke(1.dp, CrunchyOrange.copy(alpha = 0.65f)),
            shadowElevation = 18.dp
        ) {
            Column(
                modifier = Modifier
                    .padding(20.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = CrunchyOrange.copy(alpha = 0.16f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.AutoAwesome,
                            contentDescription = null,
                            tint = CrunchyOrange,
                            modifier = Modifier.padding(8.dp).size(22.dp)
                        )
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "What's New in This Update",
                            color = Color.White,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.ExtraBold
                        )
                        if (versionName.isNotBlank()) {
                            Text(
                                text = "Nanami Anime v$versionName",
                                color = CrunchyOrange,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold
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
                        lineHeight = 19.sp
                    )
                }

                HorizontalDivider(color = CrunchyBorder)

                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    highlights.forEach { item ->
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = CrunchyTeal,
                                modifier = Modifier.padding(top = 2.dp).size(16.dp)
                            )
                            Text(
                                text = item,
                                color = Color(0xFFD5D8E4),
                                fontSize = 13.sp,
                                lineHeight = 18.5.sp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                Button(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                    shape = RoundedCornerShape(6.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = CrunchyOrange,
                        contentColor = Color.Black
                    )
                ) {
                    Text("Got it", fontWeight = FontWeight.ExtraBold, fontSize = 14.sp)
                }
            }
        }
    }
}
