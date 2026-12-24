// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.locale

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SUNDAY
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WeekStartTest {

    private fun first(app: String, system: String) =
        WeekStart.firstDay(Locale.forLanguageTag(app), Locale.forLanguageTag(system))

    @Test fun `German always starts on Monday, whatever the phone speaks`() {
        listOf("de-DE", "de-AT", "de-CH", "en-US", "en-GB", "de").forEach {
            assertEquals(it, MONDAY, first(app = "de", system = it))
        }
    }

    @Test fun `a language without region follows the region of the phone`() {
        assertEquals(MONDAY, first(app = "en", system = "de-DE"))
        assertEquals(MONDAY, first(app = "en", system = "en-GB"))
        assertEquals(SUNDAY, first(app = "en", system = "en-US"))
    }

    @Test fun `a region of its own wins`() {
        assertEquals(MONDAY, first(app = "en-GB", system = "en-US"))
        assertEquals(SUNDAY, first(app = "en-US", system = "de-DE"))
    }

    @Test
    @Config(sdk = [32, 34], qualifiers = "en-rUS")
    fun `on a US phone with the app in German`() {
        val days = WeekStart.weekDays(ApplicationProvider.getApplicationContext(), Locale.GERMAN)
        assertEquals(MONDAY, days.first())
        assertEquals(SUNDAY, days.last())
        assertEquals(7, days.distinct().size)
    }
}
