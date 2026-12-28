package com.copilot.amaze.ui

import com.copilot.amaze.ui.widgets.Chip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** The colours stay readable: WCAG contrast of every text/background pair the app draws. */
class PaletteTest {
    private val palettes = listOf(Theme.DAY, Theme.SLATE, Theme.AMBER)

    private fun lum(c: Int): Double {
        fun ch(shift: Int): Double {
            val v = ((c shr shift) and 0xFF) / 255.0
            return if (v <= 0.03928) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * ch(16) + 0.7152 * ch(8) + 0.0722 * ch(0)
    }

    private fun contrast(a: Int, b: Int): Double {
        val x = lum(a)
        val y = lum(b)
        return (max(x, y) + 0.05) / (min(x, y) + 0.05)
    }

    private val bad = ArrayList<String>()

    private fun check(p: Palette, what: String, fg: Int, bg: Int, least: Double = 4.5) {
        val c = contrast(fg, bg)
        if (c < least) bad += "${p.name}: $what %.2f < $least".format(c)
    }

    @Test
    fun everyTextIsReadable() {
        for (p in palettes) {
            for ((on, back) in listOf("surface" to p.surface, "background" to p.bg, "pill" to p.pillBg)) {
                check(p, "ink on $on", p.ink, back)
                check(p, "ink2 on $on", p.ink2, back)
                check(p, "ink3 on $on", p.ink3, back)
                check(p, "accent on $on", p.accent, back)
                for (t in Tone.values()) check(p, "$t text on $on", p.text(t), back)
            }
            check(p, "ink on sunken", p.ink, p.surfaceSunken)
            check(p, "ink2 on sunken", p.ink2, p.surfaceSunken)
            check(p, "accent on its tint", p.accent, p.accentTint)
            check(p, "ink on accent tint", p.ink, p.accentTint)
            check(p, "text on accent", p.onAccent, p.accent)
            check(p, "text on pressed accent", p.onAccent, p.accentPressed)
            check(p, "text on critical", p.onCrit, p.crit)
            check(p, "message on ink", p.bg, p.ink)
            check(p, "snackbar", p.surface, p.ink)
            check(p, "banner text on info tint", p.ink, p.infoTint)
            check(p, "banner close on info tint", p.ink2, p.infoTint)
            // Grade badge of the report card
            for (t in listOf(Tone.GOOD, Tone.WARN)) check(p, "badge $t", p.onAccent, p.mark(t))
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    @Test
    fun warningCardsAndChipsAreReadable() {
        for (p in palettes) {
            for ((name, l) in listOf("warn card" to p.warnCard, "critical card" to p.critCard, "quiet chip" to p.quietChip, "good chip" to p.goodChip, "info chip" to p.infoChip)) {
                check(p, "$name ink", l.ink, l.fill)
                check(p, "$name ink2", l.ink2, l.fill)
            }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** Bars and marks are shapes, not text: 3 : 1 is the limit for those. */
    @Test
    fun barsStandOutFromTheCard() {
        for (p in palettes) {
            for (t in Tone.values()) check(p, "$t bar on surface", p.mark(t), p.surface, 3.0)
            check(p, "warn card bar", p.warnCard.bar, p.warnCard.fill, 3.0)
            check(p, "critical card bar", p.critCard.bar, p.critCard.fill, 3.0)
            // "Unknown" is quiet on purpose, but still visible
            check(p, "unknown value", p.stale, p.surface, 2.7)
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
    }

    /** A warning is never only another colour: the card itself changes and an icon appears. */
    @Test
    fun warningsDoNotRelyOnColour() {
        for (p in palettes) {
            for (t in listOf(Tone.WARN, Tone.CRIT)) {
                val card = p.look(t)
                val plain = p.look(Tone.NONE)
                assertTrue("${p.name} $t has no frame", max(contrast(card.border, p.bg), contrast(card.fill, p.bg)) >= 3.0)
                assertTrue("${p.name} $t looks like a plain card", card.fill != plain.fill && card.ink != plain.ink)
            }
        }
        assertEquals(Icon.ALERT, Chip.icon(Chip.Kind.WARN))
        assertEquals(Icon.ALERT, Chip.icon(Chip.Kind.CRIT))
        for (k in listOf(Chip.Kind.NEUTRAL, Chip.Kind.GOOD, Chip.Kind.INFO)) assertNull(Chip.icon(k))
        for (k in Chip.Kind.values()) assertNotNull(Chip.look(k))
    }

    /** At night nothing on the screen is brighter than the numbers themselves. */
    @Test
    fun nightBackgroundsAreDark() {
        for (p in palettes.filter { it.night }) {
            for (c in listOf(p.bg, p.surface, p.surfaceSunken, p.accentTint, p.goodTint, p.infoTint, p.track)) {
                assertTrue("${p.name} has a bright area", lum(c) < 0.05)
            }
        }
    }
}
