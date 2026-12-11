package com.alert360.core

import com.alert360.core.detect.KeywordMatcher
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class KeywordMatcherTest {
    private val m = KeywordMatcher()

    @Test
    fun exactAndNoisyReads() {
        assertEquals("POLICE", m.match("POLICE")!!.hits.single().keyword)
        assertEquals("POLICE", m.match("p0lice")!!.hits.single().keyword)
        assertEquals("POLICE", m.match("POLlCE\nDEPT")!!.hits.single().keyword)
        assertEquals("SHERIFF", m.match("COUNTY SHERIFFS OFFICE")!!.hits.single().keyword)
        assertEquals("SHERIFF", m.match("SHERIF")!!.hits.single().keyword)
        assertEquals("STATE POLICE", m.match("STATE\nPOLICE")!!.hits.single().keyword)
        assertEquals("HIGHWAY PATROL", m.match("HIGHWAY PATROL")!!.hits.single().keyword)
        assertEquals("STATE TROOPER", m.match("STATE TROOPER")!!.hits.maxBy { it.weight }.keyword)
        assertEquals("ALEA", m.match("ALEA")!!.hits.single().keyword)
        assertEquals("TENNESSEE HIGHWAY PATROL", m.match("TENNESSEE\nHIGHWAY PATROL")!!.hits.single().keyword)
        assertNotNull(m.match("MADISON COUNTY SHERIFF"))
    }

    @Test
    fun weakWordsAreWeak() {
        val e = m.match("CALL 911")!!
        assertTrue(e.strength < 0.5)
    }

    @Test
    fun ordinaryTextDoesNotMatch() {
        assertNull(m.match("TOYOTA CAMRY"))
        assertNull(m.match("UBER"))
        assertNull(m.match(""))
        assertNull(m.match("POLISH"))
        assertNull(m.match("PD")) // too ambiguous on its own
    }

    @Test
    fun editDistance() {
        assertTrue(KeywordMatcher.editDistanceAtMost1("POLICE", "POLICE"))
        assertTrue(KeywordMatcher.editDistanceAtMost1("POLIC", "POLICE"))
        assertTrue(KeywordMatcher.editDistanceAtMost1("POLIICE", "POLICE"))
        assertTrue(KeywordMatcher.editDistanceAtMost1("POLIXE", "POLICE"))
        assertTrue(!KeywordMatcher.editDistanceAtMost1("POLXXE", "POLICE"))
    }
}
