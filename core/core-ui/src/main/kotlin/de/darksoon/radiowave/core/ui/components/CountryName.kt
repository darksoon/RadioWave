// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import de.darksoon.radiowave.core.model.localizedCountryName

/** [localizedCountryName] in the app language. */
@Composable
fun rememberCountryName(code: String?, fallback: String? = null): String? {
    val locale = LocalConfiguration.current.locales[0]
    return remember(code, fallback, locale) { localizedCountryName(code, fallback, locale) }
}
