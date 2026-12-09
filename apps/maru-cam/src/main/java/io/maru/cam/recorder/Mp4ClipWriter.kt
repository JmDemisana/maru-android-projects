package io.maru.cam.recorder

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class TimedFrame(
    val jpeg: ByteArray,
    val timestampMs: Long
)

/**
 * Hardware-accelerated H.264 MP4 encoder using Surface input.
 * Using COLOR_FormatSurface avoids SoC-specific YUV stride/color issues on
 * Huawei Kirin, Snapdragon, and MediaTek tablets.
 */
object Mp4ClipWriter {
    private const val MIME_TYPE = MediaFormat.MIMETYPE_VIDEO_AVC
    private const val BITRATE = 1_500_000
    private const val FRAME_RATE = 10
    private const val IFRAME_INTERVAL = 2

    fun encodeClip(
        frames: List<TimedFrame>,
        outputFile: File,
        thumbFile: File
    ): Long {
        if (frames.isEmpty()) return 0L

        // Probe first valid frame dimensions
        val firstBmp = frames.firstNotNullOfOrNull {
            BitmapFactory.decodeByteArray(it.jpeg, 0, it.jpeg.size)
        } ?: return 0L

        // Ensure dimensions are multiples of 16 for universal H.264 hardware encoder compatibility
        val width = (firstBmp.width / 16) * 16
        val height = (firstBmp.height / 16) * 16
        firstBmp.recycle()
        if (width < 64 || height < 64) return 0L

        // Save middle frame as crisp thumbnail
        val thumbFrame = frames[frames.size / 2]
        try {
            thumbFile.writeBytes(thumbFrame.jpeg)
        } catch (_: Exception) {
        }

        val format = MediaFormat.createVideoFormat(MIME_TYPE, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, BITRATE)
            setInteger(MediaFormat.KEY_FRAME_RATE, FRAME_RATE)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, IFRAME_INTERVAL)
        }

        var codec: MediaCodec? = null
        var surface: Surface? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        var trackIndex = -1
        val bufferInfo = MediaCodec.BufferInfo()
        val timeFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = (height * 0.036f).coerceIn(14f, 24f)
            setShadowLayer(2f, 1f, 1f, Color.BLACK)
        }
        val bgPaint = Paint().apply {
            color = Color.argb(140, 0, 0, 0)
        }

        val baseTsMs = frames.first().timestampMs
        var lastPtsUs = -1L
        val ptsQueue = ArrayDeque<Long>(frames.size)
        var lastMuxPtsUs = -1L

        fun drain(endOfStream: Boolean) {
            val enc = codec ?: return
            if (endOfStream) {
                enc.signalEndOfInputStream()
            }
            while (true) {
                val outIndex = enc.dequeueOutputBuffer(bufferInfo, if (endOfStream) 10_000L else 0L)
                when {
                    outIndex == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!endOfStream) break
                    }
                    outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        if (!muxerStarted) {
                            val mx = muxer ?: throw IllegalStateException("Muxer null")
                            trackIndex = mx.addTrack(enc.outputFormat)
                            mx.start()
                            muxerStarted = true
                        }
                    }
                    outIndex >= 0 -> {
                        val encoded = enc.getOutputBuffer(outIndex)
                        if (encoded != null && bufferInfo.size > 0 &&
                            (bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 &&
                            muxerStarted
                        ) {
                            val targetPts = if (ptsQueue.isNotEmpty()) {
                                ptsQueue.removeFirst()
                            } else {
                                if (lastMuxPtsUs < 0L) 0L else lastMuxPtsUs + 100_000L
                            }
                            val safePts = if (targetPts <= lastMuxPtsUs) lastMuxPtsUs + 33_333L else targetPts
                            lastMuxPtsUs = safePts
                            bufferInfo.presentationTimeUs = safePts

                            encoded.position(bufferInfo.offset)
                            encoded.limit(bufferInfo.offset + bufferInfo.size)
                            muxer?.writeSampleData(trackIndex, encoded, bufferInfo)
                        }
                        enc.releaseOutputBuffer(outIndex, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            break
                        }
                    }
                }
            }
        }

        try {
            codec = MediaCodec.createEncoderByType(MIME_TYPE)
            codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            surface = codec.createInputSurface()
            codec.start()
            muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

            val dstRect = Rect(0, 0, width, height)
            val drawPaint = Paint(Paint.FILTER_BITMAP_FLAG)

            for (frame in frames) {
                val bmp = BitmapFactory.decodeByteArray(frame.jpeg, 0, frame.jpeg.size) ?: continue
                try {
                    val rawPtsUs = ((frame.timestampMs - baseTsMs).coerceAtLeast(0L)) * 1000L
                    val ptsUs = if (rawPtsUs <= lastPtsUs) lastPtsUs + 100_000L else rawPtsUs
                    lastPtsUs = ptsUs
                    ptsQueue.addLast(ptsUs)

                    val canvas: Canvas = surface.lockCanvas(null)
                    try {
                        canvas.drawColor(Color.BLACK)
                        canvas.drawBitmap(bmp, null, dstRect, drawPaint)
                        // Subtle timestamp watermark in top-left corner
                        val stamp = timeFormat.format(Date(frame.timestampMs))
                        val tw = textPaint.measureText(stamp)
                        val pad = 8f
                        canvas.drawRect(8f, 8f, 8f + tw + pad * 2, 8f + textPaint.textSize + pad * 1.4f, bgPaint)
                        canvas.drawText(stamp, 8f + pad, 8f + textPaint.textSize + pad * 0.3f, textPaint)
                    } finally {
                        surface.unlockCanvasAndPost(canvas)
                    }
                    drain(endOfStream = false)
                } finally {
                    bmp.recycle()
                }
            }

            drain(endOfStream = true)
            return (frames.last().timestampMs - baseTsMs).coerceAtLeast(1000L)
        } catch (_: Exception) {
            outputFile.delete()
            return 0L
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                surface?.release()
            } catch (_: Exception) {
            }
            try {
                if (muxerStarted) muxer?.stop()
            } catch (_: Exception) {
            }
            try {
                muxer?.release()
            } catch (_: Exception) {
            }
        }
    }
}
