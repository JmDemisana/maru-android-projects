package io.maru.manime.player

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.StreamKey
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.LoadingInfo
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SampleStream
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.effect.OverlayEffect
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExoPlayerAssetLoader
import com.google.common.collect.ImmutableList
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import io.maru.manime.torrent.STREAM_READ_TIMEOUT_MS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

const val SNIPPET_MIN_DURATION_MS = 1_000L
const val SNIPPET_DEFAULT_DURATION_MS = 15_000L

data class SnippetRange(
    val startMs: Long,
    val endMs: Long
) {
    val durationMs: Long get() = (endMs - startMs).coerceAtLeast(0L)
}

internal data class ClipAudioSelection(
    val preferredAudioMode: String = "SUB",
    val selectedTrackId: String? = null,
    val selectedLanguage: String? = null,
    val selectedLabel: String? = null,
    val selectedAudioIndex: Int? = null
)

internal data class ClipAudioTrackCandidate(
    val groupIndex: Int,
    val trackIndex: Int,
    val flatAudioIndex: Int,
    val id: String?,
    val language: String?,
    val label: String?
)

internal fun normalizeClipAudioLanguage(raw: String?): String? {
    val token = raw?.trim()?.lowercase()?.substringBefore('-')?.substringBefore('_')
        ?.takeIf { it.isNotEmpty() && it != "und" } ?: return null
    return when (token) {
        "en", "eng", "english" -> "en"
        "ja", "jpn", "jap", "japanese" -> "ja"
        else -> token
    }
}

internal fun selectPreferredClipAudioCandidate(
    candidates: List<ClipAudioTrackCandidate>,
    selection: ClipAudioSelection
): ClipAudioTrackCandidate? {
    if (candidates.size <= 1) return candidates.firstOrNull()
    val wantLang = normalizeClipAudioLanguage(selection.selectedLanguage)
    val wantModeLang = if (selection.preferredAudioMode.equals("DUB", ignoreCase = true)) "en" else "ja"
    val wantLabel = selection.selectedLabel?.trim()?.takeIf { it.isNotEmpty() }

    var best: ClipAudioTrackCandidate? = null
    var bestScore = 0
    for (candidate in candidates) {
        var score = 0
        if (!selection.selectedTrackId.isNullOrBlank() && candidate.id == selection.selectedTrackId) {
            score += 1000
        }
        val candLang = normalizeClipAudioLanguage(candidate.language)
        if (wantLang != null && candLang == wantLang) {
            score += 400
        }
        val candLabel = candidate.label?.trim().orEmpty()
        if (wantLabel != null && candLabel.equals(wantLabel, ignoreCase = true)) {
            score += 300
        }
        if (selection.selectedAudioIndex != null && candidate.flatAudioIndex == selection.selectedAudioIndex) {
            score += 250
        }
        val labelLower = candLabel.lowercase()
        val matchesMode = candLang == wantModeLang || if (wantModeLang == "en") {
            labelLower.contains("english") || labelLower.contains("dub")
        } else {
            labelLower.contains("japanese") || labelLower.contains("jpn")
        }
        if (matchesMode) {
            score += 180
        }
        if (score > bestScore) {
            bestScore = score
            best = candidate
        }
    }
    return best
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
    if (e < s) {
        val tmp = s
        s = e
        e = tmp
    }

    if (e - s < effectiveMin) {
        if (s + effectiveMin <= durationMs) {
            e = s + effectiveMin
        } else {
            e = durationMs
            s = (durationMs - effectiveMin).coerceAtLeast(0L)
        }
    }
    if (e - s > effectiveMax) {
        e = (s + effectiveMax).coerceAtMost(durationMs)
    }
    return SnippetRange(s, e)
}

