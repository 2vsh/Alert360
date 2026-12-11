package com.alert360.core.detect

/** An axis-aligned box in view pixels. */
data class Box(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2
}

/**
 * One vehicle seen in one perspective view of one frame, with whatever police
 * evidence the per-crop analyzers found. Fields left null were not measured
 * (for example OCR is rate-limited and only runs on some crops).
 */
data class Observation(
    val timestampMs: Long,
    val viewName: String,
    val box: Box,
    /** Vehicle class from the general detector, e.g. "car", "truck". */
    val label: String,
    val detectorScore: Float,
    /** Rig-frame bearing of the box centre, degrees clockwise from ahead. */
    val bearingDeg: Double,
    val elevationDeg: Double,
    /** Horizontal angle the box spans. */
    val angularWidthDeg: Double,
    /** Distance of the box centre from the view's centre, 0..1; lower = less distorted. */
    val offCenter: Double = 0.0,
    val text: TextEvidence? = null,
    val lights: LightEvidence? = null,
    val classifier: ClassifierEvidence? = null,
)

/** Police-related words recognized on the vehicle. */
data class TextEvidence(val rawText: String, val hits: List<KeywordHit>) {
    val strength: Double get() = hits.sumOf { it.weight }.coerceAtMost(2.0)
}

/** Fraction of saturated red and blue pixels in the roof band of the vehicle box. */
data class LightEvidence(val redFraction: Double, val blueFraction: Double, val brightFraction: Double)

/**
 * Output of an optional trained crop classifier (see training/). Scores are
 * probabilities for "marked police", "unmarked police" and "other vehicle".
 */
data class ClassifierEvidence(val marked: Float, val unmarked: Float, val other: Float)
