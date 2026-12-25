// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import org.junit.Assert.assertEquals
import org.junit.Test

class NameHighlightTest {

    private fun marked(query: String, name: String) = highlightRanges(query, name).map { name.substring(it) }

    @Test fun `marks the matching part as written in the name`() {
        assertEquals(listOf("Hardb"), marked("hardb", "Hardbase.FM"))
        assertEquals(listOf("HardBase"), marked("hard base", "HardBase.FM"))
        assertEquals(listOf("HardBase.FM"), marked("hardbasefm", "HardBase.FM"))
        assertEquals(listOf("Österreich"), marked("osterreich", "Radio Österreich"))
        assertEquals(listOf("Österreich"), marked("oesterreich", "Radio Österreich"))
        assertEquals(listOf("1LIVE"), marked("eins live", "1LIVE Chillout"))
        assertEquals(listOf("Antenne", "Bayern"), marked("bayern antenne", "Antenne Bayern"))
    }

    @Test fun `prefers the beginning of a word and marks nothing for a typo`() {
        assertEquals(listOf(IntRange(9, 12)), highlightRanges("rock", "Hardrock Rock FM"))
        assertEquals(emptyList<IntRange>(), highlightRanges("harbase", "HardBase.FM"))
        assertEquals(emptyList<IntRange>(), highlightRanges("", "HardBase.FM"))
    }
}
