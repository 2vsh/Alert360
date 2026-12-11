package com.alert360.app.source

import android.graphics.Rect
import android.media.Image
import com.alert360.core.geometry.SourceProjection
import java.nio.ByteBuffer

/**
 * A YUV 4:2:0 picture in whatever memory layout the producer uses
 * (MediaCodec, CameraX and ImageReader all hand out android.media.Image).
 * Coordinates passed to the renderer are relative to [crop].
 */
class YuvPicture(
    val width: Int,
    val height: Int,
    val crop: Rect,
    val y: ByteBuffer,
    val yRowStride: Int,
    val yPixelStride: Int,
    val u: ByteBuffer,
    val v: ByteBuffer,
    val uvRowStride: Int,
    val uvPixelStride: Int,
) {
    companion object {
        fun of(image: Image): YuvPicture {
            val planes = image.planes
            val crop = image.cropRect ?: Rect(0, 0, image.width, image.height)
            return YuvPicture(
                crop.width(), crop.height(), crop,
                planes[0].buffer, planes[0].rowStride, planes[0].pixelStride,
                planes[1].buffer, planes[2].buffer, planes[1].rowStride, planes[1].pixelStride,
            )
        }
    }
}

/** What a source tells the pipeline once it knows its picture geometry. */
data class SourceInfo(
    val description: String,
    val projection: SourceProjection,
    /** Number of pictures that make one frame (2 for one-lens-per-track files). */
    val planesPerFrame: Int,
    /** Path or URI of the replayed file, for alert logs. */
    val file: String? = null,
)

/** Receives pictures from a source. Called on the source's own thread. */
interface FrameSink {
    fun onSourceInfo(info: SourceInfo)

    /**
     * One decoded picture. Its buffers are only valid during the call.
     * @param plane which plane of the frame this is (0 unless planesPerFrame > 1)
     * @param ptsUs presentation time of the picture
     * @param mediaTimeMs position in the replayed file, null for live sources
     */
    fun onPicture(picture: YuvPicture, plane: Int, ptsUs: Long, mediaTimeMs: Long?)

    /** Raw encoded video, for sources that have it (Insta360 SDK) so clips can be saved without re-encoding. */
    fun onEncodedVideo(data: ByteArray, size: Int, ptsUs: Long, isKeyFrame: Boolean) {}

    /** For file replay when not real-time: block until the pipeline can take another frame. */
    fun awaitReady() {}

    fun onStatus(message: String)
    fun onError(message: String, error: Throwable? = null)
    fun onEnded()
}

interface FrameSource {
    fun start(sink: FrameSink)
    fun stop()
}
