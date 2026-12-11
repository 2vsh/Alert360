package com.alert360.app.source

import android.content.Context
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import com.alert360.app.LayoutType
import com.alert360.app.Settings
import com.alert360.core.geometry.DualFisheye
import com.alert360.core.geometry.Equirectangular
import com.alert360.core.geometry.Pinhole
import com.alert360.core.geometry.Rot3
import com.alert360.core.insv.Insv
import com.alert360.core.insv.InsvMetadata
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Replays a recorded video through the same pipeline as a live camera.
 *
 * Handles:
 *  - X4/X5 `.insv` with two video tracks (one fisheye lens each): both are
 *    decoded and paired by timestamp; the trailer says which track is lens 0.
 *  - Single-track `.insv`/`.lrv` with both lenses side by side.
 *  - Stitched 360 MP4 exports (equirectangular).
 *  - Ordinary dashcam MP4s (treated as a forward-facing normal camera).
 *
 * Tip: if the phone can't decode two 3840x3840 HEVC tracks in real time,
 * replay the matching `LRV_*.lrv` proxy instead (same timeline, low-res).
 */
class VideoFileSource(
    private val context: Context,
    private val uri: Uri,
    private val settings: Settings,
) : FrameSource {
    @Volatile private var running = false
    private var thread: Thread? = null

    override fun start(sink: FrameSink) {
        running = true
        thread = Thread({ runCatching { run(sink) }.onFailure { sink.onError("Replay failed: ${it.message}", it) }; sink.onEnded() }, "replay").also { it.start() }
    }

    override fun stop() {
        running = false
        thread?.join(2000)
        thread = null
    }

    private fun readMetadata(): InsvMetadata? = runCatching {
        context.contentResolver.openFileDescriptor(uri, "r")!!.use { pfd ->
            FileInputStream(pfd.fileDescriptor).channel.use { ch ->
                val src = ChannelSource(ch)
                val trailer = Insv.readTrailer(src) ?: return@use null
                val ref = trailer.find(Insv.RecordType.METADATA) ?: return@use null
                InsvMetadata.decode(src.read(ref.fileOffset, ref.size))
            }
        }
    }.onFailure { Log.w(TAG, "trailer read failed", it) }.getOrNull()

    private class ChannelSource(private val ch: FileChannel) : Insv.Source {
        override val length: Long get() = ch.size()
        override fun read(offset: Long, size: Int): ByteArray {
            val b = ByteBuffer.allocate(size)
            var pos = offset
            while (b.hasRemaining()) {
                val n = ch.read(b, pos)
                if (n < 0) break
                pos += n
            }
            return b.array()
        }
    }

    private fun run(sink: FrameSink) {
        val meta = readMetadata()
        val extractor = MediaExtractor()
        extractor.setDataSource(context, uri, null)
        val videoTracks = (0 until extractor.trackCount).filter {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
        }
        require(videoTracks.isNotEmpty()) { "no video track" }
        val useTracks = if (videoTracks.size >= 2) videoTracks.take(2) else videoTracks.take(1)
        val formats = useTracks.map { extractor.getTrackFormat(it) }
        val w = formats[0].getInteger(MediaFormat.KEY_WIDTH)
        val h = formats[0].getInteger(MediaFormat.KEY_HEIGHT)
        val mount = Rot3.yaw(settings.mountYawDeg.toDouble())
        val fov = settings.fisheyeFovDeg.toDouble()

        // Which plane (decoder) carries the front lens.
        val lens0Track = meta?.lens0Track(useTracks.size) ?: 0
        val frontPlane = if (settings.frontIsFirstLens) lens0Track else 1 - lens0Track

        val layout = when (settings.layout) {
            LayoutType.AUTO -> when {
                useTracks.size == 2 -> LayoutType.TWO_TRACK_FISHEYE
                meta != null && w == 2 * h -> LayoutType.DUAL_FISHEYE
                w == 2 * h -> LayoutType.EQUIRECT
                else -> LayoutType.PINHOLE
            }
            else -> settings.layout
        }
        val projection = when (layout) {
            LayoutType.TWO_TRACK_FISHEYE -> DualFisheye.twoPlanes(minOf(w, h), frontPlane, fov, mount = mount)
            LayoutType.DUAL_FISHEYE -> DualFisheye.sideBySide(w, h, settings.frontIsFirstLens, fov, mount = mount)
            LayoutType.EQUIRECT -> Equirectangular(w, h, mount)
            else -> Pinhole(w, h, settings.phoneCameraHfovDeg.toDouble(), 0, mount)
        }
        val planes = if (layout == LayoutType.TWO_TRACK_FISHEYE) 2 else 1
        val activeTracks = useTracks.take(planes)
        sink.onSourceInfo(
            SourceInfo(
                "${meta?.cameraType ?: "video"} ${w}x$h, ${layout.label}" + (meta?.firmware?.let { ", fw $it" } ?: ""),
                projection, planes, uri.toString(),
            ),
        )

        val decoders = activeTracks.mapIndexed { plane, track ->
            extractor.selectTrack(track)
            val fmt = extractor.getTrackFormat(track)
            fmt.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(fmt, null, null, 0)
            codec.start()
            track to (plane to codec)
        }.toMap()

        val info = MediaCodec.BufferInfo()
        var inputDone = false
        val ended = BooleanArray(decoders.size)
        val eosSent = BooleanArray(decoders.size)
        val wallStart = SystemClock.elapsedRealtime()
        var firstPts = -1L
        try {
            while (running && !ended.all { it }) {
                if (!inputDone) {
                    val track = extractor.sampleTrackIndex
                    if (track < 0) {
                        for ((plane, codec) in decoders.values) {
                            if (eosSent[plane]) continue
                            val idx = codec.dequeueInputBuffer(10_000)
                            if (idx >= 0) {
                                codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                eosSent[plane] = true
                            }
                        }
                        inputDone = eosSent.all { it }
                    } else {
                        val codec = decoders[track]?.second
                        if (codec == null) {
                            extractor.advance()
                        } else {
                            val idx = codec.dequeueInputBuffer(10_000)
                            if (idx >= 0) {
                                val buf = codec.getInputBuffer(idx)!!
                                val n = extractor.readSampleData(buf, 0)
                                if (n < 0) {
                                    codec.queueInputBuffer(idx, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    eosSent[decoders.getValue(track).first] = true
                                } else {
                                    codec.queueInputBuffer(idx, 0, n, extractor.sampleTime, 0)
                                }
                                extractor.advance()
                            }
                        }
                    }
                }
                for ((plane, codec) in decoders.values) {
                    if (ended[plane]) continue
                    val out = codec.dequeueOutputBuffer(info, 2_000)
                    if (out < 0) continue
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        ended[plane] = true
                    }
                    if (info.size > 0) {
                        if (firstPts < 0) firstPts = info.presentationTimeUs
                        val mediaMs = (info.presentationTimeUs - firstPts) / 1000
                        if (settings.replayRealtime) {
                            val wait = mediaMs - (SystemClock.elapsedRealtime() - wallStart)
                            if (wait > 0) Thread.sleep(wait)
                        } else if (plane == 0) {
                            sink.awaitReady()
                        }
                        codec.getOutputImage(out)?.use { img ->
                            sink.onPicture(YuvPicture.of(img), plane, info.presentationTimeUs, mediaMs)
                        }
                    }
                    codec.releaseOutputBuffer(out, false)
                }
            }
        } finally {
            decoders.values.forEach { (_, c) -> runCatching { c.stop() }; runCatching { c.release() } }
            extractor.release()
        }
        if (running) sink.onStatus("Replay finished")
    }

    companion object {
        private const val TAG = "VideoFileSource"
    }
}
