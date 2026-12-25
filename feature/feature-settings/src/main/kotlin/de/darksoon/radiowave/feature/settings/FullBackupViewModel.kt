// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.backup.BackupCreateResult
import de.darksoon.radiowave.core.backup.BackupManager
import de.darksoon.radiowave.core.backup.BackupReadResult
import de.darksoon.radiowave.core.backup.BackupSection
import de.darksoon.radiowave.core.backup.RestoreMode
import de.darksoon.radiowave.core.backup.RestoreResult
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.player.AlarmScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

internal sealed interface FullBackupUiState {
    data object Idle : FullBackupUiState

    /** Asking what goes into the file. */
    data object ChooseContents : FullBackupUiState
    data object Working : FullBackupUiState

    /** The file is fine: show what is in it and ask what to restore. */
    data class ChooseRestore(val backup: BackupReadResult.Ready) : FullBackupUiState
    data class Finished(
        val result: RestoreResult,
        val withPodcasts: Boolean,
        /** The restored alarm is on, but Android does not allow it to ring. */
        val alarmBlocked: Boolean,
    ) : FullBackupUiState

    /** Short message; nothing was changed. */
    data class Message(@param:StringRes val text: Int) : FullBackupUiState
}

@HiltViewModel
class FullBackupViewModel @Inject constructor(
    private val manager: BackupManager,
    private val settings: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _state = MutableStateFlow<FullBackupUiState>(FullBackupUiState.Idle)
    internal val state: StateFlow<FullBackupUiState> = _state.asStateFlow()

    fun startCreating() {
        _state.value = FullBackupUiState.ChooseContents
    }

    fun dismiss() {
        _state.value = FullBackupUiState.Idle
    }

    /** History and statistics only when the user ticked them. */
    fun createAt(uri: Uri, withHistory: Boolean, withStatistics: Boolean) {
        val sections = BackupSection.entries.toMutableSet()
        if (!withHistory) sections -= BackupSection.HISTORY
        if (!withStatistics) sections -= BackupSection.STATISTICS
        _state.value = FullBackupUiState.Working
        viewModelScope.launch {
            val message = when (val created = manager.create(sections)) {
                is BackupCreateResult.Created -> when {
                    !write(uri, created.json) -> R.string.settings_backup_create_failed
                    created.withoutSongs -> R.string.settings_backup_created_without_songs
                    else -> R.string.settings_backup_created
                }
                BackupCreateResult.TooLarge -> R.string.settings_backup_create_too_large
                BackupCreateResult.Failed -> R.string.settings_backup_create_failed
            }
            _state.value = FullBackupUiState.Message(message)
        }
    }

    fun open(uri: Uri) {
        _state.value = FullBackupUiState.Working
        viewModelScope.launch {
            _state.value = when (val result = manager.read { context.contentResolver.openInputStream(uri) }) {
                is BackupReadResult.Ready ->
                    if (result.contents.sections.isEmpty()) {
                        FullBackupUiState.Message(R.string.settings_backup_empty)
                    } else {
                        FullBackupUiState.ChooseRestore(result)
                    }
                BackupReadResult.NotABackup -> FullBackupUiState.Message(R.string.settings_backup_not_a_backup)
                BackupReadResult.NewerVersion -> FullBackupUiState.Message(R.string.settings_backup_newer)
                BackupReadResult.TooLarge -> FullBackupUiState.Message(R.string.settings_backup_too_large)
                BackupReadResult.Unreadable -> FullBackupUiState.Message(R.string.settings_backup_unreadable)
            }
        }
    }

    fun restore(sections: Set<BackupSection>, mode: RestoreMode) {
        val chosen = (_state.value as? FullBackupUiState.ChooseRestore)?.backup?.contents?.only(sections) ?: return
        _state.value = FullBackupUiState.Working
        viewModelScope.launch {
            val result = manager.restore(chosen, mode)
            _state.value = FullBackupUiState.Finished(
                result = result,
                withPodcasts = !chosen.podcasts?.podcasts.isNullOrEmpty(),
                alarmBlocked = BackupSection.ALARMS in sections && result is RestoreResult.Restored &&
                    settings.data.first().alarmEnabled && !AlarmScheduler.canScheduleExact(context),
            )
        }
    }

    private suspend fun write(uri: Uri, json: String): Boolean = withContext(Dispatchers.IO) {
        try {
            // "wt": a longer file that is overwritten must not keep its old end.
            context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(json.toByteArray(Charsets.UTF_8)) }
                ?: throw IOException("openOutputStream returned null")
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w("RadioWaveBackup", "Backup not written (${e.javaClass.simpleName})")
            false
        }
    }
}
