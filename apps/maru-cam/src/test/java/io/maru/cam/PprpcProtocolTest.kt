package io.maru.cam

import io.maru.cam.protocol.PprpcProtocol
import io.maru.cam.recorder.MotionDetector
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class PprpcProtocolTest {

    @Test
    fun varintRoundTripHandlesUnsigned64Bit() {
        val values = longArrayOf(0L, 1L, 127L, 128L, 2600L, 2650L, 1_700_000_000_000L, PprpcProtocol.HB_CONST)
        for (v in values) {
            val enc = PprpcProtocol.encodeVarint(v)
            val dec = PprpcProtocol.decodeVarint(enc, 0)
            assertEquals(v, dec.value)
            assertEquals(enc.size, dec.nextIndex)
        }
    }

    @Test
    fun protobufAndCtrlCryptoRoundTrip() {
        val did = "PPHA13035ABC4E0040".toByteArray(StandardCharsets.UTF_8)
        val secret = "\$L9\$0123456789abcdef0123456789abcdef".toByteArray(StandardCharsets.UTF_8)
        val payload = ByteArrayOutputStream().apply {
            write(PprpcProtocol.pbFieldBytes(2, did))
            write(PprpcProtocol.pbFieldBytes(3, secret))
            write(PprpcProtocol.pbFieldVarint(7, 42L))
        }.toByteArray()

        val frame = PprpcProtocol.buildCtrlFrame(seq = 3L, cmd = PprpcProtocol.CMD_LANAUTH, plaintext = payload)
        assertEquals(0x48, frame[0].toInt() and 0xFF)

        val lenRes = PprpcProtocol.decodeVarint(frame, 1)
        val body = frame.copyOfRange(lenRes.nextIndex, lenRes.nextIndex + lenRes.value.toInt())
        val hdr = PprpcProtocol.parseCtrlExhdr(body)
        assertEquals(PprpcProtocol.CMD_LANAUTH, hdr.cmd)
        assertEquals(3L, hdr.seq)
        assertEquals(0, hdr.rpc)

        val dec = PprpcProtocol.ctrlDecrypt(hdr.cmd, hdr.seq, hdr.rpc, hdr.ciphertext)
        assertNotNull(dec)
        val parsed = PprpcProtocol.pbParse(dec!!)
        assertArrayEquals(did, parsed[2]?.firstOrNull() as ByteArray)
        assertArrayEquals(secret, parsed[3]?.firstOrNull() as ByteArray)
        assertEquals(42L, parsed[7]?.firstOrNull() as Long)
    }

    @Test
    fun decryptMediaFrameCarvesJpegAcrossFragments() {
        val sessionKey = "0123456789abcdef0123456789abcdef".toByteArray(StandardCharsets.US_ASCII)
        val fakeJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0, 16, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1,
            1, 2, 3, 4, 5, 6, 7, 8,
            0xFF.toByte(), 0xD9.toByte()
        )
        val avCh = 0L
        val avSeq = 7L
        val tt = 123456L
        val keyInput = (String(sessionKey, StandardCharsets.US_ASCII) + ",AVSeq:$avSeq-TT:$tt-AVChannel:$avCh")
            .toByteArray(StandardCharsets.US_ASCII)
        val digest = MessageDigest.getInstance("MD5").digest(keyInput)
        val hexKey = digest.joinToString("") { "%02x".format(it) }.toByteArray(StandardCharsets.US_ASCII)
        val iv = hexKey.copyOfRange(16, 32)
        val cipher = Cipher.getInstance("AES/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hexKey, "AES"), IvParameterSpec(iv))
        val encPrefix = cipher.doFinal(fakeJpeg.copyOfRange(0, 16))

        val frag0 = ByteArrayOutputStream().apply {
            write(0x84) // start=1, subtype=4
            write(0x00)
            write(PprpcProtocol.encodeVarint(avCh))
            write(PprpcProtocol.encodeVarint(avSeq))
            write(PprpcProtocol.encodeVarint(tt))
            write(PprpcProtocol.encodeVarint(16L)) // enclen=16
            write(PprpcProtocol.encodeVarint(1L))
            write(byteArrayOf(0x01, 0x00)) // fragment marker
            write(encPrefix)
        }.toByteArray()

        val frag1 = ByteArrayOutputStream().apply {
            write(0x04) // start=0, subtype=4
            write(0x00)
            write(PprpcProtocol.encodeVarint(avCh))
            write(PprpcProtocol.encodeVarint(avSeq))
            write(PprpcProtocol.encodeVarint(tt + 5))
            write(PprpcProtocol.encodeVarint(0L)) // enclen=0
            write(PprpcProtocol.encodeVarint(1L))
            write(byteArrayOf(0xFF.toByte(), 0x00)) // final marker
            write(fakeJpeg.copyOfRange(16, fakeJpeg.size))
        }.toByteArray()

        val recovered = PprpcProtocol.decryptMediaFrame(listOf(frag0, frag1), sessionKey)
        assertNotNull(recovered)
        assertArrayEquals(fakeJpeg, recovered)
    }

    @Test
    fun motionDetectorTriggersOnRealMotionAndIgnoresIrFlash() {
        val detector = MotionDetector(thresholdPercent = 5.0f, pixelDelta = 25, minConsecutiveFrames = 2)
        val w = 20
        val h = 10
        val still = ByteArray(w * h) { 50.toByte() }

        // Warm-up frames should never trigger
        repeat(6) {
            val r = detector.analyzeLuma(still, w, h)
            assertFalse(r.triggered)
        }

        // Whole-frame sudden brightness jump (IR switch) should be suppressed
        val irFlash = ByteArray(w * h) { 200.toByte() }
        val flashRes = detector.analyzeLuma(irFlash, w, h)
        assertFalse(flashRes.triggered)

        // Localized movement (20% of pixels change) across 2 consecutive frames must trigger
        val moving = irFlash.copyOf()
        for (i in 0 until 40) moving[i] = 20.toByte()
        val hit1 = detector.analyzeLuma(moving, w, h)
        assertFalse(hit1.triggered) // requires 2 consecutive frames
        val hit2 = detector.analyzeLuma(moving, w, h)
        assertTrue(hit2.triggered)
        assertTrue(hit2.changedPercent >= 15.0f)
    }
}
