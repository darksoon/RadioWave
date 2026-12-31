// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.AppSettings
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Applies the user-selected app language via [AppCompatDelegate.setApplicationLocales].
 *
 * On app start the language comes from [SettingsRepository.initialSnapshotBlocking]. That
 * blocks on the first DataStore read, but adds no wait of its own: the player controller is
 * injected into [RadioWaveApp] before this runs and has already read the same cached
 * snapshot. The legacy SharedPreferences are no source any more — the DataStore migration
 * deletes them, which up to Android 12 meant the system language at every cold start.
 *
 * After the application is up, MainActivity collects [SettingsRepository.appLanguage]
 * via a `LaunchedEffect` and calls [applyLanguage] on changes, so DataStore writes
 * from Settings are still honoured at runtime.
 */
@Singleton
class AppLanguageManager @Inject constructor(
    private val settingsRepository: SettingsRepository,
) {
    /** Read the persisted language synchronously and apply it. Safe to call from [Application.onCreate]. */
    fun applyPersistedLanguage() {
        val language = runCatching { settingsRepository.initialSnapshotBlocking().appLanguage }
            .getOrDefault(AppSettings.LANGUAGE_SYSTEM)
        applyLanguage(language)
    }

    companion object {
        /** Apply the given language token without touching persistent storage. */
        fun applyLanguage(language: String) {
            val locales = when (language) {
                AppSettings.LANGUAGE_DE -> LocaleListCompat.forLanguageTags("de")
                AppSettings.LANGUAGE_EN -> LocaleListCompat.forLanguageTags("en")
                else -> LocaleListCompat.getEmptyLocaleList()
            }
            AppCompatDelegate.setApplicationLocales(locales)
        }
    }
}
