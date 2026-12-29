// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import de.darksoon.radiowave.auto.AlarmRinging
import de.darksoon.radiowave.core.data.update.WhatsNew
import de.darksoon.radiowave.feature.settings.WhatsNewDialog
import de.darksoon.radiowave.feature.settings.hasWhatsNewSince

/**
 * Shows "What's new" once after an update. Waits while [allowed] is false (introduction,
 * player, another page), the radio alarm rings or another start dialog is pending; if one of
 * those comes up later, this dialog makes room and returns afterwards.
 */
@Composable
internal fun WhatsNewHost(whatsNew: WhatsNew, allowed: Boolean) {
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // Until the first answer another dialog counts as pending.
    val otherDialog by whatsNew.otherDialogPending.collectAsStateWithLifecycle(initialValue = true)
    val alarm by AlarmRinging.state.collectAsStateWithLifecycle()
    val updatedFrom by whatsNew.updatedFrom.collectAsStateWithLifecycle(initialValue = null)
    val due by whatsNew.due.collectAsStateWithLifecycle(initialValue = false)
    var open by rememberSaveable { mutableStateOf(false) }

    val free = allowed && !otherDialog && alarm == null
    val visible = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(due, free, visible, updatedFrom) {
        if (!due || !free || !visible || updatedFrom == null) return@LaunchedEffect
        // An update without points of its own shows nothing.
        open = hasWhatsNewSince(updatedFrom)
        whatsNew.markShown()
    }
    if (open && free) {
        WhatsNewDialog(updatedFrom = updatedFrom, onDismiss = { open = false })
    }
}
