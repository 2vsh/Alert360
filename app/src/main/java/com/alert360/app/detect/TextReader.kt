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

    fun read(crop: Bitmap): String? = runCatching {
        val text = Tasks.await(recognizer.process(InputImage.fromBitmap(crop, 0)), 1500, TimeUnit.MILLISECONDS)
        text.text.takeIf { it.isNotBlank() }
    }.getOrNull()

    override fun close() = recognizer.close()
}
