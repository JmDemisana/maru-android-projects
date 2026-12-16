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
import io.maru.manime.tv.nanamiFocusHighlight

internal fun formatMoviesVersionLabel(rawVersion: String): String {
    val v = rawVersion.trim()
    if (v.isEmpty()) return ""
    Regex("""^(\d+)-rotator\.(\d+)$""", RegexOption.IGNORE_CASE).matchEntire(v)?.let { m ->
        val rel = m.groupValues[1]
        val rot = m.groupValues[2].toIntOrNull()?.let { "%02d".format(it) } ?: m.groupValues[2]
        return "Rotator $rel-$rot"
    }
    if (Regex("""^\d+$""").matches(v)) {
        return "Release $v"
    }
    return if (v.startsWith("v", ignoreCase = true) || v.startsWith("Release ", ignoreCase = true) || v.startsWith("Rotator ", ignoreCase = true)) v else "v$v"
}

/**
 * Offline-first curated highlights displayed once when a user opens a newly installed update,
 * and always re-readable from Account -> About -> What's New.
 */
internal object MoviesReleaseNotes {
    const val HEADLINE = "Release 23: Animated TV Theater Mode, smart remote focus navigation, and Desktop subtitle fill"

    val HIGHLIGHTS: List<String> = listOf(
        "New animated Theater Mode: automatically active on Android TV, or press any arrow/remote/gamepad key twice on Desktop and Tablets to switch into a flat 10-foot UI with top navigation tabs (click with a mouse anytime to exit).",
        "Smart remote cursor everywhere: high-contrast flat focus frames that adapt to card size, poster-only artwork frames, column-locked vertical grid scrolling, remembered row/column focus, and smooth slider navigation.",
        "Theater Mode fullscreen player: opens directly into fullscreen with a slide-over Episodes drawer, clean Back/Esc exit, no distracting miniplayer, and no phone dock overlap.",
        "Cleaner Account & Settings remote navigation: permanently mounted scrollable settings, clean account switching/removal controls, and deterministic top-tab Down entry.",
        "Desktop libmpv subtitle fill fix: enforces crisp translucent black fill behind styled ASS/SSA and embedded subtitles whenever Black fill behind subtitles is turned on, plus cleaner TV UI without download clutter.",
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
                                text = "Nanami Movies • ${formatMoviesVersionLabel(versionName)}",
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
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .nanamiFocusHighlight(Color.White, cornerRadius = 6.dp),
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
