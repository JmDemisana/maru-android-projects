package io.maru.manime.player

import android.net.Uri
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.unit.dp

val LocalNanamiMiniplayerBottomPadding = compositionLocalOf { 0.dp }

const val SNIPPET_MIN_DURATION_MS = 1_000L
const val SNIPPET_DEFAULT_DURATION_MS = 15_000L

data class SnippetRange(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

sealed interface SnippetExportState {
    data object Idle : SnippetExportState
    data class Exporting(val progressPercent: Int?, val statusLabel: String) : SnippetExportState
    data class Saved(val displayName: String, val galleryPath: String, val savedUri: Uri?) : SnippetExportState
    data class Error(val message: String) : SnippetExportState
}

internal fun normalizeSnippetRange(
    startMs: Long,
    endMs: Long,
    durationMs: Long,
    minDurationMs: Long = SNIPPET_MIN_DURATION_MS,
    maxDurationMs: Long = Long.MAX_VALUE
): SnippetRange {
    if (durationMs <= 0L) return SnippetRange(0L, 0L)
    val effectiveMin = minDurationMs.coerceAtMost(durationMs)
    val effectiveMax = maxDurationMs.coerceAtLeast(effectiveMin).coerceAtMost(durationMs)
    var s = startMs.coerceIn(0L, durationMs)
    var e = endMs.coerceIn(0L, durationMs)
    if (e - s < effectiveMin) {
        e = (s + effectiveMin).coerceAtMost(durationMs)
        s = (e - effectiveMin).coerceAtLeast(0L)
    }
    if (e - s > effectiveMax) {
        e = (s + effectiveMax).coerceAtMost(durationMs)
    }
    return SnippetRange(s, e)
}

internal fun formatSnippetDuration(durationMs: Long): String {
    val totalSec = (durationMs.coerceAtLeast(0L) / 1000L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return when {
        mins > 0L && secs == 0L -> "${mins}m"
        mins > 0L -> "${mins}m ${secs}s"
        else -> "${secs}s"
    }
}
