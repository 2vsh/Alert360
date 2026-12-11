package com.alert360.core.alert

import com.alert360.core.policy.AlertKind
import java.time.Instant

/**
 * One alert, as logged to `alerts.jsonl` and exported for BetterDashcams.
 * The schema is versioned; see docs/ALERT_LOG_FORMAT.md.
 */
data class AlertEvent(
    val id: String,
    /** Wall-clock time the alert was spoken. */
    val time: Instant,
    /** Milliseconds since the session started (matches the session clip timeline). */
    val sessionMs: Long,
    /** Source media time, when replaying a file (ms from file start), else null. */
    val mediaTimeMs: Long?,
    val kind: AlertKind,
    val confidence: Double,
    val bearingDeg: Double,
    val direction: String,
    val motion: Motion,
    val spoken: String,
    val reasons: List<String>,
    val trackId: Long,
    val firstSeenSessionMs: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    val speedMps: Double? = null,
    val headingDeg: Double? = null,
    /** Paths relative to the session directory. */
    val snapshot: String? = null,
    val clip: String? = null,
    /** For file replay: the source file the alert refers to. */
    val sourceFile: String? = null,
    /** Time from first sighting to alert. */
    val decisionLatencyMs: Long = 0,
) {
    fun toJson(): String = Json.obj(
        "schema" to "alert360.alert/1",
        "id" to id,
        "time" to time.toString(),
        "session_ms" to sessionMs,
        "media_time_ms" to mediaTimeMs,
        "kind" to kind.name.lowercase(),
        "confidence" to round(confidence, 3),
        "bearing_deg" to round(bearingDeg, 1),
        "direction" to direction,
        "motion" to motion.name.lowercase(),
        "spoken" to spoken,
        "reasons" to reasons,
        "track_id" to trackId,
        "first_seen_session_ms" to firstSeenSessionMs,
        "decision_latency_ms" to decisionLatencyMs,
        "lat" to latitude,
        "lon" to longitude,
        "speed_mps" to speedMps?.let { round(it, 2) },
        "heading_deg" to headingDeg?.let { round(it, 1) },
        "snapshot" to snapshot,
        "clip" to clip,
        "source_file" to sourceFile,
    )

    companion object {
        fun spokenText(kind: AlertKind, direction: String) = "${kind.spoken}, $direction"
        private fun round(v: Double, digits: Int): Double {
            var f = 1.0
            repeat(digits) { f *= 10 }
            return Math.round(v * f) / f
        }
    }
}

/** Tiny JSON writer so the core module has no dependencies. Nulls are omitted. */
object Json {
    fun obj(vararg pairs: Pair<String, Any?>): String = buildString {
        append('{')
        var first = true
        for ((k, v) in pairs) {
            if (v == null) continue
            if (!first) append(',')
            first = false
            append(str(k)).append(':').append(value(v))
        }
        append('}')
    }

    fun value(v: Any?): String = when (v) {
        null -> "null"
        is String -> str(v)
        is Boolean -> v.toString()
        is Double -> if (v.isFinite()) v.toString() else "null"
        is Float -> if (v.isFinite()) v.toString() else "null"
        is Number -> v.toString()
        is List<*> -> v.joinToString(",", "[", "]") { value(it) }
        is Map<*, *> -> v.entries.joinToString(",", "{", "}") { str(it.key.toString()) + ":" + value(it.value) }
        else -> str(v.toString())
    }

    fun str(s: String): String = buildString {
        append('"')
        for (c in s) {
            when (c) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                else -> if (c < ' ') append("\\u%04x".format(c.code)) else append(c)
            }
        }
        append('"')
    }
}
