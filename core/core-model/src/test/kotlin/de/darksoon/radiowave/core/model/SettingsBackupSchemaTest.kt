// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsBackupSchemaTest {

    private fun read(json: String, rules: Map<String, SettingsBackupSchema.Rule> = SettingsBackupSchema.settings) =
        SettingsBackupSchema.read(Json.parseToJsonElement(json).jsonObject, rules)

    @Test fun `every setting is either in the backup or left out on purpose`() {
        val keys = AppSettings::class.java.declaredFields
            .filter { it.name.startsWith("KEY_") }
            .map { it.get(null) as String }
        assertTrue(keys.size > 50)
        val known = SettingsBackupSchema.settings.keys + SettingsBackupSchema.alarm.keys + SettingsBackupSchema.notInBackup
        assertEquals("Add these to SettingsBackupSchema", emptyList<String>(), keys.filterNot { it in known })
    }

    @Test fun `only known keys with offered values are taken`() {
        assertEquals(
            mapOf("theme_mode" to "dark", "dynamic_colors" to true, "station_mirror_interval_hours" to 24),
            read(
                """{"theme_mode":"dark","dynamic_colors":true,"station_mirror_interval_hours":24,
                   "app_language":"xx","buffer_profile":7,"allow_mobile_data":"true","eq_preset":null,
                   "rewind_window_minutes":15.5,"music_app":{"a":1},"last_station_stream_url":"https://evil.example",
                   "listening_stats_enabled":true,"unknown":1}""",
            ),
        )
        assertEquals(mapOf("home_genres" to "rock,jazz"), read("""{"home_genres":"rock,polka,jazz,rock"}"""))
        assertTrue(read("""{"home_genres":"polka","home_start_genre":"polka"}""").isEmpty())
    }

    @Test fun `alarm values stay within what the alarm can do`() {
        val alarm = SettingsBackupSchema.alarm
        assertEquals(
            mapOf("alarm_hour" to 6, "alarm_days" to 127, "alarm_volume_percent" to 40),
            read(
                """{"alarm_hour":6,"alarm_minute":60,"alarm_days":127,"alarm_volume_percent":40,
                   "alarm_snooze_minutes":-9,"alarm_station_uuid":"a\u0000b"}""",
                alarm,
            ),
        )
        assertTrue(read("""{"alarm_days":128,"alarm_hour":99999999999,"alarm_volume_percent":0}""", alarm).isEmpty())
    }

    @Test fun `what is written can be read again`() {
        val stored = mapOf<String, Any>("theme_mode" to "light", "dynamic_colors" to false, "last_view_route" to "x", "eq_preset" to "old")
        val json = SettingsBackupSchema.write(stored, SettingsBackupSchema.settings)
        assertEquals(mapOf("theme_mode" to "light", "dynamic_colors" to false), SettingsBackupSchema.read(json, SettingsBackupSchema.settings))
    }
}
