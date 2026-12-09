package io.maru.cam.service

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import io.maru.cam.data.CameraSettings
import io.maru.cam.data.SavedCameraConfig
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

enum class ConnectionState {
    PRIVACY_OFF,
    DISCONNECTED,
    DISCOVERING,
    CONNECTING,
    STREAMING,
    ERROR
}

data class CameraFeedState(
    val did: String,
    val name: String,
    val ip: String,
    val firmware: String = "",
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val statusMessage: String = "Connecting...",
    val paused: Boolean = false,
    val fps: Float = 0f,
    val batteryPercent: Int? = null,
    val motionPercent: Float = 0f,
    val isMotionActive: Boolean = false,
    val isRecording: Boolean = false,
    val recordingTrigger: String = "",
    val recordingDurationSec: Int = 0,
    val nightMode: Int = 3,
    val flipMode: Int = 1,
    val resolution: Int = 15
)

data class MonitorUiState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val statusMessage: String = "Discovering local cameras...",
    val privacyMode: Boolean = false,
    val cameraIp: String = "",
    val cameraDid: String = "",
    val cameraFirmware: String = "",
    val cameras: List<CameraFeedState> = emptyList(),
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
    val ignoringBatteryOpt: Boolean = true,
    val toastMessage: String? = null
)

/**
 * Multi-camera passive tablet/phone receiver & motion offload coordinator.
 * Keeps recording all discovered Linklemo cameras simultaneously even in background & sleep.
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
    private val uiForeground = AtomicBoolean(false)

    private val _uiState = MutableStateFlow(MonitorUiState())
    val uiState: StateFlow<MonitorUiState> = _uiState.asStateFlow()

    private val _latestBitmaps = MutableStateFlow<Map<String, Bitmap>>(emptyMap())
    val latestBitmaps: StateFlow<Map<String, Bitmap>> = _latestBitmaps.asStateFlow()

    private val _latestJpegs = ConcurrentHashMap<String, ByteArray>()
    private val workers = ConcurrentHashMap<String, CameraWorker>()
    private val workersLock = Any()

    val settings: StateFlow<CameraSettings> = settingsRepo.settings
    private val pcControlServer = PcControlServer(this)

    private var discoveryLoopJob: Job? = null

    init {
        val s = settingsRepo.current
        // Hydrate remembered cameras immediately so startup is instant
        synchronized(workersLock) {
            s.savedCameras.forEachIndexed { idx, cam ->
                val defaultName = cam.name.ifBlank { "Camera ${idx + 1}" }
                workers[cam.did] = CameraWorker(cam.copy(name = defaultName))
            }
        }
        refreshBatteryOptimizationState()
        publishAggregateState()
        refreshClips()
    }

    fun setUiForeground(foreground: Boolean) {
        uiForeground.set(foreground)
        if (foreground) {
            refreshBatteryOptimizationState()
            // Decode latest cached JPEGs immediately so UI doesn't wait for next frame
            scope.launch {
                val updated = LinkedHashMap<String, Bitmap>()
                for ((did, jpg) in _latestJpegs.entries) {
                    try {
                        val bmp = BitmapFactory.decodeByteArray(jpg, 0, jpg.size)
                        if (bmp != null) updated[did] = bmp
                    } catch (_: Exception) {
                    }
                }
                if (updated.isNotEmpty()) {
                    _latestBitmaps.value = updated
                }
            }
        } else {
            // Release UI preview bitmaps when sleeping/backgrounded; recording uses raw JPEG bytes
            _latestBitmaps.value = emptyMap()
        }
    }

    fun refreshBatteryOptimizationState(): Boolean {
        val ignoring = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                pm.isIgnoringBatteryOptimizations(appContext.packageName)
            } catch (_: Exception) {
                true
            }
        } else {
            true
        }
        _uiState.update { it.copy(ignoringBatteryOpt = ignoring) }
        return ignoring
    }

    fun readDeviceBattery(): Pair<Int?, Boolean> {
        return try {
            val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
            val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val pct = if (level >= 0 && scale > 0) ((level * 100f) / scale).toInt() else null
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            pct to charging
        } catch (_: Exception) {
            null to false
        }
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
        refreshBatteryOptimizationState()

        if (settingsRepo.current.privacyMode) {
            enterGlobalPrivacyState()
            return
        }

        // Start any remembered camera workers right away
        synchronized(workersLock) {
            workers.values.forEach { w ->
                if (!w.config.paused) w.start()
            }
        }

        if (discoveryLoopJob?.isActive != true) {
            discoveryLoopJob = scope.launch {
                runPeriodicDiscoveryLoop()
            }
        }
    }

    fun ensureWorkersAlive() {
        pcControlServer.start()
        if (settingsRepo.current.privacyMode) return
        synchronized(workersLock) {
            workers.values.forEach { w ->
                if (!w.config.paused) w.start()
            }
        }
        if (discoveryLoopJob?.isActive != true) {
            discoveryLoopJob = scope.launch { runPeriodicDiscoveryLoop() }
        }
    }

    fun onNetworkAvailable() {
        if (settingsRepo.current.privacyMode) return
        scope.launch {
            delay(1200L)
            discoverAndSyncCameras(null)
        }
    }

    private suspend fun runPeriodicDiscoveryLoop() {
        while (scope.isActive && !settingsRepo.current.privacyMode) {
            discoverAndSyncCameras(null)
            // Re-scan every 45s so a second camera powered on later is picked up automatically
            val sleepMs = if (workers.isEmpty()) 6000L else 45000L
            delay(sleepMs)
        }
    }

    fun discoverCameraFromPc(manualIp: String? = null) {
        scope.launch {
            discoverAndSyncCameras(manualIp)
        }
    }

    private fun discoverAndSyncCameras(manualIp: String?) {
        if (settingsRepo.current.privacyMode) return
        if (workers.isEmpty()) {
            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.DISCOVERING,
                    statusMessage = "Scanning local WiFi for cameras..."
                )
            }
        }
        val direct = manualIp?.trim()?.takeIf { it.isNotBlank() }
        val found = LinklemoDiscovery.discover(appContext, directIp = direct, timeoutMs = 2600L)
        if (found.isEmpty()) {
            if (workers.isEmpty()) {
                _uiState.update {
                    it.copy(
                        connectionState = ConnectionState.ERROR,
                        statusMessage = "No cameras found on WiFi yet; retrying..."
                    )
                }
            }
            return
        }

        synchronized(workersLock) {
            for (cam in found) {
                val existing = workers[cam.did]
                if (existing != null) {
                    existing.updateEndpoint(cam.ip, cam.secret, cam.firmware)
                    if (!settingsRepo.current.privacyMode && !existing.config.paused) {
                        existing.start()
                    }
                } else {
                    val idx = workers.size + 1
                    val saved = settingsRepo.current.savedCameras.firstOrNull { it.did == cam.did }
                    val cfg = SavedCameraConfig(
                        did = cam.did,
                        ip = cam.ip,
                        secret = cam.secret,
                        firmware = cam.firmware,
                        name = saved?.name?.ifBlank { "Camera $idx" } ?: "Camera $idx",
                        paused = saved?.paused ?: false,
                        nightMode = saved?.nightMode ?: settingsRepo.current.nightMode,
                        flipMode = saved?.flipMode ?: settingsRepo.current.flipMode,
                        resolution = saved?.resolution ?: settingsRepo.current.resolution
                    )
                    val w = CameraWorker(cfg)
                    workers[cam.did] = w
                    if (!settingsRepo.current.privacyMode && !cfg.paused) {
                        w.start()
                    }
                }
            }
            persistSavedCamerasLocked()
        }
        publishAggregateState()
    }

    private fun persistSavedCamerasLocked() {
        val list = workers.values
            .sortedBy { it.config.ip }
            .map { it.config }
        settingsRepo.update { it.copy(savedCameras = list) }
    }

    /**
     * Global pause/resume across all cameras on this Android device (called exclusively from PC).
     */
    fun setPrivacyModeFromPc(enabled: Boolean) {
        settingsRepo.update { it.copy(privacyMode = enabled) }
        if (enabled) {
            enterGlobalPrivacyState()
        } else {
            synchronized(workersLock) {
                workers.values.forEach { w ->
                    w.setPaused(false)
                    w.start()
                }
                persistSavedCamerasLocked()
            }
            if (discoveryLoopJob?.isActive != true) {
                discoveryLoopJob = scope.launch { runPeriodicDiscoveryLoop() }
            }
            publishAggregateState()
        }
    }

    /**
     * Per-camera pause/resume on this Android device (called exclusively from PC).
     */
    fun setCameraPausedFromPc(did: String, paused: Boolean) {
        synchronized(workersLock) {
            val w = workers[did] ?: return
            w.setPaused(paused)
            if (!paused && !settingsRepo.current.privacyMode) {
                w.start()
            }
            persistSavedCamerasLocked()
        }
        publishAggregateState()
    }

    private fun enterGlobalPrivacyState() {
        discoveryLoopJob?.cancel()
        discoveryLoopJob = null
        synchronized(workersLock) {
            workers.values.forEach { it.stopForPrivacy() }
        }
        _latestJpegs.clear()
        _latestBitmaps.value = emptyMap()
        publishAggregateState()
    }

    fun setNightModeFromPc(mode: Int, did: String? = null) {
        settingsRepo.update { it.copy(nightMode = mode) }
        synchronized(workersLock) {
            targetWorkersLocked(did).forEach { it.setNightMode(mode) }
            persistSavedCamerasLocked()
        }
        publishAggregateState()
    }

    fun setFlipModeFromPc(mode: Int, did: String? = null) {
        settingsRepo.update { it.copy(flipMode = mode) }
        synchronized(workersLock) {
            targetWorkersLocked(did).forEach { it.setFlipMode(mode) }
            persistSavedCamerasLocked()
        }
        publishAggregateState()
    }

    fun setResolutionFromPc(code: Int, did: String? = null) {
        settingsRepo.update { it.copy(resolution = code) }
        synchronized(workersLock) {
            targetWorkersLocked(did).forEach { it.setResolution(code) }
            persistSavedCamerasLocked()
        }
        publishAggregateState()
    }

    fun setCameraNameFromPc(did: String, name: String) {
        val clean = name.trim()
        if (clean.isBlank()) return
        synchronized(workersLock) {
            val w = workers[did] ?: return
            w.setName(clean)
            persistSavedCamerasLocked()
        }
        publishAggregateState()
    }

    fun toggleManualRecordFromPc(did: String? = null): Boolean {
        if (settingsRepo.current.privacyMode) return false
        var anyRecording = false
        synchronized(workersLock) {
            for (w in targetWorkersLocked(did)) {
                if (w.toggleManualRecord()) anyRecording = true
            }
        }
        publishAggregateState()
        return anyRecording
    }

    fun takeSnapshotFromPc(did: String? = null): Boolean {
        var ok = false
        synchronized(workersLock) {
            for (w in targetWorkersLocked(did)) {
                val jpg = _latestJpegs[w.config.did] ?: continue
                scope.launch { clipStore.saveSnapshot(jpg, w.config.name) }
                ok = true
            }
        }
        return ok
    }

    fun updateSettingsFromPc(transform: (CameraSettings) -> CameraSettings) {
        val next = settingsRepo.update(transform)
        synchronized(workersLock) {
            workers.values.forEach { w ->
                w.applyMotionSettings(next.motionThresholdPercent, next.pixelDelta)
            }
        }
    }

    fun getLatestJpeg(did: String?): ByteArray? {
        if (!did.isNullOrBlank()) return _latestJpegs[did]
        val firstDid = _uiState.value.cameras.firstOrNull()?.did ?: return _latestJpegs.values.firstOrNull()
        return _latestJpegs[firstDid]
    }

    private fun targetWorkersLocked(did: String?): List<CameraWorker> {
        if (!did.isNullOrBlank()) {
            val w = workers[did]
            return if (w != null) listOf(w) else emptyList()
        }
        return workers.values.sortedBy { it.config.ip }
    }

    fun listClipsNow(): List<RecordedClip> = clipStore.listClips()

    fun getClipNow(id: String): RecordedClip? = clipStore.getClip(id)

    fun refreshClips() {
        scope.launch {
            refreshClipsSync()
        }
    }

    private fun refreshClipsSync() {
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

    fun toggleProtectClip(id: String): Boolean {
        val next = clipStore.toggleProtected(id)
        refreshClips()
        return next
    }

    fun deleteClip(id: String) {
        scope.launch {
            clipStore.deleteClip(id)
            refreshClipsSync()
            _uiState.update { it.copy(toastMessage = "Recording deleted") }
        }
    }

    fun deleteClipSync(id: String): Boolean {
        val ok = clipStore.deleteClip(id)
        refreshClipsSync()
        return ok
    }

    fun deleteClipsSync(ids: Collection<String>): Int {
        val removed = clipStore.deleteClips(ids)
        refreshClipsSync()
        return removed
    }

    fun clearClipsSync(includeProtected: Boolean): Int {
        val removed = clipStore.clearClips(includeProtected)
        refreshClipsSync()
        return removed
    }

    fun exportClipToGallery(clip: RecordedClip) {
        scope.launch {
            val ok = clipStore.exportToPublicGallery(clip)
            _uiState.update {
                it.copy(
                    toastMessage = if (ok) {
                        "Saved to Movies/MaruCam gallery"
                    } else {
                        "Export failed"
                    }
                )
            }
        }
    }

    private fun enqueueEncode(frames: List<TimedFrame>, draft: ClipMetaDraft) {
        if (frames.size < 3) return
        val pending = encodingCounter.incrementAndGet()
        _uiState.update { it.copy(encodingCount = pending) }

        encodeExecutor.execute {
            try {
                val (id, videoFile, thumbFile) = clipStore.allocateClipFiles(
                    draft.createdAtMs,
                    draft.triggerType,
                    draft.cameraDid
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
                        triggerType = draft.triggerType,
                        cameraDid = draft.cameraDid,
                        cameraName = draft.cameraName
                    )
                    val cfg = settingsRepo.current
                    if (cfg.autoExportGallery) {
                        clipStore.exportToPublicGallery(saved)
                    }
                    if (cfg.storageCapMb > 0L) {
                        clipStore.enforceStorageCap(cfg.storageCapMb * 1024L * 1024L)
                    }
                    refreshClipsSync()
                }
            } finally {
                val left = encodingCounter.decrementAndGet().coerceAtLeast(0)
                _uiState.update { it.copy(encodingCount = left) }
            }
        }
    }

    private fun publishAggregateState() {
        val globalPrivacy = settingsRepo.current.privacyMode
        val camStates = synchronized(workersLock) {
            workers.values
                .sortedBy { it.config.ip }
                .map { it.snapshot(globalPrivacy) }
        }
        val primary = camStates.firstOrNull { it.connectionState == ConnectionState.STREAMING }
            ?: camStates.firstOrNull()
        val liveCount = camStates.count { it.connectionState == ConnectionState.STREAMING }
        val recCam = camStates.firstOrNull { it.isRecording }
        val maxMotion = camStates.maxOfOrNull { it.motionPercent } ?: 0f
        val anyMotion = camStates.any { it.isMotionActive }

        val aggState = when {
            globalPrivacy -> ConnectionState.PRIVACY_OFF
            liveCount > 0 -> ConnectionState.STREAMING
            camStates.isEmpty() -> _uiState.value.connectionState.takeIf {
                it == ConnectionState.DISCOVERING || it == ConnectionState.ERROR
            } ?: ConnectionState.DISCOVERING
            camStates.all { it.paused } -> ConnectionState.PRIVACY_OFF
            camStates.any { it.connectionState == ConnectionState.CONNECTING } -> ConnectionState.CONNECTING
            else -> ConnectionState.ERROR
        }

        val aggMsg = when {
            globalPrivacy -> "Privacy Mode active (paused by PC)"
            liveCount > 0 -> {
                if (camStates.size > 1) "$liveCount/${camStates.size} cameras live"
                else "Monitoring ${primary?.ip.orEmpty()}"
            }
            camStates.isEmpty() -> "Scanning local WiFi for cameras..."
            camStates.all { it.paused } -> "All cameras paused by PC"
            else -> primary?.statusMessage ?: "Connecting..."
        }

        _uiState.update {
            it.copy(
                privacyMode = globalPrivacy,
                connectionState = aggState,
                statusMessage = aggMsg,
                cameraIp = primary?.ip ?: "",
                cameraDid = primary?.did ?: "",
                cameraFirmware = primary?.firmware ?: "",
                cameras = camStates,
                fps = primary?.fps ?: 0f,
                batteryPercent = primary?.batteryPercent,
                motionPercent = maxMotion,
                isMotionActive = anyMotion,
                isRecording = recCam != null,
                recordingTrigger = recCam?.recordingTrigger ?: "",
                recordingDurationSec = recCam?.recordingDurationSec ?: 0
            )
        }
    }

    private data class ClipMetaDraft(
        val createdAtMs: Long,
        val peakMotionPercent: Float,
        val triggerType: String,
        val cameraDid: String,
        val cameraName: String
    )

    private inner class CameraWorker(initialConfig: SavedCameraConfig) {
        @Volatile
        var config: SavedCameraConfig = initialConfig
            private set

        private val motionDetector = MotionDetector(
            thresholdPercent = settingsRepo.current.motionThresholdPercent,
            pixelDelta = settingsRepo.current.pixelDelta
        )

        private val recLock = Any()
        private val preBuffer = ArrayDeque<TimedFrame>(48)
        private var activeFrames: MutableList<TimedFrame>? = null
        private var activeTrigger = ""
        private var clipStartMs = 0L
        private var lastMotionMs = 0L
        private var peakMotion = 0f

        @Volatile
        private var activeClient: PprpcCameraClient? = null
        private var streamJob: Job? = null

        @Volatile
        private var connState = if (initialConfig.paused) ConnectionState.PRIVACY_OFF else ConnectionState.DISCONNECTED
        @Volatile
        private var statusMsg = if (initialConfig.paused) "Paused by PC" else "Connecting..."
        @Volatile
        private var fps = 0f
        @Volatile
        private var battery: Int? = null
        @Volatile
        private var motionPct = 0f
        @Volatile
        private var motionActive = false

        private var fpsWindowStart = 0L
        private var fpsFrames = 0
        private var lastUiPublishMs = 0L

        fun updateEndpoint(ip: String, secret: String, fw: String) {
            val changed = config.ip != ip || (secret.isNotBlank() && config.secret != secret)
            config = config.copy(
                ip = ip,
                secret = secret.ifBlank { config.secret },
                firmware = fw.ifBlank { config.firmware }
            )
            if (changed && streamJob?.isActive == true) {
                activeClient?.stop()
            }
        }

        fun setName(name: String) {
            config = config.copy(name = name)
        }

        fun applyMotionSettings(threshold: Float, pixelDelta: Int) {
            motionDetector.thresholdPercent = threshold
            motionDetector.pixelDelta = pixelDelta
        }

        fun setNightMode(mode: Int) {
            config = config.copy(nightMode = mode)
            scope.launch { activeClient?.sendNightMode(mode.toLong()) }
        }

        fun setFlipMode(mode: Int) {
            config = config.copy(flipMode = mode)
            scope.launch { activeClient?.sendFlip(mode.toLong()) }
        }

        fun setResolution(code: Int) {
            config = config.copy(resolution = code)
            scope.launch { activeClient?.sendResolution(code.toLong()) }
        }

        fun setPaused(paused: Boolean) {
            config = config.copy(paused = paused)
            if (paused) {
                stopForPrivacy()
            }
        }

        fun start() {
            if (settingsRepo.current.privacyMode || config.paused) return
            if (streamJob?.isActive == true) return
            streamJob = scope.launch { runLoop() }
        }

        fun stopForPrivacy() {
            flushActiveClipIfNeeded()
            streamJob?.cancel()
            streamJob = null
            activeClient?.stop()
            activeClient = null
            motionDetector.reset()
            synchronized(recLock) { preBuffer.clear() }
            _latestJpegs.remove(config.did)
            _latestBitmaps.update { it - config.did }
            connState = ConnectionState.PRIVACY_OFF
            statusMsg = "Paused by PC"
            fps = 0f
            motionPct = 0f
            motionActive = false
        }

        fun snapshot(globalPrivacy: Boolean): CameraFeedState {
            val (recNow, trigNow, secNow) = synchronized(recLock) {
                val active = activeFrames != null
                val sec = if (active) ((System.currentTimeMillis() - clipStartMs) / 1000L).toInt().coerceAtLeast(0) else 0
                Triple(active, activeTrigger, sec)
            }
            val effPaused = globalPrivacy || config.paused
            return CameraFeedState(
                did = config.did,
                name = config.name.ifBlank { "Camera" },
                ip = config.ip,
                firmware = config.firmware,
                connectionState = if (effPaused) ConnectionState.PRIVACY_OFF else connState,
                statusMessage = if (effPaused) "Paused by PC" else statusMsg,
                paused = effPaused,
                fps = if (effPaused) 0f else fps,
                batteryPercent = battery,
                motionPercent = if (effPaused) 0f else motionPct,
                isMotionActive = !effPaused && motionActive,
                isRecording = !effPaused && recNow,
                recordingTrigger = if (effPaused) "" else trigNow,
                recordingDurationSec = if (effPaused) 0 else secNow,
                nightMode = config.nightMode,
                flipMode = config.flipMode,
                resolution = config.resolution
            )
        }

        private suspend fun runLoop() {
            while (scope.isActive && !settingsRepo.current.privacyMode && !config.paused) {
                val cur = config
                if (cur.ip.isBlank() || cur.secret.isBlank()) {
                    connState = ConnectionState.DISCOVERING
                    statusMsg = "Waiting for camera discovery..."
                    publishAggregateState()
                    delay(3000L)
                    continue
                }

                connState = ConnectionState.CONNECTING
                statusMsg = "Connecting to ${cur.ip}:20190..."
                publishAggregateState()

                motionDetector.reset()
                fpsWindowStart = System.currentTimeMillis()
                fpsFrames = 0

                val client = PprpcCameraClient(
                    ip = cur.ip,
                    port = PprpcProtocol.DEFAULT_PORT,
                    did = cur.did,
                    secret = cur.secret,
                    enableAudio = false,
                    onConnected = {
                        connState = ConnectionState.STREAMING
                        statusMsg = "Live (${cur.ip})"
                        activeClient?.sendNightMode(config.nightMode.toLong())
                        activeClient?.sendFlip(config.flipMode.toLong())
                        activeClient?.sendResolution(config.resolution.toLong())
                        publishAggregateState()
                    },
                    onFrame = { jpeg, ts -> handleFrame(jpeg, ts) },
                    onStatus = { st ->
                        if (st.batteryPercent != null) {
                            battery = st.batteryPercent
                            publishAggregateState()
                        }
                    },
                    onError = { msg ->
                        flushActiveClipIfNeeded()
                        if (!settingsRepo.current.privacyMode && !config.paused) {
                            connState = ConnectionState.ERROR
                            statusMsg = "Reconnecting ($msg)..."
                            fps = 0f
                            publishAggregateState()
                        }
                    }
                )
                activeClient = client
                client.runSession()
                activeClient = null
                flushActiveClipIfNeeded()

                if (!scope.isActive || settingsRepo.current.privacyMode || config.paused) break
                delay(2500L)
            }
        }

        private fun handleFrame(jpeg: ByteArray, timestampMs: Long) {
            val cfg = settingsRepo.current
            if (cfg.privacyMode || config.paused) return

            _latestJpegs[config.did] = jpeg

            fpsFrames++
            val elapsed = timestampMs - fpsWindowStart
            if (elapsed >= 1000L) {
                fps = (fpsFrames * 1000f) / elapsed.toFloat()
                fpsFrames = 0
                fpsWindowStart = timestampMs
            }

            // Only decode preview Bitmap when app UI is visible on screen (huge battery/CPU win while sleeping!)
            if (uiForeground.get()) {
                val bmp = try {
                    BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)
                } catch (_: Exception) {
                    null
                }
                if (bmp != null) {
                    _latestBitmaps.update { cur -> cur + (config.did to bmp) }
                }
            }

            motionDetector.thresholdPercent = cfg.motionThresholdPercent
            motionDetector.pixelDelta = cfg.pixelDelta
            val motion = motionDetector.analyzeJpeg(jpeg)
            motionPct = motion.changedPercent
            motionActive = motion.triggered
            connState = ConnectionState.STREAMING

            var clipToEncode: Pair<List<TimedFrame>, ClipMetaDraft>? = null
            var recStateChanged = false

            synchronized(recLock) {
                val wasRec = activeFrames != null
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

                if (activeFrames == null && motion.triggered) {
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
                        "MOTION" -> (idleMs >= postMs) || (elapsedClipMs >= maxClipMs)
                        "MANUAL" -> (elapsedClipMs >= maxClipMs)
                        else -> true
                    }
                    if (shouldFinalize) {
                        val finished = list.toList()
                        val draft = ClipMetaDraft(
                            createdAtMs = clipStartMs,
                            peakMotionPercent = peakMotion,
                            triggerType = activeTrigger,
                            cameraDid = config.did,
                            cameraName = config.name.ifBlank { "Camera" }
                        )
                        clipToEncode = finished to draft
                        activeFrames = null
                        activeTrigger = ""
                        clipStartMs = 0L
                        peakMotion = 0f
                    }
                }
                recStateChanged = wasRec != (activeFrames != null)
            }

            clipToEncode?.let { (frames, draft) -> enqueueEncode(frames, draft) }

            val now = timestampMs
            if (recStateChanged || now - lastUiPublishMs >= 350L) {
                lastUiPublishMs = now
                publishAggregateState()
            }
        }

        fun toggleManualRecord(): Boolean {
            if (settingsRepo.current.privacyMode || config.paused) return false
            var clipToEncode: Pair<List<TimedFrame>, ClipMetaDraft>? = null
            synchronized(recLock) {
                if (activeFrames != null) {
                    val finished = activeFrames!!.toList()
                    val draft = ClipMetaDraft(
                        createdAtMs = clipStartMs,
                        peakMotionPercent = peakMotion,
                        triggerType = activeTrigger,
                        cameraDid = config.did,
                        cameraName = config.name.ifBlank { "Camera" }
                    )
                    clipToEncode = finished to draft
                    activeFrames = null
                    activeTrigger = ""
                    clipStartMs = 0L
                    peakMotion = 0f
                } else {
                    val now = System.currentTimeMillis()
                    val list = ArrayList<TimedFrame>(120)
                    _latestJpegs[config.did]?.let { list.add(TimedFrame(it, now)) }
                    activeFrames = list
                    activeTrigger = "MANUAL"
                    clipStartMs = now
                    lastMotionMs = now
                    peakMotion = 0f
                }
            }
            clipToEncode?.let { (frames, draft) -> enqueueEncode(frames, draft) }
            return synchronized(recLock) { activeFrames != null }
        }

        private fun flushActiveClipIfNeeded() {
            var clipToEncode: Pair<List<TimedFrame>, ClipMetaDraft>? = null
            synchronized(recLock) {
                val list = activeFrames
                if (list != null && list.size >= 5) {
                    val draft = ClipMetaDraft(
                        createdAtMs = clipStartMs,
                        peakMotionPercent = peakMotion,
                        triggerType = activeTrigger,
                        cameraDid = config.did,
                        cameraName = config.name.ifBlank { "Camera" }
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
    }
}
