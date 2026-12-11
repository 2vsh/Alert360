package com.alert360.core

import com.alert360.core.alert.AlertEvent
import com.alert360.core.alert.Direction
import com.alert360.core.alert.Motion
import com.alert360.core.detect.Observation
import com.alert360.core.policy.AlertPolicy
import com.alert360.core.policy.Decision
import com.alert360.core.track.Track
import com.alert360.core.track.Tracker

/** An alert the app should speak and log. */
data class PendingAlert(
    val track: Track,
    val decision: Decision,
    val direction: String,
    val motion: Motion,
    val spoken: String,
)

/**
 * The platform-independent heart of Alert360. Per processed frame the app:
 *
 *  1. runs the vehicle detector on each perspective view and builds [Observation]s,
 *  2. calls [associate] to update tracks,
 *  3. runs the expensive per-crop analyzers (OCR, classifier) only on the
 *     tracks [selectForAnalysis] picks, adding results to `track.evidence`,
 *  4. calls [decide] and announces whatever comes back.
 */
class AlertEngine(
    val policy: AlertPolicy = AlertPolicy(),
    val tracker: Tracker = Tracker(),
    /** Minimum time between OCR/classifier runs on the same track. */
    private val analysisIntervalMs: Long = 250,
    /** Vehicles narrower than this are too small to read; skip analysis. */
    private val minAnalysisWidthDeg: Double = 1.5,
) {
    private val lastAnalysisMs = HashMap<Long, Long>()

    fun associate(observations: List<Observation>, nowMs: Long): List<Track> {
        val touched = tracker.update(observations, nowMs)
        val live = tracker.liveTracks.map { it.id }.toHashSet()
        lastAnalysisMs.keys.retainAll(live)
        return touched
    }

    /**
     * Picks up to [budget] tracks seen this frame for OCR/classification:
     * not yet alerted, big enough to read, not analysed very recently,
     * largest (closest) first.
     */
    fun selectForAnalysis(touched: List<Track>, nowMs: Long, budget: Int): List<Track> =
        touched.asSequence()
            .filter { !it.alerted }
            .filter { it.last.angularWidthDeg >= minAnalysisWidthDeg }
            .filter { nowMs - (lastAnalysisMs[it.id] ?: Long.MIN_VALUE / 2) >= analysisIntervalMs }
            .sortedByDescending { it.last.angularWidthDeg }
            .take(budget)
            .onEach { lastAnalysisMs[it.id] = nowMs }
            .toList()

    fun decide(touched: List<Track>, nowMs: Long, egoSpeedMps: Double?): List<PendingAlert> =
        touched.mapNotNull { t ->
            val d = policy.shouldAlert(t, nowMs) ?: return@mapNotNull null
            val motion = Direction.motionOf(t, egoSpeedMps)
            val dir = Direction.phrase(t.bearingDeg, motion, if (motion == Motion.STOPPED) t.lateralOffsetM() else null)
            PendingAlert(t, d, dir, motion, AlertEvent.spokenText(d.kind, dir))
        }
}
