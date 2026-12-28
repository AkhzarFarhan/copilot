package com.copilot.amaze.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/** The shipped fonts have every character the app writes, so no head unit has to borrow one from elsewhere. */
class FontTest {
    private val root = listOf(File("."), File("app")).first { File(it, "src/main/assets/fonts").isDirectory }
    private val fonts = File(root, "src/main/assets/fonts")

    /** Characters and advance widths of a TrueType file (cmap format 4 or 12). */
    private class Ttf(f: File) {
        private val b: ByteBuffer = ByteBuffer.wrap(f.readBytes())
        private val tables = (0 until b.getShort(4)).associate { i ->
            val o = 12 + i * 16
            String(ByteArray(4) { b.get(o + it) }) to b.getInt(o + 8)
        }
        val glyphs = HashMap<Int, Int>()

        init {
            val cmap = tables.getValue("cmap")
            for (i in 0 until u16(cmap + 2)) {
                val t = cmap + b.getInt(cmap + 4 + i * 8 + 4)
                when (u16(t)) {
                    4 -> format4(t)
                    12 -> repeat(b.getInt(t + 12)) { g ->
                        val o = t + 16 + g * 12
                        for (c in b.getInt(o)..b.getInt(o + 4)) glyphs[c] = b.getInt(o + 8) + c - b.getInt(o)
                    }
                }
            }
        }

        private fun u16(o: Int) = b.getShort(o).toInt() and 0xFFFF

        private fun format4(t: Int) {
            val n = u16(t + 6) / 2
            for (s in 0 until n) {
                val end = u16(t + 14 + s * 2)
                val start = u16(t + 16 + n * 2 + s * 2)
                val delta = u16(t + 16 + n * 4 + s * 2)
                val at = t + 16 + n * 6 + s * 2
                val range = u16(at)
                for (c in start..end) {
                    if (c == 0xFFFF) continue
                    val g = if (range == 0) (c + delta) and 0xFFFF else u16(at + range + (c - start) * 2).let { if (it == 0) 0 else (it + delta) and 0xFFFF }
                    if (g != 0) glyphs[c] = g
                }
            }
        }

        fun width(c: Char): Int {
            val metrics = u16(tables.getValue("hhea") + 34)
            return u16(tables.getValue("hmtx") + minOf(glyphs.getValue(c.code), metrics - 1) * 4)
        }
    }

    /** Text in quotes, without the ${'$'}{code} parts and escapes. */
    private fun literals(f: File): List<Pair<Int, String>> = f.readLines().flatMapIndexed { n, line ->
        val code = line.trimStart()
        if (code.startsWith("*") || code.startsWith("//") || code.startsWith("/*")) emptyList()
        else Regex("\"((?:[^\"\\\\]|\\\\.)*)\"").findAll(line).map { n + 1 to it.groupValues[1] }.toList()
    }

    @Test
    fun everyCharacterOnTheScreenIsInTheTextFont() {
        val have = Ttf(File(fonts, "jakarta-regular.ttf")).glyphs
        assertTrue(have.size > 200)
        val missing = ArrayList<String>()
        for (dir in listOf("ui", "overlay", "core", "engine", "carlink", "link", "update")) {
            File(root, "src/main/java/com/copilot/amaze/$dir").walk().filter { it.extension == "kt" }.forEach { f ->
                for ((line, text) in literals(f)) for (c in text) {
                    // Kit.marked draws these two as icons
                    if (c.code > 126 && c !in "✓✗" && c.code !in have) missing += "${f.name}:$line '$c'"
                }
            }
        }
        assertTrue(missing.joinToString("\n"), missing.isEmpty())
    }

    @Test
    fun faultCodeTextsAreInTheTextFont() {
        val have = Ttf(File(fonts, "jakarta-regular.ttf")).glyphs
        val text = File(root, "src/main/assets/dtc_en.json").readText()
        assertEquals("", text.filter { it.code > 126 && it.code !in have }.toSet().joinToString(""))
    }

    @Test
    fun allWeightsHaveTheSameCharacters() {
        val sets = listOf("regular", "medium", "bold").map { Ttf(File(fonts, "jakarta-$it.ttf")).glyphs.keys }
        assertEquals(sets[0], sets[1])
        assertEquals(sets[0], sets[2])
    }

    @Test
    fun cockpitAndDiagnosticsDigitsAllHaveOneWidth() {
        for (name in listOf("b612-bold", "jetbrainsmono-regular", "jetbrainsmono-bold")) {
            val f = Ttf(File(fonts, "$name.ttf"))
            assertEquals(name, 1, "0123456789".map { f.width(it) }.toSet().size)
        }
    }

    @Test
    fun theNumberFontHasWhatNumbersNeed() {
        val f = Ttf(File(fonts, "b612-bold.ttf")).glyphs
        for (c in "0123456789.,:-+−–°₹%") assertTrue("B612 lacks '$c'", c.code in f)
    }
}
