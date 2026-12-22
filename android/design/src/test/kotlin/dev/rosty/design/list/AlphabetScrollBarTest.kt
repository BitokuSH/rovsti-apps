/*
 * Convx Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 *
 * Ported from Convx (https://github.com/cosmictaserdev-creator/Convx), GPL-3.0, app/src/test/kotlin/com/convx/music/ui/component/AlphabetScrollBarTest.kt
 * Changes for Rosty: package; section keys are `Char`.
 */

package dev.rosty.design.list

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlphabetScrollBarTest {
    private val ascending = listOf("Abba", "Beck", "Cake", "Zappa")
    private val descending = ascending.reversed()

    @Test
    fun `section keys bucket digits letters and everything else`() {
        assertEquals('0', alphabetSectionKey("2Pac"))
        assertEquals('A', alphabetSectionKey("Abba"))
        assertEquals('A', alphabetSectionKey("  abba"))
        assertEquals('#', alphabetSectionKey("Ólafur"))
        assertEquals('#', alphabetSectionKey(""))
    }

    @Test
    fun `index map points at the first item of each section`() {
        val map = buildAlphabetSectionIndex(ascending) { it }
        assertEquals(mapOf('A' to 0, 'B' to 1, 'C' to 2, 'Z' to 3), map)
    }

    @Test
    fun `empty section falls forward to the next populated one`() {
        val map = buildAlphabetSectionIndex(ascending) { it }
        // No "D" in the library, so "D" lands on the next section that exists: Z.
        assertEquals(3, findAlphabetTargetIndex('D', map))
    }

    @Test
    fun `section past the end falls back to the last populated section`() {
        val map = buildAlphabetSectionIndex(listOf("Abba", "Beck")) { it }
        // Scrubbing to the bottom of the rail must reach the bottom of the list, not 0.
        assertEquals(1, findAlphabetTargetIndex('#', map))
    }

    @Test
    fun `descending sort is detected from the index map`() {
        assertFalse(sectionIndexIsDescending(buildAlphabetSectionIndex(ascending) { it }))
        assertTrue(sectionIndexIsDescending(buildAlphabetSectionIndex(descending) { it }))
    }

    @Test
    fun `a single populated section is not descending`() {
        val map = buildAlphabetSectionIndex(listOf("Abba", "Air")) { it }
        assertFalse(sectionIndexIsDescending(map))
    }

    @Test
    fun `proportional stops span the whole list and stay in range`() {
        val stops = buildProportionalSectionIndex(itemCount = 100, stops = 27)
        assertEquals(27, stops.size)
        val keys = stops.keys.sorted()
        assertEquals(0, stops.getValue(keys.first()))
        assertEquals(99, stops.getValue(keys.last()))
        assertTrue(stops.values.all { it in 0..99 })
        // Monotonic: dragging down the rail never scrolls the list back up.
        val ordered = keys.map { stops.getValue(it) }
        assertEquals(ordered.sorted(), ordered)
    }

    @Test
    fun `proportional stops survive lists shorter than the stop count`() {
        val stops = buildProportionalSectionIndex(itemCount = 3, stops = 27)
        val keys = stops.keys.sorted()
        assertTrue(stops.values.all { it in 0..2 })
        assertEquals(0, stops.getValue(keys.first()))
        assertEquals(2, stops.getValue(keys.last()))
    }

    @Test
    fun `an empty list produces no stops`() {
        assertTrue(buildProportionalSectionIndex(itemCount = 0, stops = 27).isEmpty())
    }

    @Test
    fun `the letter under the finger swells most and far letters not at all`() {
        assertEquals(1f, letterSwell(0f), 0f)
        assertEquals(letterSwell(1f), letterSwell(-1f), 0f)
        assertTrue(letterSwell(1f) > letterSwell(2f))
        assertEquals(0f, letterSwell(6f), 0.001f)
    }

    @Test
    fun `the drop stretches with its speed up to a limit`() {
        assertEquals(0f, dropStretch(0f), 0f)
        assertEquals(dropStretch(600f), dropStretch(-600f), 0f)
        assertTrue(dropStretch(1200f) > dropStretch(600f))
        assertEquals(dropStretch(5_000f), dropStretch(50_000f), 0f)
    }
}
