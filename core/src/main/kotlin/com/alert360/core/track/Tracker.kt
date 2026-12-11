package com.alert360.core.track

import com.alert360.core.detect.ClassifierEvidence
import com.alert360.core.detect.LightEvidence
import com.alert360.core.detect.TextEvidence
import com.alert360.core.detect.Observation
import com.alert360.core.geometry.angleDiff
import com.alert360.core.geometry.estimateRangeMeters
import com.alert360.core.geometry.rad
import com.alert360.core.geometry.wrap180
import com.alert360.core.geometry.wrap360
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Accumulated police evidence for one tracked vehicle. */
class TrackEvidence {
    /** Frames in which police wording was read, with the strongest hit's weight. */
    var textFrames = 0; private set
    var textStrength = 0.0; private set
    var lastText: String? = null; private set
    var lastKeyword: String? = null; private set

    /** Light samples (time, red, blue) for flash detection. */
    private val lightSamples = ArrayDeque<Triple<Long, Double, Double>>()

    /** Exponential moving averages of classifier scores. */
    var markedScore = 0.0; private set
    var unmarkedScore = 0.0; private set
    var classifierFrames = 0; private set

    fun add(o: Observation) {
        o.text?.let { addText(it) }
        o.lights?.let { addLights(o.timestampMs, it) }
        o.classifier?.let { addClassifier(it) }
    }

    fun addText(t: TextEvidence) {
        if (t.hits.isEmpty()) return
        textFrames++
        textStrength += t.strength
        lastText = t.rawText
        lastKeyword = t.hits.maxByOrNull { it.weight }?.keyword
    }

    fun addLights(timestampMs: Long, l: LightEvidence) {
        lightSamples.addLast(Triple(timestampMs, l.redFraction, l.blueFraction))
        while (lightSamples.size > 40 || (lightSamples.isNotEmpty() && timestampMs - lightSamples.first().first > 4000)) {
            lightSamples.removeFirst()
        }
    }

    fun addClassifier(c: ClassifierEvidence) {
        val a = if (classifierFrames == 0) 1.0 else 0.35
        markedScore = markedScore * (1 - a) + c.marked * a
        unmarkedScore = unmarkedScore * (1 - a) + c.unmarked * a
        classifierFrames++
    }

    /**
     * 0..1 score that this vehicle has active law-enforcement lights on its roof.
     *
     * In Alabama (Code 32-5A-115) and Tennessee (TCA 55-9-414) blue emergency
     * lights are reserved for police, so **flashing blue** is the key signal;
     * red alone is fire/EMS or just tail lights and never counts. Steady blue
     * (a blue car's roof in the sun) is rejected by requiring the blue fraction
     * to flicker between frames.
     */
    fun emergencyLightScore(minFraction: Double = 0.006): Double {
        if (lightSamples.size < 3) return 0.0
        var redFrames = 0; var blueFrames = 0; var both = 0; var switches = 0
        var lastDominant = 0
        var maxBlue = 0.0; var minBlue = Double.MAX_VALUE
        for ((_, r, b) in lightSamples) {
            val isR = r >= minFraction; val isB = b >= minFraction
            if (isR) redFrames++
            if (isB) blueFrames++
            if (isR && isB) both++
            maxBlue = max(maxBlue, b); minBlue = min(minBlue, b)
            val dominant = when {
                r >= minFraction && r > b * 1.5 -> 1
                b >= minFraction && b > r * 1.5 -> 2
                else -> 0
            }
            if (dominant != 0) {
                if (lastDominant != 0 && dominant != lastDominant) switches++
                lastDominant = dominant
            }
        }
        val n = lightSamples.size.toDouble()
        if (blueFrames == 0) return 0.0
        // Red+blue together or alternating.
        val coverage = min(redFrames, blueFrames) / n
        val alternation = min(1.0, switches / 3.0)
        val redBlue = max(both / n, max(coverage * 0.8, alternation * min(1.0, blueFrames / 2.0)))
        // Blue alone, flickering (strobe/flash patterns sampled at a few Hz).
        val flicker = if (maxBlue > 0) (maxBlue - minBlue) / maxBlue else 0.0
        val blueFlash = if (blueFrames / n >= 0.25 && flicker >= 0.6) 0.5 + 0.5 * min(1.0, blueFrames / 4.0) else 0.0
        return max(redBlue, blueFlash)
    }

    val lightSampleCount get() = lightSamples.size
}

class Track(val id: Long, first: Observation) {
    var last: Observation = first; private set
    val firstSeenMs = first.timestampMs
    var lastSeenMs = first.timestampMs; private set
    var observations = 0; private set
    val evidence = TrackEvidence()
    var alerted = false

    /** Recent (time, bearing, range) for relative-motion estimates. */
    private val history = ArrayDeque<Triple<Long, Double, Double>>()

    // Must come after every property initializer above: update() uses them.
    init { update(first) }

