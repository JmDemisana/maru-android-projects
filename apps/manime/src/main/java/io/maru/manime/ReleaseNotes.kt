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

internal fun formatNanamiVersionLabel(rawVersion: String): String {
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
 * and always re-readable from Settings -> About -> What's New.
 */
internal object NanamiReleaseNotes {
    const val HEADLINE = "Unified multiplatform Release 20: Desktop parity, TV & Tablet polish, and cleaner widescreen details"

    val HIGHLIGHTS: List<String> = listOf(
        "Unified Release numbering across Nanami Anime and Nanami Movies on Android and Desktop (Release N for stable, Rotator N-01 for testing builds).",
        "Refined widescreen Detail view (Desktop, Tablet, and Android TV): crisp left-pane hero backdrop with zero stretched blur and full-height Episodes, Cast, and More Like This tabs.",
        "Full 6-button Android TV remote navigation across browsing and the video player, non-clipping focus highlights, icon-only 4K Android TV launcher cards, and zero PiP buttons on TV.",
        "Unified QR + Same-Device Browser Sign-In dialog on TV, Tablet, and Desktop with an upgraded sign-in handoff page.",
        "Desktop player parity: real Windows master volume HUD with zero redundant player volume, full Mobile playback & subtitle settings, Clip Studio MP4 export, fullscreen hint pill, and double-press X exit protection.",
        "Bluetooth earbuds & headset controls, resilient auto-resuming downloads, dual Sub/Dub release countdowns, and slow-buffer Download Instead prompts."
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
                                text = "Nanami Anime • ${formatNanamiVersionLabel(versionName)}",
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
