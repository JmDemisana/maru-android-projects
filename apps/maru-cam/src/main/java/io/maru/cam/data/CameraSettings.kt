package io.maru.cam.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

data class SavedCameraConfig(
    val did: String,
    val ip: String,
    val secret: String,
    val firmware: String = "",
    val name: String = "",
    val paused: Boolean = false,
    val nightMode: Int = 3, // 1=On, 2=Off, 3=Auto
    val flipMode: Int = 1,  // 1=Upright, 2=H, 3=V, 4=180
    val resolution: Int = 15 // 10=HD, 15=UHD
)

data class CameraSettings(
    val cameraIp: String = "",
    val cameraDid: String = "",
    val cameraSecret: String = "",
    val cameraFirmware: String = "",
    val savedCameras: List<SavedCameraConfig> = emptyList(),
    val privacyMode: Boolean = false,
    val motionThresholdPercent: Float = 2.2f,
    val pixelDelta: Int = 26,
    val preBufferSeconds: Int = 3,
    val postMotionSeconds: Int = 8,
    val maxClipSeconds: Int = 60,
    val storageCapMb: Long = 0L, // 0 = Unlimited
    val autoExportGallery: Boolean = false,
    val keepScreenOn: Boolean = false,
    val autoStartOnBoot: Boolean = true,
    val nightMode: Int = 3, // 1=On, 2=Off, 3=Auto
    val flipMode: Int = 1,  // 1=Upright, 2=H, 3=V, 4=180
    val resolution: Int = 15 // 10=HD, 15=UHD
)

class SettingsRepository(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("maru_cam_prefs", Context.MODE_PRIVATE)

    private val _settings = MutableStateFlow(load())
    val settings: StateFlow<CameraSettings> = _settings.asStateFlow()

    val current: CameraSettings
        get() = _settings.value

    private fun load(): CameraSettings {
        val legacyIp = prefs.getString("camera_ip", "") ?: ""
        val legacyDid = prefs.getString("camera_did", "") ?: ""
        val legacySecret = prefs.getString("camera_secret", "") ?: ""
        val legacyFw = prefs.getString("camera_fw", "") ?: ""
        val nightMode = prefs.getInt("night_mode", 3)
        val flipMode = prefs.getInt("flip_mode", 1)
        val resolution = prefs.getInt("resolution_code", 15)

        val saved = parseSavedCameras(prefs.getString("saved_cameras_json", "") ?: "").toMutableList()
        if (saved.isEmpty() && legacyDid.isNotBlank() && legacyIp.isNotBlank() && legacySecret.isNotBlank()) {
            saved.add(
                SavedCameraConfig(
                    did = legacyDid,
                    ip = legacyIp,
                    secret = legacySecret,
                    firmware = legacyFw,
                    name = "",
                    paused = false,
                    nightMode = nightMode,
                    flipMode = flipMode,
                    resolution = resolution
                )
            )
        }

        val rawCap = prefs.getLong("storage_cap_mb", 0L).coerceAtLeast(0L)
        val effectiveCap = if (!prefs.getBoolean("storage_unlimited_migrated", false) && rawCap == 5120L) {
            prefs.edit()
                .putLong("storage_cap_mb", 0L)
                .putBoolean("storage_unlimited_migrated", true)
                .apply()
            0L
        } else {
            rawCap
        }

        val effectiveAutoExport = if (!prefs.getBoolean("auto_export_off_migrated", false)) {
            prefs.edit()
                .putBoolean("auto_export_gallery", false)
                .putBoolean("auto_export_off_migrated", true)
                .apply()
            false
        } else {
            prefs.getBoolean("auto_export_gallery", false)
        }

        return CameraSettings(
            cameraIp = legacyIp,
            cameraDid = legacyDid,
            cameraSecret = legacySecret,
            cameraFirmware = legacyFw,
            savedCameras = saved,
            privacyMode = prefs.getBoolean("privacy_mode", false),
            motionThresholdPercent = prefs.getFloat("motion_threshold", 2.2f).coerceIn(0.4f, 20f),
            pixelDelta = prefs.getInt("pixel_delta", 26).coerceIn(10, 80),
            preBufferSeconds = prefs.getInt("pre_buffer_sec", 3).coerceIn(0, 6),
            postMotionSeconds = prefs.getInt("post_motion_sec", 8).coerceIn(3, 30),
            maxClipSeconds = prefs.getInt("max_clip_sec", 60).coerceIn(15, 180),
            storageCapMb = effectiveCap,
            autoExportGallery = effectiveAutoExport,
            keepScreenOn = prefs.getBoolean("keep_screen_on", false),
            autoStartOnBoot = prefs.getBoolean("auto_start_boot", true),
            nightMode = nightMode,
            flipMode = flipMode,
            resolution = resolution
        )
    }

    @Synchronized
    fun update(transform: (CameraSettings) -> CameraSettings): CameraSettings {
        val next = transform(_settings.value)
        _settings.value = next
        val first = next.savedCameras.firstOrNull()
        prefs.edit()
            .putString("camera_ip", first?.ip ?: next.cameraIp)
            .putString("camera_did", first?.did ?: next.cameraDid)
            .putString("camera_secret", first?.secret ?: next.cameraSecret)
            .putString("camera_fw", first?.firmware ?: next.cameraFirmware)
            .putString("saved_cameras_json", serializeSavedCameras(next.savedCameras))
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
            .putInt("resolution_code", next.resolution)
            .apply()
        return next
    }

    private fun serializeSavedCameras(list: List<SavedCameraConfig>): String {
        val arr = JSONArray()
        for (c in list) {
            arr.put(
                JSONObject().apply {
                    put("did", c.did)
                    put("ip", c.ip)
                    put("secret", c.secret)
                    put("firmware", c.firmware)
                    put("name", c.name)
                    put("paused", c.paused)
                    put("nightMode", c.nightMode)
                    put("flipMode", c.flipMode)
                    put("resolution", c.resolution)
                }
            )
        }
        return arr.toString()
    }

    private fun parseSavedCameras(raw: String): List<SavedCameraConfig> {
        if (raw.isBlank()) return emptyList()
        return try {
            val arr = JSONArray(raw)
            val out = ArrayList<SavedCameraConfig>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val did = o.optString("did", "").trim()
                val ip = o.optString("ip", "").trim()
                val secret = o.optString("secret", "").trim()
                if (did.isBlank() || ip.isBlank()) continue
                out.add(
                    SavedCameraConfig(
                        did = did,
                        ip = ip,
                        secret = secret,
                        firmware = o.optString("firmware", ""),
                        name = o.optString("name", ""),
                        paused = o.optBoolean("paused", false),
                        nightMode = o.optInt("nightMode", 3),
                        flipMode = o.optInt("flipMode", 1),
                        resolution = o.optInt("resolution", 15)
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }
}
