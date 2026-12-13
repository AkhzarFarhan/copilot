package com.copilot.amaze

import com.copilot.amaze.link.LineSplitter
import org.junit.Assert.assertEquals
import org.junit.Test

class LineSplitterTest {
    @Test
    fun splitsAcrossChunksAndStripsCr() {
        val lines = mutableListOf<String>()
        val splitter = LineSplitter { b, o, l -> lines += String(b, o, l, Charsets.UTF_8) }
        splitter.feed("{\"k\":\"T\",\r".toByteArray())
        splitter.feed("\n{\"k\":\"E\"}\nHEL".toByteArray())
        splitter.feed("LO\n".toByteArray())
        assertEquals(listOf("{\"k\":\"T\",", "{\"k\":\"E\"}", "HELLO"), lines)
    }

    @Test
    fun oversizeLineIsDroppedAndCounted() {
        val lines = mutableListOf<String>()
        val splitter = LineSplitter { b, o, l -> lines += String(b, o, l, Charsets.UTF_8) }
        splitter.feed(ByteArray(1100) { 'x'.code.toByte() })
        splitter.feed("\nOK\n".toByteArray())
        assertEquals(listOf("OK"), lines)
        assertEquals(1L, splitter.oversizeLines)
    }
}
