package io.maru.cam.protocol

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Single live TCP session to a Linklemo / XCThings PPRPC camera on port 20190.
 * Handles LanAuth, video/audio framing, keepalives, status updates, and live controls.
 */
class PprpcCameraClient(
    private val ip: String,
    private val port: Int = PprpcProtocol.DEFAULT_PORT,
    private val did: String,
    private val secret: String,
    private val prekey: String = PprpcProtocol.DEFAULT_PREKEY,
    private val enableAudio: Boolean = true,
    private val onConnected: () -> Unit = {},
    private val onFrame: (jpeg: ByteArray, timestampMs: Long) -> Unit,
    private val onAudio: (pcm8k: ShortArray) -> Unit = {},
    private val onStatus: (PprpcProtocol.DeviceStatus) -> Unit = {},
    private val onError: (String) -> Unit = {}
) {
    private val stopped = AtomicBoolean(false)
    private val seqCounter = AtomicLong(1L)
    private val writeLock = Any()

    @Volatile
    private var activeSocket: Socket? = null

    @Volatile
    private var activeOut: OutputStream? = null

    fun stop() {
        stopped.set(true)
        closeQuietly()
    }

    fun sendNightMode(mode: Long): Boolean {
        return sendCtrl(PprpcProtocol.CMD_NIGHT_SET, PprpcProtocol.buildNightModePayload(mode))
    }

    fun sendFlip(mode: Long): Boolean {
        return sendCtrl(PprpcProtocol.CMD_FLIP_SET, PprpcProtocol.buildFlipPayload(mode))
    }

    fun sendResolution(code: Long): Boolean {
        return sendCtrl(PprpcProtocol.CMD_SETRES, PprpcProtocol.buildResolutionPayload(code))
    }

    private fun sendCtrl(cmd: Long, payload: ByteArray, flag: Int = 0x0C): Boolean {
        synchronized(writeLock) {
            val out = activeOut ?: return false
            return try {
                val seq = seqCounter.getAndIncrement()
                val frame = PprpcProtocol.buildCtrlFrame(seq, cmd, payload, flag, prekey)
                out.write(frame)
                out.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    private fun sendCtrlWithSeq(seq: Long, cmd: Long, payload: ByteArray, flag: Int): Boolean {
        synchronized(writeLock) {
            val out = activeOut ?: return false
            return try {
                val frame = PprpcProtocol.buildCtrlFrame(seq, cmd, payload, flag, prekey)
                out.write(frame)
                out.flush()
                true
            } catch (_: Exception) {
                false
            }
        }
    }

    /**
     * Runs one blocking streaming session until stopped, disconnected, or stalled.
     */
    fun runSession() {
        val sock = Socket()
        activeSocket = sock
        try {
            sock.tcpNoDelay = true
            sock.soTimeout = 400
            sock.connect(InetSocketAddress(ip, port), 5000)
            val input = BufferedInputStream(sock.getInputStream(), 65536)
            val output = sock.getOutputStream()
            activeOut = output

            val reader = StreamFrameReader(input)

            // 1. LanAuth (cmd 2650)
            val authPayload = ByteArrayOutputStream().apply {
                write(PprpcProtocol.pbFieldBytes(2, did.toByteArray(StandardCharsets.UTF_8)))
                write(PprpcProtocol.pbFieldBytes(3, secret.toByteArray(StandardCharsets.UTF_8)))
            }.toByteArray()
            if (!sendCtrl(PprpcProtocol.CMD_LANAUTH, authPayload)) {
                throw IllegalStateException("Failed to send LanAuth")
            }

            var sessionKey: ByteArray? = null
            val authDeadline = System.currentTimeMillis() + 6000L
            while (!stopped.get() && System.currentTimeMillis() < authDeadline && sessionKey == null) {
                val frame = reader.nextFrame() ?: continue
                if (frame.msgType == 4) {
                    val hdr = PprpcProtocol.parseCtrlExhdr(frame.body)
                    if (hdr.cmd == PprpcProtocol.CMD_LANAUTH) {
                        val pt = PprpcProtocol.ctrlDecrypt(hdr.cmd, hdr.seq, hdr.rpc, hdr.ciphertext, prekey)
                        if (pt != null) {
                            val fields = PprpcProtocol.pbParse(pt)
                            sessionKey = fields[1]?.firstOrNull() as? ByteArray
                        }
                    }
                }
            }
            val key = sessionKey ?: throw IllegalStateException("Camera rejected LanAuth")

            var lastVideoAvSeq = 0L
            val fragments = ArrayList<ByteArray>(16)
            var fragBytes = 0
            var started = false
            var lastMediaTs = System.currentTimeMillis()

            fun handleFrame(frame: RawFrame) {
                when (frame.msgType) {
                    4 -> {
                        val hdr = try {
                            PprpcProtocol.parseCtrlExhdr(frame.body)
                        } catch (_: Exception) {
                            return
                        }
                        if (hdr.rpc == 0) {
                            if (hdr.cmd == PprpcProtocol.CMD_PING) {
                                val pt = PprpcProtocol.ctrlDecrypt(hdr.cmd, hdr.seq, hdr.rpc, hdr.ciphertext, prekey)
                                val echo = if (pt != null) {
                                    (PprpcProtocol.pbParse(pt)[1]?.firstOrNull() as? Long) ?: 0L
                                } else 0L
                                val pong = ByteArrayOutputStream().apply {
                                    write(PprpcProtocol.pbFieldVarint(1, echo))
                                    write(PprpcProtocol.pbFieldVarint(2, PprpcProtocol.HB_CONST))
                                    write(PprpcProtocol.pbFieldVarint(3, System.currentTimeMillis()))
                                }.toByteArray()
                                sendCtrlWithSeq(hdr.seq, PprpcProtocol.CMD_PING, pong, flag = 0x0D)
                            } else if (hdr.cmd == PprpcProtocol.CMD_HELLO) {
                                sendCtrlWithSeq(
                                    hdr.seq,
                                    PprpcProtocol.CMD_HELLO,
                                    PprpcProtocol.pbFieldVarint(1, 1L),
                                    flag = 0x0D
                                )
                            }
                        }
                        if (hdr.cmd == PprpcProtocol.CMD_STATUS && hdr.ciphertext.isNotEmpty()) {
                            val pt = PprpcProtocol.ctrlDecrypt(hdr.cmd, hdr.seq, hdr.rpc, hdr.ciphertext, prekey)
                            if (pt != null) {
                                PprpcProtocol.decodeStatus2780(pt)?.let(onStatus)
                            }
                        }
                    }

                    6 -> {
                        if (frame.body.isEmpty()) return
                        lastMediaTs = System.currentTimeMillis()
                        val b0 = frame.body[0].toInt() and 0xFF
                        val subtype = b0 and 0x7F
                        val isStart = (b0 and 0x80) != 0

                        if (subtype == 21) {
                            // G.711 A-law 8kHz mono audio
                            try {
                                val hdr = PprpcProtocol.parseMediaExhdr(frame.body)
                                if (hdr.payload.isNotEmpty()) {
                                    onAudio(PprpcProtocol.decodeAlaw(hdr.payload))
                                }
                            } catch (_: Exception) {
                            }
                            return
                        }
                        if (subtype != 4) return

                        if (isStart) {
                            try {
                                val hdr = PprpcProtocol.parseMediaExhdr(frame.body)
                                lastVideoAvSeq = hdr.avSeq
                            } catch (_: Exception) {
                            }
                            if (started && fragments.isNotEmpty()) {
                                val jpg = PprpcProtocol.decryptMediaFrame(fragments, key)
                                if (jpg != null) {
                                    onFrame(jpg, System.currentTimeMillis())
                                }
                            }
                            fragments.clear()
                            fragments.add(frame.body)
                            fragBytes = frame.body.size
                            started = true
                        } else if (started) {
                            if (fragments.size < 256 && fragBytes + frame.body.size < PprpcProtocol.MAX_FRAME_BYTES) {
                                fragments.add(frame.body)
                                fragBytes += frame.body.size
                            } else {
                                fragments.clear()
                                fragBytes = 0
                                started = false
                            }
                        }
                    }
                }
            }

            fun pump(durationMs: Long) {
                val end = System.currentTimeMillis() + durationMs
                while (!stopped.get() && System.currentTimeMillis() < end) {
                    val f = reader.nextFrame() ?: continue
                    handleFrame(f)
                }
            }

            // 2. Startup sequence
            sendCtrl(PprpcProtocol.CMD_HELLO, PprpcProtocol.pbFieldVarint(1, 1L))
            pump(250L)
            for (cmd in longArrayOf(2653L, 2645L, PprpcProtocol.CMD_VIDEOPLAY)) {
                sendCtrl(cmd, ByteArray(0))
                pump(120L)
            }
            if (enableAudio) {
                sendCtrl(PprpcProtocol.CMD_AUDIO_START, ByteArray(0))
            }

            onConnected()
            lastMediaTs = System.currentTimeMillis()
            var lastPingTs = 0L

            // 3. Steady-state loop with 250ms flow-control keepalive
            while (!stopped.get()) {
                val now = System.currentTimeMillis()
                if (now - lastPingTs >= 250L) {
                    val pingBody = ByteArrayOutputStream().apply {
                        write(PprpcProtocol.pbFieldVarint(1, now))
                        write(PprpcProtocol.pbFieldVarint(4, lastVideoAvSeq))
                    }.toByteArray()
                    if (!sendCtrl(PprpcProtocol.CMD_PING, pingBody)) {
                        throw IllegalStateException("Keepalive send failed")
                    }
                    lastPingTs = now
                }

                val f = reader.nextFrame()
                if (f != null) {
                    handleFrame(f)
                }

                if (System.currentTimeMillis() - lastMediaTs > 7000L) {
                    throw IllegalStateException("Camera stream stalled")
                }
            }
        } catch (e: Exception) {
            if (!stopped.get()) {
                onError(e.message ?: e.javaClass.simpleName)
            }
        } finally {
            closeQuietly()
        }
    }

    private fun closeQuietly() {
        synchronized(writeLock) {
            activeOut = null
        }
        val s = activeSocket
        activeSocket = null
        if (s != null) {
            try {
                s.shutdownInput()
            } catch (_: Exception) {
            }
            try {
                s.close()
            } catch (_: Exception) {
            }
        }
    }

    private data class RawFrame(val msgType: Int, val flag: Int, val body: ByteArray)

    private class StreamFrameReader(private val input: InputStream) {
        fun nextFrame(): RawFrame? {
            while (true) {
                val ctrl = try {
                    input.read()
                } catch (_: SocketTimeoutException) {
                    return null
                }
                if (ctrl < 0) throw EOFException("Camera closed connection")
                val msgType = (ctrl ushr 4) and 0x0F
                if (msgType !in 2..8) continue

                var remain = 0L
                var shift = 0
                var validVarint = false
                while (shift < 35) {
                    val b = readByteBlocking()
                    remain = remain or ((b.toLong() and 0x7FL) shl shift)
                    if ((b and 0x80) == 0) {
                        validVarint = true
                        break
                    }
                    shift += 7
                }
                if (!validVarint || remain <= 0L || remain > PprpcProtocol.MAX_FRAME_BYTES) continue

                val len = remain.toInt()
                val body = ByteArray(len)
                var read = 0
                while (read < len) {
                    val n = try {
                        input.read(body, read, len - read)
                    } catch (_: SocketTimeoutException) {
                        continue
                    }
                    if (n < 0) throw EOFException("Truncated PPRPC frame")
                    read += n
                }
                return RawFrame(msgType = msgType, flag = ctrl and 0x0F, body = body)
            }
        }

        private fun readByteBlocking(): Int {
            while (true) {
                val b = try {
                    input.read()
                } catch (_: SocketTimeoutException) {
                    continue
                }
                if (b < 0) throw EOFException("Unexpected EOF in header")
                return b
            }
        }
    }
}
