package io.maru.cam.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class CameraSettings(
    val cameraIp: String = "",
    val cameraDid: String = "",
    val cameraSecret: String = "",
    val cameraFirmware: String = "",
    val privacyMode: Boolean = false,
    val motionThresholdPercent: Float = 2.2f,
    val pixelDelta: Int = 26,
    val preBufferSeconds: Int = 3,
    val postMotionSeconds: Int = 8,
    val maxClipSeconds: Int = 60,
    val storageCapMb: Long = 5120L,
    val autoExportGallery: Boolean = true,
    val keepScreenOn: Boolean = true,
    val autoStartOnBoot: Boolean = true,
    val nightMode: Int = 3, // 1=On, 2=Off, 3=Auto
    val flipMode: Int = 1   // 1=Upright, 2=H, 3=V, 4=180
)

class SettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("maru_cam_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<CameraSettings> = _settings.asStateFlow()

    val current: CameraSettings
        get() = _settings.value

    private fun load(): CameraSettings = CameraSettings(
        cameraIp = prefs.getString("camera_ip", "") ?: "",
        cameraDid = prefs.getString("camera_did", "") ?: "",
        cameraSecret = prefs.getString("camera_secret", "") ?: "",
        cameraFirmware = prefs.getString("camera_fw", "") ?: "",
        privacyMode = prefs.getBoolean("privacy_mode", false),
        motionThresholdPercent = prefs.getFloat("motion_threshold", 2.2f).coerceIn(0.4f, 20f),
        pixelDelta = prefs.getInt("pixel_delta", 26).coerceIn(10, 80),
        preBufferSeconds = prefs.getInt("pre_buffer_sec", 3).coerceIn(0, 6),
        postMotionSeconds = prefs.getInt("post_motion_sec", 8).coerceIn(3, 30),
        maxClipSeconds = prefs.getInt("max_clip_sec", 60).coerceIn(15, 180),
        storageCapMb = prefs.getLong("storage_cap_mb", 5120L).coerceAtLeast(0L),
        autoExportGallery = prefs.getBoolean("auto_export_gallery", true),
        keepScreenOn = prefs.getBoolean("keep_screen_on", true),
        autoStartOnBoot = prefs.getBoolean("auto_start_boot", true),
        nightMode = prefs.getInt("night_mode", 3),
        flipMode = prefs.getInt("flip_mode", 1)
    )

    fun update(transform: (CameraSettings) -> CameraSettings): CameraSettings {
        val next = transform(_settings.value)
        _settings.value = next
        prefs.edit()
            .putString("camera_ip", next.cameraIp)
            .putString("camera_did", next.cameraDid)
            .putString("camera_secret", next.cameraSecret)
            .putString("camera_fw", next.cameraFirmware)
            .putBoolean("privacy_mode", next.privacyMode)
            .putFloat("motion_threshold", next.motionThresholdPercent)
            .putInt("pixel_delta", next.pixelDelta)
            .putInt("pre_buffer_sec", next.preBufferSeconds)
            .putInt("post_motion_sec", next.postMotionSeconds)
            .putInt("max_clip_sec", next.maxClipSeconds)
            .putLong("storage_cap_mb", next.storageCapMb)
            .putBoolean("auto_export_gallery", next.autoExportGallery)
            .putBoolean("keep_screen_on", next.keepScreenOn)
            .putBoolean("auto_start_boot", next.autoStartOnBoot)
            .putInt("night_mode", next.nightMode)
            .putInt("flip_mode", next.flipMode)
            .apply()
        return next
    }
}
