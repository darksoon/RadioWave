// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.locale

import android.app.LocaleManager
import android.content.Context
import android.content.res.Resources
import android.icu.util.ULocale
import android.os.Build
import java.time.DayOfWeek
import java.time.temporal.WeekFields
import java.util.Locale

/**
 * First day of the week. It depends on the region, but the app language chosen in the settings
 * ("de", "en") names none, and Java then starts every week on Sunday.
 */
object WeekStart {

    /** The seven days in the order shown to a user of [appLocale]. */
    fun weekDays(context: Context, appLocale: Locale): List<DayOfWeek> {
        val first = firstDay(context, appLocale)
        return List(DayOfWeek.entries.size) { first.plus(it.toLong()) }
    }

    fun firstDay(context: Context, appLocale: Locale): DayOfWeek = firstDay(appLocale, systemLocale(context))

    /**
     * Without a region in [appLocale] the one of [systemLocale] counts, if the language is used
     * there (English on a German phone: Monday). Otherwise the main region of the language does
     * (German on a US phone: Monday).
     */
    internal fun firstDay(appLocale: Locale, systemLocale: Locale): DayOfWeek {
        val region = appLocale.country.ifEmpty {
            systemLocale.country.takeIf { it.isNotEmpty() && isUsedIn(appLocale.language, it) }
                ?: ULocale.addLikelySubtags(ULocale.forLocale(appLocale)).country
        }
        val locale = if (region == appLocale.country) appLocale else Locale.Builder().setLocale(appLocale).setRegion(region).build()
        return WeekFields.of(locale).firstDayOfWeek
    }

    private fun isUsedIn(language: String, region: String): Boolean =
        Locale.getAvailableLocales().any { it.language == language && it.country == region }

    /** The phone's language, not the one chosen for this app. */
    private fun systemLocale(context: Context): Locale {
        val locales = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.getSystemService(LocaleManager::class.java)?.systemLocales
        } else {
            Resources.getSystem().configuration.locales
        }
        return locales?.takeIf { !it.isEmpty }?.get(0) ?: Locale.getDefault()
    }
}
