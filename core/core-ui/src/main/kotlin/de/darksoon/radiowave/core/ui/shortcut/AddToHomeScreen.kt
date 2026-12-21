// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.shortcut

import android.widget.Toast
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.ui.R
import kotlinx.coroutines.launch

/**
 * "Add to home screen" for a station menu: null when the launcher can't pin shortcuts
 * (then the menu entry is hidden). The launcher shows its own confirmation dialog.
 */
@Composable
fun rememberAddToHomeScreen(): ((Station) -> Unit)? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val supported = remember(context) { StationShortcuts.isPinSupported(context) }
    if (!supported) return null
    return remember(context, scope) {
        { station: Station ->
            scope.launch {
                if (!StationShortcuts.requestPin(context, station)) {
                    Toast.makeText(context, R.string.core_ui_shortcut_failed, Toast.LENGTH_SHORT).show()
                }
            }
            Unit
        }
    }
}
