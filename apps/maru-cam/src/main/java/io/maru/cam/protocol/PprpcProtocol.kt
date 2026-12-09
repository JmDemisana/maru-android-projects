package io.maru.cam.protocol

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin implementation of the local Linklemo / XCThings PPRPC protocol
 * (TCP/UDP port 20190). Zero cloud or external dependencies.
 */
object PprpcProtocol {
    const val DEFAULT_PORT = 20190
    const val DEFAULT_PREKEY = "A2r0i1m1a2M0a1x6toriQue"
    val UDP_PREFIX = byteArrayOf(0x51, 0x70)

    // Unsigned 18446744073709551586 == -30L in two's complement signed 64-bit
    const val HB_CONST: Long = -30L

    const val CMD_HELLO = 106L
    const val CMD_PING = 107L
    const val CMD_DEVINFO = 2600L
    const val CMD_VIDEOPLAY = 2610L
    const val CMD_SETRES = 2612L
    const val CMD_FLIP_SET = 2613L
    const val CMD_AUDIO_START = 2614L
    const val CMD_NIGHT_SET = 2635L
    const val CMD_LANAUTH = 2650L
    const val CMD_STATUS = 2780L

    const val NIGHT_ON = 1L
    const val NIGHT_OFF = 2L
    const val NIGHT_AUTO = 3L

    const val FLIP_UPRIGHT = 1L
    const val FLIP_HORIZONTAL = 2L
    const val FLIP_VERTICAL = 3L
    const val FLIP_ROTATE_180 = 4L

    const val RES_HD = 10L
    const val RES_UHD = 15L

    const val MAX_FRAME_BYTES = 8 * 1024 * 1024

    data class VarintResult(val value: Long, val nextIndex: Int)
    data class CtrlHeader(val cmd: Long, val seq: Long, val rpc: Int, val ciphertext: ByteArray)
    data class MediaHeader(
        val isFrameStart: Boolean,
        val subtype: Int,
        val avChannel: Long,
        val avSeq: Long,
        val timestamp: Long,
        val encLen: Long,
        val payload: ByteArray
    )
    data class DeviceStatus(
        val did: String?,
        val batteryPercent: Int?,
        val chargingFlag: Int?,
        val info: List<String>
    )

    fun encodeVarint(value: Long): ByteArray {
        val out = ByteArrayOutputStream(10)
        var v = value
        while (true) {
            val b = (v and 0x7FL).toInt()
            v = v ushr 7
            if (v != 0L) {
                out.write(b or 0x80)
            } else {
                out.write(b)
                break
            }
        }
        return out.toByteArray()
    }

    fun decodeVarint(buf: ByteArray, startIndex: Int): VarintResult {
        var i = startIndex
        var shift = 0
        var result = 0L
        while (i < buf.size && shift < 64) {
            val b = buf[i].toInt() and 0xFF
            i++
            result = result or ((b.toLong() and 0x7FL) shl shift)
            if ((b and 0x80) == 0) {
                return VarintResult(result, i)
            }
            shift += 7
        }
        throw IllegalArgumentException("Truncated or invalid varint at $startIndex")
    }

    fun pbFieldBytes(field: Int, data: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(data.size + 12)
        out.write(encodeVarint(((field.toLong() shl 3) or 2L)))
        out.write(encodeVarint(data.size.toLong()))
        out.write(data)
        return out.toByteArray()
    }

    fun pbFieldVarint(field: Int, value: Long): ByteArray {
        val out = ByteArrayOutputStream(16)
        out.write(encodeVarint((field.toLong() shl 3)))
        out.write(encodeVarint(value))
        return out.toByteArray()
    }

    fun pbParse(buf: ByteArray): Map<Int, List<Any>> {
        val out = LinkedHashMap<Int, MutableList<Any>>()
        var i = 0
        val n = buf.size
        while (i < n) {
            val tagRes = try {
                decodeVarint(buf, i)
            } catch (_: Exception) {
                break
            }
            i = tagRes.nextIndex
            val field = (tagRes.value ushr 3).toInt()
            val wireType = (tagRes.value and 7L).toInt()
            val value: Any = try {
                when (wireType) {
                    0 -> {
                        val v = decodeVarint(buf, i)
                        i = v.nextIndex
                        v.value
                    }
                    2 -> {
                        val ln = decodeVarint(buf, i)
                        i = ln.nextIndex
                        val lenInt = ln.value.toInt()
                        if (lenInt < 0 || i + lenInt > n) break
                        val bytes = buf.copyOfRange(i, i + lenInt)
                        i += lenInt
                        bytes
                    }
                    5 -> {
                        if (i + 4 > n) break
                        val v = (buf[i].toLong() and 0xFF) or
                            ((buf[i + 1].toLong() and 0xFF) shl 8) or
                            ((buf[i + 2].toLong() and 0xFF) shl 16) or
                            ((buf[i + 3].toLong() and 0xFF) shl 24)
                        i += 4
                        v
                    }
                    1 -> {
                        if (i + 8 > n) break
                        var v = 0L
                        for (k in 0 until 8) {
                            v = v or ((buf[i + k].toLong() and 0xFF) shl (k * 8))
                        }
                        i += 8
                        v
                    }
                    else -> break
                }
            } catch (_: Exception) {
                break
            }
            out.getOrPut(field) { mutableListOf() }.add(value)
        }
        return out
    }

