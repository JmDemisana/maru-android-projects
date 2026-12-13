package io.maru.movies

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.IBinder
import android.os.SystemClock
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import io.maru.manime.cast.NanamiCastSubtitleHelper
import io.maru.manime.extensions.StremioAddonClient
import io.maru.manime.extensions.StremioStreamResult
import io.maru.manime.readResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

class MoviesDownloadService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val vault = MoviesDownloadVault
    private lateinit var notifications: NotificationManager
    private var worker: Job? = null
    private var seedingJob: Job? = null
    private var latestStartId = 0

    override fun onCreate() {
        super.onCreate()
        vault.ensureNetworkMonitor(applicationContext)
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Offline downloads", NotificationManager.IMPORTANCE_LOW),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        latestStartId = startId
        if (intent?.action == STOP_SEEDING) {
            seedingJob?.cancel()
            stopIfIdle()
            return START_NOT_STICKY
        }
        if (intent?.action == PAUSE) {
            val key = intent.getStringExtra(EXTRA_KEY)
            scope.launch {
                try {
                    if (key != null) vault.pause(applicationContext, key)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Could not pause the download", error)
                } finally {
                    stopIfIdle()
                }
            }
            return START_NOT_STICKY
        }
        if (intent?.action == CANCEL) {
            val key = intent.getStringExtra(EXTRA_KEY)
            scope.launch {
                try {
                    if (key != null) vault.cancel(applicationContext, key)
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Could not cancel the download", error)
                } finally {
                    stopIfIdle()
                }
            }
            return START_NOT_STICKY
        }
        if (worker?.isActive != true) {
            startForeground(NOTIFICATION_ID, notification(null, "Preparing download queue…"))
            worker = scope.launch {
                try {
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val item = vault.takeNext(applicationContext) ?: break
                        val networkPaused = transfer(item)
                        if (networkPaused) {
                            // Stop pulling remaining queued items so a batch NEVER fail-cascades offline!
                            break
                        }
                    }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Unable to read the download queue", error)
                } finally {
                    if (seedingJob?.isActive == true) {
                        notifications.notify(NOTIFICATION_ID, notification(null, "Seeding on Wi-Fi", isSeeding = true))
                    } else {
                        stopSelfResult(latestStartId)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Move active work cleanly to PAUSED so staging progress is never destroyed on Android 14+ FGS timeout!
        val active = vault.items.value.filter { it.state == MovieDownloadState.DOWNLOADING }
        worker?.cancel()
        seedingJob?.cancel()
        scope.launch(NonCancellable) {
            active.forEach { runCatching { vault.pause(applicationContext, it.key) } }
            stopSelf()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Returns true if the queue was cleanly suspended waiting for network/Wi-Fi. */
    private suspend fun transfer(item: MovieDownload): Boolean = supervisorScope {
        val context = applicationContext
        val task = async(Dispatchers.IO) {
            fetchDownload(
                context = context,
                item = item,
                subtitleScope = scope,
                offerSeed = ::offerSeed,
                report = { message, progress ->
                    vault.progress(item, message, progress)
                    if (vault.isCurrent(item)) notifications.notify(NOTIFICATION_ID, notification(item, message, progress))
                },
            )
        }
        val cancellation = launch {
            vault.items.first { !vault.isCurrent(item) }
            if (vault.items.value.none { it.key == item.key && it.state == MovieDownloadState.COMPLETE }) {
                task.cancel()
            }
        }
        try {
            task.await()
            false
        } catch (wait: DownloadWaitException) {
            withContext(NonCancellable) {
                vault.markWaiting(context, item, wait.wifiOnly, wait.message.orEmpty())
                vault.markQueuedAsWaiting(context, wait.wifiOnly, wait.message.orEmpty())
            }
            true
        } catch (error: CancellationException) {
            // Check if the item was explicitly PAUSED or CANCELLED by the user; do NOT overwrite with FAILED!
            val currentRow = vault.items.value.firstOrNull { it.key == item.key }
            if (currentRow?.state == MovieDownloadState.DOWNLOADING) {
                withContext(NonCancellable) {
                    vault.pause(context, item.key)
                }
            }
            currentCoroutineContext().ensureActive()
            false
        } catch (error: Exception) {
            // If network dropped mid-stream and caused an IOException, cleanly suspend into WAITING_FOR_NETWORK instead of FAILED!
            val networkCheck = checkDownloadNetwork(context)
            if (networkCheck != null) {
                withContext(NonCancellable) {
                    vault.markWaiting(context, item, networkCheck.wifiOnly, networkCheck.message.orEmpty())
                    vault.markQueuedAsWaiting(context, networkCheck.wifiOnly, networkCheck.message.orEmpty())
                }
                true
            } else {
                Log.w(TAG, "Download failed for ${item.key}", error)
                safelyFail(item, (error as? MovieDownloadException)?.message ?: "Couldn't save the video. Tap Retry to try again.")
                false
            }
        } catch (error: LinkageError) {
            Log.w(TAG, "Download engine unavailable", error)
            safelyFail(item, "Offline downloads are unavailable on this device.")
            false
        } finally {
            cancellation.cancel()
        }
    }

    private suspend fun offerSeed(torrent: MovieTorrentTransfer, savedFile: File, staging: File): Boolean =
        withContext(NonCancellable + Dispatchers.Main.immediate) {
            val context = applicationContext
            if (!scope.isActive || seedingJob?.isActive == true || !maySeed(context) || !torrent.file.isFile) {
                return@withContext false
            }
            val job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    withContext(Dispatchers.IO) { torrent.seed { savedFile.isFile && maySeed(context) } }
                } catch (error: Exception) {
                    if (error is CancellationException) throw error
                    Log.w(TAG, "Could not seed downloaded video", error)
                } finally {
                    withContext(NonCancellable + Dispatchers.IO) {
                        torrent.stop()
                        staging.deleteRecursively()
                    }
                }
            }
            seedingJob = job
            job.invokeOnCompletion {
                scope.launch {
                    if (seedingJob === job) seedingJob = null
                    stopIfIdle()
                }
            }
            true
        }

    private fun stopIfIdle() {
        if (worker?.isActive != true && seedingJob?.isActive != true) stopSelfResult(latestStartId)
    }

    private suspend fun safelyFail(item: MovieDownload, message: String) {
        try {
            vault.fail(applicationContext, item, message)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            Log.w(TAG, "Unable to record a failed download", error)
        }
    }

    private fun notification(
        item: MovieDownload?,
        message: String,
        progress: MovieDownloadProgress? = null,
        isSeeding: Boolean = false,
    ): Notification {
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        val launch = Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
        val percent = progress?.fraction?.times(100)?.roundToInt()?.coerceIn(0, 99)
        val notifTitle = item?.let { dl ->
            if (dl.episode != null) "${dl.title.title} · ${dl.label}" else dl.title.title
        } ?: "Nanami Movies"
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(notifTitle)
            .setContentText(message)
            .setContentIntent(PendingIntent.getActivity(this, 0, launch, flags))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setProgress(if (isSeeding) 0 else 100, percent ?: 0, percent == null && !isSeeding)
            .apply {
                if (item != null) {
                    val pauseIntent = Intent(this@MoviesDownloadService, MoviesDownloadService::class.java)
                        .setAction(PAUSE).putExtra(EXTRA_KEY, item.key)
                    addAction(
                        android.R.drawable.ic_media_pause,
                        "Pause",
                        PendingIntent.getService(this@MoviesDownloadService, item.key.hashCode() + 1, pauseIntent, flags),
                    )
                    val cancelIntent = Intent(this@MoviesDownloadService, MoviesDownloadService::class.java)
                        .setAction(CANCEL).putExtra(EXTRA_KEY, item.key)
                    addAction(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        "Cancel",
                        PendingIntent.getService(this@MoviesDownloadService, item.key.hashCode(), cancelIntent, flags),
                    )
                }
                if (isSeeding) {
                    val stop = Intent(this@MoviesDownloadService, MoviesDownloadService::class.java).setAction(STOP_SEEDING)
                    addAction(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        "Stop seeding",
                        PendingIntent.getService(this@MoviesDownloadService, 0, stop, flags),
                    )
                }
            }.build()
    }

    private companion object {
        const val TAG = "MoviesDownloadService"
        const val CHANNEL_ID = "movies_offline_downloads"
        const val NOTIFICATION_ID = 7052
        const val PAUSE = "io.maru.movies.action.PAUSE_DOWNLOAD"
        const val CANCEL = "io.maru.movies.action.CANCEL_DOWNLOAD"
        const val STOP_SEEDING = "io.maru.movies.action.STOP_SEEDING"
        const val EXTRA_KEY = "download_key"
    }
}

private val downloadHttp = OkHttpClient.Builder()
    .connectTimeout(14, TimeUnit.SECONDS)
    .readTimeout(25, TimeUnit.SECONDS)
    .followSslRedirects(false)
    .build()

private suspend fun fetchDownload(
    context: Context,
    item: MovieDownload,
    subtitleScope: CoroutineScope,
    offerSeed: suspend (MovieTorrentTransfer, File, File) -> Boolean,
    report: (String, MovieDownloadProgress?) -> Unit,
) {
    requireDownloadNetwork(context)
    report("Finding sources…", item.progress)
    // Preserve findMovieSources quality, remux, and bonus-extra filtering!
    val candidates = findMovieSources(
        title = item.title,
        episode = item.episode,
        context = context,
        preferredQuality = MoviesPreferences.preferredQuality(context),
    ).filter { it.downloadUrl() != null || it.magnetUri() != null }
        .distinctBy { it.url ?: "${it.infoHash}:${it.fileIdx}" }
        .take(5)
    if (candidates.isEmpty()) throw MovieDownloadException("No source offers an offline video file for this title.")

    // Deduplicate 2-in-1 / 3-in-1 episode packs across ALL top candidates!
    val knownEpisodes = item.title.episodes.ifEmpty { MoviesDownloadVault.knownEpisodesFor(item.title.imdbId) }
    if (item.episode != null) {
        for (cand in candidates) {
            val dedupKey = streamDedupKey(cand) ?: continue
            val existing = MoviesDownloadVault.findCompletedBySourceKey(
                item.title.imdbId,
                item.episode.season,
                dedupKey,
            )
            if (existing != null && MoviesDownloadVault.completedFile(context, existing) != null) {
                val cov = detectMultiEpisodeCoverage(cand, item.episode, knownEpisodes)
                if (MoviesDownloadVault.linkCoveredEpisode(
                        context = context,
                        existingKey = existing.key,
                        redundantItem = item,
                        extraEpisode = item.episode.episode,
                        segmentLabel = cov?.segmentLabel,
                    )
                ) {
                    return
                }
            }
        }
    }

    var failure = "Couldn't connect to the available download sources."
    val staging = MoviesDownloadVault.itemStagingDir(context, item.key)
    for ((index, candidate) in candidates.withIndex()) {
        currentCoroutineContext().ensureActive()
        requireDownloadNetwork(context)
        var torrent: MovieTorrentTransfer? = null
        var retainedForSeed = false
        var keepStagingForResume = false
        try {
            val attempt = "Source ${index + 1} of ${candidates.size}"
            report("Connecting · $attempt", item.progress)
            val progress: (MovieDownloadProgress) -> Unit = { stats ->
                requireDownloadNetwork(context)
                val speed = stats.speed.takeIf { it > 0 }?.let { "${Formatter.formatFileSize(context, it)}/s" }
                val percent = stats.fraction?.times(100)?.roundToInt()?.coerceIn(0, 99)?.let { "$it%" }
                val details = listOfNotNull(percent, speed).joinToString(" · ")
                report(details.ifBlank { "Starting download · $attempt" }, stats)
            }
            val direct = candidate.downloadUrl()
            val file = if (direct != null) {
                downloadMovieFile(staging, candidate, direct, progress)
            } else {
                val transfer = downloadMoviesTorrent(staging, candidate, item.episode, MoviesDownloadVault.torrentSpeedKib(context), progress)
                torrent = transfer
                transfer.file
            }
            currentCoroutineContext().ensureActive()
            val seeding = torrent?.takeIf { maySeed(context) }
            if (seeding == null) {
                torrent?.stop()
                torrent = null
            }
            val rawCoverage = detectMultiEpisodeCoverage(candidate, item.episode, knownEpisodes)
            val coverage = when {
                rawCoverage != null && item.episode != null && rawCoverage.segmentLabel.isNullOrBlank() -> {
                    MoviesSeasonPairingResolver.cachedCoverageForFile(
                        item.title.imdbId,
                        item.episode.season,
                        rawCoverage.fileEpisodes,
                    ) ?: rawCoverage
                }
                rawCoverage != null -> rawCoverage
                item.episode != null -> {
                    detectSingleSlotRemap(candidates, item.episode, knownEpisodes)
                        ?: MoviesSeasonPairingResolver.cachedCoverageForAnchor(
                            item.title.imdbId,
                            item.episode.season,
                            item.episode.episode,
                        )?.takeIf { it.isRemapped }
                }
                else -> null
            }
            val segmentThumb = coverage?.takeIf { it.isRemapped }?.episodes?.firstOrNull()?.let { firstEpNum ->
                knownEpisodes.firstOrNull { it.season == item.episode?.season && it.episode == firstEpNum }?.thumbnail
            }
            val dedupKey = streamDedupKey(candidate)
            val savedFile = MoviesDownloadVault.finish(
                context = context,
                item = item,
                source = file,
                preserveForSeed = seeding != null,
                coverage = coverage,
                segmentThumbnail = segmentThumb,
                sourceKey = dedupKey,
            )
            // Download subtitles non-blockingly with an 8s cap so the next queued episode starts immediately!
            subtitleScope.launch(Dispatchers.IO) {
                withTimeoutOrNull(8_000L) {
                    runCatching {
                        val tracks = candidate.subtitles.ifEmpty { findMovieSubtitles(item.title, item.episode) }
                        NanamiCastSubtitleHelper.saveDownloadedSubtitles(savedFile, tracks)
                    }
                }
            }
            if (seeding != null) {
                withContext(NonCancellable) { retainedForSeed = offerSeed(seeding, savedFile, staging) }
            }
            return
        } catch (wait: DownloadWaitException) {
            keepStagingForResume = true
            throw wait
        } catch (error: CancellationException) {
            keepStagingForResume = true
            throw error
        } catch (error: DownloadStorageException) {
            // Never overwrite storage-full with a generic source error!
            throw error
        } catch (error: Exception) {
            // If network dropped during transfer, keep staging & bubble up as DownloadWaitException!
            val netBlock = checkDownloadNetwork(context)
            if (netBlock != null) {
                keepStagingForResume = true
                throw netBlock
            }
            failure = (error as? MovieDownloadException)?.message ?: "The available download sources failed."
        } finally {
            if (!retainedForSeed) {
                torrent?.stop()
                if (!keepStagingForResume) {
                    // Clean partial staging only when moving on to a different candidate or after successful finish
                    staging.listFiles()?.forEach { it.deleteRecursively() }
                }
            }
        }
    }
    throw MovieDownloadException(failure)
}

private val contentRangeRegex = Regex("""bytes\s+(\d+)-(\d+)/(\d+|\*)""", RegexOption.IGNORE_CASE)

private suspend fun downloadMovieFile(
    staging: File,
    candidate: StremioStreamResult,
    url: HttpUrl,
    report: (MovieDownloadProgress) -> Unit,
): File {
    val pathExtension = url.pathSegments.lastOrNull()?.substringAfterLast('.', "")?.lowercase()
    val existingPart = staging.listFiles()?.firstOrNull { it.isFile && it.name.startsWith("video.") && it.name.endsWith(".part") }
    val existingLen = existingPart?.length()?.takeIf { it > 0L } ?: 0L

    val requestBuilder = Request.Builder().url(url).header("User-Agent", StremioAddonClient.BROWSER_UA)
    candidate.headers.filterKeys { !it.equals("Range", true) }.forEach { (name, value) -> requestBuilder.header(name, value) }
    if (existingLen > 0L) {
        requestBuilder.header("Range", "bytes=$existingLen-")
    }

    val ctx = currentCoroutineContext()
    return downloadHttp.newCall(requestBuilder.build()).readResponse { response ->
        val isPartial = response.code == 206
        if (response.code != 200 && !isPartial) {
            throw MovieDownloadException("The direct source returned HTTP ${response.code}.")
        }
        val body = response.body ?: throw MovieDownloadException("The direct source didn't return a video.")
        val mime = body.contentType()?.toString()?.substringBefore(';').orEmpty().lowercase()
        if (mime.startsWith("text/") || mime.endsWith("json") || mime.contains("mpegurl") || mime.contains("dash+xml")) {
            throw MovieDownloadException("This source can't be saved as an offline file.")
        }

        val extension = when (mime) {
            "video/webm" -> "webm"
            "video/x-matroska" -> "mkv"
            else -> pathExtension?.takeIf { it in directExtensions } ?: "mp4"
        }
        val partFile = File(staging, "video.$extension.part")
        if (existingPart != null && existingPart != partFile) {
            existingPart.delete()
        }

        var appendMode = false
        var startOffset = 0L
        var totalSize = body.contentLength()
        if (isPartial) {
            val cr = response.header("Content-Range")
            val m = cr?.let { contentRangeRegex.find(it) }
            val rangeStart = m?.groupValues?.get(1)?.toLongOrNull()
            val rangeTotal = m?.groupValues?.get(3)?.toLongOrNull()
            if (rangeStart != null && rangeStart == existingLen && partFile.isFile && partFile.length() == existingLen) {
                appendMode = true
                startOffset = existingLen
                totalSize = rangeTotal ?: if (body.contentLength() > 0L) existingLen + body.contentLength() else -1L
            } else {
                throw MovieDownloadException("The direct source returned an unexpected partial range.")
            }
        }

        val remainingNeeded = if (totalSize > 0L) (totalSize - startOffset).coerceAtLeast(0L) else -1L
        if (remainingNeeded > 0L && staging.usableSpace < remainingNeeded) throw DownloadStorageException()

        var written = startOffset
        var sampleTime = SystemClock.elapsedRealtime()
        var sampleBytes = startOffset
        body.byteStream().use { input ->
            FileOutputStream(partFile, appendMode).use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    ctx.ensureActive()
                    val count = input.read(buffer)
                    if (count == -1) break
                    output.write(buffer, 0, count)
                    written += count
                    val now = SystemClock.elapsedRealtime()
                    val elapsed = now - sampleTime
                    if (elapsed >= 800) {
                        report(MovieDownloadProgress(written, totalSize, (written - sampleBytes) * 1000L / elapsed))
                        sampleTime = now
                        sampleBytes = written
                    }
                }
                output.fd.sync()
            }
        }
        if (written == 0L || (totalSize > 0L && written != totalSize)) {
            throw IOException("The source ended before the full video downloaded.")
        }
        val finalFile = File(staging, "video.$extension")
        if (finalFile.exists()) finalFile.delete()
        if (!partFile.renameTo(finalFile)) {
            throw MovieDownloadException("Couldn't finalize downloaded video.")
        }
        finalFile
    }
}

