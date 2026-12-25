// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.net.Uri
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.backup.BackupFile
import de.darksoon.radiowave.core.backup.BackupReadResult
import de.darksoon.radiowave.core.backup.BackupSection
import de.darksoon.radiowave.core.backup.RestoreMode
import de.darksoon.radiowave.core.backup.RestoreResult
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.SettingsBackupSchema
import java.time.LocalDate
import java.util.Calendar
import java.util.Date

/** Actions of the "Full backup" row. */
internal class FullBackupActions(val create: () -> Unit, val restore: () -> Unit)

/**
 * File pickers and dialogs of the full backup. Called at the top of the settings screen, so they
 * do not depend on the row being visible when the file picker returns.
 */
@Composable
internal fun rememberFullBackup(viewModel: FullBackupViewModel = hiltViewModel()): FullBackupActions {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    var withHistory by rememberSaveable { mutableStateOf(false) }
    var withStatistics by rememberSaveable { mutableStateOf(false) }

    val createLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json"),
    ) { uri: Uri? -> uri?.let { viewModel.createAt(it, withHistory, withStatistics) } }
    val openLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? -> uri?.let(viewModel::open) }

    when (val current = state) {
        FullBackupUiState.Idle -> Unit
        FullBackupUiState.ChooseContents -> CreateDialog(
            withHistory = withHistory,
            withStatistics = withStatistics,
            onHistory = { withHistory = it },
            onStatistics = { withStatistics = it },
            onConfirm = {
                viewModel.dismiss()
                createLauncher.launch("radiowave-backup-${LocalDate.now()}.json")
            },
            onDismiss = viewModel::dismiss,
        )
        FullBackupUiState.Working -> WorkingDialog()
        is FullBackupUiState.ChooseRestore -> RestoreDialog(
            backup = current.backup,
            onRestore = viewModel::restore,
            onDismiss = viewModel::dismiss,
        )
        is FullBackupUiState.Finished -> FinishedDialog(current, onDismiss = viewModel::dismiss)
        is FullBackupUiState.Message -> if (current.text == R.string.settings_backup_created) {
            LaunchedEffect(current) {
                Toast.makeText(context, resources.getString(current.text), Toast.LENGTH_SHORT).show()
                viewModel.dismiss()
            }
        } else {
            // Not a toast: Android cuts those off after two lines, together with the advice.
            MessageDialog(current.text, onDismiss = viewModel::dismiss)
        }
    }
    return FullBackupActions(
        create = {
            withHistory = false
            withStatistics = false
            viewModel.startCreating()
        },
        // Broad filter: many file apps know no type for .json and would grey the file out.
        restore = { openLauncher.launch(arrayOf("*/*")) },
    )
}

@Composable
internal fun MessageDialog(@StringRes text: Int, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_backup_title)) },
        text = { Text(stringResource(text)) },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_ok)) }
        },
    )
}

@Composable
private fun CreateDialog(
    withHistory: Boolean,
    withStatistics: Boolean,
    onHistory: (Boolean) -> Unit,
    onStatistics: (Boolean) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_backup_create_title)) },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(stringResource(R.string.settings_backup_create_body))
                CheckRow(stringResource(R.string.settings_backup_with_history), null, withHistory, onHistory)
                CheckRow(stringResource(R.string.settings_backup_with_statistics), null, withStatistics, onStatistics)
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(stringResource(R.string.settings_backup_choose_file)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
        },
    )
}

@Composable
private fun WorkingDialog() {
    // Not dismissible: a restore runs to its end anyway.
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                CircularProgressIndicator()
                Text(stringResource(R.string.settings_backup_working))
            }
        },
    )
}

/** What is in the file, part by part, and whether it is added or takes the place of what is there. */
@Composable
internal fun RestoreDialog(
    backup: BackupReadResult.Ready,
    onRestore: (Set<BackupSection>, RestoreMode) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val contents = backup.contents
    var chosen by remember(backup) { mutableStateOf(contents.sections) }
    var mode by remember(backup) { mutableStateOf(RestoreMode.MERGE) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(
                    R.string.settings_backup_from,
                    DateFormat.getMediumDateFormat(context).format(Date(contents.createdAtMs)),
                ),
            )
        },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                contents.sections.forEach { section ->
                    CheckRow(
                        title = stringResource(sectionTitle(section)),
                        subtitle = sectionSummary(contents, section),
                        checked = section in chosen,
                        onCheckedChange = { checked -> chosen = if (checked) chosen + section else chosen - section },
                    )
                }
                if (backup.skipped > 0) {
                    Text(
                        text = stringResource(R.string.settings_backup_skipped, backup.skipped),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 4.dp),
                    )
                }
                HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))
                ModeRow(
                    title = stringResource(R.string.settings_backup_mode_merge),
                    hint = stringResource(R.string.settings_backup_mode_merge_hint),
                    selected = mode == RestoreMode.MERGE,
                    onSelect = { mode = RestoreMode.MERGE },
                )
                ModeRow(
                    title = stringResource(R.string.settings_backup_mode_replace),
                    hint = stringResource(R.string.settings_backup_mode_replace_hint),
                    selected = mode == RestoreMode.REPLACE,
                    onSelect = { mode = RestoreMode.REPLACE },
                    warns = true,
                )
            }
        },
        confirmButton = {
            TextButton(onClick = { onRestore(chosen, mode) }, enabled = chosen.isNotEmpty()) {
                Text(
                    stringResource(
                        if (mode == RestoreMode.REPLACE) R.string.settings_backup_mode_replace else R.string.settings_backup_restore,
                    ),
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) }
        },
    )
}

