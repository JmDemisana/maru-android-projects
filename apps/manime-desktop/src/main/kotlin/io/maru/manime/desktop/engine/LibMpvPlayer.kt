package io.maru.manime.desktop.engine

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import com.sun.jna.Callback
import com.sun.jna.Library
import com.sun.jna.Memory
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.Structure
import com.sun.jna.ptr.PointerByReference
import io.maru.manime.extensions.StremioAddonClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.ImageInfo
import org.json.JSONArray
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

@Structure.FieldOrder("event_id", "error", "reply_userdata", "data")
open class MpvEvent : Structure {
    @JvmField var event_id: Int = 0
    @JvmField var error: Int = 0
    @JvmField var reply_userdata: Long = 0L
    @JvmField var data: Pointer? = null

    constructor() : super()
    constructor(p: Pointer) : super(p) {
        read()
    }
}

@Structure.FieldOrder("reason", "error")
open class MpvEventEndFile : Structure {
    @JvmField var reason: Int = 0
    @JvmField var error: Int = 0

    constructor() : super()
    constructor(p: Pointer) : super(p) {
        read()
    }
}

@Structure.FieldOrder("type", "data")
open class MpvRenderParam : Structure {
    @JvmField var type: Int = 0
    @JvmField var data: Pointer? = null

    constructor() : super()
    constructor(p: Pointer) : super(p) {
        read()
    }
}

interface MpvRenderUpdateCallback : Callback {
    fun invoke(cbCtx: Pointer?)
}

internal interface LibMpvApi : Library {
    fun mpv_create(): Pointer?
    fun mpv_initialize(ctx: Pointer): Int
    fun mpv_set_option_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_command(ctx: Pointer, args: Array<String?>): Int
    fun mpv_set_property_string(ctx: Pointer, name: String, data: String): Int
    fun mpv_get_property_string(ctx: Pointer, name: String): Pointer?
    fun mpv_wait_event(ctx: Pointer, timeout: Double): Pointer?
    fun mpv_wakeup(ctx: Pointer)
    fun mpv_free(data: Pointer)
    fun mpv_terminate_destroy(ctx: Pointer)

    // Render API (<mpv/render.h>)
    fun mpv_render_context_create(res: PointerByReference, mpv: Pointer, params: MpvRenderParam): Int
    fun mpv_render_context_set_update_callback(ctx: Pointer, callback: MpvRenderUpdateCallback?, callbackCtx: Pointer?)
    fun mpv_render_context_update(ctx: Pointer): Long
    fun mpv_render_context_render(ctx: Pointer, params: MpvRenderParam): Int
    fun mpv_render_context_free(ctx: Pointer)

    companion object {
        const val MPV_EVENT_NONE = 0
        const val MPV_EVENT_SHUTDOWN = 1
        const val MPV_EVENT_END_FILE = 7
        const val MPV_EVENT_FILE_LOADED = 8
        const val MPV_END_FILE_REASON_EOF = 0
        const val MPV_END_FILE_REASON_ERROR = 4

        const val MPV_RENDER_PARAM_INVALID = 0
        const val MPV_RENDER_PARAM_API_TYPE = 1
        const val MPV_RENDER_PARAM_SW_SIZE = 17
        const val MPV_RENDER_PARAM_SW_FORMAT = 18
        const val MPV_RENDER_PARAM_SW_STRIDE = 19
        const val MPV_RENDER_PARAM_SW_POINTER = 20
        const val MPV_RENDER_UPDATE_FRAME = 1L
    }
}

data class MpvTrack(
    val id: Int,
    val type: String, // "audio" | "sub" | "video"
    val title: String?,
    val lang: String?,
    val codec: String?,
    val selected: Boolean,
    val external: Boolean,
    val externalFilename: String?
) {
    val displayLabel: String
        get() {
            val parts = mutableListOf<String>()
            if (!title.isNullOrBlank()) parts += title
            if (!lang.isNullOrBlank() && (title.isNullOrBlank() || !title.contains(lang, ignoreCase = true))) {
                parts += lang.uppercase(Locale.US)
            }
            if (parts.isEmpty()) parts += "Track #$id"
            if (external) parts += "External"
            return parts.joinToString(" • ")
        }
}

