package com.alert360.core.alert

import com.alert360.core.geometry.wrap360
import com.alert360.core.track.Track
import kotlin.math.abs

/** Relative motion of the other vehicle, as far as we can tell. */
enum class Motion { UNKNOWN, STOPPED, SAME_DIRECTION, ONCOMING }

/**
 * Words a driver can act on without looking: a clock-free, eight-sector
 * direction, plus "shoulder" when the vehicle is beside the road and not
 * moving (the parked cruiser case).
 */
object Direction {
    /** Half a lane plus half a car: anything further out is not in our lane. */
    const val SHOULDER_OFFSET_M = 2.5

    /** Eight sectors, clockwise from ahead. */
    fun sector(bearingDeg: Double): String {
        val b = wrap360(bearingDeg)
        return when {
            b < 22.5 || b >= 337.5 -> "ahead"
            b < 67.5 -> "ahead right"
            b < 112.5 -> "right"
            b < 157.5 -> "behind right"
            b < 202.5 -> "behind"
            b < 247.5 -> "behind left"
            b < 292.5 -> "left"
            else -> "ahead left"
        }
    }

    /**
     * @param egoSpeedMps our speed from GPS, or null if unknown
     */
    fun motionOf(track: Track, egoSpeedMps: Double?): Motion {
        if (egoSpeedMps == null || egoSpeedMps < 4.0) return Motion.UNKNOWN
        val v = track.groundSpeedAlongTrackMps(egoSpeedMps) ?: return Motion.UNKNOWN
        return when {
            abs(v) < 0.35 * egoSpeedMps -> Motion.STOPPED
            v < -0.5 * egoSpeedMps -> Motion.ONCOMING
            else -> Motion.SAME_DIRECTION
        }
    }

    /**
     * @param lateralM estimated sideways offset of the vehicle (m, + = right), if known.
     *   A stopped car well to the side of our path is "on the shoulder" even
     *   while it is still almost straight ahead in bearing terms.
     */
    fun phrase(bearingDeg: Double, motion: Motion, lateralM: Double? = null): String {
        val b = wrap360(bearingDeg)
        val sector = sector(b)
        val beside = lateralM != null && abs(lateralM) >= SHOULDER_OFFSET_M && (b <= 170.0 || b >= 190.0)
        val rightSide = b in 20.0..160.0 || (beside && lateralM!! > 0)
        val leftSide = b in 200.0..340.0 || (beside && lateralM!! < 0)
        return when (motion) {
            Motion.STOPPED -> when {
                rightSide -> "right shoulder"
                leftSide -> "left shoulder"
                else -> "$sector, stopped"
            }
            Motion.ONCOMING -> "oncoming, $sector"
            else -> sector
        }
    }
}
