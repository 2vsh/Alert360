package com.alert360.core.geometry

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * Coordinate frame used everywhere in Alert360 (the "rig" frame):
 *
 *  - +z points out of the car's windshield (forward),
 *  - +x points to the driver's right,
 *  - +y points down.
 *
 * A **bearing** is measured clockwise from forward when seen from above, in degrees:
 * 0 = ahead, 90 = right, 180 = behind, 270 (or -90) = left.
 * **Elevation** is positive above the horizon.
 */
data class Vec3(val x: Double, val y: Double, val z: Double) {
    fun normalized(): Vec3 {
        val n = sqrt(x * x + y * y + z * z)
        return Vec3(x / n, y / n, z / n)
    }
}

fun deg(rad: Double) = rad * 180.0 / PI
fun rad(deg: Double) = deg * PI / 180.0

/** Wraps an angle into [0, 360). */
fun wrap360(a: Double): Double {
    val r = a % 360.0
    return if (r < 0) r + 360.0 else r
}

/** Wraps an angle into (-180, 180]. */
fun wrap180(a: Double): Double {
    val r = wrap360(a)
    return if (r > 180.0) r - 360.0 else r
}

/** Smallest absolute difference between two bearings, in [0, 180]. */
fun angleDiff(a: Double, b: Double): Double = abs(wrap180(a - b))

fun directionOf(bearingDeg: Double, elevationDeg: Double): Vec3 {
    val b = rad(bearingDeg)
    val e = rad(elevationDeg)
    return Vec3(sin(b) * cos(e), -sin(e), cos(b) * cos(e))
}

fun bearingOf(v: Vec3): Double = wrap360(deg(atan2(v.x, v.z)))
fun elevationOf(v: Vec3): Double {
    val n = v.normalized()
    return deg(asin((-n.y).coerceIn(-1.0, 1.0)))
}

/** 3x3 rotation, row-major. */
class Rot3(private val m: DoubleArray) {
    operator fun times(v: Vec3) = Vec3(
        m[0] * v.x + m[1] * v.y + m[2] * v.z,
        m[3] * v.x + m[4] * v.y + m[5] * v.z,
        m[6] * v.x + m[7] * v.y + m[8] * v.z,
    )

    operator fun times(o: Rot3): Rot3 {
        val r = DoubleArray(9)
        for (i in 0..2) for (j in 0..2) {
            var s = 0.0
            for (k in 0..2) s += m[i * 3 + k] * o.m[k * 3 + j]
            r[i * 3 + j] = s
        }
        return Rot3(r)
    }

    fun transposed() = Rot3(doubleArrayOf(m[0], m[3], m[6], m[1], m[4], m[7], m[2], m[5], m[8]))

    companion object {
        val IDENTITY = Rot3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0))

        /** Turn to the right by [deg] (rotation about the down axis). */
        fun yaw(deg: Double): Rot3 {
            val c = cos(rad(deg)); val s = sin(rad(deg))
            // Positive yaw turns +z towards +x.
            return Rot3(doubleArrayOf(c, 0.0, s, 0.0, 1.0, 0.0, -s, 0.0, c))
        }

        /** Tilt up by [deg] (rotation about the right axis). */
        fun pitch(deg: Double): Rot3 {
            val c = cos(rad(deg)); val s = sin(rad(deg))
            // Positive pitch turns +z towards -y (up).
            return Rot3(doubleArrayOf(1.0, 0.0, 0.0, 0.0, c, -s, 0.0, s, c))
        }

        /** Roll clockwise (as seen from behind) by [deg] (rotation about the forward axis). */
        fun roll(deg: Double): Rot3 {
            val c = cos(rad(deg)); val s = sin(rad(deg))
            return Rot3(doubleArrayOf(c, -s, 0.0, s, c, 0.0, 0.0, 0.0, 1.0))
        }

        /** Yaw, then pitch, then roll, applied to a vector expressed in the rotated frame. */
        fun ypr(yawDeg: Double, pitchDeg: Double, rollDeg: Double) = yaw(yawDeg) * pitch(pitchDeg) * roll(rollDeg)
    }
}

/**
 * A virtual pinhole camera looking out of the rig at ([yawDeg], [pitchDeg]),
 * rendering [width] x [height] pixels over [hfovDeg] horizontally.
 * Detections are found in these views, then mapped back to bearings.
 */
