package io.maru.manime.extensions

/** Track metadata returned by the shared Stremio client. */
data class SubtitleTrack(val url: String, val language: String, val isDefault: Boolean = false)