data class MpvPlaybackState(
    val available: Boolean = false,
    val ready: Boolean = false,
    val loaded: Boolean = false,
    val positionSec: Double = 0.0,
    val durationSec: Double = 0.0,
    val bufferedSec: Double = 0.0,
    val paused: Boolean = false,
    val buffering: Boolean = false,
    val eof: Boolean = false,
    val volume: Int = 100,
    val muted: Boolean = false,
    val speed: Double = 1.0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val cacheSpeedBps: Long = 0L,
    val audioTracks: List<MpvTrack> = emptyList(),
    val subTracks: List<MpvTrack> = emptyList(),
    val error: String? = null
)

data class RenderedVideoFrame(
    val image: ImageBitmap,
    val width: Int,
    val height: Int,
    val frameNumber: Long
)

data class DeferredExternalSubtitle(
    val url: String,
    val title: String
)

/**
 * Pure JVM + JNA libmpv engine rendering frames directly via mpv_render_context (SW API
 * backed by hardware D3D11VA decode via hwdec=auto-copy) into double-buffered Skia Bitmaps
 * for native Compose Canvas playback with full libass subtitle styling and zero HWND bugs.
 */
class LibMpvPlayer {
    private val _state = MutableStateFlow(MpvPlaybackState())
    val state: StateFlow<MpvPlaybackState> = _state.asStateFlow()

    private val _frame = MutableStateFlow<RenderedVideoFrame?>(null)
    val frame: StateFlow<RenderedVideoFrame?> = _frame.asStateFlow()

