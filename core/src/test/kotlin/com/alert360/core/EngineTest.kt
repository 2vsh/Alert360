package com.alert360.core

import com.alert360.core.alert.AlertEvent
import com.alert360.core.alert.Direction
import com.alert360.core.alert.Motion
import com.alert360.core.detect.Box
import com.alert360.core.detect.ClassifierEvidence
import com.alert360.core.detect.KeywordMatcher
import com.alert360.core.detect.LightEvidence
import com.alert360.core.detect.Observation
import com.alert360.core.policy.AlertKind
import com.alert360.core.track.Tracker
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EngineTest {
    private val matcher = KeywordMatcher()

    private fun obs(t: Long, bearing: Double, width: Double = 6.0, view: String = "front", text: String? = null,
                    lights: LightEvidence? = null, cls: ClassifierEvidence? = null, offCenter: Double = 0.1) =
        Observation(t, view, Box(0f, 0f, 10f, 10f), "car", 0.8f, bearing, 0.0, width, offCenter,
            text?.let { matcher.match(it) }, lights, cls)

    @Test
    fun markedVehicleNeedsTwoReads() {
        val engine = AlertEngine()
        var alerts = engine.decide(engine.associate(listOf(obs(0, 60.0, text = "POLICE")), 0), 0, null)
        assertTrue(alerts.isEmpty())
        alerts = engine.decide(engine.associate(listOf(obs(200, 62.0)), 200), 200, null)
        assertTrue(alerts.isEmpty())
        alerts = engine.decide(engine.associate(listOf(obs(400, 64.0, text = "P0LICE")), 400), 400, null)
        assertEquals(1, alerts.size)
        assertEquals(AlertKind.MARKED, alerts[0].decision.kind)
        assertEquals("Marked police vehicle, ahead right", alerts[0].spoken)
        // Never twice for the same track.
        alerts = engine.decide(engine.associate(listOf(obs(600, 66.0, text = "POLICE")), 600), 600, null)
        assertTrue(alerts.isEmpty())
    }

    @Test
    fun ordinaryCarsStaySilent() {
        val engine = AlertEngine()
        for (i in 0 until 50) {
            val t = i * 100L
            val a = engine.decide(engine.associate(listOf(obs(t, 10.0 + i * 0.2, text = "TOYOTA", lights = LightEvidence(0.05, 0.0, 0.0),
                cls = ClassifierEvidence(0.1f, 0.2f, 0.7f))), t), t, 25.0)
            assertTrue(a.isEmpty(), "frame $i")
        }
    }

    @Test
    fun flashingRedBlueLightsAlert() {
        val engine = AlertEngine()
        var got = emptyList<PendingAlert>()
        for (i in 0 until 8) {
            val t = i * 120L
            val l = if (i % 2 == 0) LightEvidence(0.03, 0.001, 0.0) else LightEvidence(0.001, 0.03, 0.0)
            got = got + engine.decide(engine.associate(listOf(obs(t, 180.0, lights = l)), t), t, null)
        }
        assertEquals(1, got.size)
        assertEquals(AlertKind.EMERGENCY_LIGHTS, got[0].decision.kind)
        assertEquals("Police lights, behind", got[0].spoken)
    }

    @Test
    fun flashingBlueOnlyAlerts() {
        val engine = AlertEngine()
        var got = emptyList<PendingAlert>()
        for (i in 0 until 8) {
            val t = i * 150L
            val l = LightEvidence(0.0, if (i % 3 == 0) 0.002 else 0.04, 0.0)
            got = got + engine.decide(engine.associate(listOf(obs(t, 20.0, lights = l)), t), t, null)
        }
        assertEquals(AlertKind.EMERGENCY_LIGHTS, got.single().decision.kind)
    }

    @Test
    fun steadyBlueCarIsNotPoliceLights() {
        val engine = AlertEngine()
        for (i in 0 until 20) {
            val t = i * 100L
            val a = engine.decide(engine.associate(listOf(obs(t, 0.0, lights = LightEvidence(0.0, 0.05 + (i % 2) * 0.005, 0.0))), t), t, null)
            assertTrue(a.isEmpty())
        }
    }

    @Test
    fun brakeLightsAloneAreNotPoliceLights() {
        val engine = AlertEngine()
        for (i in 0 until 20) {
            val t = i * 100L
            val a = engine.decide(engine.associate(listOf(obs(t, 0.0, lights = LightEvidence(0.08, 0.0, 0.0))), t), t, null)
            assertTrue(a.isEmpty())
        }
    }

    @Test
    fun unmarkedNeedsStrongRepeatedClassifierEvidence() {
        val engine = AlertEngine()
        var got = emptyList<PendingAlert>()
        for (i in 0 until 5) {
            val t = i * 100L
            got = got + engine.decide(engine.associate(listOf(obs(t, 300.0, cls = ClassifierEvidence(0.02f, 0.95f, 0.03f))), t), t, null)
        }
        assertTrue(got.isEmpty(), "five frames is not enough")
        for (i in 5 until 7) {
            val t = i * 100L
            got = got + engine.decide(engine.associate(listOf(obs(t, 300.0, cls = ClassifierEvidence(0.02f, 0.95f, 0.03f))), t), t, null)
        }
        assertEquals(1, got.size)
        assertEquals(AlertKind.UNMARKED, got[0].decision.kind)

        // A borderline classifier stays silent forever.
        val e2 = AlertEngine()
        for (i in 0 until 30) {
            val t = i * 100L
            assertTrue(e2.decide(e2.associate(listOf(obs(t, 300.0, cls = ClassifierEvidence(0.1f, 0.7f, 0.2f))), t), t, null).isEmpty())
        }
    }

    @Test
    fun overlappingViewsAreMerged() {
        val a = obs(0, 49.0, view = "front", offCenter = 0.9, text = "POLICE")
        val b = obs(0, 50.0, view = "right", offCenter = 0.4)
        val merged = Tracker.dedupe(listOf(a, b))
        assertEquals(1, merged.size)
        assertEquals("right", merged[0].viewName)
        assertTrue(merged[0].text != null, "evidence carried over")
    }

    @Test
    fun trackFollowsBearingSweepWhenPassing() {
        val tracker = Tracker()
        // A parked car swept from 40° to 140° over 2 s as we pass.
        var ids = mutableSetOf<Long>()
        for (i in 0..20) {
            val t = i * 100L
            val touched = tracker.update(listOf(obs(t, 40.0 + i * 5.0, width = 15.0)), t)
            ids.add(touched.single().id)
        }
        assertEquals(1, ids.size)
    }

    @Test
    fun repeatSuppressionAfterTrackBreak() {
        val engine = AlertEngine()
        val first = (0..2).flatMap { i -> val t = i * 100L; engine.decide(engine.associate(listOf(obs(t, 90.0, text = "SHERIFF")), t), t, null) }
        assertEquals(1, first.size)
        // Track lost for 3 s, re-acquired at the same bearing: no second alert.
        val second = (0..2).flatMap { i -> val t = 3000 + i * 100L; engine.decide(engine.associate(listOf(obs(t, 92.0, text = "SHERIFF")), t), t, null) }
        assertTrue(second.isEmpty())
    }

    @Test
    fun directionWording() {
        assertEquals("ahead", Direction.sector(5.0))
        assertEquals("ahead left", Direction.sector(-30.0))
        assertEquals("behind right", Direction.sector(140.0))
        assertEquals("right shoulder", Direction.phrase(80.0, Motion.STOPPED))
        assertEquals("ahead, stopped", Direction.phrase(2.0, Motion.STOPPED))
        assertEquals("oncoming, ahead left", Direction.phrase(330.0, Motion.ONCOMING))
        assertEquals("left", Direction.phrase(270.0, Motion.SAME_DIRECTION))
    }

    @Test
    fun parkedCarIsDetectedAsStopped() {
        // We drive at 20 m/s past a car parked 4 m to the right, starting 40 m ahead.
        val tracker = Tracker()
        var track: com.alert360.core.track.Track? = null
        for (i in 0..10) {
            val t = i * 100L
            val fwd = 40.0 - 20.0 * (t / 1000.0)
            val lat = 4.0
            val range = Math.hypot(fwd, lat)
            val bearing = Math.toDegrees(Math.atan2(lat, fwd))
            val width = Math.toDegrees(2 * Math.atan(1.9 / 2 / range))
            track = tracker.update(listOf(obs(t, bearing, width)), t).single()
        }
        assertEquals(Motion.STOPPED, Direction.motionOf(track!!, 20.0))
        assertEquals("right shoulder", Direction.phrase(track.bearingDeg, Direction.motionOf(track, 20.0), track.lateralOffsetM()))
        // In our own lane it's "ahead, stopped".
        assertEquals("ahead, stopped", Direction.phrase(3.0, Motion.STOPPED, 0.5))
    }

    @Test
    fun alertJson() {
        val e = AlertEvent("a1", Instant.parse("2026-12-11T13:00:00Z"), 1234, null, AlertKind.MARKED, 0.9, 80.0,
            "right shoulder", Motion.STOPPED, "Marked police vehicle, right shoulder", listOf("text \"POLICE\""), 7, 1000,
            latitude = 30.1, longitude = -97.2)
        val j = e.toJson()
        assertTrue(j.startsWith("{\"schema\":\"alert360.alert/1\""))
        assertTrue(j.contains("\"kind\":\"marked\""))
        assertTrue(j.contains("\"reasons\":[\"text \\\"POLICE\\\"\"]"))
        assertTrue(!j.contains("media_time_ms"))
        assertNull(null)
    }
}
