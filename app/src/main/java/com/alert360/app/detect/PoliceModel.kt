package com.alert360.app.detect

import android.content.Context
import android.graphics.Bitmap
import com.alert360.core.detect.Box
import com.alert360.core.detect.ClassifierEvidence
import org.tensorflow.lite.DataType
import kotlin.math.exp

/**
 * Optional trained police models (produced by the training work, not shipped
 * yet). Either or both may be present:
 *
 *  - `police_classifier.tflite`: image classifier run on vehicle crops.
 *    Input [1,H,W,3] (uint8, int8 or float32 in [0,1]); output [1,N] scores
 *    (probabilities or logits; logits are softmaxed); labels in the TFLite
 *    metadata (MediaPipe Model Maker / TFLite Model Maker exports both work).
 *  - `police_detector.tflite`: detector run on whole views, with on-model NMS
 *    (TFLite_Detection_PostProcess: boxes, classes, scores, count). Its boxes
 *    are matched to vehicle boxes by IoU.
 *
 * Looked up in the app's external files dir (Android/data/com.alert360.app/files/,
 * so a new model can be `adb push`ed without rebuilding), then in assets.
 * Labels map by name: police_marked / police_low_profile -> marked,
 * police_unmarked -> unmarked, anything else -> other.
 */
class PoliceModel private constructor(
    private val classifier: TfliteModel?,
    private val detector: TfliteModel?,
) : AutoCloseable {
    val description: String = listOfNotNull(classifier?.let { "classifier(${it.labels.size} labels)" }, detector?.let { "detector" }).joinToString("+").ifEmpty { "none" }
    val hasClassifier get() = classifier != null
    val hasDetector get() = detector != null
    private val detParser = detector?.let { SsdOutputs(it) }

    fun classifyCrop(crop: Bitmap): ClassifierEvidence? {
        val c = classifier ?: return null
        val outT = c.interpreter.getOutputTensor(0)
        val n = outT.shape().last()
        val scores = FloatArray(n)
        runCatching {
            when (outT.dataType()) {
                DataType.FLOAT32 -> { val o = Array(1) { FloatArray(n) }; c.interpreter.run(c.input(crop), o); o[0].copyInto(scores) }
                else -> {
                    val o = Array(1) { ByteArray(n) }; c.interpreter.run(c.input(crop), o)
                    val q = outT.quantizationParams()
                    val signed = outT.dataType() == DataType.INT8
                    for (i in 0 until n) {
                        val raw = if (signed) o[0][i].toInt() else (o[0][i].toInt() and 0xff)
                        scores[i] = (raw - q.zeroPoint) * q.scale
                    }
                }
            }
        }.getOrElse { return null }
        val probs = if (scores.all { it in 0f..1f } && scores.sum() in 0.9f..1.1f) scores else softmax(scores)
        var marked = 0f; var unmarked = 0f; var other = 0f
        for (i in 0 until n) {
            when (map(c.labels.getOrNull(i) ?: "class$i")) {
                0 -> marked += probs[i]
                1 -> unmarked += probs[i]
                else -> other += probs[i]
            }
        }
        return ClassifierEvidence(marked, unmarked, other)
    }

    data class PoliceBox(val box: Box, val evidence: ClassifierEvidence)

    fun detectView(view: Bitmap): List<PoliceBox> {
        val p = detParser ?: return emptyList()
        return runCatching { p.run(view, 0.3f) }.getOrDefault(emptyList()).map { d ->
            val ev = when (map(d.label)) {
                0 -> ClassifierEvidence(d.score, 0f, 1 - d.score)
                1 -> ClassifierEvidence(0f, d.score, 1 - d.score)
                else -> ClassifierEvidence(0f, 0f, 1f)
            }
            PoliceBox(Box(d.left * view.width, d.top * view.height, d.right * view.width, d.bottom * view.height), ev)
        }
    }

    override fun close() {
        classifier?.close(); detector?.close()
    }

    companion object {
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

        private fun softmax(x: FloatArray): FloatArray {
            val m = x.max()
            val e = x.map { exp((it - m).toDouble()).toFloat() }
            val s = e.sum()
            return FloatArray(x.size) { e[it] / s }
        }

        fun load(context: Context, useGpu: Boolean): PoliceModel =
            PoliceModel(TfliteModel.load(context, CLASSIFIER, useGpu), TfliteModel.load(context, DETECTOR, useGpu))
    }
}