    private val commandExecutor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "NanamiMpvCmd").apply { isDaemon = true }
    }

    @Volatile private var api: LibMpvApi? = null
    @Volatile private var mpvHandle: Pointer? = null
    @Volatile private var renderContext: Pointer? = null
    @Volatile private var updateCallbackRef: MpvRenderUpdateCallback? = null

    private val closed = AtomicBoolean(false)
    private val renderSignal = Semaphore(0)
    private val targetWidth = AtomicInteger(1280)
    private val targetHeight = AtomicInteger(720)
    private val frameCounter = AtomicLong(0L)
    private val mediaGeneration = AtomicLong(0L)

    @Volatile private var hasActiveMedia = false
    @Volatile private var fileLoaded = false
    @Volatile private var lastError: String? = null
    @Volatile private var pendingSub: DeferredExternalSubtitle? = null
    @Volatile private var currentMediaUrl: String? = null
    @Volatile private var currentHeaders: Map<String, String> = emptyMap()

    private var eventThread: Thread? = null
    private var renderThread: Thread? = null

    fun initialize(): Boolean {
        if (mpvHandle != null) return true
        val loadedApi = loadLibMpv() ?: run {
            _state.value = _state.value.copy(
                available = false,
                error = "libmpv-2.dll could not be located next to Nanami Anime."
            )
            return false
        }
        api = loadedApi

        val handle = loadedApi.mpv_create() ?: run {
            _state.value = _state.value.copy(available = false, error = "mpv_create failed")
            return false
        }
        setOpt(loadedApi, handle, "vo", "libmpv")
        setOpt(loadedApi, handle, "hwdec", "auto-copy")
        setOpt(loadedApi, handle, "keep-open", "yes")
        setOpt(loadedApi, handle, "idle", "yes")
        setOpt(loadedApi, handle, "ytdl", "no")
        setOpt(loadedApi, handle, "cache", "yes")
        setOpt(loadedApi, handle, "demuxer-max-bytes", "140MiB")
        setOpt(loadedApi, handle, "demuxer-max-back-bytes", "45MiB")
        setOpt(loadedApi, handle, "sub-auto", "no")
        setOpt(loadedApi, handle, "subs-with-matching-audio", "no")
        setOpt(loadedApi, handle, "audio-client-name", "Nanami Anime")
        setOpt(loadedApi, handle, "user-agent", StremioAddonClient.BROWSER_UA)
        setOpt(loadedApi, handle, "volume-max", "150")
        setOpt(loadedApi, handle, "osd-level", "0")
        setOpt(loadedApi, handle, "sub-font", "Segoe UI")
        setOpt(loadedApi, handle, "sub-bold", "yes")
        setOpt(loadedApi, handle, "sub-border-size", "2.4")

        val initRc = loadedApi.mpv_initialize(handle)
        if (initRc < 0) {
            loadedApi.mpv_terminate_destroy(handle)
            _state.value = _state.value.copy(available = false, error = "mpv_initialize failed ($initRc)")
            return false
        }

        // Create software render context (MPV_RENDER_API_TYPE_SW = "sw")
        val apiTypeMem = Memory(3).apply { setString(0, "sw") }
        @Suppress("UNCHECKED_CAST")
        val params = MpvRenderParam().toArray(2) as Array<MpvRenderParam>
        params[0].type = LibMpvApi.MPV_RENDER_PARAM_API_TYPE
        params[0].data = apiTypeMem
        params[1].type = LibMpvApi.MPV_RENDER_PARAM_INVALID
        params[1].data = null
        params.forEach { it.write() }

        val ctxRef = PointerByReference()
        val rc = loadedApi.mpv_render_context_create(ctxRef, handle, params[0])
        if (rc < 0 || ctxRef.value == null) {
            loadedApi.mpv_terminate_destroy(handle)
            _state.value = _state.value.copy(available = false, error = "mpv_render_context_create failed ($rc)")
            return false
        }

        mpvHandle = handle
        renderContext = ctxRef.value

        val callback = object : MpvRenderUpdateCallback {
            override fun invoke(cbCtx: Pointer?) {
                if (!closed.get() && renderSignal.availablePermits() == 0) {
                    renderSignal.release()
                }
            }
        }
        updateCallbackRef = callback
        loadedApi.mpv_render_context_set_update_callback(ctxRef.value, callback, null)

        _state.value = _state.value.copy(available = true, ready = true, error = null)
        startRenderLoop(loadedApi, ctxRef.value)
        startEventLoop(loadedApi, handle)
        return true
    }

    fun setRenderTargetSize(widthPx: Int, heightPx: Int) {
        // Keep SW render target crisp while protecting iGPU/low-power CPUs (max 1600x900)
        val w = widthPx.coerceIn(320, 1600)
        val h = heightPx.coerceIn(180, 900)
        val prevW = targetWidth.getAndSet(w)
        val prevH = targetHeight.getAndSet(h)
        if ((prevW != w || prevH != h) && renderSignal.availablePermits() == 0) {
            renderSignal.release()
        }
    }

    fun loadMedia(
        url: String,
        headers: Map<String, String> = emptyMap(),
        startSec: Double = 0.0,
        volume: Int = 100,
        muted: Boolean = false,
        speed: Double = 1.0,
        externalSubtitle: DeferredExternalSubtitle? = null,
        subtitleScale: Float = 1.0f,
        subtitleMarginY: Int = 26,
        subtitleColorHex: String = "#FFFFFF",
        subtitleBgOpacity: Float = 0.45f
    ) {
        val gen = mediaGeneration.incrementAndGet()
        currentMediaUrl = url
        currentHeaders = headers
        pendingSub = externalSubtitle
        fileLoaded = false
        hasActiveMedia = true
        lastError = null
        _state.value = _state.value.copy(
            loaded = false,
            positionSec = startSec.coerceAtLeast(0.0),
            durationSec = 0.0,
            bufferedSec = 0.0,
            paused = false,
            buffering = true,
            eof = false,
            audioTracks = emptyList(),
            subTracks = emptyList(),
            error = null
        )

        submitMpv { a, h ->
            if (mediaGeneration.get() != gen) return@submitMpv
            applyHttpHeaders(a, h, headers)
            a.mpv_set_property_string(h, "volume", volume.coerceIn(0, 150).toString())
            a.mpv_set_property_string(h, "mute", if (muted) "yes" else "no")
            a.mpv_set_property_string(h, "speed", String.format(Locale.US, "%.2f", speed.coerceIn(0.5, 2.0)))
            applySubtitleStyleInternal(a, h, subtitleScale, subtitleMarginY, subtitleColorHex, subtitleBgOpacity)
            a.mpv_set_property_string(h, "start", if (startSec > 1.0) String.format(Locale.US, "%.2f", startSec) else "none")
            a.mpv_set_property_string(h, "pause", "no")
            runCmd(a, h, "loadfile", url, "replace")
        }
    }

    fun stopMedia() {
        mediaGeneration.incrementAndGet()
        hasActiveMedia = false
        fileLoaded = false
        pendingSub = null
        currentMediaUrl = null
        lastError = null
        _frame.value = null
        _state.value = _state.value.copy(
            loaded = false,
            positionSec = 0.0,
            durationSec = 0.0,
            bufferedSec = 0.0,
            paused = false,
            buffering = false,
            eof = false,
            audioTracks = emptyList(),
            subTracks = emptyList(),
            error = null
        )
        submitMpv { a, h -> runCmd(a, h, "stop") }
    }

    fun setPaused(paused: Boolean) {
        submitMpv { a, h -> a.mpv_set_property_string(h, "pause", if (paused) "yes" else "no") }
    }

    fun togglePlayPause() {
        submitMpv { a, h -> runCmd(a, h, "cycle", "pause") }
    }

    fun seekAbsolute(seconds: Double) {
        val target = seconds.coerceAtLeast(0.0)
        submitMpv { a, h -> runCmd(a, h, "seek", String.format(Locale.US, "%.3f", target), "absolute") }
    }

    fun seekRelative(deltaSec: Double) {
        submitMpv { a, h -> runCmd(a, h, "seek", String.format(Locale.US, "%.3f", deltaSec), "relative") }
    }

    fun setVolume(volume: Int) {
        val clamped = volume.coerceIn(0, 150)
        submitMpv { a, h -> a.mpv_set_property_string(h, "volume", clamped.toString()) }
    }

    fun setMuted(muted: Boolean) {
        submitMpv { a, h -> a.mpv_set_property_string(h, "mute", if (muted) "yes" else "no") }
    }

    fun setSpeed(speed: Double) {
        val clamped = speed.coerceIn(0.5, 2.0)
        submitMpv { a, h -> a.mpv_set_property_string(h, "speed", String.format(Locale.US, "%.2f", clamped)) }
    }

    fun selectAudioTrack(trackId: Int) {
        submitMpv { a, h -> a.mpv_set_property_string(h, "aid", trackId.toString()) }
    }

    fun selectSubtitleTrack(trackId: Int?) {
        submitMpv { a, h -> a.mpv_set_property_string(h, "sid", trackId?.toString() ?: "no") }
    }

    fun setSubtitleDelay(delaySec: Double) {
        submitMpv { a, h -> a.mpv_set_property_string(h, "sub-delay", String.format(Locale.US, "%.2f", delaySec)) }
    }

    fun applySubtitleStyle(scale: Float, marginY: Int, colorHex: String, bgOpacity: Float) {
        submitMpv { a, h -> applySubtitleStyleInternal(a, h, scale, marginY, colorHex, bgOpacity) }
    }

    /**
     * Loads an external subtitle safely: if the current media has already finished loading,
     * attaches immediately via sub-add; otherwise queues it until MPV_EVENT_FILE_LOADED so
     * loadfile never discards it.
     */
    fun loadExternalSubtitle(url: String, title: String) {
        if (url.isBlank()) return
        val deferred = DeferredExternalSubtitle(url, title)
        if (!fileLoaded) {
            pendingSub = deferred
            return
        }
        pendingSub = null
        submitMpv { a, h -> runCmd(a, h, "sub-add", url, "select", title) }
    }

    /**
     * Exports a social-media-friendly yuv420p H.264/AAC MP4 clip using an isolated offscreen
     * libmpv instance so live playback is never disturbed.
     */
    suspend fun exportClip(
        outputFile: File,
        startSec: Double,
        endSec: Double,
        burnSubTrackId: Int?,
        externalSubtitlePath: String? = null,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        val mediaUrl = currentMediaUrl ?: return@withContext Result.failure(IllegalStateException("No video loaded"))
        val loadedApi = api ?: return@withContext Result.failure(IllegalStateException("libmpv not initialized"))
        val clipDuration = (endSec - startSec).coerceAtLeast(1.0)
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) runCatching { outputFile.delete() }

        val enc = loadedApi.mpv_create()
            ?: return@withContext Result.failure(IllegalStateException("Could not create clip encoder"))
        var encodeErr: String? = null
        try {
            setOpt(loadedApi, enc, "hwdec", "no")
            setOpt(loadedApi, enc, "o", outputFile.absolutePath)
            setOpt(loadedApi, enc, "of", "mp4")
            setOpt(loadedApi, enc, "ofopts", "movflags=+faststart")
            setOpt(loadedApi, enc, "ovc", "libx264")
            setOpt(loadedApi, enc, "ovcopts", "pix_fmt=yuv420p,crf=21,preset=veryfast")
            setOpt(loadedApi, enc, "oac", "aac")
            setOpt(loadedApi, enc, "oacopts", "b=160k")
            setOpt(loadedApi, enc, "start", String.format(Locale.US, "%.3f", startSec.coerceAtLeast(0.0)))
            setOpt(loadedApi, enc, "end", String.format(Locale.US, "%.3f", endSec))
            setOpt(loadedApi, enc, "ytdl", "no")
            setOpt(loadedApi, enc, "sub-auto", "no")
            setOpt(loadedApi, enc, "user-agent", StremioAddonClient.BROWSER_UA)
            if (!externalSubtitlePath.isNullOrBlank()) {
                setOpt(loadedApi, enc, "sub-files", externalSubtitlePath)
                setOpt(loadedApi, enc, "sid", "1")
            } else if (burnSubTrackId != null && burnSubTrackId > 0) {
                setOpt(loadedApi, enc, "sid", burnSubTrackId.toString())
            } else {
                setOpt(loadedApi, enc, "sid", "no")
            }
            applyHttpHeaders(loadedApi, enc, currentHeaders)
            val rc = loadedApi.mpv_initialize(enc)
            if (rc < 0) {
                runCatching { loadedApi.mpv_terminate_destroy(enc) }
                return@withContext Result.failure(IllegalStateException("Clip encoder init failed ($rc)"))
            }
            runCmd(loadedApi, enc, "loadfile", mediaUrl, "replace")

            while (true) {
                val evPtr = loadedApi.mpv_wait_event(enc, 0.2)
                if (evPtr != null) {
                    val ev = MpvEvent(evPtr)
                    if (ev.event_id == LibMpvApi.MPV_EVENT_SHUTDOWN) break
                    if (ev.event_id == LibMpvApi.MPV_EVENT_END_FILE) {
                        if (ev.data != null) {
                            val end = MpvEventEndFile(ev.data!!)
                            if (end.reason == LibMpvApi.MPV_END_FILE_REASON_ERROR) {
                                encodeErr = "Clip export failed (mpv error ${end.error})"
                            }
                        }
                        break
                    }
                }
                val pos = getPropString(loadedApi, enc, "time-pos")?.toDoubleOrNull()
                if (pos != null) {
                    val pct = (((pos - startSec) / clipDuration) * 100.0).roundToInt().coerceIn(2, 98)
                    onProgress(pct)
                }
            }
        } catch (t: Throwable) {
            encodeErr = t.message ?: t.javaClass.simpleName
        } finally {
            // CRITICAL: terminate & destroy enc FIRST so libmpv flushes and writes the MP4 moov trailer!
            runCatching { loadedApi.mpv_terminate_destroy(enc) }
        }

        if (encodeErr != null) {
            runCatching { outputFile.delete() }
            Result.failure(IllegalStateException(encodeErr))
        } else if (!outputFile.isFile || outputFile.length() < 1024L) {
            runCatching { outputFile.delete() }
            Result.failure(IllegalStateException("Exported clip file was empty."))
        } else {
            onProgress(100)
            Result.success(outputFile)
        }
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        renderSignal.release()
        val a = api
        val h = mpvHandle
        val rctx = renderContext
        mpvHandle = null
        renderContext = null
        if (a != null && h != null) {
            runCatching { a.mpv_wakeup(h) }
        }
        runCatching { renderThread?.join(800) }
        runCatching { eventThread?.join(800) }
        if (a != null && rctx != null) {
            runCatching { a.mpv_render_context_set_update_callback(rctx, null, null) }
            runCatching { a.mpv_render_context_free(rctx) }
        }
        if (a != null && h != null) {
            runCatching { a.mpv_terminate_destroy(h) }
        }
        commandExecutor.shutdownNow()
        updateCallbackRef = null
    }

    private fun startRenderLoop(loadedApi: LibMpvApi, rctx: Pointer) {
        renderThread = Thread({
            var curW = 0
            var curH = 0
            var nativeBuf: Memory? = null
            var sizeMem: Memory? = null
            val formatMem = Memory(5).apply { setString(0, "bgr0") }
            val strideMem = Memory(Native.SIZE_T_SIZE.toLong())
            var byteBuffers = arrayOf(ByteArray(0), ByteArray(0))
            var skiaBitmaps: Array<Bitmap>? = null
            var imageInfo: ImageInfo? = null
            var bufferIndex = 0

            @Suppress("UNCHECKED_CAST")
            val renderParams = MpvRenderParam().toArray(5) as Array<MpvRenderParam>
            renderParams[0].type = LibMpvApi.MPV_RENDER_PARAM_SW_SIZE
            renderParams[1].type = LibMpvApi.MPV_RENDER_PARAM_SW_FORMAT
            renderParams[1].data = formatMem
            renderParams[2].type = LibMpvApi.MPV_RENDER_PARAM_SW_STRIDE
            renderParams[2].data = strideMem
            renderParams[3].type = LibMpvApi.MPV_RENDER_PARAM_SW_POINTER
            renderParams[4].type = LibMpvApi.MPV_RENDER_PARAM_INVALID
            renderParams[4].data = null

            while (!closed.get()) {
                try {
                    renderSignal.acquire()
                    if (closed.get()) break
                    val flags = loadedApi.mpv_render_context_update(rctx)
                    if ((flags and LibMpvApi.MPV_RENDER_UPDATE_FRAME) == 0L) continue
                    if (!hasActiveMedia) continue

                    val desiredW = targetWidth.get()
                    val desiredH = targetHeight.get()
                    if (desiredW != curW || desiredH != curH || nativeBuf == null || skiaBitmaps == null) {
                        curW = desiredW
                        curH = desiredH
                        val stride = curW * 4
                        val byteCount = stride * curH
                        nativeBuf = Memory(byteCount.toLong())
                        sizeMem = Memory(8).apply {
                            setInt(0, curW)
                            setInt(4, curH)
                        }
                        if (Native.SIZE_T_SIZE == 8) strideMem.setLong(0, stride.toLong())
                        else strideMem.setInt(0, stride)
                        byteBuffers = arrayOf(ByteArray(byteCount), ByteArray(byteCount))
                        val info = ImageInfo(curW, curH, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                        imageInfo = info
                        skiaBitmaps = arrayOf(
                            Bitmap().apply { allocPixels(info) },
                            Bitmap().apply { allocPixels(info) }
                        )
                        renderParams[0].data = sizeMem
                        renderParams[3].data = nativeBuf
                        renderParams.forEach { it.write() }
                    }

                    val rc = loadedApi.mpv_render_context_render(rctx, renderParams[0])
                    if (rc >= 0) {
                        val slot = bufferIndex and 1
                        bufferIndex++
                        val bytes = byteBuffers[slot]
                        nativeBuf!!.read(0, bytes, 0, bytes.size)
                        val stride = curW * 4
                        val info = imageInfo ?: ImageInfo(curW, curH, ColorType.BGRA_8888, ColorAlphaType.OPAQUE)
                        val bmp = skiaBitmaps!![slot]
                        bmp.installPixels(info, bytes, stride)
                        _frame.value = RenderedVideoFrame(
                            image = bmp.asComposeImageBitmap(),
                            width = curW,
                            height = curH,
                            frameNumber = frameCounter.incrementAndGet()
                        )
                    }
                } catch (_: InterruptedException) {
                    break
                } catch (_: Throwable) {
                }
            }
        }, "NanamiMpvRender").apply {
            isDaemon = true
            start()
        }
    }

    private fun startEventLoop(loadedApi: LibMpvApi, handle: Pointer) {
        eventThread = Thread({
            var lastPollMs = 0L
            while (!closed.get()) {
                try {
                    val evPtr = loadedApi.mpv_wait_event(handle, 0.2)
                    if (evPtr != null) {
                        val ev = MpvEvent(evPtr)
                        when (ev.event_id) {
                            LibMpvApi.MPV_EVENT_SHUTDOWN -> break
                            LibMpvApi.MPV_EVENT_FILE_LOADED -> {
                                fileLoaded = true
                                val sub = pendingSub
                                if (sub != null) {
                                    pendingSub = null
                                    submitMpv { a, h -> runCmd(a, h, "sub-add", sub.url, "select", sub.title) }
                                }
                            }
                            LibMpvApi.MPV_EVENT_END_FILE -> {
                                if (ev.data != null) {
                                    val end = MpvEventEndFile(ev.data!!)
                                    if (end.reason == LibMpvApi.MPV_END_FILE_REASON_ERROR) {
                                        lastError = when (end.error) {
                                            -13 -> "Video stream failed to load (network or codec error)."
                                            -14 -> "Unsupported video or container format."
                                            else -> "Video playback failed (mpv error ${end.error})."
                                        }
                                    }
                                }
                            }
                        }
                    }

                    val now = System.currentTimeMillis()
                    if (now - lastPollMs >= 220L) {
                        lastPollMs = now
                        publishSnapshot(loadedApi, handle)
                    }
                } catch (_: Throwable) {
                }
            }
        }, "NanamiMpvEvents").apply {
            isDaemon = true
            start()
        }
    }

    private fun publishSnapshot(loadedApi: LibMpvApi, handle: Pointer) {
        if (!hasActiveMedia) return
        val duration = getPropString(loadedApi, handle, "duration")?.toDoubleOrNull() ?: 0.0
        val position = getPropString(loadedApi, handle, "time-pos")?.toDoubleOrNull() ?: 0.0
        val buffered = getPropString(loadedApi, handle, "demuxer-cache-time")?.toDoubleOrNull() ?: position
        val paused = getPropString(loadedApi, handle, "pause") == "yes"
        val pausedForCache = getPropString(loadedApi, handle, "paused-for-cache") == "yes"
        val coreIdle = getPropString(loadedApi, handle, "core-idle") == "yes"
        val eof = getPropString(loadedApi, handle, "eof-reached") == "yes"
        val vol = getPropString(loadedApi, handle, "volume")?.toDoubleOrNull()?.roundToInt() ?: 100
        val muted = getPropString(loadedApi, handle, "mute") == "yes"
        val speed = getPropString(loadedApi, handle, "speed")?.toDoubleOrNull() ?: 1.0
        val vidW = getPropString(loadedApi, handle, "video-params/w")?.toIntOrNull() ?: 0
        val vidH = getPropString(loadedApi, handle, "video-params/h")?.toIntOrNull() ?: 0
        val cacheSpeed = getPropString(loadedApi, handle, "cache-speed")?.toDoubleOrNull()?.toLong() ?: 0L
        val tracks = parseTrackList(getPropString(loadedApi, handle, "track-list"))

        val isLoaded = fileLoaded || duration > 0.5 || vidW > 0
        val isBuffering = lastError == null && (!isLoaded || pausedForCache || (!paused && coreIdle && !eof))

        _state.value = MpvPlaybackState(
            available = true,
            ready = true,
            loaded = isLoaded,
            positionSec = position.coerceAtLeast(0.0),
            durationSec = duration.coerceAtLeast(0.0),
            bufferedSec = buffered.coerceAtLeast(position),
            paused = paused,
            buffering = isBuffering,
            eof = eof,
            volume = vol.coerceIn(0, 150),
            muted = muted,
            speed = speed,
            videoWidth = vidW,
            videoHeight = vidH,
            cacheSpeedBps = cacheSpeed.coerceAtLeast(0L),
            audioTracks = tracks.filter { it.type == "audio" },
            subTracks = tracks.filter { it.type == "sub" },
            error = lastError
        )
    }

    private fun submitMpv(block: (LibMpvApi, Pointer) -> Unit) {
        if (closed.get()) return
        commandExecutor.execute {
            val a = api ?: return@execute
            val h = mpvHandle ?: return@execute
            runCatching { block(a, h) }
        }
    }

    private fun applyHttpHeaders(a: LibMpvApi, h: Pointer, headers: Map<String, String>) {
        val ua = headers.entries.firstOrNull { it.key.equals("user-agent", true) }?.value
            ?: StremioAddonClient.BROWSER_UA
        val ref = headers.entries.firstOrNull { it.key.equals("referer", true) }?.value.orEmpty()
        a.mpv_set_property_string(h, "user-agent", ua)
        a.mpv_set_property_string(h, "referrer", ref)
        val extra = headers.entries
            .filterNot { it.key.equals("user-agent", true) || it.key.equals("referer", true) }
            .joinToString(",") { "${it.key}: ${it.value}" }
        a.mpv_set_property_string(h, "http-header-fields", extra)
    }

    private fun applySubtitleStyleInternal(
        a: LibMpvApi,
        h: Pointer,
        scale: Float,
        marginY: Int,
        colorHex: String,
        bgOpacity: Float
    ) {
        a.mpv_set_property_string(h, "sub-scale", String.format(Locale.US, "%.2f", scale.coerceIn(0.6f, 2.0f)))
        a.mpv_set_property_string(h, "sub-margin-y", marginY.coerceIn(0, 120).toString())
        val cleanHex = colorHex.trim().takeIf { it.startsWith("#") && it.length == 7 } ?: "#FFFFFF"
        a.mpv_set_property_string(h, "sub-color", cleanHex)
        val alpha = bgOpacity.coerceIn(0f, 1f)
        if (alpha > 0.01f) {
            // Override styled ASS/SSA fonts & border style so Black Fill always renders cleanly like Android.
            a.mpv_set_property_string(h, "sub-ass-override", "force")
            a.mpv_set_property_string(h, "sub-border-style", "background-box")
            a.mpv_set_property_string(h, "sub-border-size", "0")
            a.mpv_set_property_string(h, "sub-back-color", String.format(Locale.US, "0/0/0/%.2f", alpha))
        } else {
            a.mpv_set_property_string(h, "sub-ass-override", "scale")
            a.mpv_set_property_string(h, "sub-border-style", "outline-and-shadow")
            a.mpv_set_property_string(h, "sub-border-size", "2.4")
            a.mpv_set_property_string(h, "sub-back-color", "0/0/0/0.00")
        }
    }

    private fun setOpt(a: LibMpvApi, h: Pointer, key: String, value: String) {
        a.mpv_set_option_string(h, key, value)
    }

    private fun runCmd(a: LibMpvApi, h: Pointer, vararg args: String): Int {
        val nullTerminated = arrayOfNulls<String>(args.size + 1)
        for (i in args.indices) nullTerminated[i] = args[i]
        return a.mpv_command(h, nullTerminated)
    }

    private fun getPropString(a: LibMpvApi, h: Pointer, name: String): String? {
        val ptr = a.mpv_get_property_string(h, name) ?: return null
        return try {
            ptr.getString(0, "UTF-8")
        } finally {
            a.mpv_free(ptr)
        }
    }

    companion object {
        internal fun parseTrackList(rawJson: String?): List<MpvTrack> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val arr = JSONArray(rawJson)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val id = o.optInt("id", -1)
                        val type = o.optString("type", "")
                        if (id < 0 || type.isBlank()) continue
                        add(
                            MpvTrack(
                                id = id,
                                type = type,
                                title = o.optString("title", "").takeIf { it.isNotBlank() && it != "null" },
                                lang = o.optString("lang", "").takeIf { it.isNotBlank() && it != "null" },
                                codec = o.optString("codec", "").takeIf { it.isNotBlank() && it != "null" },
                                selected = o.optBoolean("selected", false),
                                external = o.optBoolean("external", false),
                                externalFilename = o.optString("external-filename", "").takeIf { it.isNotBlank() && it != "null" }
                            )
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }

        internal fun candidateDllPaths(): List<File> {
            val out = mutableListOf<File>()
            System.getProperty("compose.application.resources.dir")?.takeIf { it.isNotBlank() }?.let { dir ->
                out += File(dir, "libmpv-2.dll")
            }
            val cwd = File(System.getProperty("user.dir") ?: ".")
            out += File(cwd, "libmpv-2.dll")
            out += File(cwd, "app/resources/libmpv-2.dll")
            out += File(cwd, "resources/windows/libmpv-2.dll")
            System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }?.let { local ->
                out += File(local, "Programs/Nanami Anime/app/resources/libmpv-2.dll")
                out += File(local, "Programs/Nanami Anime/libmpv-2.dll")
            }
            return out.distinctBy { it.absolutePath }
        }

        private fun loadLibMpv(): LibMpvApi? {
            for (candidate in candidateDllPaths()) {
                if (candidate.isFile) {
                    runCatching { return Native.load(candidate.absolutePath, LibMpvApi::class.java) }
                }
            }
            return runCatching { Native.load("libmpv-2", LibMpvApi::class.java) }.getOrNull()
                ?: runCatching { Native.load("mpv-2", LibMpvApi::class.java) }.getOrNull()
        }
    }
}
