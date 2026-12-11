package com.alert360.app.detect

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import com.alert360.core.detect.Box
import com.alert360.core.detect.ClassifierEvidence
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.imageclassifier.ImageClassifier
import com.google.mediapipe.tasks.vision.objectdetector.ObjectDetector
import java.io.File

/**
 * Optional trained police models (produced by the training work, not shipped
 * yet). Either or both may be present:
 *
 *  - `police_classifier.tflite`: MediaPipe ImageClassifier model run on vehicle crops.
 *  - `police_detector.tflite`: MediaPipe ObjectDetector model run on whole views;
 *    its boxes are matched to vehicle boxes by IoU.
 *
 * Looked up in the app's files dir first (so a new model can be pushed with
 * `adb push` without rebuilding), then in assets. Labels are mapped by name:
 * police_marked / police_low_profile -> marked, police_unmarked -> unmarked,
 * anything else -> other.
 */
class PoliceModel private constructor(
    private val classifier: ImageClassifier?,
    private val detector: ObjectDetector?,
) : AutoCloseable {
    val description: String = listOfNotNull(classifier?.let { "classifier" }, detector?.let { "detector" }).joinToString("+").ifEmpty { "none" }
    val hasClassifier get() = classifier != null
    val hasDetector get() = detector != null

    fun classifyCrop(crop: Bitmap): ClassifierEvidence? {
        val c = classifier ?: return null
        val res = runCatching { c.classify(BitmapImageBuilder(crop).build()) }.getOrNull() ?: return null
        val cats = res.classificationResult().classifications().firstOrNull()?.categories() ?: return null
        var marked = 0f; var unmarked = 0f; var other = 0f
        for (cat in cats) {
            when (map(cat.categoryName())) {
                0 -> marked += cat.score()
                1 -> unmarked += cat.score()
                else -> other += cat.score()
            }
        }
        return ClassifierEvidence(marked, unmarked, other)
    }

    data class PoliceBox(val box: Box, val evidence: ClassifierEvidence)

    fun detectView(view: Bitmap): List<PoliceBox> {
        val d = detector ?: return emptyList()
        val res = runCatching { d.detect(BitmapImageBuilder(view).build()) }.getOrNull() ?: return emptyList()
        return res.detections().mapNotNull { det ->
            val c = det.categories().maxByOrNull { it.score() } ?: return@mapNotNull null
            val r = det.boundingBox()
            val ev = when (map(c.categoryName())) {
                0 -> ClassifierEvidence(c.score(), 0f, 1 - c.score())
                1 -> ClassifierEvidence(0f, c.score(), 1 - c.score())
                else -> ClassifierEvidence(0f, 0f, 1f)
            }
            PoliceBox(Box(r.left, r.top, r.right, r.bottom), ev)
        }
    }

    override fun close() {
        classifier?.close(); detector?.close()
    }

    companion object {
        private const val TAG = "PoliceModel"
        const val CLASSIFIER = "police_classifier.tflite"
        const val DETECTOR = "police_detector.tflite"

        /** 0 = marked, 1 = unmarked, 2 = other. */
        fun map(label: String): Int {
            val l = label.lowercase()
            return when {
                l.contains("unmarked") -> 1
                l.contains("marked") || l.contains("low_profile") || l.contains("slicktop") || l == "police" -> 0
                else -> 2
            }
        }

        private fun baseOptions(context: Context, name: String): BaseOptions? {
            val f = File(context.filesDir, name)
            if (f.exists()) return BaseOptions.builder().setModelAssetPath(f.absolutePath).build()
            val inAssets = runCatching { context.assets.open(name).close(); true }.getOrDefault(false)
            return if (inAssets) BaseOptions.builder().setModelAssetPath(name).build() else null
        }

        fun load(context: Context): PoliceModel {
            val cls = baseOptions(context, CLASSIFIER)?.let { opts ->
                runCatching {
                    ImageClassifier.createFromOptions(
                        context,
                        ImageClassifier.ImageClassifierOptions.builder().setBaseOptions(opts).setRunningMode(RunningMode.IMAGE).setMaxResults(10).build(),
                    )
                }.onFailure { Log.e(TAG, "classifier load failed", it) }.getOrNull()
            }
            val det = baseOptions(context, DETECTOR)?.let { opts ->
                runCatching {
                    ObjectDetector.createFromOptions(
                        context,
                        ObjectDetector.ObjectDetectorOptions.builder().setBaseOptions(opts).setRunningMode(RunningMode.IMAGE)
                            .setScoreThreshold(0.3f).setMaxResults(10).build(),
                    )
                }.onFailure { Log.e(TAG, "detector load failed", it) }.getOrNull()
            }
            return PoliceModel(cls, det)
        }
    }
}