private fun checkDownloadNetwork(context: Context): DownloadWaitException? {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    val capabilities = connectivity?.getNetworkCapabilities(connectivity.activeNetwork)
        ?: return DownloadWaitException(wifiOnly = false, message = "Waiting for internet…")
    val hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    if (!hasInternet) {
        return DownloadWaitException(wifiOnly = false, message = "Waiting for internet…")
    }
    if (!MoviesDownloadVault.allowCellular(context) && !capabilities.isWifiOrEthernet()) {
        return DownloadWaitException(wifiOnly = true, message = "Waiting for Wi-Fi…")
    }
    return null
}

private fun requireDownloadNetwork(context: Context) {
    checkDownloadNetwork(context)?.let { throw it }
}

private fun maySeed(context: Context): Boolean {
    if (!MoviesDownloadVault.seedOnWifi(context)) return false
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    return connectivity?.getNetworkCapabilities(connectivity.activeNetwork)?.isWifiOrEthernet() == true
}

private fun NetworkCapabilities.isWifiOrEthernet(): Boolean =
    hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)

private val directExtensions = setOf("mp4", "mkv", "webm", "m4v", "ts", "mov", "avi")

private fun StremioStreamResult.downloadUrl(): HttpUrl? = url?.toHttpUrlOrNull()?.takeIf { direct ->
    direct.isHttps && direct.pathSegments.lastOrNull()?.substringAfterLast('.')?.lowercase() !in setOf("m3u8", "mpd")
}
