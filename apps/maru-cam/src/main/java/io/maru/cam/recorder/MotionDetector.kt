package io.maru.cam.recorder

import android.graphics.BitmapFactory
import kotlin.math.abs

data class MotionResult(
    val changedPercent: Float,
    val triggered: Boolean,
    val warmedUp: Boolean
)

/**
 * Low-CPU motion detector designed for ~10 FPS MJPEG streams on tablets.
 * Uses an exponential moving background model and automatically ignores sudden
 * whole-frame illumination jumps (such as IR night vision toggling).
 */
class MotionDetector(
    @Volatile var thresholdPercent: Float = 2.2f,
    @Volatile var pixelDelta: Int = 26,
    private val minConsecutiveFrames: Int = 2,
    private val alpha: Float = 0.08f
) {
    private var background: FloatArray? = null
    private var lastWidth = 0
    private var lastHeight = 0
    private var warmupCount = 0
    private var consecutiveHits = 0

    fun reset() {
        background = null
        lastWidth = 0
        lastHeight = 0
        warmupCount = 0
        consecutiveHits = 0
    }

    fun analyzeJpeg(jpegBytes: ByteArray): MotionResult {
        val opts = BitmapFactory.Options().apply {
            inSampleSize = 8
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        val bmp = BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size, opts)
            ?: return MotionResult(0f, triggered = false, warmedUp = warmupCount >= WARMUP_FRAMES)
        return try {
            val w = bmp.width
            val h = bmp.height
            val pixels = IntArray(w * h)
            bmp.getPixels(pixels, 0, w, 0, 0, w, h)
            val luma = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                luma[i] = ((r * 77 + g * 150 + b * 29) ushr 8).toByte()
            }
            analyzeLuma(luma, w, h)
        } finally {
            bmp.recycle()
        }
    }

    fun analyzeLuma(luma: ByteArray, width: Int, height: Int): MotionResult {
        val count = width * height
        if (count <= 0 || luma.size < count) {
            return MotionResult(0f, triggered = false, warmedUp = false)
        }

        val bg = background
        if (bg == null || bg.size != count || width != lastWidth || height != lastHeight) {
            val fresh = FloatArray(count) { (luma[it].toInt() and 0xFF).toFloat() }
            background = fresh
            lastWidth = width
            lastHeight = height
            warmupCount = 1
            consecutiveHits = 0
            return MotionResult(0f, triggered = false, warmedUp = false)
        }

        val delta = pixelDelta.coerceIn(8, 120)
        var changed = 0
        for (i in 0 until count) {
            val cur = (luma[i].toInt() and 0xFF).toFloat()
            if (abs(cur - bg[i]) > delta) {
                changed++
            }
            bg[i] = bg[i] + alpha * (cur - bg[i])
        }

        val pct = (changed * 100f) / count.toFloat()

        if (warmupCount < WARMUP_FRAMES) {
            warmupCount++
            consecutiveHits = 0
            return MotionResult(pct, triggered = false, warmedUp = false)
        }

        // Ignore sudden whole-frame lighting/IR switches (>72% pixels jump at once)
        if (pct > 72f) {
            for (i in 0 until count) {
                bg[i] = (luma[i].toInt() and 0xFF).toFloat()
            }
            consecutiveHits = 0
            return MotionResult(0f, triggered = false, warmedUp = true)
        }

        if (pct >= thresholdPercent) {
            consecutiveHits++
        } else {
            consecutiveHits = 0
        }

        return MotionResult(
            changedPercent = pct,
            triggered = consecutiveHits >= minConsecutiveFrames,
            warmedUp = true
        )
    }

    companion object {
        private const val WARMUP_FRAMES = 5
    }
}
