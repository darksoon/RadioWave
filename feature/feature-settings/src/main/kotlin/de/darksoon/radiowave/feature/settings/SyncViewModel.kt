// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.backup.sync.SyncManager
import de.darksoon.radiowave.core.backup.sync.SyncResult
import de.darksoon.radiowave.core.backup.sync.SyncScheduler
import de.darksoon.radiowave.core.backup.sync.SyncStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import javax.inject.Inject

internal sealed interface SyncDialog {
    /** Explains the sync and offers a new one or joining. */
    data object Start : SyncDialog
    data class EnterCode(val wrong: SyncResult? = null) : SyncDialog
    data object Working : SyncDialog

    /** The code for another device; [isNew] right after switching on. */
    class ShowCode(val code: String, val isNew: Boolean) : SyncDialog
    data object Manage : SyncDialog
    data object ConfirmDelete : SyncDialog
    data class Failed(val result: SyncResult) : SyncDialog
    data object DeleteFailed : SyncDialog
    data object Joined : SyncDialog
}

@HiltViewModel
class SyncViewModel @Inject constructor(
    private val manager: SyncManager,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    val status: StateFlow<SyncStatus> = manager.status

    private val mutableDialog = MutableStateFlow<SyncDialog?>(null)
    internal val dialog: StateFlow<SyncDialog?> = mutableDialog.asStateFlow()

    init {
        viewModelScope.launch { if (status.value == SyncStatus.Unknown) runCatching { manager.loadStatus() } }
    }

    internal fun show(dialog: SyncDialog?) {
        mutableDialog.value = dialog
    }

    fun open() = show(if (status.value is SyncStatus.On) SyncDialog.Manage else SyncDialog.Start)

    fun create() = work {
        val result = manager.create()
        SyncScheduler.update(context)
        val code = manager.pairingCode()
        if (result == SyncResult.OK && code != null) SyncDialog.ShowCode(code, isNew = true) else SyncDialog.Failed(result)
    }

    fun join(code: String) = work {
        val result = manager.join(code)
        SyncScheduler.update(context)
        when (result) {
            SyncResult.OK -> SyncDialog.Joined
            SyncResult.UNKNOWN_CODE -> SyncDialog.EnterCode(result)
            else -> SyncDialog.Failed(result)
        }
    }

    fun showCode() = work { manager.pairingCode()?.let { SyncDialog.ShowCode(it, isNew = false) } }

    fun syncNow() = work {
        when (val result = manager.sync()) {
            SyncResult.OK -> SyncDialog.Manage
            else -> SyncDialog.Failed(result)
        }
    }

    fun leave() = work {
        manager.leave()
        SyncScheduler.update(context)
        null
    }

    fun deleteEverywhere() = work {
        val isGone = manager.deleteEverywhere()
        SyncScheduler.update(context)
        if (isGone) null else SyncDialog.DeleteFailed
    }

    private fun work(block: suspend () -> SyncDialog?) {
        mutableDialog.value = SyncDialog.Working
        viewModelScope.launch {
            mutableDialog.value = try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                SyncDialog.Failed(SyncResult.FAILED)
            }
        }
    }
}
