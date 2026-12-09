package io.maru.cam.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import io.maru.cam.data.CameraSettings
import io.maru.cam.data.SettingsRepository
import io.maru.cam.protocol.DiscoveredCamera
import io.maru.cam.protocol.LinklemoDiscovery
import io.maru.cam.protocol.PprpcCameraClient
import io.maru.cam.protocol.PprpcProtocol
import io.maru.cam.recorder.ClipStore
import io.maru.cam.recorder.MotionDetector
import io.maru.cam.recorder.Mp4ClipWriter
import io.maru.cam.recorder.RecordedClip
import io.maru.cam.recorder.TimedFrame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Calendar
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

enum class ConnectionState {
    PRIVACY_OFF,
    DISCONNECTED,
    DISCOVERING,
    CONNECTING,
    STREAMING,
    ERROR
}

data class MonitorUiState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val statusMessage: String = "Connecting to local camera...",
    val privacyMode: Boolean = false,
    val cameraIp: String = "",
    val cameraDid: String = "",
    val cameraFirmware: String = "",
    val fps: Float = 0f,
    val batteryPercent: Int? = null,
    val motionPercent: Float = 0f,
    val isMotionActive: Boolean = false,
    val isRecording: Boolean = false,
    val recordingTrigger: String = "",
    val recordingDurationSec: Int = 0,
    val encodingCount: Int = 0,
    val clipsToday: Int = 0,
    val clips: List<RecordedClip> = emptyList(),
    val totalStorageBytes: Long = 0L,
    val isMonitoringServiceRunning: Boolean = false,
    val toastMessage: String? = null
)

/**
 * Passive tablet camera receiver & motion offload coordinator.
 * All camera/privacy/sensitivity controls are accepted exclusively from the PC Control Hub
 * over PcControlServer (local LAN port 20191).
 */
