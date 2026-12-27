package com.copilot.amaze.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeechStarterTest {
    /** A head unit: which engines are there, and how long each takes to answer (null: never). */
    private class Unit(val installed: List<String>, val answers: Map<String?, Pair<Long, String?>>) {
        class Engine(val name: String?) { var closed = false }

        var now = 0L
        private val due = ArrayList<Pair<Long, () -> kotlin.Unit>>()
        val opened = ArrayList<Engine>()
        /** What was heard of it, with the time. */
        val said = ArrayList<String>()

        val starter: SpeechStarter<Engine> = SpeechStarter(
            open = { name, answer ->
                answers[name]?.let { (ms, problem) -> due += now + ms to { answer(problem) } }
                Engine(name).also { opened += it }
            },
            close = { it.closed = true },
            installed = { installed },
            later = { ms, action -> due += now + ms to action },
            changed = { note() }
        )

        private fun note() {
            said += "$now " + when (starter.ready) {
                null -> "starting"
                true -> "speaks with ${starter.engine!!.name}"
                false -> "off, ${starter.problem}"
            }
        }

        fun run(until: Long) {
            while (true) {
                val next = due.filter { it.first <= until }.minByOrNull { it.first } ?: break
                due.remove(next)
                now = next.first
                next.second()
            }
            now = until
        }
    }

    private val google = SpeechStarter.GOOGLE
    private val pico = "com.svox.pico"

    @Test fun aWorkingDefaultVoiceIsUsedAtOnce() {
        val u = Unit(listOf(pico, google), mapOf(null to (800L to null)))
        u.starter.start()
        u.run(60_000)
        assertEquals(listOf("0 starting", "800 speaks with null"), u.said)
        assertEquals(1, u.opened.size)
    }

    @Test fun aDefaultThatNeverAnswersIsReplacedByGoogleAfterFiveSeconds() {
        val u = Unit(listOf(pico, google), mapOf(google to (1_500L to null)))
        u.starter.start()
        u.run(60_000)
        assertEquals(listOf("0 starting", "6500 speaks with $google"), u.said)
        assertEquals(listOf(null, google), u.opened.map { it.name })
        assertEquals("the silent one is let go", listOf(true, false), u.opened.map { it.closed })
    }

    @Test fun anEngineThatIsNotTheDefaultIsFoundRightAway() {
        // Installed by hand: Android has no default and says so at once.
        val u = Unit(listOf("com.github.olga_yakovleva.rhvoice.android"), mapOf(null to (10L to "could not start"),
            "com.github.olga_yakovleva.rhvoice.android" to (700L to null)))
        u.starter.start()
        u.run(60_000)
        assertEquals("710 speaks with com.github.olga_yakovleva.rhvoice.android", u.said.last())
    }

    @Test fun whenNobodyAnswersItSaysSo() {
        val u = Unit(listOf(google), emptyMap())
        u.starter.start()
        u.run(9_999)
        assertNull(u.starter.ready)
        u.run(60_000)
        assertEquals("10000 off, default voice: no answer, $google: no answer", u.said.last())
        assertTrue("they may still answer", u.opened.none { it.closed })
    }

    @Test fun withoutAnyEngineItSaysThat() {
        val u = Unit(emptyList(), mapOf(null to (5L to "could not start")))
        u.starter.start()
        u.run(60_000)
        assertEquals(listOf("0 starting", "5 off, no speech engine is installed"), u.said)
    }

    @Test fun aLateAnswerStillTurnsSpeechOn() {
        for (late in listOf(7_000L, 45_000L)) {
            val u = Unit(listOf(google), mapOf(null to (late to null)))
            u.starter.start()
            u.run(60_000)
            assertEquals("$late speaks with null", u.said.last())
            assertEquals(listOf(false, true), u.opened.map { it.closed })
        }
    }

    @Test fun aVoiceWithoutItsDataIsPassedOver() {
        val u = Unit(listOf(google, pico), mapOf(null to (300L to "no English voice"), google to (300L to "no English voice"), pico to (300L to null)))
        u.starter.start()
        u.run(60_000)
        assertEquals("900 speaks with $pico", u.said.last())
    }

    @Test fun aSecondAnswerChangesNothing() {
        val u = Unit(listOf(google), mapOf(null to (5_500L to null), google to (600L to null)))
        u.starter.start()
        u.run(60_000)
        assertEquals(listOf("0 starting", "5500 speaks with null"), u.said)
    }

    @Test fun startingAgainForgetsTheFirstRound() {
        val answers = HashMap<String?, Pair<Long, String?>>()
        val u = Unit(listOf(google), answers)
        answers[null] = 20_000L to null
        u.starter.start()
        u.run(15_000)
        assertEquals(false, u.starter.ready)
        answers[null] = 400L to null
        u.starter.start()                                            // the next key-on, or Test voice
        assertEquals(listOf(true, true, false), u.opened.map { it.closed })
        u.run(60_000)
        assertEquals("15400 speaks with null", u.said.last())
        assertEquals("the first round's late answer was ignored", 1, u.said.count { it.contains("speaks") })
        u.starter.stop()
        assertTrue(u.opened.all { it.closed })
        assertNull(u.starter.engine)
    }
}
