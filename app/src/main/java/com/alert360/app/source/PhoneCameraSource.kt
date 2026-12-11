package com.alert360.app.source

import android.content.Context
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.alert360.app.Settings
import com.alert360.core.geometry.Pinhole
import com.alert360.core.geometry.Rot3
import java.util.concurrent.Executors

/**
 * The phone's own back camera, for testing the whole pipeline (detection,
 * speech, logging) with no 360 camera attached: put the phone on the
 * windshield in landscape. Only the "front" direction is covered.
 */
class PhoneCameraSource(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val settings: Settings,
) : FrameSource {
    private val executor = Executors.newSingleThreadExecutor()
    private var provider: ProcessCameraProvider? = null
    private var lastRotation = -1
    private var lastSize = Size(0, 0)

    override fun start(sink: FrameSink) {
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setResolutionStrategy(ResolutionStrategy(Size(1920, 1080), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER))
                            .build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_YUV_420_888)
                    .build()
                val start = System.nanoTime()
                analysis.setAnalyzer(executor) { proxy ->
                    proxy.use {
                        val rot = proxy.imageInfo.rotationDegrees
                        val image = proxy.image ?: return@use
                        val pic = YuvPicture.of(image)
                        if (rot != lastRotation || pic.width != lastSize.width || pic.height != lastSize.height) {
                            lastRotation = rot
                            lastSize = Size(pic.width, pic.height)
                            sink.onSourceInfo(
                                SourceInfo(
                                    "Phone camera ${pic.width}x${pic.height} rot $rot",
                                    Pinhole(pic.width, pic.height, settings.phoneCameraHfovDeg.toDouble(), rot, Rot3.yaw(settings.mountYawDeg.toDouble())),
                                    1,
                                ),
                            )
                        }
                        sink.onPicture(pic, 0, (System.nanoTime() - start) / 1000, null)
                    }
                }
                p.unbindAll()
                p.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                sink.onStatus("Phone camera running")
            } catch (e: Exception) {
                sink.onError("Camera failed: ${e.message}", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    override fun stop() {
        ContextCompat.getMainExecutor(context).execute { provider?.unbindAll() }
        executor.shutdown()
    }
}