internal fun defaultSnippetRange(
    positionMs: Long,
    durationMs: Long,
    defaultLengthMs: Long = SNIPPET_DEFAULT_DURATION_MS
): SnippetRange {
    if (durationMs <= 0L) return SnippetRange(0L, 0L)
    val length = defaultLengthMs.coerceIn(SNIPPET_MIN_DURATION_MS.coerceAtMost(durationMs), durationMs)
    val clampedPos = positionMs.coerceIn(0L, durationMs)
    val leadIn = (length / 3L).coerceAtMost(5_000L)
    val start = (clampedPos - leadIn).coerceIn(0L, (durationMs - length).coerceAtLeast(0L))
    return normalizeSnippetRange(start, start + length, durationMs)
}

internal fun applyDurationPreset(
    current: SnippetRange,
    presetLengthMs: Long,
    durationMs: Long
): SnippetRange {
    if (durationMs <= 0L) return SnippetRange(0L, 0L)
    val length = presetLengthMs.coerceIn(SNIPPET_MIN_DURATION_MS.coerceAtMost(durationMs), durationMs)
    val start = current.startMs.coerceIn(0L, (durationMs - length).coerceAtLeast(0L))
    return normalizeSnippetRange(start, start + length, durationMs)
}

internal fun shiftSnippetWindow(
    current: SnippetRange,
    deltaMs: Long,
    durationMs: Long
): SnippetRange {
    if (durationMs <= 0L) return SnippetRange(0L, 0L)
    val length = current.durationMs.coerceIn(SNIPPET_MIN_DURATION_MS.coerceAtMost(durationMs), durationMs)
    val newStart = (current.startMs + deltaMs).coerceIn(0L, (durationMs - length).coerceAtLeast(0L))
    return SnippetRange(newStart, (newStart + length).coerceAtMost(durationMs))
}

internal fun setSnippetStartTo(
    current: SnippetRange,
    positionMs: Long,
    durationMs: Long
): SnippetRange {
    if (durationMs <= 0L) return SnippetRange(0L, 0L)
    val minLen = SNIPPET_MIN_DURATION_MS.coerceAtMost(durationMs)
    val clampedPos = positionMs.coerceIn(0L, (durationMs - minLen).coerceAtLeast(0L))
    val newEnd = if (current.endMs >= clampedPos + minLen) {
        current.endMs.coerceAtMost(durationMs)
    } else {
        (clampedPos + minLen).coerceAtMost(durationMs)
    }
    return normalizeSnippetRange(clampedPos, newEnd, durationMs)
}

internal fun setSnippetEndTo(
    current: SnippetRange,
    positionMs: Long,
    durationMs: Long
): SnippetRange {
    if (durationMs <= 0L) return SnippetRange(0L, 0L)
    val minLen = SNIPPET_MIN_DURATION_MS.coerceAtMost(durationMs)
    val clampedPos = positionMs.coerceIn(minLen, durationMs)
    val newStart = if (current.startMs <= clampedPos - minLen) {
        current.startMs.coerceAtLeast(0L)
    } else {
        (clampedPos - minLen).coerceAtLeast(0L)
    }
    return normalizeSnippetRange(newStart, clampedPos, durationMs)
}

internal fun buildSnippetDisplayName(
    animeTitle: String,
    episodeNum: Int,
    startMs: Long,
    endMs: Long
): String {
    val cleanTitle = animeTitle
        .replace(Regex("[^A-Za-z0-9]+"), "_")
        .trim('_')
        .take(36)
        .ifBlank { "Anime" }
    val epTag = "Ep" + episodeNum.coerceAtLeast(0).toString().padStart(2, '0')
    val startTag = formatFilenameTimestamp(startMs)
    val endTag = formatFilenameTimestamp(endMs)
    return "Nanami_${cleanTitle}_${epTag}_${startTag}-${endTag}.mp4"
}

