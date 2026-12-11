package com.alert360.app.detect

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.alert360.core.detect.Box
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector

data class VehicleBox(val box: Box, val label: String, val score: Float)

/**
 * General-purpose vehicle detector: EfficientDet-Lite0 (COCO, Apache-2.0,
 * from MediaPipe's model zoo), run on each perspective view. It finds every
 * car/truck/bus; deciding whether one is police is the job of the evidence
 * stages that follow.
 */
class VehicleDetector(context: Context, useGpu: Boolean, private val threshold: Float, modelAsset: String = "efficientdet_lite0.tflite") : AutoCloseable {
    private val detector: ObjectDetector
    val delegate: String

    init {
        fun build(d: Delegate): ObjectDetector = ObjectDetector.createFromOptions(
            context,
            ObjectDetector.ObjectDetectorOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(modelAsset).setDelegate(d).build())
                .setRunningMode(RunningMode.IMAGE)
                .setScoreThreshold(threshold)
                .setMaxResults(20)
                .setCategoryAllowlist(listOf("car", "truck", "bus", "motorcycle"))
                .build(),
        )
        var det: ObjectDetector? = null
        var name = "CPU"
        if (useGpu) {
            det = runCatching { build(Delegate.GPU) }.onFailure { Log.w(TAG, "GPU delegate failed, using CPU", it) }.getOrNull()
            if (det != null) name = "GPU"
        }
        detector = det ?: build(Delegate.CPU)
        delegate = name
    }

    fun detect(bitmap: Bitmap): List<VehicleBox> {
        val result = detector.detect(BitmapImageBuilder(bitmap).build())
        return result.detections().mapNotNull { d ->
            val c = d.categories().maxByOrNull { it.score() } ?: return@mapNotNull null
            val r = d.boundingBox()
            VehicleBox(Box(r.left, r.top, r.right, r.bottom), c.categoryName(), c.score())
        }
    }

    override fun close() = detector.close()

    companion object {
        private const val TAG = "VehicleDetector"
    }
}