    private fun md5HexBytes(input: ByteArray): ByteArray {
        val digest = MessageDigest.getInstance("MD5").digest(input)
        val hex = StringBuilder(32)
        for (b in digest) {
            val v = b.toInt() and 0xFF
            hex.append(HEX_CHARS[v ushr 4])
            hex.append(HEX_CHARS[v and 0x0F])
        }
        return hex.toString().toByteArray(StandardCharsets.US_ASCII)
    }

    private val HEX_CHARS = "0123456789abcdef".toCharArray()

    fun ctrlKey(cmd: Long, seq: Long, rpc: Int, prekey: String = DEFAULT_PREKEY): ByteArray {
        val keyStr = "$prekey,ID:$cmd-SEQ:$seq-RPC:$rpc"
        return md5HexBytes(keyStr.toByteArray(StandardCharsets.UTF_8))
    }

    fun ctrlEncrypt(
        cmd: Long,
        seq: Long,
        rpc: Int,
        plaintext: ByteArray,
        prekey: String = DEFAULT_PREKEY
    ): ByteArray {
        if (plaintext.isEmpty()) return ByteArray(0)
        val key = ctrlKey(cmd, seq, rpc, prekey)
        val iv = key.copyOfRange(0, 16)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
        return cipher.doFinal(plaintext)
    }

