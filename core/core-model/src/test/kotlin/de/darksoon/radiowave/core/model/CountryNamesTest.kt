// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CountryNamesTest {
    @Test
    fun `the code gives the name in the app language`() {
        assertEquals("Deutschland", CountryNames.display("DE", "Germany", Locale.GERMAN))
        assertEquals("Germany", CountryNames.display(" de ", "Germany", Locale.ENGLISH))
        assertEquals("Österreich", CountryNames.display("AT", null, Locale.GERMAN))
    }

    @Test
    fun `without a usable code the name of the directory stays`() {
        assertEquals("Atlantis", CountryNames.display(null, " Atlantis ", Locale.GERMAN))
        assertEquals("Atlantis", CountryNames.display("Germany", "Atlantis", Locale.GERMAN))
        assertNull(CountryNames.display("", " ", Locale.GERMAN))
    }
}