data class PerspectiveView(
    val name: String,
    val yawDeg: Double,
    val pitchDeg: Double = 0.0,
    val hfovDeg: Double = 100.0,
    val width: Int = 640,
    val height: Int = 640,
) {
    val focalPx: Double = (width / 2.0) / tan(rad(hfovDeg / 2.0))
    private val rot = Rot3.yaw(yawDeg) * Rot3.pitch(pitchDeg)

    /** Ray in the rig frame through pixel centre (u, v); u, v may be fractional. */
    fun rayAt(u: Double, v: Double): Vec3 {
        val local = Vec3((u - width / 2.0) / focalPx, (v - height / 2.0) / focalPx, 1.0).normalized()
        return rot * local
    }

    fun bearingAt(u: Double, v: Double) = bearingOf(rayAt(u, v))
    fun elevationAt(u: Double, v: Double) = elevationOf(rayAt(u, v))

    /** Angle subtended horizontally by a span of pixels centred at u. */
    fun angularWidthDeg(left: Double, right: Double): Double =
        deg(atan((right - width / 2.0) / focalPx) - atan((left - width / 2.0) / focalPx))

    companion object {
        /**
         * Four 100° views covering the full circle with 10° overlap on each seam,
         * so a car on a seam is still whole in at least one view.
         */
        fun ring(count: Int = 4, hfovDeg: Double = 100.0, size: Int = 640, pitchDeg: Double = -3.0): List<PerspectiveView> {
            val names = when (count) {
                4 -> listOf("front", "right", "rear", "left")
                6 -> listOf("front", "front-right", "rear-right", "rear", "rear-left", "front-left")
                else -> List(count) { "view$it" }
            }
            return List(count) { i -> PerspectiveView(names[i], 360.0 / count * i, pitchDeg, hfovDeg, size, size) }
        }
    }
}

/** Where in the source frame(s) a rig ray lands. plane = -1 means "not covered". */
data class SourcePixel(val plane: Int, val x: Double, val y: Double)

/**
 * How the camera's pixels map onto rays. Implementations cover the layouts an
 * Insta360 can produce:
 *
 *  - [Equirectangular]: a stitched 2:1 panorama (exported MP4, webcam mode on some firmware).
 *  - [DualFisheye]: both lenses side by side in one frame (SDK preview stream,
 *    older single-track .insv) or one lens per plane (X4/X5 two-track .insv).
 */
sealed interface SourceProjection {
    /** Rotation that takes a rig-frame ray into the camera body frame (camera mount offset). */
    val mount: Rot3

    fun project(rigRay: Vec3): SourcePixel
}

class Equirectangular(
    val width: Int,
    val height: Int,
    /** Bearing (rig frame) shown at the horizontal centre of the panorama. Insta360 exports put "front" there. */
    override val mount: Rot3 = Rot3.IDENTITY,
) : SourceProjection {
    override fun project(rigRay: Vec3): SourcePixel {
        val v = mount * rigRay
        val lon = atan2(v.x, v.z) // -pi..pi, 0 = centre
        val lat = asin((-v.y / sqrt(v.x * v.x + v.y * v.y + v.z * v.z)).coerceIn(-1.0, 1.0))
        val x = (lon / (2 * PI) + 0.5) * width
        val y = (0.5 - lat / PI) * height
        return SourcePixel(0, x.coerceIn(0.0, width - 1.0), y.coerceIn(0.0, height - 1.0))
    }
}

/**
 * One fisheye lens: an equidistant model r = f * theta, which is close to what
 * Insta360 lenses do and is what the SDK preview needs for detection. Accurate
 * stitching would use the camera's `offset` calibration string (see
 * docs/INSTA360_FILE_FORMAT.md); detection does not need sub-pixel seams.
 */
data class FisheyeLens(
    /** Which frame plane holds this lens's image. */
    val plane: Int,
    val centerX: Double,
    val centerY: Double,
    /** Image radius, in pixels, at half of [fovDeg]. */
    val radiusPx: Double,
    val fovDeg: Double = 200.0,
    /** Rotation taking a camera-body ray into this lens's frame (lens looks along its +z). */
    val orientation: Rot3,
)

