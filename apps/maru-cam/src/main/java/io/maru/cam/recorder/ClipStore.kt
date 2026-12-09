package io.maru.cam.recorder

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class RecordedClip(
    val id: String,
    val videoFile: File,
    val thumbFile: File,
    val createdAtMs: Long,
    val durationMs: Long,
    val peakMotionPercent: Float,
    val triggerType: String, // "MOTION" or "MANUAL"
    val sizeBytes: Long,
    val protectedClip: Boolean,
    val cameraDid: String = "",
    val cameraName: String = ""
)

class ClipStore(private val context: Context) {
    private val clipsDir: File
        get() {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_MOVIES) ?: context.filesDir
            return File(base, "MaruCam").apply { mkdirs() }
        }

    private val snapshotsDir: File
        get() {
            val base = context.getExternalFilesDir(Environment.DIRECTORY_PICTURES) ?: context.filesDir
            return File(base, "MaruCam").apply { mkdirs() }
        }

    fun allocateClipFiles(
        timestampMs: Long,
        triggerType: String,
        cameraDid: String = ""
    ): Triple<String, File, File> {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(timestampMs))
        val tag = if (triggerType == "MANUAL") "manual" else "motion"
        val camSuffix = cameraDid.takeLast(4).lowercase(Locale.US).replace(Regex("[^a-z0-9]"), "")
        val id = if (camSuffix.isNotEmpty()) {
            "clip_${stamp}_${camSuffix}_${tag}_${timestampMs % 1000}"
        } else {
            "clip_${stamp}_${tag}_${timestampMs % 1000}"
        }
        val dir = clipsDir
        return Triple(id, File(dir, "$id.mp4"), File(dir, "$id.jpg"))
    }

    fun writeMetadata(
        id: String,
        videoFile: File,
        thumbFile: File,
        createdAtMs: Long,
        durationMs: Long,
        peakMotionPercent: Float,
        triggerType: String,
        protectedClip: Boolean = false,
        cameraDid: String = "",
        cameraName: String = ""
    ): RecordedClip {
        val size = if (videoFile.exists()) videoFile.length() else 0L
        val meta = JSONObject().apply {
            put("id", id)
            put("createdAtMs", createdAtMs)
            put("durationMs", durationMs)
            put("peakMotionPercent", peakMotionPercent.toDouble())
            put("triggerType", triggerType)
            put("sizeBytes", size)
            put("protected", protectedClip)
            put("cameraDid", cameraDid)
            put("cameraName", cameraName)
        }
        File(clipsDir, "$id.json").writeText(meta.toString())
        return RecordedClip(
            id = id,
            videoFile = videoFile,
            thumbFile = thumbFile,
            createdAtMs = createdAtMs,
            durationMs = durationMs,
            peakMotionPercent = peakMotionPercent,
            triggerType = triggerType,
            sizeBytes = size,
            protectedClip = protectedClip,
            cameraDid = cameraDid,
            cameraName = cameraName
        )
    }

    fun listClips(): List<RecordedClip> {
        val dir = clipsDir
        val mp4s = dir.listFiles { f -> f.isFile && f.name.endsWith(".mp4") } ?: return emptyList()
        return mp4s.mapNotNull { mp4 ->
            if (mp4.length() < 1024L) return@mapNotNull null
            val id = mp4.nameWithoutExtension
            val thumb = File(dir, "$id.jpg")
            val metaFile = File(dir, "$id.json")
            var createdAt = mp4.lastModified()
            var durationMs = 0L
            var peakMotion = 0f
            var trigger = if (id.contains("_manual_")) "MANUAL" else "MOTION"
            var locked = false
            var cameraDid = ""
            var cameraName = ""
            if (metaFile.exists()) {
                try {
                    val obj = JSONObject(metaFile.readText())
                    createdAt = obj.optLong("createdAtMs", createdAt)
                    durationMs = obj.optLong("durationMs", 0L)
                    peakMotion = obj.optDouble("peakMotionPercent", 0.0).toFloat()
                    trigger = obj.optString("triggerType", trigger)
                    locked = obj.optBoolean("protected", false)
                    cameraDid = obj.optString("cameraDid", "")
                    cameraName = obj.optString("cameraName", "")
                } catch (_: Exception) {
                }
            }
            RecordedClip(
                id = id,
                videoFile = mp4,
                thumbFile = thumb,
                createdAtMs = createdAt,
                durationMs = durationMs,
                peakMotionPercent = peakMotion,
                triggerType = trigger,
                sizeBytes = mp4.length(),
                protectedClip = locked,
                cameraDid = cameraDid,
                cameraName = cameraName
            )
        }.sortedByDescending { it.createdAtMs }
    }

    fun getClip(id: String): RecordedClip? {
        if (!isSafeClipId(id)) return null
        return listClips().firstOrNull { it.id == id }
    }

    fun totalBytes(): Long = listClips().sumOf { it.sizeBytes }

    fun toggleProtected(id: String): Boolean {
        val clip = getClip(id) ?: return false
        val next = !clip.protectedClip
        writeMetadata(
            id = clip.id,
            videoFile = clip.videoFile,
            thumbFile = clip.thumbFile,
            createdAtMs = clip.createdAtMs,
            durationMs = clip.durationMs,
            peakMotionPercent = clip.peakMotionPercent,
            triggerType = clip.triggerType,
            protectedClip = next,
            cameraDid = clip.cameraDid,
            cameraName = clip.cameraName
        )
        return next
    }

    fun deleteClip(id: String): Boolean {
        if (!isSafeClipId(id)) return false
        val dir = clipsDir
        val deletedMp4 = File(dir, "$id.mp4").delete()
        File(dir, "$id.jpg").delete()
        File(dir, "$id.json").delete()
        return deletedMp4
    }

    fun deleteClips(ids: Collection<String>): Int {
        var removed = 0
        for (id in ids) {
            if (deleteClip(id)) removed++
        }
        return removed
    }

    fun clearClips(includeProtected: Boolean = false): Int {
        var removed = 0
        for (clip in listClips()) {
            if (includeProtected || !clip.protectedClip) {
                if (deleteClip(clip.id)) removed++
            }
        }
        return removed
    }

    fun clearUnprotected(): Int = clearClips(includeProtected = false)

    fun enforceStorageCap(maxBytes: Long): Int {
        if (maxBytes <= 0L) return 0
        val clips = listClips().sortedBy { it.createdAtMs } // oldest first
        var used = clips.sumOf { it.sizeBytes }
        var removed = 0
        for (clip in clips) {
            if (used <= maxBytes) break
            if (clip.protectedClip) continue
            deleteClip(clip.id)
            used -= clip.sizeBytes
            removed++
        }
        return removed
    }

    fun exportToPublicGallery(clip: RecordedClip): Boolean {
        if (!clip.videoFile.exists()) return false
        return try {
            val resolver = context.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, clip.videoFile.name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/MaruCam")
                    put(MediaStore.Video.Media.IS_PENDING, 1)
                }
            }
            val uri = resolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, values) ?: return false
            resolver.openOutputStream(uri)?.use { out ->
                clip.videoFile.inputStream().use { input -> input.copyTo(out) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                resolver.update(uri, done, null, null)
            }
            true
        } catch (_: Exception) {
            false
        }
    }

    fun saveSnapshot(jpegBytes: ByteArray, cameraTag: String = ""): File? {
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val suffix = cameraTag.replace(Regex("[^A-Za-z0-9_-]"), "").take(16)
        val name = if (suffix.isNotEmpty()) "snap_${suffix}_$stamp.jpg" else "snap_$stamp.jpg"
        val localFile = File(snapshotsDir, name)
        return try {
            localFile.writeBytes(jpegBytes)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val resolver = context.contentResolver
                val values = ContentValues().apply {
                    put(MediaStore.Images.Media.DISPLAY_NAME, name)
                    put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                    put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/MaruCam")
                    put(MediaStore.Images.Media.IS_PENDING, 1)
                }
                val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    resolver.openOutputStream(uri)?.use { it.write(jpegBytes) }
                    resolver.update(
                        uri,
                        ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) },
                        null,
                        null
                    )
                }
            }
            localFile
        } catch (_: Exception) {
            null
        }
    }

    private fun isSafeClipId(id: String): Boolean {
        return id.isNotBlank() && id.length <= 96 && !id.contains('/') && !id.contains('\\') && !id.contains("..")
    }
}
