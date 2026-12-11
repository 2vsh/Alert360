package com.alert360.core.detect

import kotlin.math.max
import kotlin.math.min

/**
 * Looks at the roof band of a vehicle box for saturated red and blue light.
 *
 * In the US, red-and-blue (or all-blue in some states) rooftop lights are
 * reserved for law enforcement in most states, so an active red/blue bar that
 * alternates over time is strong evidence. A single frame is not: tail lights
 * are red and many cars are painted blue. The temporal part lives in
 * [com.alert360.core.track.TrackEvidence]; this class only measures one crop.
 */
object LightbarAnalyzer {
    /**
     * @param argb pixels of the full view, row-major, 0xAARRGGBB
     * @param box vehicle box in the same pixel space
     */
    fun analyze(argb: IntArray, width: Int, height: Int, box: Box): LightEvidence {
        // The roof band: top 35% of the box plus a little above it, because
        // detectors often cut the bar off.
        val bandTop = max(0, (box.top - box.height * 0.12f).toInt())
        val bandBottom = min(height, (box.top + box.height * 0.35f).toInt())
        val left = max(0, (box.left + box.width * 0.05f).toInt())
        val right = min(width, (box.right - box.width * 0.05f).toInt())
        var total = 0; var red = 0; var blue = 0; var bright = 0
        // Subsample: every second pixel is enough for fractions.
        var y = bandTop
        while (y < bandBottom) {
            var x = left
            val row = y * width
            while (x < right) {
                val p = argb[row + x]
                val r = (p shr 16) and 0xff
                val g = (p shr 8) and 0xff
                val b = p and 0xff
                total++
                when (classify(r, g, b)) {
                    1 -> red++
                    2 -> blue++
                }
                if (r > 235 && g > 235 && b > 235) bright++
                x += 2
            }
            y += 2
        }
        if (total == 0) return LightEvidence(0.0, 0.0, 0.0)
        return LightEvidence(red.toDouble() / total, blue.toDouble() / total, bright.toDouble() / total)
    }

    /** 0 = neither, 1 = emitter-like red, 2 = emitter-like blue. */
    fun classify(r: Int, g: Int, b: Int): Int {
        val mx = max(r, max(g, b))
        val mn = min(r, min(g, b))
        if (mx < 150) return 0 // lights are bright
        val sat = (mx - mn).toDouble() / mx
        if (sat < 0.55) return 0
        // Hue in degrees.
        val d = (mx - mn).toDouble()
        val hue = when (mx) {
            r -> 60.0 * (((g - b) / d) % 6.0)
            g -> 60.0 * (((b - r) / d) + 2.0)
            else -> 60.0 * (((r - g) / d) + 4.0)
        }.let { if (it < 0) it + 360.0 else it }
        return when {
            hue >= 345.0 || hue <= 15.0 -> 1
            hue in 205.0..250.0 -> 2
            else -> 0
        }
    }
}
