package com.alert360.app.source

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.ImageFormat
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.util.Size
import com.alert360.app.LayoutType
import com.alert360.app.Settings
import com.alert360.core.geometry.DualFisheye
import com.alert360.core.geometry.Equirectangular
import com.alert360.core.geometry.Pinhole
import com.alert360.core.geometry.Rot3

/**
 * A UVC camera exposed by Android as an EXTERNAL Camera2 device. Insta360
 * X-series cameras offer a USB "webcam" mode; whether a given phone exposes
 * UVC devices through Camera2 depends on the phone and Android version
 * (Pixels on Android 14+ do for many webcams; untested with Insta360).
 * The picture layout is chosen in settings because webcam firmware may send
 * either a stitched panorama or raw dual fisheye.
 */
class UsbWebcamSource(
    private val context: Context,
    private val settings: Settings,
) : FrameSource {
    private val thread = HandlerThread("uvc").apply { start() }
    private val handler = Handler(thread.looper)
    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var reader: ImageReader? = null

    @SuppressLint("MissingPermission")
    override fun start(sink: FrameSink) {
        val mgr = context.getSystemService(CameraManager::class.java)
        val id = mgr.cameraIdList.firstOrNull {
            mgr.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_EXTERNAL
        }
        if (id == null) {
            sink.onError("No external USB camera found. Put the Insta360 in USB webcam mode, or this phone may not support UVC cameras.")
            sink.onEnded()
            return
        }
        val map = mgr.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)!!
        val sizes = map.getOutputSizes(ImageFormat.YUV_420_888).sortedByDescending { it.width * it.height }
        // Prefer the largest 2:1 mode (360 output), else the largest.
        val size: Size = sizes.firstOrNull { it.width == 2 * it.height } ?: sizes.first()
        val mount = Rot3.yaw(settings.mountYawDeg.toDouble())
        val projection = when (settings.layout) {
            LayoutType.DUAL_FISHEYE -> DualFisheye.sideBySide(size.width, size.height, settings.frontIsFirstLens, settings.fisheyeFovDeg.toDouble(), mount = mount)
            LayoutType.PINHOLE -> Pinhole(size.width, size.height, settings.phoneCameraHfovDeg.toDouble(), 0, mount)
            else -> if (size.width == 2 * size.height) Equirectangular(size.width, size.height, mount) else Pinhole(size.width, size.height, 90.0, 0, mount)
        }
        sink.onSourceInfo(SourceInfo("USB camera $id ${size.width}x${size.height}", projection, 1))
        val r = ImageReader.newInstance(size.width, size.height, ImageFormat.YUV_420_888, 3)
        reader = r
        val t0 = System.nanoTime()
        r.setOnImageAvailableListener({ rd ->
            rd.acquireLatestImage()?.use { img -> sink.onPicture(YuvPicture.of(img), 0, (System.nanoTime() - t0) / 1000, null) }
        }, handler)
        mgr.openCamera(id, object : CameraDevice.StateCallback() {
            override fun onOpened(camera: CameraDevice) {
                device = camera
                val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(r.surface) }
                camera.createCaptureSession(
                    SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        listOf(OutputConfiguration(r.surface)),
                        { handler.post(it) },
                        object : CameraCaptureSession.StateCallback() {
                            override fun onConfigured(s: CameraCaptureSession) {
                                session = s
                                s.setRepeatingRequest(req.build(), null, handler)
                                sink.onStatus("USB camera streaming")
                            }

                            override fun onConfigureFailed(s: CameraCaptureSession) {
                                sink.onError("USB camera session failed")
                            }
                        },
                    ),
                )
            }

            override fun onDisconnected(camera: CameraDevice) {
                sink.onError("USB camera disconnected"); camera.close()
            }

            override fun onError(camera: CameraDevice, error: Int) {
                sink.onError("USB camera error $error"); camera.close()
            }
        }, handler)
    }

    override fun stop() {
        runCatching { session?.close() }
        runCatching { device?.close() }
        runCatching { reader?.close() }
        thread.quitSafely()
    }
}