class DualFisheye(
    val lenses: List<FisheyeLens>,
    override val mount: Rot3 = Rot3.IDENTITY,
) : SourceProjection {
    init {
        require(lenses.size == 2)
    }

    override fun project(rigRay: Vec3): SourcePixel {
        val body = (mount * rigRay).normalized()
        // Choose the lens whose axis is closer to the ray: it has the least distortion.
        var best: SourcePixel? = null
        var bestTheta = Double.MAX_VALUE
        for (lens in lenses) {
            val l = lens.orientation * body
            val theta = acos(l.z.coerceIn(-1.0, 1.0))
            if (theta >= bestTheta) continue
            val half = rad(lens.fovDeg / 2)
            if (theta > half) continue
            val r = theta / half * lens.radiusPx
            val phi = atan2(l.y, l.x)
            best = SourcePixel(lens.plane, lens.centerX + r * cos(phi), lens.centerY + r * sin(phi))
            bestTheta = theta
        }
        return best ?: SourcePixel(-1, 0.0, 0.0)
    }

    companion object {
        /**
         * Both lenses side by side in one [width] x [height] frame (width = 2 * height).
         * This is the layout of the Insta360 SDK preview stream (X5: 2656x1328).
         *
         * [frontOnLeft] says which half holds the lens that faces the car's front.
         * Insta360 cameras have no "front" as such; mount the camera with the
         * lens you choose facing forward and flip this if alerts come out mirrored.
         */
        fun sideBySide(
            width: Int,
            height: Int,
            frontOnLeft: Boolean = true,
            fovDeg: Double = 200.0,
            radiusScale: Double = 1.0,
            mount: Rot3 = Rot3.IDENTITY,
        ): DualFisheye {
            val half = width / 2.0
            val r = minOf(half, height.toDouble()) / 2.0 * radiusScale
            val frontCx = if (frontOnLeft) half / 2 else half * 1.5
            val backCx = if (frontOnLeft) half * 1.5 else half / 2
            return DualFisheye(
                listOf(
                    FisheyeLens(0, frontCx, height / 2.0, r, fovDeg, Rot3.IDENTITY),
                    FisheyeLens(0, backCx, height / 2.0, r, fovDeg, Rot3.yaw(180.0)),
                ),
                mount,
            )
        }

        /** One lens per plane, each [size] x [size] (X4/X5 two-track .insv: 3840x3840 per track). */
        fun twoPlanes(
            size: Int,
            frontPlane: Int = 0,
            fovDeg: Double = 200.0,
            radiusScale: Double = 1.0,
            mount: Rot3 = Rot3.IDENTITY,
        ): DualFisheye {
            val c = size / 2.0
            val r = size / 2.0 * radiusScale
            return DualFisheye(
                listOf(
                    FisheyeLens(frontPlane, c, c, r, fovDeg, Rot3.IDENTITY),
                    FisheyeLens(1 - frontPlane, c, c, r, fovDeg, Rot3.yaw(180.0)),
                ),
                mount,
            )
        }
    }
}

/**
 * An ordinary (non-360) camera, e.g. the phone's own back camera on the
 * windshield. Only rays inside its field of view are covered.
 *
 * [rotationDeg] is how far the buffer must be rotated clockwise to be upright
 * (CameraX `rotationDegrees`), so sensor-oriented buffers can be used as-is.
 */
class Pinhole(
    val width: Int,
    val height: Int,
    /** Horizontal field of view of the UPRIGHT image. */
    val hfovDeg: Double,
    val rotationDeg: Int = 0,
    override val mount: Rot3 = Rot3.IDENTITY,
) : SourceProjection {
    private val uprightW = if (rotationDeg % 180 == 0) width else height
    private val uprightH = if (rotationDeg % 180 == 0) height else width
    private val f = (uprightW / 2.0) / tan(rad(hfovDeg / 2))

    override fun project(rigRay: Vec3): SourcePixel {
        val v = mount * rigRay
        if (v.z <= 1e-6) return SourcePixel(-1, 0.0, 0.0)
        val u = uprightW / 2.0 + f * v.x / v.z
        val w = uprightH / 2.0 + f * v.y / v.z
        if (u < 0 || w < 0 || u >= uprightW || w >= uprightH) return SourcePixel(-1, 0.0, 0.0)
        // Map upright coordinates back into the buffer.
        val (bx, by) = when (((rotationDeg % 360) + 360) % 360) {
            90 -> w to (uprightW - 1 - u)
            180 -> (uprightW - 1 - u) to (uprightH - 1 - w)
            270 -> (uprightH - 1 - w) to u
            else -> u to w
        }
        return SourcePixel(0, bx.coerceIn(0.0, width - 1.0), by.coerceIn(0.0, height - 1.0))
    }
}

/**
 * A precomputed lookup table from view pixels to source pixels. Building one is
 * expensive (trig per pixel); sampling a frame through it is a gather, cheap
 * enough to do on the CPU for several views per frame on a phone.
 */
class RemapTable(val view: PerspectiveView, val planes: ByteArray, val xs: IntArray, val ys: IntArray) {
    val size get() = xs.size

    companion object {
        fun build(view: PerspectiveView, source: SourceProjection): RemapTable {
            val n = view.width * view.height
            val planes = ByteArray(n)
            val xs = IntArray(n)
            val ys = IntArray(n)
            var i = 0
            for (v in 0 until view.height) for (u in 0 until view.width) {
                val p = source.project(view.rayAt(u + 0.5, v + 0.5))
                planes[i] = p.plane.toByte()
                xs[i] = p.x.toInt()
                ys[i] = p.y.toInt()
                i++
            }
            return RemapTable(view, planes, xs, ys)
        }
    }
}

/** Rough range estimate from apparent width, assuming a typical car/SUV width. */
fun estimateRangeMeters(angularWidthDeg: Double, vehicleWidthM: Double = 1.9): Double {
    val w = rad(angularWidthDeg.coerceAtLeast(0.2))
    return vehicleWidthM / (2 * tan(w / 2))
}