@Composable
private fun FinishedDialog(state: FullBackupUiState.Finished, onDismiss: () -> Unit) {
    val (title, body) = when (state.result) {
        is RestoreResult.Restored -> R.string.settings_backup_done_title to
            if (state.withPodcasts) R.string.settings_backup_done_body else R.string.settings_backup_done_plain
        RestoreResult.Unchanged -> R.string.settings_backup_failed_title to R.string.settings_backup_failed_body
        RestoreResult.Pending -> R.string.settings_backup_pending_title to R.string.settings_backup_pending_body
    }
    val notAdded = (state.result as? RestoreResult.Restored)?.notAdded ?: 0
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(body))
                if (notAdded > 0) Text(stringResource(R.string.settings_backup_done_not_added, notAdded))
                if (state.alarmBlocked) {
                    Text(stringResource(R.string.settings_backup_done_alarm_blocked), color = MaterialTheme.colorScheme.error)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_ok)) }
        },
    )
}

@StringRes
private fun sectionTitle(section: BackupSection): Int = when (section) {
    BackupSection.FAVORITES -> R.string.settings_backup_section_favorites
    BackupSection.SAVED_SONGS -> R.string.settings_backup_section_songs
    BackupSection.PODCASTS -> R.string.settings_backup_section_podcasts
    BackupSection.ALARMS -> R.string.settings_backup_section_alarms
    BackupSection.SETTINGS -> R.string.settings_backup_section_settings
    BackupSection.HISTORY -> R.string.settings_backup_section_history
    BackupSection.STATISTICS -> R.string.settings_backup_section_statistics
}

@Composable
private fun sectionSummary(contents: BackupFile, section: BackupSection): String? = when (section) {
    BackupSection.FAVORITES -> contents.favorites?.let {
        stringResource(R.string.settings_backup_count_favorites, it.stations.size, it.folders.size, it.customStations.size)
    }
    BackupSection.SAVED_SONGS -> contents.savedTracks?.let { stringResource(R.string.settings_backup_count_songs, it.size) }
    BackupSection.PODCASTS -> contents.podcasts?.let { backup ->
        stringResource(
            R.string.settings_backup_count_podcasts,
            backup.podcasts.size,
            backup.podcasts.sumOf { podcast -> podcast.episodes.count { it.hasProgress } },
            backup.upNext.size,
        )
    }
    BackupSection.ALARMS -> listOfNotNull(
        alarmSummary(contents),
        contents.reminders?.let { stringResource(R.string.settings_backup_count_reminders, it.size) },
    ).joinToString(" · ")
    BackupSection.SETTINGS -> null
    BackupSection.HISTORY -> contents.history?.let {
        stringResource(R.string.settings_backup_count_history, it.stations.size, it.songs.size)
    }
    BackupSection.STATISTICS -> contents.statistics?.let { statistics ->
        stringResource(R.string.settings_backup_count_days, statistics.days.distinctBy { it.day }.size)
    }
}

@Composable
private fun alarmSummary(contents: BackupFile): String? {
    val alarm = SettingsBackupSchema.read(contents.alarm ?: return null, SettingsBackupSchema.alarm)
    if (alarm[AppSettings.KEY_ALARM_ENABLED] != true) return stringResource(R.string.settings_backup_alarm_off)
    val time = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, alarm[AppSettings.KEY_ALARM_HOUR] as? Int ?: 7)
        set(Calendar.MINUTE, alarm[AppSettings.KEY_ALARM_MINUTE] as? Int ?: 0)
    }.time
    return stringResource(R.string.settings_backup_alarm_at, DateFormat.getTimeFormat(LocalContext.current).format(time))
}

@Composable
private fun CheckRow(title: String, subtitle: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = onCheckedChange)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ModeRow(title: String, hint: String, selected: Boolean, onSelect: () -> Unit, warns: Boolean = false) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(vertical = 8.dp),
    ) {
        RadioButton(selected = selected, onClick = null)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                text = hint,
                style = MaterialTheme.typography.bodySmall,
                color = if (warns && selected) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