    fun ctrlDecrypt(
        cmd: Long,
        seq: Long,
        rpc: Int,
        ciphertext: ByteArray,
        prekey: String = DEFAULT_PREKEY
    ): ByteArray? {
        if (ciphertext.isEmpty() || ciphertext.size % 16 != 0) return null
        return try {
            val key = ctrlKey(cmd, seq, rpc, prekey)
            val iv = key.copyOfRange(0, 16)
            val cipher = Cipher.getInstance("AES/CBC/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            val padded = cipher.doFinal(ciphertext)
            val pad = padded.last().toInt() and 0xFF
            if (pad !in 1..16 || pad > padded.size) return null
            for (k in padded.size - pad until padded.size) {
                if ((padded[k].toInt() and 0xFF) != pad) return null
            }
            padded.copyOfRange(0, padded.size - pad)
        } catch (_: Exception) {
            null
        }
    }

    fun buildCtrlFrame(
        seq: Long,
        cmd: Long,
        plaintext: ByteArray = ByteArray(0),
        flag: Int = 0x0C,
        prekey: String = DEFAULT_PREKEY
    ): ByteArray {
        val rpc = flag and 3
        val encrypted = ctrlEncrypt(cmd, seq, rpc, plaintext, prekey)
        val body = ByteArrayOutputStream(encrypted.size + 24)
        body.write(encodeVarint(seq))
        body.write(encodeVarint(cmd))
        body.write(flag and 0xFF)
        if (rpc == 1) {
            body.write(encodeVarint(0L))
        }
        body.write(encrypted)
        val bodyBytes = body.toByteArray()

        val frame = ByteArrayOutputStream(bodyBytes.size + 8)
        frame.write(0x48)
        frame.write(encodeVarint(bodyBytes.size.toLong()))
        frame.write(bodyBytes)
        return frame.toByteArray()
    }

    fun parseCtrlExhdr(body: ByteArray): CtrlHeader {
        val seqRes = decodeVarint(body, 0)
        val cmdRes = decodeVarint(body, seqRes.nextIndex)
        var p = cmdRes.nextIndex
        if (p >= body.size) throw IllegalArgumentException("Truncated CTRL header")
        val flag = body[p].toInt() and 0xFF
        p++
        val rpc = flag and 3
        if (rpc == 1) {
            val extra = decodeVarint(body, p)
            p = extra.nextIndex
        }
        val ct = if (p < body.size) body.copyOfRange(p, body.size) else ByteArray(0)
        return CtrlHeader(cmd = cmdRes.value, seq = seqRes.value, rpc = rpc, ciphertext = ct)
    }

    fun parseMediaExhdr(body: ByteArray): MediaHeader {
        if (body.size < 2) throw IllegalArgumentException("Truncated MEDIA header")
        val b0 = body[0].toInt() and 0xFF
        val isStart = (b0 and 0x80) != 0
        val subtype = b0 and 0x7F
        var p = 2
        val vals = LongArray(5)
        for (k in 0 until 5) {
            val r = decodeVarint(body, p)
            vals[k] = r.value
            p = r.nextIndex
        }
        // Fixed 2-byte fragment marker (01 00, 02 00, ..., ff 00)
        if (p + 2 > body.size) throw IllegalArgumentException("Truncated MEDIA fragment marker")
        p += 2
        val payload = if (p < body.size) body.copyOfRange(p, body.size) else ByteArray(0)
        return MediaHeader(
            isFrameStart = isStart,
            subtype = subtype,
            avChannel = vals[0],
            avSeq = vals[1],
            timestamp = vals[2],
            encLen = vals[3],
            payload = payload
        )
    }

    fun decryptMediaFrame(fragments: List<ByteArray>, sessionKey: ByteArray): ByteArray? {
        if (fragments.isEmpty()) return null
        val out = ByteArrayOutputStream(32768)
        for (frag in fragments) {
            val hdr = try {
                parseMediaExhdr(frag)
            } catch (_: Exception) {
                return null
            }
            val data = hdr.payload
            if (hdr.encLen > 0L) {
                val suffix = ",AVSeq:${hdr.avSeq}-TT:${hdr.timestamp}-AVChannel:${hdr.avChannel}"
                    .toByteArray(StandardCharsets.US_ASCII)
                val keyInput = ByteArray(sessionKey.size + suffix.size)
                System.arraycopy(sessionKey, 0, keyInput, 0, sessionKey.size)
                System.arraycopy(suffix, 0, keyInput, sessionKey.size, suffix.size)
                val key = md5HexBytes(keyInput)
                val iv = key.copyOfRange(16, 32)
                val alignedEnc = (hdr.encLen.toInt() / 16) * 16
                val alignedData = (data.size / 16) * 16
                val n = minOf(alignedEnc, alignedData)
                if (n > 0) {
                    val cipher = Cipher.getInstance("AES/CBC/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
                    out.write(cipher.doFinal(data, 0, n))
                }
                if (n < data.size) {
                    out.write(data, n, data.size - n)
                }
            } else {
                out.write(data)
            }
        }
        val blob = out.toByteArray()
        val soi = findMarker(blob, 0xFF.toByte(), 0xD8.toByte(), 0)
        if (soi < 0) return null
        val eoi = findMarker(blob, 0xFF.toByte(), 0xD9.toByte(), soi + 2)
        if (eoi < 0) return null
        return blob.copyOfRange(soi, eoi + 2)
    }

    private fun findMarker(data: ByteArray, b1: Byte, b2: Byte, start: Int): Int {
        val limit = data.size - 1
        var i = start
        while (i < limit) {
            if (data[i] == b1 && data[i + 1] == b2) return i
            i++
        }
        return -1
    }

    fun decodeStatus2780(plaintext: ByteArray): DeviceStatus? {
        val f = pbParse(plaintext)
        val inner = f[1]?.firstOrNull() as? ByteArray ?: return null
        val o = pbParse(inner)
        val did = (o[2]?.firstOrNull() as? ByteArray)?.toString(StandardCharsets.UTF_8)
        var battery: Int? = null
        var flag0: Int? = null
        val infoList = mutableListOf<String>()
        val nested = o[4]?.firstOrNull() as? ByteArray
        if (nested != null) {
            val nf = pbParse(nested)
            val flags = nf[2]?.firstOrNull() as? ByteArray
            if (flags != null) {
                if (flags.isNotEmpty()) flag0 = flags[0].toInt() and 0xFF
                if (flags.size >= 2) battery = flags[1].toInt() and 0xFF
            }
            nf[4]?.forEach { item ->
                if (item is ByteArray && item.isNotEmpty() && item.all { it in 32..126 }) {
                    infoList.add(item.toString(StandardCharsets.US_ASCII))
                }
            }
        }
        return DeviceStatus(did = did, batteryPercent = battery, chargingFlag = flag0, info = infoList)
    }

    fun decodeAlaw(alaw: ByteArray): ShortArray {
        val pcm = ShortArray(alaw.size)
        for (i in alaw.indices) {
            val v = (alaw[i].toInt() and 0xFF) xor 0x55
            var sample = (v and 0x0F) shl 4
            val seg = (v and 0x70) ushr 4
            if (seg == 0) {
                sample += 8
            } else {
                sample += 0x108
                sample = sample shl (seg - 1)
            }
            pcm[i] = (if ((v and 0x80) != 0) sample else -sample).toShort()
        }
        return pcm
    }

    fun buildDiscoveryPing(): ByteArray {
        // 0x5170 + CTRL(0x48) + len(4) + seq=1, cmd=2600 (a8 14), flag=0x0c
        return byteArrayOf(0x51, 0x70, 0x48, 0x04, 0x01, 0xA8.toByte(), 0x14, 0x0C)
    }

    fun buildNightModePayload(mode: Long): ByteArray = pbFieldVarint(2, mode)
    fun buildFlipPayload(mode: Long): ByteArray = pbFieldVarint(2, mode)
    fun buildResolutionPayload(code: Long): ByteArray = pbFieldVarint(2, code)
}