class CameraController(
    private val appContext: Context,
    private val settingsRepo: SettingsRepository,
    private val clipStore: ClipStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val encodeExecutor = Executors.newSingleThreadExecutor()
    private val encodingCounter = AtomicInteger(0)

    private val _uiState = MutableStateFlow(MonitorUiState())
    val uiState: StateFlow<MonitorUiState> = _uiState.asStateFlow()

    private val _latestBitmap = MutableStateFlow<Bitmap?>(null)
    val latestBitmap: StateFlow<Bitmap?> = _latestBitmap.asStateFlow()

    private val _latestJpegFlow = MutableStateFlow<ByteArray?>(null)
    val latestJpegFlow: StateFlow<ByteArray?> = _latestJpegFlow.asStateFlow()

    val settings: StateFlow<CameraSettings> = settingsRepo.settings

    private val motionDetector = MotionDetector(
        thresholdPercent = settingsRepo.current.motionThresholdPercent,
        pixelDelta = settingsRepo.current.pixelDelta
    )

    private val pcControlServer = PcControlServer(this)

    private val recLock = Any()
    private val preBuffer = ArrayDeque<TimedFrame>(48)
    private var activeFrames: MutableList<TimedFrame>? = null
    private var activeTrigger = ""
    private var clipStartMs = 0L
    private var lastMotionMs = 0L
    private var peakMotion = 0f

    @Volatile
    private var latestJpeg: ByteArray? = null

    @Volatile
    private var activeClient: PprpcCameraClient? = null

    private var streamJob: Job? = null
    private var fpsWindowStart = 0L
    private var fpsFrames = 0

    init {
        val s = settingsRepo.current
        _uiState.update {
            it.copy(
                privacyMode = s.privacyMode,
                cameraIp = s.cameraIp,
                cameraDid = s.cameraDid,
                cameraFirmware = s.cameraFirmware,
                connectionState = if (s.privacyMode) ConnectionState.PRIVACY_OFF else ConnectionState.DISCONNECTED,
                statusMessage = if (s.privacyMode) "Privacy Mode active (paused by PC)" else "Starting camera offload..."
            )
        }
        refreshClips()
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun setServiceRunning(running: Boolean) {
        _uiState.update { it.copy(isMonitoringServiceRunning = running) }
    }

    fun startMonitoring() {
        pcControlServer.start()
        CameraMonitorService.start(appContext)
        if (settingsRepo.current.privacyMode) {
            enterPrivacyState()
            return
        }
        if (streamJob?.isActive == true) return
        streamJob = scope.launch {
            runReconnectLoop()
        }
    }

    /**
     * Called exclusively by the PC Control Hub over LAN to turn monitoring OFF for privacy
     * or resume it when away.
     */
    fun setPrivacyModeFromPc(enabled: Boolean) {
        settingsRepo.update { it.copy(privacyMode = enabled) }
        if (enabled) {
            enterPrivacyState()
        } else {
            _uiState.update {
                it.copy(
                    privacyMode = false,
                    connectionState = ConnectionState.CONNECTING,
                    statusMessage = "Resumed by PC · connecting to camera..."
                )
            }
            if (streamJob?.isActive != true) {
                streamJob = scope.launch { runReconnectLoop() }
            }
        }
    }

    private fun enterPrivacyState() {
        flushActiveClipIfNeeded()
        streamJob?.cancel()
        streamJob = null
        activeClient?.stop()
        activeClient = null
        motionDetector.reset()
        synchronized(recLock) {
            preBuffer.clear()
        }
        latestJpeg = null
        _latestBitmap.value = null
        _latestJpegFlow.value = null
        _uiState.update {
            it.copy(
                privacyMode = true,
                connectionState = ConnectionState.PRIVACY_OFF,
                statusMessage = "Privacy Mode active (paused by PC)",
                fps = 0f,
                motionPercent = 0f,
                isMotionActive = false,
                isRecording = false,
                recordingTrigger = "",
                recordingDurationSec = 0
            )
        }
    }

    fun discoverCameraFromPc(manualIp: String? = null) {
        scope.launch {
            if (settingsRepo.current.privacyMode) return@launch
            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.DISCOVERING,
                    statusMessage = "Scanning local WiFi for camera..."
                )
            }
            val direct = manualIp?.trim()?.takeIf { it.isNotBlank() }
                ?: settingsRepo.current.cameraIp.takeIf { it.isNotBlank() }
            val found = LinklemoDiscovery.discover(appContext, directIp = direct, timeoutMs = 2800L)
            val cam = found.firstOrNull() ?: return@launch
            saveDiscovered(cam)
            streamJob?.cancel()
            activeClient?.stop()
            activeClient = null
            delay(250L)
            if (!settingsRepo.current.privacyMode) {
                streamJob = scope.launch { runReconnectLoop() }
            }
        }
    }

    private fun saveDiscovered(cam: DiscoveredCamera) {
        settingsRepo.update {
            it.copy(
                cameraIp = cam.ip,
                cameraDid = cam.did,
                cameraSecret = cam.secret,
                cameraFirmware = cam.firmware
            )
        }
        _uiState.update {
            it.copy(
                cameraIp = cam.ip,
                cameraDid = cam.did,
                cameraFirmware = cam.firmware
            )
        }
    }

    private suspend fun runReconnectLoop() {
        while (scope.isActive && !settingsRepo.current.privacyMode) {
            var cur = settingsRepo.current
            if (cur.cameraIp.isBlank() || cur.cameraDid.isBlank() || cur.cameraSecret.isBlank()) {
                _uiState.update {
                    it.copy(
                        connectionState = ConnectionState.DISCOVERING,
                        statusMessage = "Discovering camera on local WiFi..."
                    )
                }
                val found = LinklemoDiscovery.discover(
                    appContext,
                    directIp = cur.cameraIp.takeIf { it.isNotBlank() },
                    timeoutMs = 2800L
                ).firstOrNull()
                if (found == null) {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.ERROR,
                            statusMessage = "Camera not found on WiFi; retrying..."
                        )
                    }
                    delay(4000L)
                    continue
                }
                saveDiscovered(found)
                cur = settingsRepo.current
            }

            if (settingsRepo.current.privacyMode) break

            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.CONNECTING,
                    statusMessage = "Connecting to ${cur.cameraIp}:20190..."
                )
            }
            motionDetector.reset()
            fpsWindowStart = System.currentTimeMillis()
            fpsFrames = 0

            val client = PprpcCameraClient(
                ip = cur.cameraIp,
                port = PprpcProtocol.DEFAULT_PORT,
                did = cur.cameraDid,
                secret = cur.cameraSecret,
                enableAudio = false,
                onConnected = {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.STREAMING,
                            statusMessage = "Motion offload active (${cur.cameraIp})"
                        )
                    }
                    val st = settingsRepo.current
                    activeClient?.sendNightMode(st.nightMode.toLong())
                    activeClient?.sendFlip(st.flipMode.toLong())
                },
                onFrame = { jpeg, ts -> handleIncomingFrame(jpeg, ts) },
                onStatus = { status ->
                    _uiState.update {
                        it.copy(batteryPercent = status.batteryPercent ?: it.batteryPercent)
                    }
                },
                onError = { msg ->
                    flushActiveClipIfNeeded()
                    if (!settingsRepo.current.privacyMode) {
                        _uiState.update {
                            it.copy(
                                connectionState = ConnectionState.ERROR,
                                statusMessage = "Reconnecting ($msg)...",
                                fps = 0f
                            )
                        }
                    }
                }
            )
            activeClient = client
            client.runSession()
            activeClient = null
            flushActiveClipIfNeeded()

            if (!scope.isActive || settingsRepo.current.privacyMode) break
            if (_uiState.value.statusMessage.contains("LanAuth", ignoreCase = true)) {
                settingsRepo.update { it.copy(cameraSecret = "") }
            }
            delay(2500L)
        }
    }

    private fun handleIncomingFrame(jpeg: ByteArray, timestampMs: Long) {
        if (settingsRepo.current.privacyMode) return
        latestJpeg = jpeg
        _latestJpegFlow.value = jpeg

        fpsFrames++
        val elapsed = timestampMs - fpsWindowStart
        var measuredFps = _uiState.value.fps
        if (elapsed >= 1000L) {
            measuredFps = (fpsFrames * 1000f) / elapsed.toFloat()
            fpsFrames = 0
            fpsWindowStart = timestampMs
        }

        val previewBmp = try {
            BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
        } catch (_: Exception) {
            null
        }
        if (previewBmp != null) {
            _latestBitmap.value = previewBmp
        }

        val cfg = settingsRepo.current
        motionDetector.thresholdPercent = cfg.motionThresholdPercent
        motionDetector.pixelDelta = cfg.pixelDelta
        val motion = motionDetector.analyzeJpeg(jpeg)

        var clipToEncode: Pair<List<TimedFrame>, ClipMetaDraft>? = null
        var isRecNow: Boolean
        var recTrigNow: String
        var recSecNow: Int

        synchronized(recLock) {
            val frame = TimedFrame(jpeg = jpeg, timestampMs = timestampMs)
            val maxPreFrames = (cfg.preBufferSeconds * 12).coerceIn(0, 72)
            if (maxPreFrames > 0) {
                preBuffer.addLast(frame)
                while (preBuffer.size > maxPreFrames) {
                    preBuffer.removeFirst()
                }
            } else {
                preBuffer.clear()
            }

            if (activeFrames == null && !cfg.privacyMode && motion.triggered) {
                val list = ArrayList<TimedFrame>(preBuffer.size + 120)
                list.addAll(preBuffer)
                if (list.isEmpty()) list.add(frame)
                activeFrames = list
                activeTrigger = "MOTION"
                clipStartMs = list.first().timestampMs
                lastMotionMs = timestampMs
                peakMotion = motion.changedPercent
            } else if (activeFrames != null) {
                val list = activeFrames!!
                list.add(frame)
                if (motion.changedPercent > peakMotion) {
                    peakMotion = motion.changedPercent
                }
                if (motion.triggered) {
                    lastMotionMs = timestampMs
                }

                val elapsedClipMs = timestampMs - clipStartMs
                val idleMs = timestampMs - lastMotionMs
                val maxClipMs = cfg.maxClipSeconds * 1000L
                val postMs = cfg.postMotionSeconds * 1000L

                val shouldFinalize = when (activeTrigger) {
                    "MOTION" -> (idleMs >= postMs) || (elapsedClipMs >= maxClipMs) || cfg.privacyMode
                    "MANUAL" -> (elapsedClipMs >= maxClipMs) || cfg.privacyMode
                    else -> true
                }
                if (shouldFinalize) {
                    val finished = list.toList()
                    val draft = ClipMetaDraft(
                        createdAtMs = clipStartMs,
                        peakMotionPercent = peakMotion,
                        triggerType = activeTrigger
                    )
                    clipToEncode = finished to draft
                    activeFrames = null
                    activeTrigger = ""
                    clipStartMs = 0L
                    peakMotion = 0f
                }
            }

            isRecNow = activeFrames != null
            recTrigNow = activeTrigger
            recSecNow = if (isRecNow) ((timestampMs - clipStartMs) / 1000L).toInt().coerceAtLeast(0) else 0
        }

        clipToEncode?.let { (frames, draft) -> enqueueEncode(frames, draft) }

        _uiState.update {
            it.copy(
                connectionState = ConnectionState.STREAMING,
                fps = measuredFps,
                motionPercent = motion.changedPercent,
                isMotionActive = motion.triggered,
                isRecording = isRecNow,
                recordingTrigger = recTrigNow,
                recordingDurationSec = recSecNow
            )
        }
    }

    fun toggleManualRecordFromPc(): Boolean {
        if (settingsRepo.current.privacyMode) return false
        var clipToEncode: Pair<List<TimedFrame>, ClipMetaDraft>? = null
        synchronized(recLock) {
            if (activeFrames != null) {
                val finished = activeFrames!!.toList()
                val draft = ClipMetaDraft(
                    createdAtMs = clipStartMs,
                    peakMotionPercent = peakMotion,
                    triggerType = activeTrigger
                )
                clipToEncode = finished to draft
                activeFrames = null
                activeTrigger = ""
                clipStartMs = 0L
                peakMotion = 0f
            } else {
                val now = System.currentTimeMillis()
                val list = ArrayList<TimedFrame>(120)
                latestJpeg?.let { list.add(TimedFrame(it, now)) }
                activeFrames = list
                activeTrigger = "MANUAL"
                clipStartMs = now
                lastMotionMs = now
                peakMotion = 0f
            }
        }
        clipToEncode?.let { (frames, draft) -> enqueueEncode(frames, draft) }
        val recNow = synchronized(recLock) { activeFrames != null }
        _uiState.update {
            it.copy(
                isRecording = recNow,
                recordingTrigger = if (recNow) "MANUAL" else "",
                recordingDurationSec = 0
            )
        }
        return recNow
    }

    fun takeSnapshotFromPc(): Boolean {
        val jpg = latestJpeg ?: return false
        scope.launch { clipStore.saveSnapshot(jpg) }
        return true
    }

    fun setNightModeFromPc(mode: Int) {
        settingsRepo.update { it.copy(nightMode = mode) }
        scope.launch { activeClient?.sendNightMode(mode.toLong()) }
    }

    fun setFlipModeFromPc(mode: Int) {
        settingsRepo.update { it.copy(flipMode = mode) }
        scope.launch { activeClient?.sendFlip(mode.toLong()) }
    }

    fun updateSettingsFromPc(transform: (CameraSettings) -> CameraSettings) {
        val next = settingsRepo.update(transform)
        motionDetector.thresholdPercent = next.motionThresholdPercent
        motionDetector.pixelDelta = next.pixelDelta
    }

    private fun flushActiveClipIfNeeded() {
        var clipToEncode: Pair<List<TimedFrame>, ClipMetaDraft>? = null
        synchronized(recLock) {
            val list = activeFrames
            if (list != null && list.size >= 5) {
                val draft = ClipMetaDraft(
                    createdAtMs = clipStartMs,
                    peakMotionPercent = peakMotion,
                    triggerType = activeTrigger
                )
                clipToEncode = list.toList() to draft
            }
            activeFrames = null
            activeTrigger = ""
            clipStartMs = 0L
            peakMotion = 0f
        }
        clipToEncode?.let { (frames, draft) -> enqueueEncode(frames, draft) }
    }

    private fun enqueueEncode(frames: List<TimedFrame>, draft: ClipMetaDraft) {
        if (frames.size < 3) return
        val pending = encodingCounter.incrementAndGet()
        _uiState.update { it.copy(encodingCount = pending) }

        encodeExecutor.execute {
            try {
                val (id, videoFile, thumbFile) = clipStore.allocateClipFiles(
                    draft.createdAtMs,
                    draft.triggerType
                )
                val durationMs = Mp4ClipWriter.encodeClip(frames, videoFile, thumbFile)
                if (durationMs > 0L && videoFile.exists() && videoFile.length() > 1024L) {
                    val saved = clipStore.writeMetadata(
                        id = id,
                        videoFile = videoFile,
                        thumbFile = thumbFile,
                        createdAtMs = draft.createdAtMs,
                        durationMs = durationMs,
                        peakMotionPercent = draft.peakMotionPercent,
                        triggerType = draft.triggerType
                    )
                    val cfg = settingsRepo.current
                    if (cfg.autoExportGallery) {
                        clipStore.exportToPublicGallery(saved)
                    }
                    if (cfg.storageCapMb > 0L) {
                        clipStore.enforceStorageCap(cfg.storageCapMb * 1024L * 1024L)
                    }
                    refreshClips()
                }
            } finally {
                val left = encodingCounter.decrementAndGet().coerceAtLeast(0)
                _uiState.update { it.copy(encodingCount = left) }
            }
        }
    }

    fun refreshClips() {
        scope.launch {
            val list = clipStore.listClips()
            val total = list.sumOf { it.sizeBytes }
            val startOfToday = Calendar.getInstance().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
            val todayCount = list.count { it.createdAtMs >= startOfToday }
            _uiState.update {
                it.copy(
                    clips = list,
                    totalStorageBytes = total,
                    clipsToday = todayCount
                )
            }
        }
    }

    fun toggleProtectClip(id: String) {
        scope.launch {
            clipStore.toggleProtected(id)
            refreshClips()
        }
    }

    fun deleteClip(id: String) {
        scope.launch {
            clipStore.deleteClip(id)
            refreshClips()
            _uiState.update { it.copy(toastMessage = "Clip deleted") }
        }
    }

    fun exportClipToGallery(clip: RecordedClip) {
        scope.launch {
            val ok = clipStore.exportToPublicGallery(clip)
            _uiState.update {
                it.copy(
                    toastMessage = if (ok) {
                        "Saved to tablet Movies/MaruCam gallery"
                    } else {
                        "Export failed"
                    }
                )
            }
        }
    }

    private data class ClipMetaDraft(
        val createdAtMs: Long,
        val peakMotionPercent: Float,
        val triggerType: String
    )
}
