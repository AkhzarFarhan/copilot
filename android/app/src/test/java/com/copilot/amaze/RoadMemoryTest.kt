package com.copilot.amaze

import com.copilot.amaze.state.AppSideState
import com.copilot.amaze.state.RoadHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RoadMemoryTest {
    private fun hit(type: String = "BREAKER", t: Long = 1000L, peak: Double = 0.4, speed: Double = 30.0, scrape: Boolean = false) =
        RoadHit(type = type, tHitMs = t, peakG = peak, speedKmh = speed, scrape = scrape)

    @Test
    fun clustersNearbyHitsAndAveragesPosition() {
        val state = AppSideState(null)
        state.addRoadHit(hit(), lat = 12.9700, lon = 77.5900, headingDeg = 90.0)
        state.addRoadHit(hit(t = 2000L), lat = 12.97005, lon = 77.59005, headingDeg = 95.0)
        assertEquals(1, state.roadPoints.size)
        assertEquals(2, state.roadPoints[0].hits)
        assertTrue(state.roadPoints[0].lat in 12.9699..12.9701)
    }

    @Test
    fun separateTypesDoNotCluster() {
        val state = AppSideState(null)
        state.addRoadHit(hit(type = "BREAKER"), lat = 12.97, lon = 77.59, headingDeg = 90.0)
        state.addRoadHit(hit(type = "POTHOLE"), lat = 12.97, lon = 77.59, headingDeg = 90.0)
        assertEquals(2, state.roadPoints.size)
    }

    @Test
    fun passCountingRespectsSixtySecondCooldown() {
        val state = AppSideState(null)
        state.addRoadHit(hit(), lat = 12.97, lon = 77.59, headingDeg = 90.0)
        state.updatePasses(12.97, 77.59, 90.0, 30.0, nowMs = 1_000_000L)
        state.updatePasses(12.97, 77.59, 90.0, 30.0, nowMs = 1_030_000L)
        state.updatePasses(12.97, 77.59, 90.0, 30.0, nowMs = 1_070_000L)
        assertEquals(3, state.roadPoints[0].passes)
    }

    @Test
    fun warnsAheadOnlyWithEnoughEvidenceAndSpeed() {
        val state = AppSideState(null)
        state.addRoadHit(hit(), lat = 12.9700, lon = 77.5900, headingDeg = 90.0)
        state.addRoadHit(hit(t = 2000L), lat = 12.9700, lon = 77.5900, headingDeg = 90.0)
        // ~55 m west of the point, heading east: ETA ~3.6 s at 55 km/h.
        val warning = state.warningAhead(12.9700, 77.5895, 90.0, 55.0, nowMs = 1_000_000L)
        assertNotNull(warning)
        assertEquals("BREAKER", warning!!.point.type)
        // Too slow: no warning (also after the per-point 2 min cooldown).
        assertNull(state.warningAhead(12.9700, 77.5895, 90.0, 10.0, nowMs = 1_300_000L))
    }

    @Test
    fun forgetsLowConfidenceAfterEnoughPasses() {
        val state = AppSideState(null)
        state.addRoadHit(hit(), lat = 12.97, lon = 77.59, headingDeg = 90.0)
        // Five passes without hits drops confidence to 1/5 = 0.2 boundary... add one more.
        repeat(5) { i ->
            state.updatePasses(12.97, 77.59, 90.0, 30.0, nowMs = 10_000L + i * 61_000L)
        }
        state.updatePasses(12.97, 77.59, 90.0, 30.0, nowMs = 400_000L)
        assertEquals(0, state.roadPoints.size)
    }

    @Test
    fun forgetNearestRemovesClosest() {
        val state = AppSideState(null)
        state.addRoadHit(hit(), lat = 12.97, lon = 77.59, headingDeg = 90.0)
        state.addRoadHit(hit(type = "POTHOLE"), lat = 13.00, lon = 77.62, headingDeg = 90.0)
        val removed = state.forgetNearest(12.9701, 77.5901)
        assertNotNull(removed)
        assertEquals("BREAKER", removed!!.type)
        assertEquals(1, state.roadPoints.size)
    }
}
