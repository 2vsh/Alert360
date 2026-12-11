package com.alert360.core

import com.alert360.core.detect.Box
import com.alert360.core.detect.LightbarAnalyzer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LightbarTest {
    private fun rgb(r: Int, g: Int, b: Int) = (0xff shl 24) or (r shl 16) or (g shl 8) or b

    @Test
    fun classifiesEmitterColours() {
        assertEquals(1, LightbarAnalyzer.classify(255, 20, 30))
        assertEquals(2, LightbarAnalyzer.classify(20, 60, 255))
        assertEquals(0, LightbarAnalyzer.classify(120, 10, 10)) // dark red paint
        assertEquals(0, LightbarAnalyzer.classify(240, 240, 240)) // white
        assertEquals(0, LightbarAnalyzer.classify(255, 180, 0)) // amber
    }

    @Test
    fun measuresRoofBand() {
        val w = 100; val h = 100
        val px = IntArray(w * h) { rgb(60, 60, 60) }
        // Car box 20..80 x 30..90; paint a bar at the roof: left half red, right half blue.
        for (y in 30..34) for (x in 25..75) px[y * w + x] = if (x < 50) rgb(255, 10, 10) else rgb(10, 40, 255)
        // Tail lights low on the car must not count.
        for (y in 75..80) for (x in 22..28) px[y * w + x] = rgb(255, 0, 0)
        val e = LightbarAnalyzer.analyze(px, w, h, Box(20f, 30f, 80f, 90f))
        assertTrue(e.redFraction > 0.05, "red ${e.redFraction}")
        assertTrue(e.blueFraction > 0.05, "blue ${e.blueFraction}")
    }
}
