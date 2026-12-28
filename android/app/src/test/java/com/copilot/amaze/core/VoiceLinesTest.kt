package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Every fixed sentence, wherever it is written, has a sound file of its own. */
class VoiceLinesTest {
    private val assets = File("src/main/assets/voice")
    private val firmware = File("../../copilot/src/main.cpp").readText()
    private val engine = File("src/main/java/com/copilot/amaze/engine/Engine.kt").readText()

    /** The string literals in the `emitEvent("ID", …)` calls that look like a sentence for the driver. */
    private fun firmwareSentences(): Set<String> {
        val out = LinkedHashSet<String>()
        for (call in Regex("""\bemitEvent\(\s*"([A-Z_0-9]+)"([^;]*);""").findAll(firmware)) {
            Regex(""""((?:[^"\\]|\\.)*)"""").findAll(call.groupValues[2]).map { it.groupValues[1] }
                .filter { it.length > 8 && it.first().isUpperCase() && ' ' in it }.forEach { out += it }
        }
        return out
    }

    @Test fun eachSentenceOfTheFirmwareHasItsLine() {
        val found = firmwareSentences()
        assertTrue("the test still finds the firmware's sentences: $found", found.size >= 15)
        for (s in found) assertNotNull("no sound file for “$s”", VoiceLines.keyOf(s))
    }

    @Test fun noLineIsForASentenceThatNobodySays() {
        val road = setOf("Speed breaker ahead", "Pothole ahead", "Scraper ahead, crawl")
        for (l in VoiceLines.ALL) {
            if (l.key == VoiceLines.TEST) continue
            if (l.text in road) assertTrue(l.text, "\"${l.text}\"" in engine)
            else if (l.event == "LUG_DOWNSHIFT") assertTrue(l.text, l.text.substringAfterLast(' ') in firmware)
            else assertTrue("the firmware doesn't say “${l.text}”", l.text in firmware)
            assertTrue(l.event, "\"${l.event}\"" in firmware || "\"${l.event}\"" in engine)
        }
    }

    @Test fun twentyFourSentencesPlusTheSpareAndTheTest() {
        assertEquals(24 + 2, VoiceLines.ALL.size)
        assertEquals(VoiceLines.ALL.size, VoiceLines.ALL.map { it.key }.toSet().size)
        assertEquals(VoiceLines.ALL.size, VoiceLines.ALL.map { it.text }.toSet().size)
    }

    @Test fun everyLineHasItsOwnSoundAndNoSoundIsLeftOver() {
        val files = assets.listFiles { f -> f.extension == "ogg" }!!.associateBy { it.nameWithoutExtension }
        assertEquals(VoiceLines.ALL.map { it.key }.toSet(), files.keys)
        for (f in files.values) assertEquals("${f.name} is an Ogg file", "OggS", String(f.readBytes(), 0, 4, Charsets.US_ASCII))
        assertEquals("no two sentences share a sound", files.size, files.values.map { it.readBytes().contentHashCode() }.toSet().size)
        assertTrue("the voice's licence is in the app", File(assets, "LICENSE.txt").readText().contains("Apache License 2.0"))
    }

    @Test fun wordsThatChangeNeedTextToSpeech() {
        assertNull(VoiceLines.keyOf("New engine code P0302, cylinder 2 misfire."))
        assertNull(VoiceLines.keyOf("Last drive: 12.4 kilometres."))
        assertNull(VoiceLines.keyOf(null))
        assertEquals("rolling_back", VoiceLines.keyOf("Rolling back!"))
    }

    @Test fun pickedFilesAreKnownByName() {
        assertEquals("speed_breaker_ahead", VoiceLines.keyOfFile("speed_breaker_ahead.mp3"))
        assertEquals("speed_breaker_ahead", VoiceLines.keyOfFile("Speed Breaker Ahead (1).wav"))
        assertEquals("brakes_getting_hot", VoiceLines.keyOfFile("Brakes getting hot. Use a lower gear..mp3"))
        assertNull(VoiceLines.keyOfFile("my song.mp3"))
        assertNull(VoiceLines.keyOfFile(""))
    }
}