    fun update(o: Observation) {
        last = o
        lastSeenMs = o.timestampMs
        observations++
        evidence.add(o)
        history.addLast(Triple(o.timestampMs, o.bearingDeg, estimateRangeMeters(o.angularWidthDeg)))
        while (history.size > 30) history.removeFirst()
    }

    val bearingDeg get() = last.bearingDeg

    /** Degrees per second the bearing is moving (positive = clockwise). */
    fun bearingRateDegPerS(): Double {
        if (history.size < 2) return 0.0
        val a = history.first(); val b = history.last()
        val dt = (b.first - a.first) / 1000.0
        if (dt < 0.2) return 0.0
        return wrap180(b.second - a.second) / dt
    }

    /**
     * Speed of the vehicle along our direction of travel relative to the
     * ground, from how fast its forward offset changes, given our own speed.
     * Returns null if there is not enough history. Very noisy: range comes
     * from apparent width. Used only to word alerts ("parked", "oncoming").
     */
    fun groundSpeedAlongTrackMps(egoSpeedMps: Double): Double? {
        if (history.size < 4) return null
        val a = history.first(); val b = history.last()
        val dt = (b.first - a.first) / 1000.0
        if (dt < 0.5) return null
        val fa = a.third * cos(rad(a.second)); val fb = b.third * cos(rad(b.second))
        val relForward = (fb - fa) / dt
        return relForward + egoSpeedMps
    }

    /** Lateral offset (m, + = right) at the last observation. */
    fun lateralOffsetM(): Double = estimateRangeMeters(last.angularWidthDeg) * sin(rad(last.bearingDeg))
}

/**
 * Associates per-frame vehicle observations with persistent tracks by bearing.
 *
 * The four perspective views overlap, so one car can appear in two views of
 * the same frame; [dedupe] merges those first. Then each observation is
 * matched to the nearest live track within an angular gate that widens with
 * time since the track was last seen (close cars sweep bearing quickly when
 * we pass them).
 */
class Tracker(
    private val maxGapMs: Long = 1500,
    private val baseGateDeg: Double = 8.0,
    private val gateRateDegPerS: Double = 60.0,
    private val maxGateDeg: Double = 40.0,
) {
    private var nextId = 1L
    private val tracks = mutableListOf<Track>()
    val liveTracks: List<Track> get() = tracks

    fun update(observations: List<Observation>, nowMs: Long): List<Track> {
        tracks.removeAll { nowMs - it.lastSeenMs > maxGapMs }
        val distinct = dedupe(observations)
        val free = tracks.toMutableList()
        val touched = mutableListOf<Track>()
        // Bigger (closer) vehicles first: they matter most and are least ambiguous.
        for (o in distinct.sortedByDescending { it.angularWidthDeg }) {
            val best = free
                .filter { t -> matches(t, o, nowMs) }
                .minByOrNull { t -> angleDiff(predictBearing(t, nowMs), o.bearingDeg) }
            val track = if (best != null) {
                free.remove(best)
                best.update(o)
                best
            } else {
                Track(nextId++, o).also { tracks += it }
            }
            touched += track
        }
        return touched
    }

    private fun predictBearing(t: Track, nowMs: Long): Double {
        val dt = (nowMs - t.lastSeenMs) / 1000.0
        return wrap360(t.bearingDeg + t.bearingRateDegPerS() * dt)
    }

    private fun matches(t: Track, o: Observation, nowMs: Long): Boolean {
        val dt = (nowMs - t.lastSeenMs) / 1000.0
        val gate = min(maxGateDeg, baseGateDeg + gateRateDegPerS * dt + t.last.angularWidthDeg * 0.5)
        if (angleDiff(predictBearing(t, nowMs), o.bearingDeg) > gate) return false
        val ratio = o.angularWidthDeg / t.last.angularWidthDeg.coerceAtLeast(0.1)
        return ratio in 0.4..2.5
    }

    companion object {
        /**
         * Merge observations of the same car seen in two overlapping views:
         * same bearing (within half its width) and similar size. Keep the one
         * nearer its view's centre (less stretched), but carry over evidence
         * measured on the other.
         */
        fun dedupe(obs: List<Observation>): List<Observation> {
            val out = mutableListOf<Observation>()
            for (o in obs.sortedBy { it.offCenter }) {
                val idx = out.indexOfFirst { k ->
                    k.viewName != o.viewName &&
                        angleDiff(k.bearingDeg, o.bearingDeg) <= max(4.0, 0.5 * max(k.angularWidthDeg, o.angularWidthDeg)) &&
                        (o.angularWidthDeg / k.angularWidthDeg.coerceAtLeast(0.1)) in 0.5..2.0
                }
                if (idx < 0) {
                    out += o
                } else {
                    val k = out[idx]
                    out[idx] = k.copy(
                        text = k.text ?: o.text,
                        lights = k.lights ?: o.lights,
                        classifier = k.classifier ?: o.classifier,
                        detectorScore = max(k.detectorScore, o.detectorScore),
                    )
                }
            }
            return out
        }
    }
}
