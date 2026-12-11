package com.alert360.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.alert360.app.detect.TextReader
import com.alert360.core.detect.KeywordMatcher
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

/** On-device OCR reads police wording off a plain rendered label. */
@RunWith(AndroidJUnit4::class)
class OcrTest {
    @Test
    fun readsPolice() {
        println("E2E pid=${android.os.Process.myPid()}")
        val bmp = Bitmap.createBitmap(480, 200, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.WHITE)
        c.drawText("POLICE", 40f, 130f, Paint().apply { color = Color.rgb(10, 30, 120); textSize = 90f; typeface = Typeface.DEFAULT_BOLD; isAntiAlias = true })
        val reader = TextReader()
        val t0 = SystemClock.elapsedRealtime()
        val text = reader.read(bmp, 60_000)
        println("E2E ocr ${SystemClock.elapsedRealtime() - t0} ms text=$text error=${reader.lastError}")
        assertNotNull("OCR returned nothing: ${reader.lastError}", text)
        assertNotNull("no keyword in '$text'", KeywordMatcher().match(text!!))
        val t1 = SystemClock.elapsedRealtime()
        val again = reader.read(bmp, 60_000)
        println("E2E ocr second call ${SystemClock.elapsedRealtime() - t1} ms text=$again")
        reader.close()
    }
}
