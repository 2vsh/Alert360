package com.alert360.app.alert

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.util.Log
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

/**
 * Keeps the last few seconds of the processed 360 views (as a JPEG mosaic per
 * processed frame) and, after an alert, writes [preRollMs] before to
 * [postRollMs] after it into an H.264 MP4. This works for every source, so
 * each alert has a matching clip even when the camera isn't recording itself.
 */
class ClipRecorder(
    private val preRollMs: Long = 8_000,
    private val postRollMs: Long = 4_000,
) {
    private data class Frame(val tMs: Long, val jpeg: ByteArray)
    private data class Pending(val alertMs: Long, val file: File, val onDone: (Boolean) -> Unit)

    private val frames = ArrayDeque<Frame>()
    private val pending = mutableListOf<Pending>()
    private val writer = Executors.newSingleThreadExecutor()

    @Synchronized
    fun addFrame(tMs: Long, mosaic: Bitmap) {
        val out = ByteArrayOutputStream(120_000)
        mosaic.compress(Bitmap.CompressFormat.JPEG, 70, out)
        frames.addLast(Frame(tMs, out.toByteArray()))
        val keepFrom = tMs - preRollMs - postRollMs - 2_000
        while (frames.isNotEmpty() && frames.first().tMs < keepFrom) frames.removeFirst()
        val ready = pending.filter { tMs >= it.alertMs + postRollMs }
        for (p in ready) {
            pending.remove(p)
            val clip = frames.filter { it.tMs in (p.alertMs - preRollMs)..(p.alertMs + postRollMs) }
            writer.execute {
                val ok = runCatching { encode(clip, p.file) }.onFailure { Log.e(TAG, "clip failed", it) }.isSuccess
                p.onDone(ok)
            }
        }
    }

    @Synchronized
    fun requestClip(alertMs: Long, file: File, onDone: (Boolean) -> Unit) {
        pending += Pending(alertMs, file, onDone)
    }

    /** Write any clips still waiting for post-roll (called at session end). */
    @Synchronized
    fun flush() {
        val last = frames.lastOrNull()?.tMs ?: return
        for (p in pending.toList()) {
            pending.remove(p)
            val clip = frames.filter { it.tMs in (p.alertMs - preRollMs)..last }
            writer.execute { p.onDone(runCatching { encode(clip, p.file) }.isSuccess) }
        }
    }

    fun shutdown() {
        flush()
        writer.shutdown()
    }

    private fun encode(clip: List<Frame>, file: File) {
        if (clip.isEmpty()) return
        val first = BitmapFactory.decodeByteArray(clip[0].jpeg, 0, clip[0].jpeg.size)
        val w = first.width and -16
        val h = first.height and -16
        val fps = ((clip.size - 1) * 1000.0 / (clip.last().tMs - clip.first().tMs).coerceAtLeast(1)).coerceIn(1.0, 30.0)
        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, 4_000_000)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps.toInt().coerceAtLeast(1))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }
        val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        enc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        enc.start()
        val muxer = MediaMuxer(file.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        var track = -1
        val info = MediaCodec.BufferInfo()
        val t0 = clip.first().tMs
        val argb = IntArray(w * h)
        var inputIndex = 0
        var outputDone = false
        try {
            while (!outputDone) {
                if (inputIndex <= clip.size) {
                    val idx = enc.dequeueInputBuffer(10_000)
                    if (idx >= 0) {
                        if (inputIndex == clip.size) {
                            enc.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        } else {
                            val f = clip[inputIndex]
                            val bmp = if (inputIndex == 0) first else BitmapFactory.decodeByteArray(f.jpeg, 0, f.jpeg.size)
                            bmp.getPixels(argb, 0, w, 0, 0, w, h)
                            val img = enc.getInputImage(idx)!!
                            writeYuv(argb, w, h, img)
                            enc.queueInputBuffer(idx, 0, w * h * 3 / 2, (f.tMs - t0) * 1000, 0)
                        }
                        inputIndex++
                    }
                }
                val out = enc.dequeueOutputBuffer(info, 10_000)
                when {
                    out == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        track = muxer.addTrack(enc.outputFormat)
                        muxer.start()
                    }
                    out >= 0 -> {
                        val buf = enc.getOutputBuffer(out)!!
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) info.size = 0
                        if (info.size > 0 && track >= 0) muxer.writeSampleData(track, buf, info)
                        enc.releaseOutputBuffer(out, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                    }
                }
            }
        } finally {
            runCatching { enc.stop() }; enc.release()
            runCatching { if (track >= 0) muxer.stop() }; runCatching { muxer.release() }
        }
    }

    private fun writeYuv(argb: IntArray, w: Int, h: Int, img: android.media.Image) {
        val yP = img.planes[0]; val uP = img.planes[1]; val vP = img.planes[2]
        val yb = yP.buffer; val ub = uP.buffer; val vb = vP.buffer
        for (y in 0 until h) {
            for (x in 0 until w) {
                val p = argb[y * w + x]
                val r = (p shr 16) and 0xff; val g = (p shr 8) and 0xff; val b = p and 0xff
                val yy = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                yb.put(y * yP.rowStride + x * yP.pixelStride, yy.toByte())
                if (y and 1 == 0 && x and 1 == 0) {
                    val u = ((-38 * r - 74 * g + 112 * b + 128) shr 8) + 128
                    val v = ((112 * r - 94 * g - 18 * b + 128) shr 8) + 128
                    val ci = (y / 2) * uP.rowStride + (x / 2) * uP.pixelStride
                    val vi = (y / 2) * vP.rowStride + (x / 2) * vP.pixelStride
                    ub.put(ci, u.toByte()); vb.put(vi, v.toByte())
                }
            }
        }
    }

    companion object { private const val TAG = "ClipRecorder" }
}
