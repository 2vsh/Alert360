package com.alert360.app.detect

import android.graphics.Bitmap
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.TimeUnit

/**
 * On-device OCR (ML Kit, bundled Latin model) on a vehicle crop. Returns all
 * recognized text; police keyword matching happens in core (KeywordMatcher).
 */
class TextReader : AutoCloseable {
    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    var lastError: String? = null; private set

    /**
     * Blocking OCR. Typically 20-60 ms on a Pixel; the first call loads the
     * model and can take seconds, so call [warmUp] before driving.
     */
    fun read(crop: Bitmap, timeoutMs: Long = 2500): String? = runCatching {
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(crop, 0)), timeoutMs, TimeUnit.MILLISECONDS)
        lastError = null
        text.text.takeIf { it.isNotBlank() }
    }.onFailure { lastError = "${it.javaClass.simpleName}: ${it.message}" }.getOrNull()

    fun warmUp() {
        val b = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        read(b, 20_000)
        b.recycle()
    }

    override fun close() = recognizer.close()
}