internal fun formatFilenameTimestamp(ms: Long): String {
    val totalSec = (ms.coerceAtLeast(0L) / 1000L)
    val hours = totalSec / 3600L
    val mins = (totalSec % 3600L) / 60L
    val secs = totalSec % 60L
    return if (hours > 0L) {
        "%dh%02dm%02ds".format(hours, mins, secs)
    } else {
        "%02dm%02ds".format(mins, secs)
    }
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

@OptIn(UnstableApi::class)
internal class SnippetExporter(private val context: Context) {

    @Volatile
    private var activeTransformer: Transformer? = null

    fun cancel() {
        val t = activeTransformer
        activeTransformer = null
        if (t != null) {
            CoroutineScope(Dispatchers.Main.immediate).launch {
                runCatching { t.cancel() }
            }
        }
    }

    suspend fun exportToGallery(
        videoUri: Uri,
        mimeType: String?,
        headers: Map<String, String>,
        animeTitle: String,
        episodeNum: Int,
        range: SnippetRange,
        audioSelection: ClipAudioSelection = ClipAudioSelection(),
        burnSubtitles: Boolean = true,
        externalSubtitleUrl: String? = null,
        externalSubtitleHeaders: Map<String, String> = emptyMap(),
        fallbackSubtitleCues: List<BurnInCue> = emptyList(),
        subtitleBlackFill: Boolean = true,
        subtitleSize: String = "MEDIUM",
        albumSubdir: String = "Nanami Anime",
        customDisplayName: String? = null,
        onProgress: (SnippetExportState.Exporting) -> Unit
    ): SnippetExportState.Saved {
        val appContext = context.applicationContext
        val cacheDir = File(appContext.cacheDir, "snippets").apply { mkdirs() }
        val tempFile = File(cacheDir, "clip_${System.currentTimeMillis()}.mp4")
        val displayName = customDisplayName?.takeIf { it.isNotBlank() }
            ?: buildSnippetDisplayName(animeTitle, episodeNum, range.startMs, range.endMs)

        try {
            val clipCues = if (burnSubtitles) {
                onProgress(SnippetExportState.Exporting(null, "Loading subtitles…"))
                val fetched = if (!externalSubtitleUrl.isNullOrBlank()) {
                    withContext(Dispatchers.IO) {
                        fetchExternalSubtitleCues(externalSubtitleUrl, externalSubtitleHeaders)
                    }
                } else {
                    emptyList()
                }
                val sourceCues = if (fetched.isNotEmpty()) fetched else fallbackSubtitleCues
                sourceCues.filter { it.endMs >= range.startMs - 500L && it.startMs <= range.endMs + 500L }
            } else {
                emptyList()
            }

            onProgress(
                SnippetExportState.Exporting(
                    null,
                    if (clipCues.isNotEmpty()) "Preparing clip with subtitles…" else "Preparing clip…"
                )
            )

            withContext(Dispatchers.Main.immediate) {
                runTransformer(
                    appContext = appContext,
                    videoUri = videoUri,
                    mimeType = mimeType,
                    headers = headers,
                    range = range,
                    audioSelection = audioSelection,
                    clipCues = clipCues,
                    subtitleBlackFill = subtitleBlackFill,
                    subtitleSize = subtitleSize,
                    outputPath = tempFile.absolutePath,
                    onProgress = onProgress
                )
            }

            if (!tempFile.exists() || tempFile.length() <= 0L) {
                throw IllegalStateException("Exported snippet file was empty.")
            }

            onProgress(SnippetExportState.Exporting(100, "Saving to Gallery…"))
            val (savedUri, galleryPath) = withContext(Dispatchers.IO) {
                saveMp4ToGallery(appContext, tempFile, displayName, albumSubdir)
            }

            return SnippetExportState.Saved(
                displayName = displayName,
                galleryPath = galleryPath,
                savedUri = savedUri
            )
        } finally {
            activeTransformer = null
            runCatching { if (tempFile.exists()) tempFile.delete() }
        }
    }

    private suspend fun runTransformer(
        appContext: Context,
        videoUri: Uri,
        mimeType: String?,
        headers: Map<String, String>,
        range: SnippetRange,
        audioSelection: ClipAudioSelection,
        clipCues: List<BurnInCue>,
        subtitleBlackFill: Boolean,
        subtitleSize: String,
        outputPath: String,
        onProgress: (SnippetExportState.Exporting) -> Unit
    ) {
        val baseDataSource = DefaultDataSource.Factory(
            appContext,
            DefaultHttpDataSource.Factory().setReadTimeoutMs(STREAM_READ_TIMEOUT_MS)
        )
        val dataSourceFactory = if (headers.isEmpty()) {
            baseDataSource
        } else {
            ResolvingDataSource.Factory(baseDataSource) { request ->
                request.withAdditionalHeaders(headers)
            }
        }
        val mediaSourceFactory = AudioSelectingMediaSourceFactory(
            delegate = DefaultMediaSourceFactory(dataSourceFactory),
            audioSelection = audioSelection
        )
        val assetLoaderFactory = ExoPlayerAssetLoader.Factory(
            appContext,
            DefaultDecoderFactory.Builder(appContext).build(),
            Clock.DEFAULT,
            mediaSourceFactory
        )

        val mediaItemBuilder = MediaItem.Builder()
            .setUri(videoUri)
            .setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder()
                    .setStartPositionMs(range.startMs)
                    .setEndPositionMs(range.endMs)
                    .build()
            )
        if (!mimeType.isNullOrBlank()) {
            mediaItemBuilder.setMimeType(mimeType)
        }
        val editedBuilder = EditedMediaItem.Builder(mediaItemBuilder.build())
            .setRemoveAudio(false)
            .setRemoveVideo(false)
        if (clipCues.isNotEmpty()) {
            val subtitleOverlay = SubtitleBitmapOverlay(
                cues = clipCues,
                clipStartMs = range.startMs,
                blackFill = subtitleBlackFill,
                subtitleSize = subtitleSize
            )
            editedBuilder.setEffects(
                Effects(
                    emptyList(),
                    listOf(OverlayEffect(ImmutableList.of(subtitleOverlay)))
                )
            )
        }
        val editedMediaItem = editedBuilder.build()

        var progressJob: Job? = null
        try {
            suspendCancellableCoroutine<Unit> { cont ->
                val transformer = Transformer.Builder(appContext)
                    .setAssetLoaderFactory(assetLoaderFactory)
                    .setVideoMimeType(MimeTypes.VIDEO_H264)
                    .setAudioMimeType(MimeTypes.AUDIO_AAC)
                    .addListener(object : Transformer.Listener {
                        override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                            progressJob?.cancel()
                            if (cont.isActive) cont.resume(Unit)
                        }

                        override fun onError(
                            composition: Composition,
                            exportResult: ExportResult,
                            exportException: ExportException
                        ) {
                            progressJob?.cancel()
                            if (cont.isActive) cont.resumeWithException(exportException)
                        }
                    })
                    .build()

                activeTransformer = transformer
                cont.invokeOnCancellation {
                    progressJob?.cancel()
                    runCatching { transformer.cancel() }
                    activeTransformer = null
                }

                transformer.start(editedMediaItem, outputPath)

                val holder = ProgressHolder()
                progressJob = CoroutineScope(Dispatchers.Main.immediate).launch {
                    while (isActive && cont.isActive) {
                        val state = runCatching { transformer.getProgress(holder) }
                            .getOrDefault(Transformer.PROGRESS_STATE_NOT_STARTED)
                        when (state) {
                            Transformer.PROGRESS_STATE_AVAILABLE -> {
                                val pct = holder.progress.coerceIn(0, 99)
                                onProgress(SnippetExportState.Exporting(pct, "Encoding MP4… $pct%"))
                            }
                            Transformer.PROGRESS_STATE_WAITING_FOR_AVAILABILITY -> {
                                onProgress(SnippetExportState.Exporting(null, "Buffering clip…"))
                            }
                            else -> Unit
                        }
                        delay(150L)
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            progressJob?.cancel()
        }
    }

    private fun saveMp4ToGallery(
        appContext: Context,
        sourceFile: File,
        displayName: String,
        albumSubdir: String = "Nanami Anime"
    ): Pair<Uri?, String> {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = appContext.contentResolver
            val relativePath = "${Environment.DIRECTORY_MOVIES}/$albumSubdir"
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, displayName)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, relativePath)
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val itemUri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create Gallery entry.")

            try {
                resolver.openOutputStream(itemUri)?.use { out ->
                    sourceFile.inputStream().use { input ->
                        input.copyTo(out, bufferSize = 64 * 1024)
                    }
                } ?: throw IllegalStateException("Could not write snippet to Gallery.")

                val publishValues = ContentValues().apply {
                    put(MediaStore.Video.Media.IS_PENDING, 0)
                }
                resolver.update(itemUri, publishValues, null, null)
                return itemUri to "$relativePath/$displayName"
            } catch (e: Exception) {
                runCatching { resolver.delete(itemUri, null, null) }
                throw e
            }
        } else {
            @Suppress("DEPRECATION")
            val moviesDir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_MOVIES)
            val targetDir = File(moviesDir, albumSubdir).apply { mkdirs() }
            val destFile = File(targetDir, displayName)
            sourceFile.copyTo(destFile, overwrite = true)
            MediaScannerConnection.scanFile(
                appContext,
                arrayOf(destFile.absolutePath),
                arrayOf("video/mp4"),
                null
            )
            return Uri.fromFile(destFile) to "Movies/$albumSubdir/$displayName"
        }
    }
}

