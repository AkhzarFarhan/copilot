package com.copilot.amaze.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KeypadEntryTest {
    private fun typed(initial: Double?, vararg keys: String) = KeypadEntry(initial).apply { keys.forEach { press(it) } }

    @Test fun theFirstDigitReplacesThePreFilledValue() {
        assertEquals("105", KeypadEntry(105.0).text)
        assertEquals("1", typed(105.0, "1").text)
        assertEquals("102.5", typed(105.0, "1", "0", "2", ".", "5").text)
        assertEquals(102.5, typed(105.0, "1", "0", "2", ".", "5").value!!, 0.0)
    }

    @Test fun aPointAlsoStartsANewNumber() {
        assertEquals("0.9", typed(1.05, ".", "9").text)
        assertEquals("0.9", typed(null, ".", ".", "9").text)
    }

    @Test fun backspaceEditsThePreFilledValue() {
        assertEquals("104", typed(105.0, KeypadEntry.BACKSPACE, "4").text)
        assertEquals("10", typed(105.0, KeypadEntry.BACKSPACE).text)
    }

    @Test fun okWithoutTypingKeepsThePreFilledValue() {
        val e = KeypadEntry(105.25)
        assertTrue(e.fresh)
        assertEquals(105.25, e.value!!, 0.0)
        e.press("")                       // the blank key of a whole-number keypad
        assertTrue(e.fresh)
        e.press("7")
        assertFalse(e.fresh)
    }

    @Test fun anEmptyFieldTypesAsBefore() {
        assertNull(KeypadEntry(null).value)
        assertEquals("35.5", typed(null, "3", "5", ".", ".", "5").text)
        assertEquals("", typed(null, "3", KeypadEntry.BACKSPACE, KeypadEntry.BACKSPACE).text)
        assertEquals("123456789", typed(null, "1", "2", "3", "4", "5", "6", "7", "8", "9", "1").text)
    }
}
