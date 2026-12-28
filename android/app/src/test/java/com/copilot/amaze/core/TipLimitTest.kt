package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TipLimitTest {
    private val min = 60_000L

    @Test fun threeInTenMinutes() {
        val t = TipLimit()
        assertTrue(t.allow("AC_WEAK", 3, 0))
        assertTrue(t.allow("LUG_DOWNSHIFT", 2, 2 * min))
        assertTrue(t.allow("USE_LOWER_GEAR", 2, 4 * min))
        assertFalse("the fourth", t.allow("COLD_ENGINE_REV", 3, 5 * min))
        assertFalse("just before the first is ten minutes old", t.allow("COLD_ENGINE_REV", 3, 10 * min - 1))
        assertTrue("the first one is ten minutes ago", t.allow("COLD_ENGINE_REV", 3, 10 * min))
        assertFalse("again three", t.allow("AC_WEAK", 3, 11 * min))
    }

    @Test fun safetyAlertsAreNeverLimitedAndDontCount() {
        val t = TipLimit()
        repeat(20) { assertTrue(t.allow("HILL_ROLLBACK", 1, it * 1_000L)) }
        repeat(3) { assertTrue(t.allow("AC_WEAK", 3, 30_000L + it)) }
        assertFalse(t.allow("AC_WEAK", 3, 40_000))
        assertTrue("P1 even when the three are used up", t.allow("BRAKE_HOT_80", 1, 41_000))
    }

    @Test fun roadWarningsLeaveOneForTheCar() {
        val t = TipLimit()
        val said = (0 until 8).count { t.allow("ROAD_AHEAD", 2, it * 20_000L) }
        assertEquals(TipLimit.MAX_ROAD, said)
        assertTrue("the brakes still get a word in", t.allow("BRAKE_HOT_60", 2, 3 * min))
        assertFalse(t.allow("LUG_DOWNSHIFT", 2, 3 * min + 1))
    }

    @Test fun theAnswerToAButtonAlwaysComes() {
        val t = TipLimit()
        repeat(3) { t.allow("AC_WEAK", 3, it.toLong()) }
        assertTrue(t.allow("DTC_CLEARED", 3, 10))
    }

    @Test fun muteNeverSilencesP1() {
        assertTrue(AlertPolicy.muted(2, 100, 200))
        assertTrue(AlertPolicy.muted(3, 100, 200))
        assertFalse(AlertPolicy.muted(1, 100, 200))
        assertFalse("over", AlertPolicy.muted(2, 200, 200))
        assertFalse("never muted", AlertPolicy.muted(2, 0, Long.MIN_VALUE))
    }
}

class QuietTrialTest {
    private fun trial() = QuietTrial(linkedMapOf("CLUTCH_RIDING" to "Foot on the clutch"))

    @Test fun staysSilentAndNotesWhenItWouldHaveSpoken() {
        val t = trial()
        assertTrue(t.holds("CLUTCH_RIDING", "Foot off the clutch.", 1_000))
        repeat(QuietTrial.DRIVES) { t.onDrive() }
        assertTrue("still silent after 20 drives, until the owner decides", t.holds("CLUTCH_RIDING", "Foot off the clutch.", 2_000))
        val v = t.views().single()
        assertTrue(v.done)
        assertEquals(2, v.times)
        assertEquals(listOf(2_000L, 1_000L), v.last.map { it.wall })
        assertFalse("other alerts are not on trial", t.holds("HILL_ROLLBACK", "Rolling back!", 0))
    }

    @Test fun theOwnerDecides() {
        val t = trial()
        t.choose("CLUTCH_RIDING", QuietTrial.Choice.ON)
        assertFalse(t.holds("CLUTCH_RIDING", "x", 0))
        t.choose("CLUTCH_RIDING", QuietTrial.Choice.OFF)
        assertTrue(t.holds("CLUTCH_RIDING", "x", 0))
        assertEquals("off is no trial", 0, t.views().single().times)
    }

    @Test fun survivesARestart() {
        val t = trial()
        repeat(7) { t.onDrive() }
        t.holds("CLUTCH_RIDING", "Foot off the clutch.", 5_000)
        val copy = trial().apply { load(t.toJson()) }
        assertEquals(t.views(), copy.views())
        copy.load("not json")
        assertEquals(t.views(), copy.views())
    }

    @Test fun noP1AlertIsEverOnTrial() {
        val critical = setOf("HILL_ROLLBACK", "HANDBRAKE_DRIVING", "COOLANT_OVERHEAT", "FAN_NOT_RUNNING", "OVERHEAT_HIGHWAY", "BRAKE_HOT_80")
        assertTrue(QuietTrial.NEW.keys.none { it in critical })
    }
}