@OptIn(UnstableApi::class)
private class AudioSelectingMediaSourceFactory(
    private val delegate: MediaSource.Factory,
    private val audioSelection: ClipAudioSelection
) : MediaSource.Factory {
    override fun setDrmSessionManagerProvider(
        drmSessionManagerProvider: DrmSessionManagerProvider
    ): MediaSource.Factory {
        delegate.setDrmSessionManagerProvider(drmSessionManagerProvider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(
        loadErrorHandlingPolicy: LoadErrorHandlingPolicy
    ): MediaSource.Factory {
        delegate.setLoadErrorHandlingPolicy(loadErrorHandlingPolicy)
        return this
    }

    override fun getSupportedTypes(): IntArray = delegate.supportedTypes

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        return AudioSelectingMediaSource(
            mediaSource = delegate.createMediaSource(mediaItem),
            audioSelection = audioSelection
        )
    }
}

@OptIn(UnstableApi::class)
private class AudioSelectingMediaSource(
    mediaSource: MediaSource,
    private val audioSelection: ClipAudioSelection
) : WrappingMediaSource(mediaSource) {
    override fun createPeriod(
        id: MediaSource.MediaPeriodId,
        allocator: Allocator,
        startPositionUs: Long
    ): MediaPeriod {
        return AudioSelectingMediaPeriod(
            delegate = mediaSource.createPeriod(id, allocator, startPositionUs),
            audioSelection = audioSelection
        )
    }

    override fun releasePeriod(mediaPeriod: MediaPeriod) {
        val unwrapped = (mediaPeriod as? AudioSelectingMediaPeriod)?.delegate ?: mediaPeriod
        mediaSource.releasePeriod(unwrapped)
    }
}

@OptIn(UnstableApi::class)
private class AudioSelectingMediaPeriod(
    val delegate: MediaPeriod,
    private val audioSelection: ClipAudioSelection
) : MediaPeriod {

    private var cachedFilteredGroups: TrackGroupArray? = null
    private var winningAudioGroup: TrackGroup? = null
    private var winningAudioTrackIndex: Int = 0

    override fun prepare(callback: MediaPeriod.Callback, positionUs: Long) {
        delegate.prepare(
            object : MediaPeriod.Callback {
                override fun onPrepared(mediaPeriod: MediaPeriod) {
                    cachedFilteredGroups = null
                    winningAudioGroup = null
                    callback.onPrepared(this@AudioSelectingMediaPeriod)
                }

                override fun onContinueLoadingRequested(source: MediaPeriod) {
                    callback.onContinueLoadingRequested(this@AudioSelectingMediaPeriod)
                }
            },
            positionUs
        )
    }

    override fun maybeThrowPrepareError() = delegate.maybeThrowPrepareError()

    override fun getTrackGroups(): TrackGroupArray {
        cachedFilteredGroups?.let { return it }
        val original = delegate.trackGroups
        val audioCandidates = mutableListOf<ClipAudioTrackCandidate>()
        var flatAudioIdx = 0
        for (groupIdx in 0 until original.length) {
            val group = original.get(groupIdx)
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (trackIdx in 0 until group.length) {
                val fmt = group.getFormat(trackIdx)
                audioCandidates.add(
                    ClipAudioTrackCandidate(
                        groupIndex = groupIdx,
                        trackIndex = trackIdx,
                        flatAudioIndex = flatAudioIdx++,
                        id = fmt.id,
                        language = fmt.language,
                        label = fmt.label
                    )
                )
            }
        }
        if (audioCandidates.size <= 1) {
            cachedFilteredGroups = original
            return original
        }
        val winner = selectPreferredClipAudioCandidate(audioCandidates, audioSelection)
        if (winner == null) {
            cachedFilteredGroups = original
            return original
        }

        val keptGroups = mutableListOf<TrackGroup>()
        for (groupIdx in 0 until original.length) {
            val group = original.get(groupIdx)
            if (group.type != C.TRACK_TYPE_AUDIO || groupIdx == winner.groupIndex) {
                keptGroups.add(group)
            }
        }
        winningAudioGroup = original.get(winner.groupIndex)
        winningAudioTrackIndex = winner.trackIndex
        val filtered = TrackGroupArray(*keptGroups.toTypedArray())
        cachedFilteredGroups = filtered
        return filtered
    }

    override fun getStreamKeys(trackSelections: List<ExoTrackSelection>): List<StreamKey> =
        delegate.getStreamKeys(trackSelections)

    override fun selectTracks(
        selections: Array<ExoTrackSelection?>,
        mayRetainStreamFlags: BooleanArray,
        streams: Array<SampleStream?>,
        streamResetFlags: BooleanArray,
        positionUs: Long
    ): Long {
        val targetGroup = winningAudioGroup
        val adjusted = if (targetGroup != null && targetGroup.length > 1) {
            Array(selections.size) { idx ->
                val sel = selections[idx]
                if (sel != null && sel.trackGroup == targetGroup) {
                    FixedTrackSelection(targetGroup, winningAudioTrackIndex)
                } else {
                    sel
                }
            }
        } else {
            selections
        }
        return delegate.selectTracks(adjusted, mayRetainStreamFlags, streams, streamResetFlags, positionUs)
    }

    override fun discardBuffer(positionUs: Long, toKeyframe: Boolean) =
        delegate.discardBuffer(positionUs, toKeyframe)

    override fun readDiscontinuity(): Long = delegate.readDiscontinuity()

    override fun seekToUs(positionUs: Long): Long = delegate.seekToUs(positionUs)

    override fun getAdjustedSeekPositionUs(positionUs: Long, seekParameters: SeekParameters): Long =
        delegate.getAdjustedSeekPositionUs(positionUs, seekParameters)

    override fun getBufferedPositionUs(): Long = delegate.getBufferedPositionUs()

    override fun getNextLoadPositionUs(): Long = delegate.getNextLoadPositionUs()

    override fun continueLoading(loadingInfo: LoadingInfo): Boolean =
        delegate.continueLoading(loadingInfo)

    override fun isLoading(): Boolean = delegate.isLoading()

    override fun reevaluateBuffer(positionUs: Long) = delegate.reevaluateBuffer(positionUs)
}
