package com.copilot.amaze

import com.copilot.amaze.state.FinishedSession
import com.copilot.amaze.state.SessionPersistence
import com.copilot.amaze.state.SessionTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionTrackerTest {
    private class MemoryStore : SessionPersistence {
        var saved: String? = null
        override fun loadProgress(): String? = saved
        override fun saveProgress(json: String?) { saved = json }
    }

    private fun SessionTracker.t(km: Double, l: Double, idle: Double, now: Long, cut: Double = 0.0, cost: Double = l * 100) =
        onTelemetry(km, l, idle, cut, cost, null, 90.0, now, 1_000_000L + now)

    @Test
    fun threeSecondGapDoesNotSplitTheDrive() {
        val done = mutableListOf<FinishedSession>()
        val tracker = SessionTracker(MemoryStore(), 0) { done += it }
        tracker.t(0.0, 0.0, 0.0, 1_000)
        tracker.t(2.0, 0.15, 10.0, 60_000)
        // ESP32 reset: 4 s with no lines at all, then lines resume with the trip carried over.
        tracker.tick(64_000)
        tracker.t(2.1, 0.16, 10.0, 65_000)
        tracker.t(5.0, 0.35, 40.0, 200_000)
        assertTrue(done.isEmpty())
        // Lines stop for 30 s: the drive ends once.
        tracker.tick(229_000)
        assertTrue(done.isEmpty())
        tracker.tick(230_000)
        assertEquals(1, done.size)
        assertEquals(5.0, done[0].km, 1e-9)
        assertEquals(0.35, done[0].litres, 1e-9)
        assertEquals(40.0, done[0].idleSeconds, 1e-9)
    }

    @Test
    fun killedAppResumesTheSameDriveFromSavedProgress() {
        val store = MemoryStore()
        val first = mutableListOf<FinishedSession>()
        val before = SessionTracker(store, 0) { first += it }
        before.t(10.0, 0.7, 30.0, 1_000)        // app started mid-trip: base 10 km
        before.t(14.0, 0.95, 60.0, 31_000)      // saved at 30 s
        assertNotNull(store.saved)
        // Process killed here. New process, ESP32 kept counting.
        val done = mutableListOf<FinishedSession>()
        val after = SessionTracker(store, 40_000) { done += it }
        after.t(15.0, 1.0, 62.0, 45_000)
        after.t(20.0, 1.3, 70.0, 300_000)
        after.endNow()
        assertTrue(first.isEmpty())
        assertEquals(1, done.size)
        assertEquals(10.0, done[0].km, 1e-9)       // 20 - 10, nothing lost
        assertEquals(0.6, done[0].litres, 1e-9)
        assertNull(store.saved)
    }

    @Test
    fun powerCutFinishesTheSavedDriveWhenCountersReset() {
        val store = MemoryStore()
        val before = SessionTracker(store, 0) { }
        before.t(0.0, 0.0, 0.0, 1_000)
        before.t(12.0, 0.8, 50.0, 40_000)       // saved at the 30 s mark (40 s)
        before.t(12.3, 0.82, 50.0, 55_000)      // not yet saved, lost in the power cut
        val done = mutableListOf<FinishedSession>()
        val after = SessionTracker(store, 0) { done += it }
        // New key cycle: firmware trip starts from zero.
        after.t(0.0, 0.0, 0.0, 5_000)
        assertEquals(1, done.size)
        assertEquals(12.0, done[0].km, 1e-9)
        assertEquals(0.8, done[0].litres, 1e-9)
        assertNotNull(after.current)
    }

    @Test
    fun savedDriveIsFinishedIfNoTelemetryArrivesAfterStartup() {
        val store = MemoryStore()
        val before = SessionTracker(store, 0) { }
        before.t(0.0, 0.0, 0.0, 1_000)
        before.t(3.0, 0.2, 5.0, 31_000)
        val done = mutableListOf<FinishedSession>()
        val after = SessionTracker(store, 0) { done += it }
        after.tick(59_000)
        assertTrue(done.isEmpty())
        after.tick(60_000)
        assertEquals(1, done.size)
        assertEquals(3.0, done[0].km, 1e-9)
    }

    @Test
    fun fuelCutPercentUsesCutKmNotTripKm() {
        val done = mutableListOf<FinishedSession>()
        val tracker = SessionTracker(null, 0) { done += it }
        // App restarted mid-trip: trip 50 km, 5 km of it on fuel cut already.
        tracker.t(50.0, 3.0, 0.0, 1_000, cut = 5.0)
        tracker.t(60.0, 3.6, 0.0, 600_000, cut = 7.0)
        tracker.endNow()
        assertEquals(20.0, done[0].fuelCutPercent, 1e-9)   // 2 km of 10 km
        assertEquals(60.0, done[0].costRupees, 1e-6)       // 0.6 L × 100
    }

    @Test
    fun alertCountsAndMaxCoolantGoIntoTheRow() {
        val done = mutableListOf<FinishedSession>()
        val tracker = SessionTracker(null, 0) { done += it }
        tracker.onAlert(3)                     // before first T row
        tracker.t(0.0, 0.0, 0.0, 1_000)
        tracker.onAlert(1); tracker.onAlert(2); tracker.onAlert(2)
        tracker.onTelemetry(1.0, 0.1, 0.0, 0.0, 10.0, 2.5, 103.0, 2_000, 1_002_000)
        tracker.endNow()
        val p = done[0].progress
        assertEquals(1, p.p1); assertEquals(2, p.p2); assertEquals(1, p.p3)
        assertEquals(103.0, p.maxCoolant ?: 0.0, 1e-9)
        assertEquals(2.5, p.clutchKj, 1e-9)
    }

    @Test
    fun emptyKeyOnWritesNoRow() {
        val done = mutableListOf<FinishedSession>()
        val tracker = SessionTracker(null, 0) { done += it }
        tracker.t(0.0, 0.0, 0.0, 1_000)
        tracker.tick(40_000)
        assertTrue(done.isEmpty())
        assertNull(tracker.current)
    }
}
