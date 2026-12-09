package io.maru.cam.service

import android.os.Build
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tiny LAN control & live-relay endpoint on TCP/UDP port 20191.
 * Only the PC Control Panel talks to this endpoint so all privacy and camera
 * controls live exclusively on the PC while the tablet stays a passive recorder.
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
                            put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                            put("port", CONTROL_PORT)
                            put("privacyMode", st.privacyMode)
                            put("cameraIp", st.cameraIp)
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
                s.soTimeout = 5000
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8))
                val requestLine = reader.readLine() ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val path = parts[1].substringBefore("?")

                var contentLength = 0
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Content-Length:", ignoreCase = true)) {
                        contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                    }
                }

                val body = if (contentLength in 1..65536) {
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

                    method == "GET" && path == "/stream.mjpg" -> {
                        if (controller.settings.value.privacyMode) {
                            sendJson(out, 423, JSONObject().put("error", "privacy_mode_active"))
                        } else {
                            streamMjpeg(out)
                        }
                    }

                    method == "POST" && path == "/api/privacy" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        val enabled = json.optBoolean("enabled", !controller.settings.value.privacyMode)
                        controller.setPrivacyModeFromPc(enabled)
                        sendJson(out, 200, buildStatusJson())
                    }

                    method == "POST" && path == "/api/control" -> {
                        val json = if (body.isNotBlank()) JSONObject(body) else JSONObject()
                        if (json.has("nightMode")) {
                            controller.setNightModeFromPc(json.optInt("nightMode", 3))
                        }
                        if (json.has("flipMode")) {
                            controller.setFlipModeFromPc(json.optInt("flipMode", 1))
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
                        val rec = controller.toggleManualRecordFromPc()
                        sendJson(out, 200, buildStatusJson().put("recording", rec))
                    }

                    method == "POST" && path == "/api/snapshot" -> {
                        val ok = controller.takeSnapshotFromPc()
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

    private fun buildStatusJson(): JSONObject {
        val st = controller.uiState.value
        val cfg = controller.settings.value
        return JSONObject().apply {
            put("app", "maru-cam")
            put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
            put("privacyMode", st.privacyMode)
            put("connectionState", st.connectionState.name)
            put("statusMessage", st.statusMessage)
            put("cameraIp", st.cameraIp)
            put("cameraDid", st.cameraDid)
            put("cameraFirmware", st.cameraFirmware)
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
            })
        }
    }

    private fun streamMjpeg(out: OutputStream) {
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
            val jpg = controller.latestJpegFlow.value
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
