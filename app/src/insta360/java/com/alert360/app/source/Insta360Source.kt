package com.alert360.app.source

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.alert360.app.Settings
import com.alert360.core.geometry.DualFisheye
import com.alert360.core.geometry.Rot3
// NOTE: written against the public CameraSDK-Android README (v1.8.x). The
// package names below follow the SDK demo; adjust them if the SDK you are
// issued differs. This flavor is not built in CI because the SDK is private.
import com.arashivision.sdkcamera.InstaCameraSDK
import com.arashivision.sdkcamera.camera.InstaCameraManager
import com.arashivision.sdkcamera.camera.callback.ICameraChangedCallback
import com.arashivision.sdkcamera.camera.callback.IPreviewStatusListener
import com.arashivision.sdkcamera.camera.resolution.PreviewStreamResolution
import com.arashivision.sdkcamera.camera.preview.VideoData
import com.arashivision.sdkcamera.camera.preview.PreviewParamsBuilder

object Insta360Support {
    const val AVAILABLE = true

    fun init(app: Application) {
        InstaCameraSDK.init(app)
    }

    fun createSource(context: Context, settings: Settings): FrameSource = Insta360UsbSource(settings)
}

/**
 * Live 360 frames from an Insta360 X-series camera over USB-C.
 *
 * Flow: openCamera(USB) -> onCameraStatusChanged(enabled) -> startPreviewStream
 * -> onVideoData (H.264 access units, both fisheyes side by side; X5: 2656x1328)
 * -> MediaCodec -> pipeline. The camera must be in "Android" USB mode.
 *
 * With "record to SD" on, the preview is opened as PREVIEW_TYPE_RECORD and
 * startNormalRecord() is called, so the camera keeps its own full-quality
 * .insv recording (for BetterDashcams) while streaming the preview here.
 * Whether X5 firmware allows both at once is an open question (README).
 */
class Insta360UsbSource(private val settings: Settings) : FrameSource, ICameraChangedCallback, IPreviewStatusListener {
    private val main = Handler(Looper.getMainLooper())
    private var sink: FrameSink? = null
    private var decoder: H264StreamDecoder? = null
    private var recording = false
    private val recordToSd: Boolean get() = settings.saveClips
    @Volatile private var stopped = false

    /** Hubs can reset the USB link when car power blips; keep trying to reconnect. */
    private val reconnect = object : Runnable {
        override fun run() {
            if (stopped) return
            val mgr = InstaCameraManager.getInstance()
            if (mgr.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_NONE) {
                sink?.onStatus("Insta360 link lost, reconnecting…")
                runCatching { mgr.openCamera(InstaCameraManager.CONNECT_TYPE_USB) }
                main.postDelayed(this, 3000)
            }
        }
    }

    override fun start(sink: FrameSink) {
        this.sink = sink
        main.post {
            val mgr = InstaCameraManager.getInstance()
            mgr.registerCameraChangedCallback(this)
            if (mgr.cameraConnectedType == InstaCameraManager.CONNECT_TYPE_USB) {
                onCameraStatusChanged(true, InstaCameraManager.CONNECT_TYPE_USB)
            } else {
                sink.onStatus("Connecting to Insta360 over USB… (set the camera's USB mode to Android)")
                mgr.openCamera(InstaCameraManager.CONNECT_TYPE_USB)
            }
        }
    }

    override fun stop() {
        stopped = true
        main.removeCallbacks(reconnect)
        main.post {
            val mgr = InstaCameraManager.getInstance()
            if (recording) runCatching { mgr.stopNormalRecord() }
            recording = false
            mgr.setPreviewStatusChangedListener(null)
            runCatching { mgr.closePreviewStream() }
            mgr.unregisterCameraChangedCallback(this)
            decoder?.stop()
            decoder = null
        }
    }

    // ICameraChangedCallback
    override fun onCameraStatusChanged(enabled: Boolean, connectType: Int) {
        val s = sink ?: return
        if (!enabled) {
            s.onError("Insta360 disconnected")
            decoder?.stop(); decoder = null
            recording = false
            if (!stopped) main.postDelayed(reconnect, 3000)
            return
        }
        main.removeCallbacks(reconnect)
        decoder?.stop()
        val mgr = InstaCameraManager.getInstance()
        val type = mgr.cameraType ?: "Insta360"
        // X5 preview is fixed at 2656x1328, X4 at 2880x1440 (SDK docs).
        val (w, h) = when {
            type.contains("X5", ignoreCase = true) -> 2656 to 1328
            type.contains("X4", ignoreCase = true) -> 2880 to 1440
            else -> 1440 to 720
        }
        s.onSourceInfo(
            SourceInfo(
                "$type USB preview ${w}x$h",
                DualFisheye.sideBySide(w, h, settings.frontIsFirstLens, settings.fisheyeFovDeg.toDouble(), mount = Rot3.yaw(settings.mountYawDeg.toDouble())),
                1,
            ),
        )
        decoder = H264StreamDecoder(w, h) { pic, pts -> s.onPicture(pic, 0, pts, null) }.also { it.start() }
        mgr.setPreviewStatusChangedListener(this)
        val previewType = if (recordToSd) InstaCameraManager.PREVIEW_TYPE_RECORD else InstaCameraManager.PREVIEW_TYPE_NORMAL
        val res = mgr.getSupportedPreviewStreamResolution(previewType)?.firstOrNull() ?: PreviewStreamResolution.STREAM_1440_720_30FPS
        mgr.startPreviewStream(PreviewParamsBuilder().setStreamResolution(res).setPreviewType(previewType).setAudioEnabled(false))
        s.onStatus("Insta360 $type connected, opening preview")
    }

    override fun onCameraConnectError(errorCode: Int) {
        sink?.onError("Insta360 connection failed ($errorCode). Close the Insta360 app and replug the cable.")
        if (!stopped) main.postDelayed(reconnect, 3000)
    }

    override fun onCameraSDCardStateChanged(enabled: Boolean) {}

    // IPreviewStatusListener
    override fun onOpening() {}

    override fun onOpened() {
        sink?.onStatus("Insta360 preview streaming")
        if (recordToSd && !recording) {
            runCatching { InstaCameraManager.getInstance().startNormalRecord() }
                .onSuccess { recording = true; sink?.onStatus("Insta360 recording to SD card + streaming") }
                .onFailure { sink?.onStatus("Could not start SD recording: ${it.message}") }
        }
    }

    override fun onIdle() {
        sink?.onStatus("Insta360 preview stopped")
    }

    override fun onError() {
        sink?.onError("Insta360 preview failed")
    }

    override fun onVideoData(videoData: VideoData) {
        val s = sink ?: return
        val pts = videoData.timestamp * 1000 // ms since camera power-on -> µs
        val key = H264StreamDecoder.isKeyFrame(videoData.data, videoData.size)
        s.onEncodedVideo(videoData.data, videoData.size, pts, key)
        decoder?.feed(videoData.data, 0, videoData.size, pts)
    }
}
