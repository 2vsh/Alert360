package com.alert360.app.detect

import android.content.Context
import android.graphics.Bitmap
import com.alert360.core.detect.Box

data class VehicleBox(val box: Box, val label: String, val score: Float)

/**
 * General-purpose vehicle detector: EfficientDet-Lite0 (COCO, Apache-2.0,
 * TensorFlow Lite task-library build with on-model NMS), run on each
 * perspective view. It finds every car/truck/bus; deciding whether one is
 * police is the job of the evidence stages that follow.
 */
class VehicleDetector(context: Context, useGpu: Boolean, private val threshold: Float, modelAsset: String = "efficientdet_lite0.tflite") : AutoCloseable {
    private val model = TfliteModel.load(context, modelAsset, useGpu) ?: error("missing $modelAsset")
    val delegate get() = model.delegate
    private val parser = SsdOutputs(model)

    fun detect(bitmap: Bitmap): List<VehicleBox> =
        parser.run(bitmap, threshold).filter { it.label in VEHICLES }.map {
            VehicleBox(Box(it.left * bitmap.width, it.top * bitmap.height, it.right * bitmap.width, it.bottom * bitmap.height), it.label, it.score)
        }

    override fun close() = model.close()

    companion object {
        val VEHICLES = setOf("car", "truck", "bus", "motorcycle")
    }
}

/**
 * Reads the four outputs of a TFLite_Detection_PostProcess model: boxes
 * [1,N,4] (ymin, xmin, ymax, xmax, normalized), classes [1,N], scores [1,N],
 * count [1]. Classes and scores have the same shape, so they are told apart
 * by whether the values are whole numbers.
 */
class SsdOutputs(private val model: TfliteModel) {
    data class Det(val left: Float, val top: Float, val right: Float, val bottom: Float, val label: String, val score: Float)

    private val n = model.interpreter.getOutputTensor(0).shape()[1]
    private val boxes = Array(1) { Array(n) { FloatArray(4) } }
    private val a = Array(1) { FloatArray(n) }
    private val b = Array(1) { FloatArray(n) }
    private val count = FloatArray(1)

    fun run(bitmap: Bitmap, threshold: Float): List<Det> {
        val outputs = mapOf<Int, Any>(0 to boxes, 1 to a, 2 to b, 3 to count)
        model.interpreter.runForMultipleInputsOutputs(arrayOf(model.input(bitmap)), outputs)
        val k = count[0].toInt().coerceIn(0, n)
        val aIsClass = (0 until k).all { a[0][it] == a[0][it].toInt().toFloat() }
        val classes = if (aIsClass) a[0] else b[0]
        val scores = if (aIsClass) b[0] else a[0]
        val out = ArrayList<Det>()
        for (i in 0 until k) {
            if (scores[i] < threshold) continue
            val c = classes[i].toInt()
            val label = model.labels.getOrNull(c) ?: c.toString()
            val bx = boxes[0][i]
            out += Det(bx[1].coerceIn(0f, 1f), bx[0].coerceIn(0f, 1f), bx[3].coerceIn(0f, 1f), bx[2].coerceIn(0f, 1f), label, scores[i])
        }
        return out
    }
}
