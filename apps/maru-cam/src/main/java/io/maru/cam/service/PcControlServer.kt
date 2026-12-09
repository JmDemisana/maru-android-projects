package io.maru.cam.service

import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * LAN control, recording management, and live-relay endpoint on TCP/UDP port 20191.
 * The PC Tauri Control Hub talks to this endpoint across all connected phones & tablets
 * to pause/resume video, control cameras (night vision, flip, resolution), and view/delete recordings.
 */
class PcControlServer(private val controller: CameraController) {
    private val running = AtomicBoolean(false)
    private val pool = Executors.newCachedThreadPool()

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var udpSocket: DatagramSocket? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        pool.execute { runUdpDiscoveryResponder() }
        pool.execute { runHttpServer() }
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        try {
            udpSocket?.close()
        } catch (_: Exception) {
        }
    }

    private fun runUdpDiscoveryResponder() {
        while (running.get()) {
            var sock: DatagramSocket? = null
            try {
                sock = DatagramSocket(CONTROL_PORT).apply {
                    reuseAddress = true
                    broadcast = true
                }
                udpSocket = sock
                val buf = ByteArray(512)
                while (running.get()) {
                    val pkt = DatagramPacket(buf, buf.size)
                    sock.receive(pkt)
                    val msg = String(pkt.data, 0, pkt.length, StandardCharsets.UTF_8).trim()
                    if (msg == DISCOVERY_MAGIC) {
                        val st = controller.uiState.value
                        val reply = JSONObject().apply {
                            put("app", "maru-cam")
                            put("device", friendlyDeviceName())
                            put("model", Build.MODEL ?: "")
                            put("manufacturer", Build.MANUFACTURER ?: "")
                            put("port", CONTROL_PORT)
                            put("privacyMode", st.privacyMode)
                            put("cameraIp", st.cameraIp)
                            put("cameraCount", st.cameras.size)
                            put("clipCount", st.clips.size)
                            put("totalStorageBytes", st.totalStorageBytes)
                            put("connectionState", st.connectionState.name)
                        }.toString().toByteArray(StandardCharsets.UTF_8)
                        sock.send(DatagramPacket(reply, reply.size, pkt.address, pkt.port))
                    }
                }
            } catch (_: Exception) {
                if (running.get()) {
                    try {
                        Thread.sleep(1500L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } finally {
                try {
                    sock?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun runHttpServer() {
        while (running.get()) {
            var srv: ServerSocket? = null
            try {
                srv = ServerSocket(CONTROL_PORT).apply { reuseAddress = true }
                serverSocket = srv
                while (running.get()) {
                    val client = srv.accept()
                    pool.execute { handleClient(client) }
                }
            } catch (_: Exception) {
                if (running.get()) {
                    try {
                        Thread.sleep(1500L)
                    } catch (_: InterruptedException) {
                        break
                    }
                }
            } finally {
                try {
                    srv?.close()
                } catch (_: Exception) {
                }
            }
        }
    }

    private fun handleClient(sock: Socket) {
        sock.use { s ->
            try {
                s.soTimeout = 8000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val rawTarget = parts[1]
                val path = rawTarget.substringBefore("?")
                val query = parseQuery(rawTarget.substringAfter("?", ""))

                var contentLength = 0
                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    } else if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(":").trim()
                    }
                }

                val body = if (contentLength in 1..262144) {
                    val chars = CharArray(contentLength)
                    var read = 0
                    while (read < contentLength) {
                        val n = reader.read(chars, read, contentLength - read)
                        if (n < 0) break
                        read += n
                    }
                    String(chars, 0, read)
                } else {
                    ""
                }

                val out = s.getOutputStream()
                when {
                    method == "GET" && path == "/api/status" -> {
                        sendJson(out, 200, buildStatusJson())
                    }

                    method == "GET" && path == "/api/clips" -> {
                        sendJson(out, 200, buildClipsJson())
                    }

                    method == "GET" && path.startsWith("/api/clips/") && path.endsWith("/thumb.jpg") -> {
                        val id = decodeSegment(path.removePrefix("/api/clips/").removeSuffix("/thumb.jpg"))
                        val clip = controller.getClipNow(id)
                        if (clip == null || !clip.thumbFile.exists()) {
                            sendJson(out, 404, JSONObject().put("error", "thumb_not_found"))
                        } else {
                            sendFileBytes(out, clip.thumbFile, "image/jpeg")
                        }
                    }

                    method == "GET" && path.startsWith("/api/clips/") && path.endsWith("/video.mp4") -> {
                        val id = decodeSegment(path.removePrefix("/api/clips/").removeSuffix("/video.mp4"))
                        val clip = controller.getClipNow(id)
                        if (clip == null || !clip.videoFile.exists()) {
                            sendJson(out, 404, JSONObject().put("error", "clip_not_found"))
                        } else {
                            streamFileWithRange(out, clip.videoFile, "video/mp4", rangeHeader)
                        }
                    }

                    (method == "DELETE" && path.startsWith("/api/clips/")) ||
                        (method == "POST" && path.startsWith("/api/clips/") && path.endsWith("/delete")) -> {
                        val rawId = path.removePrefix("/api/clips/").removeSuffix("/delete")
                        val id = decodeSegment(rawId)
                        val deleted = controller.deleteClipSync(id)
                        sendJson(out, 200, buildStatusJson().put("deleted", deleted).put("id", id))
                    }

                    method == "POST" && path.startsWith("/api/clips/") && path.endsWith("/protect") -> {
                        val id = decodeSegment(path.removePrefix("/api/clips/").removeSuffix("/protect"))
                        val nextProtected = controller.toggleProtectClip(id)
                        sendJson(out, 200, JSONObject().put("ok", true).put("id", id).put("protected", nextProtected))
                    }

                    method == "POST" && path == "/api/clips/delete-batch" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val arr = json.optJSONArray("ids") ?: JSONArray()
                        val ids = ArrayList<String>(arr.length())
                        for (i in 0 until arr.length()) {
                            val id = arr.optString(i, "")
                            if (id.isNotBlank()) ids.add(id)
                        }
                        val removed = controller.deleteClipsSync(ids)
                        sendJson(out, 200, buildStatusJson().put("removed", removed))
                    }

                    method == "POST" && path == "/api/clips/clear" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val includeProtected = json.optBoolean("includeProtected", false)
                        val removed = controller.clearClipsSync(includeProtected)
                        sendJson(out, 200, buildStatusJson().put("removed", removed))
                    }

                    method == "GET" && path == "/stream.mjpg" -> {
                        val did = query["did"]
                        if (controller.settings.value.privacyMode) {
                            sendJson(out, 423, JSONObject().put("error", "privacy_mode_active"))
                        } else {
                            streamMjpeg(out, did)
                        }
                    }

                    method == "POST" && path == "/api/privacy" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val did = json.optString("cameraDid", "").takeIf { it.isNotBlank() }
                        val enabled = json.optBoolean("enabled", !controller.settings.value.privacyMode)
                        if (did != null) {
                            controller.setCameraPausedFromPc(did, enabled)
                        } else {
                            controller.setPrivacyModeFromPc(enabled)
                        }
                        sendJson(out, 200, buildStatusJson())
                    }

                    method == "POST" && path == "/api/control" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val did = json.optString("cameraDid", "").takeIf { it.isNotBlank() }
                        if (json.has("nightMode")) {
                            controller.setNightModeFromPc(json.optInt("nightMode", 3), did)
                        }
                        if (json.has("flipMode")) {
                            controller.setFlipModeFromPc(json.optInt("flipMode", 1), did)
                        }
                        if (json.has("resolution")) {
                            controller.setResolutionFromPc(json.optInt("resolution", 15), did)
                        }
                        if (json.has("cameraNames")) {
                            val names = json.optJSONObject("cameraNames")
                            if (names != null) {
                                val keys = names.keys()
                                while (keys.hasNext()) {
                                    val k = keys.next()
                                    val v = names.optString(k, "")
                                    if (v.isNotBlank()) controller.setCameraNameFromPc(k, v)
                                }
                            }
                        }
                        controller.updateSettingsFromPc { cur ->
                            cur.copy(
                                motionThresholdPercent = if (json.has("motionThresholdPercent")) {
                                    json.optDouble("motionThresholdPercent", cur.motionThresholdPercent.toDouble())
                                        .toFloat().coerceIn(0.4f, 20f)
                                } else cur.motionThresholdPercent,
                                pixelDelta = if (json.has("pixelDelta")) {
                                    json.optInt("pixelDelta", cur.pixelDelta).coerceIn(10, 80)
                                } else cur.pixelDelta,
                                preBufferSeconds = if (json.has("preBufferSeconds")) {
                                    json.optInt("preBufferSeconds", cur.preBufferSeconds).coerceIn(0, 6)
                                } else cur.preBufferSeconds,
                                postMotionSeconds = if (json.has("postMotionSeconds")) {
                                    json.optInt("postMotionSeconds", cur.postMotionSeconds).coerceIn(3, 30)
                                } else cur.postMotionSeconds,
                                maxClipSeconds = if (json.has("maxClipSeconds")) {
                                    json.optInt("maxClipSeconds", cur.maxClipSeconds).coerceIn(15, 180)
                                } else cur.maxClipSeconds,
                                storageCapMb = if (json.has("storageCapMb")) {
                                    json.optLong("storageCapMb", cur.storageCapMb).coerceAtLeast(0L)
                                } else cur.storageCapMb,
                                autoExportGallery = if (json.has("autoExportGallery")) {
                                    json.optBoolean("autoExportGallery", cur.autoExportGallery)
                                } else cur.autoExportGallery,
                                keepScreenOn = if (json.has("keepScreenOn")) {
                                    json.optBoolean("keepScreenOn", cur.keepScreenOn)
                                } else cur.keepScreenOn
                            )
                        }
                        if (json.optBoolean("rediscover", false) || json.has("cameraIp")) {
                            val manualIp = json.optString("cameraIp", "").takeIf { it.isNotBlank() }
                            controller.discoverCameraFromPc(manualIp)
                        }
                        sendJson(out, 200, buildStatusJson())
                    }

                    method == "POST" && path == "/api/manual-record" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val did = json.optString("cameraDid", "").takeIf { it.isNotBlank() }
                        val rec = controller.toggleManualRecordFromPc(did)
                        sendJson(out, 200, buildStatusJson().put("recording", rec))
                    }

                    method == "POST" && path == "/api/snapshot" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val did = json.optString("cameraDid", "").takeIf { it.isNotBlank() }
                        val ok = controller.takeSnapshotFromPc(did)
                        sendJson(out, 200, JSONObject().put("ok", ok))
                    }

                    else -> {
                        sendJson(out, 404, JSONObject().put("error", "not_found"))
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun friendlyDeviceName(): String {
        val mfr = Build.MANUFACTURER?.trim().orEmpty()
        val model = Build.MODEL?.trim().orEmpty()
        return when {
            model.equals("SLG-W09", ignoreCase = true) || model.equals("SLG-W29", ignoreCase = true) ->
                "Huawei MatePad 11.5S"
            model.equals("Z2577", ignoreCase = true) ->
                "ZTE Blade V80 Max"
            model.startsWith(mfr, ignoreCase = true) -> model
            else -> "$mfr $model".trim()
        }
    }

    private fun buildStatusJson(): JSONObject {
        val st = controller.uiState.value
        val cfg = controller.settings.value
        val (devBattery, devCharging) = controller.readDeviceBattery()
        val camsArr = JSONArray()
        for (c in st.cameras) {
            camsArr.put(
                JSONObject().apply {
                    put("did", c.did)
                    put("name", c.name)
                    put("ip", c.ip)
                    put("firmware", c.firmware)
                    put("connectionState", c.connectionState.name)
                    put("statusMessage", c.statusMessage)
                    put("paused", c.paused)
                    put("fps", c.fps.toDouble())
                    put("batteryPercent", c.batteryPercent ?: JSONObject.NULL)
                    put("motionPercent", c.motionPercent.toDouble())
                    put("isMotionActive", c.isMotionActive)
                    put("isRecording", c.isRecording)
                    put("recordingTrigger", c.recordingTrigger)
                    put("recordingDurationSec", c.recordingDurationSec)
                    put("nightMode", c.nightMode)
                    put("flipMode", c.flipMode)
                    put("resolution", c.resolution)
                }
            )
        }
        return JSONObject().apply {
            put("app", "maru-cam")
            put("device", friendlyDeviceName())
            put("model", Build.MODEL ?: "")
            put("androidVersion", Build.VERSION.RELEASE ?: "")
            put("deviceBatteryPercent", devBattery ?: JSONObject.NULL)
            put("deviceCharging", devCharging)
            put("ignoringBatteryOpt", st.ignoringBatteryOpt)
            put("privacyMode", st.privacyMode)
            put("connectionState", st.connectionState.name)
            put("statusMessage", st.statusMessage)
            put("cameraIp", st.cameraIp)
            put("cameraDid", st.cameraDid)
            put("cameraFirmware", st.cameraFirmware)
            put("cameras", camsArr)
            put("fps", st.fps.toDouble())
            put("batteryPercent", st.batteryPercent ?: JSONObject.NULL)
            put("motionPercent", st.motionPercent.toDouble())
            put("isMotionActive", st.isMotionActive)
            put("isRecording", st.isRecording)
            put("recordingTrigger", st.recordingTrigger)
            put("recordingDurationSec", st.recordingDurationSec)
            put("clipsToday", st.clipsToday)
            put("clipCount", st.clips.size)
            put("totalStorageBytes", st.totalStorageBytes)
            put("settings", JSONObject().apply {
                put("motionThresholdPercent", cfg.motionThresholdPercent.toDouble())
                put("pixelDelta", cfg.pixelDelta)
                put("preBufferSeconds", cfg.preBufferSeconds)
                put("postMotionSeconds", cfg.postMotionSeconds)
                put("maxClipSeconds", cfg.maxClipSeconds)
                put("storageCapMb", cfg.storageCapMb)
                put("autoExportGallery", cfg.autoExportGallery)
                put("keepScreenOn", cfg.keepScreenOn)
                put("nightMode", cfg.nightMode)
                put("flipMode", cfg.flipMode)
                put("resolution", cfg.resolution)
            })
        }
    }

    private fun buildClipsJson(): JSONObject {
        val clips = controller.listClipsNow()
        val arr = JSONArray()
        for (c in clips) {
            arr.put(
                JSONObject().apply {
                    put("id", c.id)
                    put("fileName", c.videoFile.name)
                    put("createdAtMs", c.createdAtMs)
                    put("durationMs", c.durationMs)
                    put("peakMotionPercent", c.peakMotionPercent.toDouble())
                    put("triggerType", c.triggerType)
                    put("sizeBytes", c.sizeBytes)
                    put("protectedClip", c.protectedClip)
                    put("cameraDid", c.cameraDid)
                    put("cameraName", c.cameraName.ifBlank { "Camera" })
                    put("hasThumb", c.thumbFile.exists())
                }
            )
        }
        return JSONObject().apply {
            put("device", friendlyDeviceName())
            put("totalStorageBytes", clips.sumOf { it.sizeBytes })
            put("clips", arr)
        }
    }

    private fun streamMjpeg(out: OutputStream, did: String?) {
        val header = (
            "HTTP/1.1 200 OK\r\n" +
                "Cache-Control: no-store, no-cache, must-revalidate\r\n" +
                "Pragma: no-cache\r\n" +
                "Content-Type: multipart/x-mixed-replace; boundary=frame\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        out.write(header)
        out.flush()

        var lastRef: ByteArray? = null
        while (running.get() && !controller.settings.value.privacyMode) {
            val jpg = controller.getLatestJpeg(did)
            if (jpg != null && jpg !== lastRef) {
                lastRef = jpg
                val part = (
                    "--frame\r\n" +
                        "Content-Type: image/jpeg\r\n" +
                        "Content-Length: ${jpg.size}\r\n\r\n"
                    ).toByteArray(StandardCharsets.US_ASCII)
                out.write(part)
                out.write(jpg)
                out.write("\r\n".toByteArray(StandardCharsets.US_ASCII))
                out.flush()
            } else {
                Thread.sleep(45L)
            }
        }
    }

    private fun sendFileBytes(out: OutputStream, file: File, contentType: String) {
        val bytes = file.readBytes()
        val hdr = (
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: $contentType\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Cache-Control: max-age=300\r\n" +
                "Connection: close\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        out.write(hdr)
        out.write(bytes)
        out.flush()
    }

    private fun streamFileWithRange(out: OutputStream, file: File, contentType: String, rangeHeader: String?) {
        val totalLen = file.length()
        var start = 0L
        var end = (totalLen - 1L).coerceAtLeast(0L)
        var partial = false

        if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
            val spec = rangeHeader.removePrefix("bytes=").substringBefore(",").trim()
            val dash = spec.indexOf('-')
            if (dash >= 0) {
                val sPart = spec.substring(0, dash).trim()
                val ePart = spec.substring(dash + 1).trim()
                val parsedStart = sPart.toLongOrNull()
                val parsedEnd = ePart.toLongOrNull()
                if (parsedStart != null) {
                    start = parsedStart.coerceIn(0L, (totalLen - 1L).coerceAtLeast(0L))
                    if (parsedEnd != null) {
                        end = parsedEnd.coerceIn(start, (totalLen - 1L).coerceAtLeast(0L))
                    }
                    partial = true
                }
            }
        }

        val length = (end - start + 1L).coerceAtLeast(0L)
        val hdr = if (partial) {
            "HTTP/1.1 206 Partial Content\r\n" +
                "Content-Type: $contentType\r\n" +
                "Accept-Ranges: bytes\r\n" +
                "Content-Range: bytes $start-$end/$totalLen\r\n" +
                "Content-Length: $length\r\n" +
                "Connection: close\r\n\r\n"
        } else {
            "HTTP/1.1 200 OK\r\n" +
                "Content-Type: $contentType\r\n" +
                "Accept-Ranges: bytes\r\n" +
                "Content-Length: $length\r\n" +
                "Connection: close\r\n\r\n"
        }
        out.write(hdr.toByteArray(StandardCharsets.US_ASCII))
        RandomAccessFile(file, "r").use { raf ->
            raf.seek(start)
            val buf = ByteArray(32768)
            var left = length
            while (left > 0L) {
                val n = raf.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n <= 0) break
                out.write(buf, 0, n)
                left -= n
            }
        }
        out.flush()
    }

    private fun parseQuery(qs: String): Map<String, String> {
        if (qs.isBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in qs.split("&")) {
            val idx = pair.indexOf('=')
            if (idx > 0) {
                out[decodeSegment(pair.substring(0, idx))] = decodeSegment(pair.substring(idx + 1))
            }
        }
        return out
    }

    private fun decodeSegment(s: String): String {
        return try {
            URLDecoder.decode(s, "UTF-8")
        } catch (_: Exception) {
            s
        }
    }

    private fun sendJson(out: OutputStream, status: Int, body: JSONObject) {
        val bytes = body.toString().toByteArray(StandardCharsets.UTF_8)
        val statusText = when (status) {
            200 -> "OK"
            423 -> "Locked"
            else -> "Not Found"
        }
        val hdr = (
            "HTTP/1.1 $status $statusText\r\n" +
                "Content-Type: application/json; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                "Connection: close\r\n\r\n"
            ).toByteArray(StandardCharsets.US_ASCII)
        out.write(hdr)
        out.write(bytes)
        out.flush()
    }

    companion object {
        const val CONTROL_PORT = 20191
        const val DISCOVERY_MAGIC = "MARUCAM_WHOIS"
    }
}
