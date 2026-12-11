package com.alert360.app.detect

import android.graphics.Bitmap
import com.google.mlkit.vision.text.Text
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeoutException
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
    private val callbacks = Executors.newSingleThreadExecutor { r -> Thread(r, "ocr-callbacks") }

    var lastError: String? = null; private set

    /**
     * Blocking OCR. Typically 20-60 ms on a Pixel; the first call loads the
     * model and can take seconds, so call [warmUp] before driving.
     */
    fun read(crop: Bitmap, timeoutMs: Long = 2500): String? = runCatching {
        // Complete on our own executor rather than the main thread, so a busy
        // UI thread can never stall the analysis loop.
        val latch = CountDownLatch(1)
        var result: Text? = null
        var error: Exception? = null
        recognizer.process(InputImage.fromBitmap(crop, 0))
            .addOnSuccessListener(callbacks) { result = it; latch.countDown() }
            .addOnFailureListener(callbacks) { error = it; latch.countDown() }
        if (!latch.await(timeoutMs, TimeUnit.MILLISECONDS)) throw TimeoutException("OCR took > $timeoutMs ms")
        error?.let { throw it }
        lastError = null
        result?.text?.takeIf { it.isNotBlank() }
    }.onFailure { lastError = "${it.javaClass.simpleName}: ${it.message}" }.getOrNull()

    fun warmUp() {
        val b = Bitmap.createBitmap(64, 32, Bitmap.Config.ARGB_8888)
        read(b, 20_000)
        b.recycle()
    }

    override fun close() {
        recognizer.close()
        callbacks.shutdown()
    }
}
