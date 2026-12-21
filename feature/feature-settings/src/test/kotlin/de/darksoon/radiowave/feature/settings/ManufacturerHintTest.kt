// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ManufacturerHintTest {
    @Test
    fun `xiaomi brands share one guide`() {
        listOf("Xiaomi", "Redmi", "POCO", " xiaomi ").forEach {
            assertEquals("xiaomi", ManufacturerHint.slugFor(it))
        }
    }

    @Test
    fun `huawei and honor share one guide`() {
        assertEquals("huawei", ManufacturerHint.slugFor("HUAWEI"))
        assertEquals("huawei", ManufacturerHint.slugFor("HONOR"))
    }

    @Test
    fun `samsung and oneplus have their own guide`() {
        assertEquals("samsung", ManufacturerHint.slugFor("samsung"))
        assertEquals("oneplus", ManufacturerHint.slugFor("OnePlus"))
    }

    @Test
    fun `other manufacturers get no hint`() {
        assertNull(ManufacturerHint.slugFor("Google"))
        assertNull(ManufacturerHint.slugFor(""))
        assertNull(ManufacturerHint.slugFor(null))
    }

    @Test
    fun `guide url points to dontkillmyapp`() {
        assertEquals("https://dontkillmyapp.com/samsung", ManufacturerHint.urlFor("samsung"))
    }
}
