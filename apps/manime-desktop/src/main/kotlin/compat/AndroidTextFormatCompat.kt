package android.text.format

import android.content.Context
import java.util.Locale

object Formatter {
    fun formatFileSize(context: Context?, number: Long): String {
        val bytes = number.coerceAtLeast(0L).toDouble()
        return when {
            bytes >= 1_000_000_000.0 -> String.format(Locale.US, "%.2f GB", bytes / 1_000_000_000.0)
            bytes >= 1_000_000.0 -> String.format(Locale.US, "%.1f MB", bytes / 1_000_000.0)
            bytes >= 1_000.0 -> String.format(Locale.US, "%.0f KB", bytes / 1_000.0)
            else -> "${number.coerceAtLeast(0L)} B"
        }
    }

    fun formatShortFileSize(context: Context?, number: Long): String = formatFileSize(context, number)
}
