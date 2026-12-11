package com.alert360.app.detect

import android.content.Context
import android.graphics.Bitmap
import android.util.Log
import org.tensorflow.lite.DataType
import org.tensorflow.lite.Interpreter
import org.tensorflow.lite.gpu.CompatibilityList
import org.tensorflow.lite.gpu.GpuDelegate
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.zip.ZipInputStream

/**
 * A TensorFlow Lite (LiteRT) model plus the label file packed in its metadata.
 * Plain LiteRT runs on every ABI (arm64 phones and x86_64 emulators in CI)
 * and can use the GPU delegate on the Pixel.
 */
class TfliteModel private constructor(
    private val buffer: ByteBuffer,
    useGpu: Boolean,
    val name: String,
) : AutoCloseable {
    private var gpu: GpuDelegate? = null
    val interpreter: Interpreter
    val delegate: String
    val labels: List<String> = readLabels(buffer)

    init {
        var interp: Interpreter? = null
        var d = "CPU"
        if (useGpu) {
            interp = runCatching {
                val compat = CompatibilityList()
                require(compat.isDelegateSupportedOnThisDevice) { "GPU delegate unsupported" }
                val g = GpuDelegate(compat.bestOptionsForThisDevice)
                gpu = g
                Interpreter(buffer, Interpreter.Options().addDelegate(g))
            }.onFailure {
                Log.w(TAG, "$name: GPU delegate failed, using CPU: ${it.message}")
                gpu?.close(); gpu = null
            }.getOrNull()
            if (interp != null) d = "GPU"
        }
        interpreter = interp ?: Interpreter(buffer, Interpreter.Options().setNumThreads(4))
        delegate = d
    }

    val inputShape: IntArray get() = interpreter.getInputTensor(0).shape()
    val inputType: DataType get() = interpreter.getInputTensor(0).dataType()

    /** Resizes [bmp] to the model's input and packs it (uint8, or float in [-1, 1] / quantization-aware). */
    fun input(bmp: Bitmap): ByteBuffer {
        val h = inputShape[1]; val w = inputShape[2]
        val scaled = if (bmp.width == w && bmp.height == h) bmp else Bitmap.createScaledBitmap(bmp, w, h, true)
        val px = IntArray(w * h)
        scaled.getPixels(px, 0, w, 0, 0, w, h)
        if (scaled !== bmp) scaled.recycle()
        val t = interpreter.getInputTensor(0)
        return when (t.dataType()) {
            DataType.UINT8 -> ByteBuffer.allocateDirect(w * h * 3).order(ByteOrder.nativeOrder()).apply {
                for (p in px) { put(((p shr 16) and 0xff).toByte()); put(((p shr 8) and 0xff).toByte()); put((p and 0xff).toByte()) }
                rewind()
            }
            DataType.INT8 -> ByteBuffer.allocateDirect(w * h * 3).order(ByteOrder.nativeOrder()).apply {
                for (p in px) { put((((p shr 16) and 0xff) - 128).toByte()); put((((p shr 8) and 0xff) - 128).toByte()); put(((p and 0xff) - 128).toByte()) }
                rewind()
            }
            else -> ByteBuffer.allocateDirect(w * h * 3 * 4).order(ByteOrder.nativeOrder()).apply {
                // Most exported image models expect [0,1]; Model Maker classifiers say so in metadata.
                for (p in px) {
                    putFloat(((p shr 16) and 0xff) / 255f); putFloat(((p shr 8) and 0xff) / 255f); putFloat((p and 0xff) / 255f)
                }
                rewind()
            }
        }
    }

    override fun close() {
        interpreter.close(); gpu?.close()
    }

    companion object {
        private const val TAG = "TfliteModel"

        private fun mapAsset(context: Context, asset: String): MappedByteBuffer =
            context.assets.openFd(asset).use { fd ->
                FileInputStream(fd.fileDescriptor).channel.use { it.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength) }
            }

        private fun mapFile(f: File): MappedByteBuffer =
            FileInputStream(f).channel.use { it.map(FileChannel.MapMode.READ_ONLY, 0, it.size()) }

        /** App files dir first (adb-pushable), then assets. Null if neither has it. */
        fun load(context: Context, name: String, useGpu: Boolean): TfliteModel? {
            val f = File(context.getExternalFilesDir(null), name).takeIf { it.exists() } ?: File(context.filesDir, name).takeIf { it.exists() }
            val buf = when {
                f != null -> mapFile(f)
                runCatching { context.assets.openFd(name).close(); true }.getOrDefault(false) -> mapAsset(context, name)
                else -> return null
            }
            return TfliteModel(buf, useGpu, name)
        }

        /** TFLite metadata stores associated files (labels) as a zip appended to the flatbuffer. */
        fun readLabels(buf: ByteBuffer): List<String> = runCatching {
            val bytes = ByteArray(buf.capacity()).also { val d = buf.duplicate(); d.rewind(); d.get(it) }
            var start = -1
            for (i in 0 until bytes.size - 4) {
                if (bytes[i] == 0x50.toByte() && bytes[i + 1] == 0x4b.toByte() && bytes[i + 2] == 3.toByte() && bytes[i + 3] == 4.toByte()) { start = i; break }
            }
            if (start < 0) return@runCatching emptyList()
            ZipInputStream(ByteArrayInputStream(bytes, start, bytes.size - start)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.name.endsWith(".txt")) return@runCatching z.readBytes().toString(Charsets.UTF_8).lines().map { it.trim() }.filter { it.isNotEmpty() }
                }
            }
            emptyList()
        }.getOrDefault(emptyList())
    }
}
