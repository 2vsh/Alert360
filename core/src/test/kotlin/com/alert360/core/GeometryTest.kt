package com.alert360.core

import com.alert360.core.geometry.DualFisheye
import com.alert360.core.geometry.Equirectangular
import com.alert360.core.geometry.PerspectiveView
import com.alert360.core.geometry.RemapTable
import com.alert360.core.geometry.angleDiff
import com.alert360.core.geometry.bearingOf
import com.alert360.core.geometry.directionOf
import com.alert360.core.geometry.elevationOf
import com.alert360.core.geometry.estimateRangeMeters
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class GeometryTest {
    @Test
    fun bearingRoundTrip() {
        for (b in listOf(0.0, 45.0, 90.0, 135.0, 180.0, 270.0, 359.0)) {
            for (e in listOf(-20.0, 0.0, 15.0)) {
                val v = directionOf(b, e)
                assertTrue(angleDiff(bearingOf(v), b) < 1e-6, "bearing $b")
                assertEquals(e, elevationOf(v), 1e-6)
            }
        }
    }

    @Test
    fun viewCentreLooksAlongItsYaw() {
        for (view in PerspectiveView.ring()) {
            val b = view.bearingAt(view.width / 2.0, view.height / 2.0)
            assertTrue(angleDiff(b, view.yawDeg) < 1e-6, "${view.name}: $b")
        }
        val right = PerspectiveView("right", 90.0, 0.0)
        // Right edge of the right-facing view points further clockwise (towards the rear).
        assertTrue(right.bearingAt(right.width - 1.0, right.height / 2.0) > 130)
        // Top of image is above horizon.
        assertTrue(right.elevationAt(right.width / 2.0, 0.0) > 30)
    }

    @Test
    fun ringCoversEveryBearing() {
        val ring = PerspectiveView.ring()
        for (b in 0 until 360) {
            assertTrue(ring.any { angleDiff(it.yawDeg, b.toDouble()) <= it.hfovDeg / 2 }, "bearing $b uncovered")
        }
    }

    @Test
    fun equirectMapsFrontToCentreAndRightToThreeQuarters() {
        val eq = Equirectangular(4000, 2000)
        val front = eq.project(directionOf(0.0, 0.0))
        assertEquals(2000.0, front.x, 1.0); assertEquals(1000.0, front.y, 1.0)
        val right = eq.project(directionOf(90.0, 0.0))
        assertEquals(3000.0, right.x, 1.0)
        val up = eq.project(directionOf(0.0, 45.0))
        assertEquals(500.0, up.y, 1.0)
    }

    @Test
    fun sideBySideFisheyeUsesFrontLensForwardAndBackLensBehind() {
        val p = DualFisheye.sideBySide(2656, 1328, frontOnLeft = true)
        val front = p.project(directionOf(0.0, 0.0))
        assertEquals(0, front.plane)
        assertEquals(664.0, front.x, 1.0); assertEquals(664.0, front.y, 1.0)
        val back = p.project(directionOf(180.0, 0.0))
        assertEquals(1992.0, back.x, 1.0)
        // 90° right is 90° off the front axis: r = 90/100 * 664 = 597.6 px right of centre.
        val right = p.project(directionOf(80.0, 0.0))
        assertEquals(0, right.plane)
        assertEquals(664.0 + 80.0 / 100.0 * 664, right.x, 1.0)
        // Rear-right appears on the LEFT side of the back lens image (it faces backwards).
        val rearRight = p.project(directionOf(150.0, 0.0))
        assertTrue(rearRight.x < 1992.0, "rear-right x=${rearRight.x}")
        // Up is up in both lenses.
        assertTrue(p.project(directionOf(0.0, 30.0)).y < 664)
        assertTrue(p.project(directionOf(180.0, 30.0)).y < 664)
    }

    @Test
    fun twoPlaneFisheyeSelectsPlanes() {
        val p = DualFisheye.twoPlanes(3840, frontPlane = 1)
        assertEquals(1, p.project(directionOf(0.0, 0.0)).plane)
        assertEquals(0, p.project(directionOf(180.0, 0.0)).plane)
    }

    @Test
    fun remapTableBuildsAndStaysInBounds() {
        val view = PerspectiveView("front", 0.0, 0.0, 100.0, 64, 64)
        val src = DualFisheye.sideBySide(2656, 1328)
        val t = RemapTable.build(view, src)
        assertEquals(64 * 64, t.size)
        for (i in 0 until t.size) {
            assertEquals(0, t.planes[i].toInt())
            assertTrue(t.xs[i] in 0 until 1328, "x=${t.xs[i]}")
            assertTrue(t.ys[i] in 0 until 1328)
        }
    }

    @Test
    fun pinholeRotation() {
        // Upright 1920x1080 image delivered as a 1080x1920 sensor buffer rotated 90°.
        val upright = com.alert360.core.geometry.Pinhole(1920, 1080, 70.0, 0)
        val rotated = com.alert360.core.geometry.Pinhole(1080, 1920, 70.0, 90)
        val ray = directionOf(20.0, 5.0)
        val a = upright.project(ray); val b = rotated.project(ray)
        // Rotating buffer point b by 90° clockwise gives upright point (1080-1-b.y... ) -> check via inverse mapping.
        assertEquals(a.x, 1920 - 1 - b.y, 1.0)
        assertEquals(a.y, b.x, 1.0)
        assertEquals(-1, upright.project(directionOf(180.0, 0.0)).plane)
        assertEquals(-1, upright.project(directionOf(60.0, 0.0)).plane)
    }

    @Test
    fun rangeFromWidth() {
        // A 1.9 m wide car spanning ~5.4° is ~20 m away.
        assertTrue(abs(estimateRangeMeters(5.44) - 20.0) < 0.5)
    }
}
