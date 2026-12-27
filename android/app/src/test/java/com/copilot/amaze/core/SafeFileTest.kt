package com.copilot.amaze.core

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class SafeFileTest {
    @get:Rule val tmp = TemporaryFolder()
    private val f get() = File(tmp.root, "x.json")
    private val bak get() = File(tmp.root, "x.json.bak")
    private val damage = ArrayList<Pair<String, Boolean>>()

    private class PowerCut : RuntimeException()

    @Before fun listen() { SafeFile.onDamage = { name, recovered -> damage += name to recovered } }
    @After fun stop() { SafeFile.onDamage = { _, _ -> } }

    @Test fun aSaveKeepsThePreviousCopy() {
        assertNull(SafeFile.readText(f))
        assertTrue(SafeFile.writeText(f, "{\"v\":1}", SafeFile.JSON))
        assertTrue(SafeFile.writeText(f, "{\"v\":2}", SafeFile.JSON))
        assertEquals("{\"v\":2}", SafeFile.readText(f, SafeFile.JSON))
        assertEquals("{\"v\":1}", bak.readText())
        assertFalse(File(tmp.root, "x.json.tmp").exists())
        assertEquals(true, SafeFile.renamesForced)
        assertTrue(damage.isEmpty())
    }

    @Test fun aPowerCutAtAnyStepLeavesTheOldOrTheNewContent() {
        for (cut in SafeFile.Step.entries) {
            SafeFile.writeText(f, "{\"v\":\"old\"}", SafeFile.JSON)
            try {
                SafeFile.writeText(f, "{\"v\":\"new\"}", SafeFile.JSON) { if (it == cut) throw PowerCut() }
            } catch (_: PowerCut) {
            }
            // Data that was not forced yet is gone after a real cut.
            if (cut == SafeFile.Step.WRITTEN) File(tmp.root, "x.json.tmp").writeText("")
            val expected = if (cut == SafeFile.Step.RENAMED) "{\"v\":\"new\"}" else "{\"v\":\"old\"}"
            assertEquals("cut after $cut", expected, SafeFile.readText(f, SafeFile.JSON))
            // And the next save works as if nothing had happened.
            assertTrue(SafeFile.writeText(f, "{\"v\":\"next\"}", SafeFile.JSON))
            assertEquals("{\"v\":\"next\"}", SafeFile.readText(f, SafeFile.JSON))
        }
    }

    @Test fun anEmptyZeroFilledOrBrokenFileFallsBackToThePreviousCopy() {
        for (spoiled in listOf("", "\u0000\u0000\u0000\u0000", "{\"v\":")) {
            damage.clear()
            SafeFile.writeText(f, "{\"v\":1}", SafeFile.JSON)
            SafeFile.writeText(f, "{\"v\":2}", SafeFile.JSON)
            f.writeText(spoiled)
            assertEquals("{\"v\":1}", SafeFile.readText(f, SafeFile.JSON))
            assertEquals(listOf("x.json" to true), damage)
            // The good copy is not replaced by the damaged file.
            SafeFile.writeText(f, "{\"v\":3}", SafeFile.JSON)
            assertEquals("{\"v\":3}", SafeFile.readText(f, SafeFile.JSON))
            assertEquals("{\"v\":1}", bak.readText())
        }
    }

    @Test fun damageWithoutACopyKeepsTheReadableRows() {
        f.writeText("1,a\n2,b\n\u0000\u0000\u0000")          // left by a version that didn't force its saves
        assertEquals("1,a\n2,b\n", SafeFile.readText(f))
        assertEquals(listOf("x.json" to false), damage)
        assertNull(SafeFile.readText(f, SafeFile.JSON))
    }

    @Test fun clearedContentDoesNotComeBack() {
        SafeFile.writeText(f, "1,a\n")
        SafeFile.writeText(f, "")
        assertEquals("", SafeFile.readText(f)!!.trim())
        assertTrue(SafeFile.lines(f).isEmpty())
        assertTrue(damage.isEmpty())
    }

    @Test fun appendClosesATornLineFirst() {
        assertTrue(SafeFile.append(f, "one"))
        f.appendText("tw")                                   // a cut in the middle of a line
        assertTrue(SafeFile.append(f, "three"))
        assertEquals(listOf("one", "tw", "three"), SafeFile.lines(f))
        f.appendText("\u0000\u0000")                         // or the length grew but not the data
        assertTrue(SafeFile.append(f, "four"))
        assertEquals(listOf("one", "tw", "three", "four"), SafeFile.lines(f))
    }

    @Test fun anAppendedFileThatWasLostUsesItsPreviousCopy() {
        SafeFile.writeText(f, "one\n")
        SafeFile.writeText(f, "one\ntwo\n")
        f.writeText("")
        assertEquals(listOf("one"), SafeFile.lines(f))
        assertEquals(listOf("x.json" to true), damage)
    }

    @Test fun aRefusedSaveKeepsTheOldContent() {
        SafeFile.writeText(f, "1\n")
        File(tmp.root, "x.json.tmp").mkdir()                 // the temporary file cannot be made
        assertFalse(SafeFile.writeText(f, "2\n"))
        assertEquals("1\n", SafeFile.readText(f))
    }

    @Test fun diskSettingsForTheReport() {
        val mounts = """
            /dev/block/dm-0 / ext4 ro,seclabel,relatime 0 0
            /dev/block/by-name/UDISK /data ext4 rw,seclabel,nosuid,nodev,noatime,noauto_da_alloc,data=ordered 0 0
            tmpfs /data_mirror tmpfs rw 0 0
        """.trimIndent()
        val d = MountInfo.describe(mounts, "/data/user/0/com.copilot.amaze/files")!!
        assertTrue(d, d.startsWith("/data is ext4 (rw,seclabel"))
        assertTrue(d, d.endsWith("unforced saves can come back empty"))
        assertEquals("/ is ext4 (ro,seclabel,relatime)", MountInfo.describe(mounts, "/system/x"))
        assertNull(MountInfo.describe("", "/data"))
    }
}
