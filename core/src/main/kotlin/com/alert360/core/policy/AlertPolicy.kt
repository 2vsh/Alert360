package com.alert360.core.policy

import com.alert360.core.geometry.angleDiff
import com.alert360.core.track.Track
import java.util.Locale

/** What kind of alert a track earned. Ordered from most to least certain. */
enum class AlertKind(val spoken: String) {
    MARKED("Marked police vehicle"),
    EMERGENCY_LIGHTS("Police lights"),
    UNMARKED("Unmarked police vehicle"),
}

data class Decision(val kind: AlertKind, val confidence: Double, val reasons: List<String>)

/**
 * Turns accumulated evidence into a decision, following the product rules:
 *
 *  1. Marked vehicles are the main target. Readable police wording on the
 *     vehicle (seen in at least two frames), or a trained classifier that is
 *     confident across several frames, is enough.
 *  2. Active red+blue roof lights are announced as "Police lights".
 *  3. Unmarked vehicles alert only with strong, repeated classifier evidence.
 *     No heuristic alone can produce an unmarked alert.
 *  4. Everything else stays silent.
 *
 * All thresholds are here so they can be tuned against recorded drives.
 */
data class PolicyConfig(
    val minTextFrames: Int = 2,
    /** A single very strong read (e.g. "STATE POLICE") plus any supporting signal. */
    val singleFrameTextStrength: Double = 1.0,
    val markedClassifierThreshold: Double = 0.80,
    val minClassifierFrames: Int = 3,
    val unmarkedClassifierThreshold: Double = 0.90,
    val minUnmarkedFrames: Int = 6,
    val lightScoreThreshold: Double = 0.5,
    val minLightFrames: Int = 4,
    /** Don't announce the same kind again within this angle and time (track breaks). */
    val repeatSuppressDeg: Double = 30.0,
    val repeatSuppressMs: Long = 20_000,
    /** Ignore far-off vehicles: smaller than this many degrees wide. */
    val minAngularWidthDeg: Double = 1.2,
)

class AlertPolicy(val config: PolicyConfig = PolicyConfig()) {
    private data class Recent(val kind: AlertKind, val bearing: Double, val atMs: Long)
    private val recent = ArrayDeque<Recent>()

    fun evaluate(track: Track): Decision? {
        val e = track.evidence
        val reasons = mutableListOf<String>()
        val c = config

        val textOk = e.textFrames >= c.minTextFrames ||
            (e.textFrames >= 1 && e.textStrength >= c.singleFrameTextStrength &&
                (e.markedScore >= 0.5 || e.emergencyLightScore() >= c.lightScoreThreshold))
        val classifierMarked = e.classifierFrames >= c.minClassifierFrames && e.markedScore >= c.markedClassifierThreshold
        val lights = e.lightSampleCount >= c.minLightFrames && e.emergencyLightScore() >= c.lightScoreThreshold

        if (textOk || classifierMarked) {
            var conf = 0.0
            if (textOk) {
                reasons += "text \"${e.lastKeyword}\" in ${e.textFrames} frame(s)"
                conf = maxOf(conf, (0.6 + 0.15 * e.textFrames).coerceAtMost(0.98))
            }
            if (classifierMarked) {
                reasons += String.format(Locale.US, "classifier marked=%.2f over %d frames", e.markedScore, e.classifierFrames)
                conf = maxOf(conf, e.markedScore)
            }
            if (lights) reasons += "red/blue roof lights"
            return Decision(AlertKind.MARKED, conf, reasons)
        }
        if (lights) {
            reasons += String.format(Locale.US, "red/blue roof lights score=%.2f", e.emergencyLightScore())
            return Decision(AlertKind.EMERGENCY_LIGHTS, e.emergencyLightScore(), reasons)
        }
        val unmarked = e.classifierFrames >= c.minUnmarkedFrames &&
            e.unmarkedScore >= c.unmarkedClassifierThreshold &&
            e.unmarkedScore > e.markedScore
        if (unmarked) {
            reasons += String.format(Locale.US, "classifier unmarked=%.2f over %d frames", e.unmarkedScore, e.classifierFrames)
            return Decision(AlertKind.UNMARKED, e.unmarkedScore, reasons)
        }
        return null
    }

    /**
     * Returns a decision only the first time a track qualifies, and not if the
     * same kind was just announced near the same bearing (the tracker can lose
     * and re-acquire a car).
     */
    fun shouldAlert(track: Track, nowMs: Long): Decision? {
        if (track.alerted) return null
        if (track.last.angularWidthDeg < config.minAngularWidthDeg) return null
        val d = evaluate(track) ?: return null
        while (recent.isNotEmpty() && nowMs - recent.first().atMs > config.repeatSuppressMs) recent.removeFirst()
        if (recent.any { it.kind == d.kind && angleDiff(it.bearing, track.bearingDeg) <= config.repeatSuppressDeg }) {
            track.alerted = true // still mark it so it isn't re-evaluated every frame
            return null
        }
        track.alerted = true
        recent.addLast(Recent(d.kind, track.bearingDeg, nowMs))
        return d
    }
}
