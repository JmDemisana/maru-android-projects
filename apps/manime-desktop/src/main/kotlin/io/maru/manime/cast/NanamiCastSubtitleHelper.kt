package io.maru.manime.cast

import io.maru.manime.extensions.StremioAddonClient
import io.maru.manime.extensions.SubtitleTrack
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

internal object NanamiCastSubtitleHelper {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build()

    internal fun subtitleSidecarFile(videoFile: File): File =
        File(videoFile.parentFile, "${videoFile.nameWithoutExtension}.sub.ass")

    internal fun deleteSidecarForVideo(videoFile: File) {
        val stem = videoFile.nameWithoutExtension
        val parent = videoFile.parentFile ?: return
        listOf("ass", "vtt", "srt", "sub.ass", "sub.vtt", "sub.srt", "subs.json").forEach { ext ->
            runCatching { File(parent, "$stem.$ext").delete() }
        }
    }

    internal fun findSidecarForVideo(videoFile: File): File? {
        val stem = videoFile.nameWithoutExtension
        val parent = videoFile.parentFile ?: return null
        return listOf("ass", "sub.ass", "vtt", "sub.vtt", "srt", "sub.srt")
            .map { File(parent, "$stem.$it") }
            .firstOrNull { it.isFile && it.length() > 32L }
    }

    internal fun saveDownloadedSubtitles(videoFile: File, tracks: List<SubtitleTrack>) {
        val chosen = tracks.firstOrNull { it.isDefault } ?: tracks.firstOrNull() ?: return
        runCatching {
            val req = Request.Builder()
                .url(chosen.url)
                .header("User-Agent", StremioAddonClient.BROWSER_UA)
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return
                val raw = resp.body?.string()?.takeIf { it.isNotBlank() } ?: return
                val cleanUrl = chosen.url.substringBefore('?').lowercase()
                val ext = when {
                    cleanUrl.endsWith(".ass") || cleanUrl.endsWith(".ssa") -> "ass"
                    cleanUrl.endsWith(".vtt") -> "vtt"
                    else -> "srt"
                }
                File(videoFile.parentFile, "${videoFile.nameWithoutExtension}.$ext")
                    .writeText(raw, Charsets.UTF_8)
            }
        }
    }
}
