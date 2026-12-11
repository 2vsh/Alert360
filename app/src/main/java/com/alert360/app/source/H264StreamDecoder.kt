package com.alert360.app.source

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log

/**
 * Decodes a live Annex-B H.264/H.265 elementary stream (as the Insta360 SDK
 * preview delivers it, SPS/PPS in-band) into YUV pictures for the pipeline.
 * Call [feed] from the producer thread; pictures are delivered synchronously
 * to [onPicture] from the same thread.
 */
class H264StreamDecoder(
    private val width: Int,
    private val height: Int,
    private val mime: String = MediaFormat.MIMETYPE_VIDEO_AVC,
    private val onPicture: (YuvPicture, Long) -> Unit,
) {
    private var codec: MediaCodec? = null
    private val info = MediaCodec.BufferInfo()
    var decodedFrames = 0L; private set
    var droppedInputs = 0L; private set

    fun start() {
        val fmt = MediaFormat.createVideoFormat(mime, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            // Ask for low latency where supported (Android 11+ decoders honour it).
            setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            setInteger(MediaFormat.KEY_PRIORITY, 0)
        }
        codec = MediaCodec.createDecoderByType(mime).also {
            it.configure(fmt, null, null, 0)
            it.start()
        }
    }

    fun feed(data: ByteArray, offset: Int, size: Int, ptsUs: Long) {
        val c = codec ?: return
        val idx = c.dequeueInputBuffer(5_000)
        if (idx < 0) {
            droppedInputs++
        } else {
            val buf = c.getInputBuffer(idx)!!
            buf.clear()
            if (size > buf.remaining()) {
                Log.w(TAG, "access unit $size > input buffer ${buf.remaining()}")
                c.queueInputBuffer(idx, 0, 0, ptsUs, 0)
            } else {
                buf.put(data, offset, size)
                c.queueInputBuffer(idx, 0, size, ptsUs, 0)
            }
        }
        drain()
    }

    private fun drain() {
        val c = codec ?: return
        while (true) {
            val out = c.dequeueOutputBuffer(info, 0)
            if (out < 0) return
            if (info.size > 0) {
                c.getOutputImage(out)?.use { img ->
                    decodedFrames++
                    onPicture(YuvPicture.of(img), info.presentationTimeUs)
                }
            }
            c.releaseOutputBuffer(out, false)
        }
    }

    fun stop() {
        codec?.let { runCatching { it.stop() }; runCatching { it.release() } }
        codec = null
    }

    companion object {
        private const val TAG = "H264StreamDecoder"

        /** True if an Annex-B access unit contains an IDR (H.264 NAL type 5) or SPS (7). */
        fun isKeyFrame(data: ByteArray, size: Int): Boolean {
            var i = 0
            while (i + 4 < size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 &&
                    (data[i + 2].toInt() == 1 || (data[i + 2].toInt() == 0 && data[i + 3].toInt() == 1))
                ) {
                    val h = if (data[i + 2].toInt() == 1) i + 3 else i + 4
                    if (h < size) {
                        val t = data[h].toInt() and 0x1f
                        if (t == 5 || t == 7) return true
                    }
                    i = h
                } else {
                    i++
                }
            }
            return false
        }
    }
}
