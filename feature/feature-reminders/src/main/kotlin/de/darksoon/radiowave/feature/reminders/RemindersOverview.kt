// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.reminders

import android.Manifest
import android.content.Intent
import android.os.Build
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.model.ProgramReminder

/** All programme reminders (settings page): on/off, tap to edit, delete, and what stands in the way. */
@Composable
fun RemindersOverview(viewModel: RemindersViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val reminders by viewModel.reminders.collectAsStateWithLifecycle()
    val hasUnreadable by viewModel.hasUnreadable.collectAsStateWithLifecycle()
    var canNotify by remember { mutableStateOf(viewModel.canNotify()) }
    var onTime by remember { mutableStateOf(viewModel.isOnTime()) }
    // Both are changed in system settings: check again when the user comes back.
    LifecycleResumeEffect(Unit) {
        canNotify = viewModel.canNotify()
        onTime = viewModel.isOnTime()
        onPauseOrDispose { }
    }
    val open = { intent: Intent? ->
        if (intent != null) runCatching { context.startActivity(intent) }
        Unit
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        canNotify = viewModel.canNotify()
        // Refused for good: Android no longer asks, only its settings page helps.
        val refusedForGood = !granted && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.POST_NOTIFICATIONS)
        if (refusedForGood) open(viewModel.notificationSettingsIntent())
    }

    var editId by rememberSaveable { mutableStateOf<String?>(null) }
    var deleteId by rememberSaveable { mutableStateOf<String?>(null) }

    val list = reminders ?: return
    if (hasUnreadable) {
        AccessHint(
            text = stringResource(R.string.reminders_unreadable),
            action = stringResource(R.string.reminders_unreadable_discard),
            color = MaterialTheme.colorScheme.error,
            onClick = { viewModel.discardUnreadable() },
        )
    }
    if (list.isEmpty()) {
        HintText(stringResource(R.string.reminders_empty))
        return
    }
    if (!canNotify) {
        AccessHint(
            text = stringResource(R.string.reminders_notifications_off),
            action = stringResource(R.string.reminders_allow),
            color = MaterialTheme.colorScheme.error,
            onClick = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !viewModel.hasNotificationPermission()) {
                    permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    open(viewModel.notificationSettingsIntent())
                }
            },
        )
    }
    list.forEachIndexed { index, reminder ->
        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        ReminderRow(
            reminder = reminder,
            onEdit = { editId = reminder.id },
            onEnabledChange = { viewModel.setEnabled(reminder.id, it) },
            onDelete = { deleteId = reminder.id },
        )
    }
    if (!onTime) {
        AccessHint(
            text = stringResource(R.string.reminders_inexact_hint),
            action = stringResource(R.string.reminders_exact_action),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            onClick = { open(viewModel.exactAlarmSettingsIntent()) },
        )
    }

    list.firstOrNull { it.id == editId }?.let { reminder ->
        ReminderEditorDialog(
            station = remember(reminder.id) { reminder.toStation() },
            existing = reminder,
            onDismiss = {
                editId = null
                canNotify = viewModel.canNotify()
            },
            viewModel = viewModel,
        )
    }
    list.firstOrNull { it.id == deleteId }?.let { reminder ->
        AlertDialog(
            onDismissRequest = { deleteId = null },
            title = { Text(stringResource(R.string.reminders_delete_title)) },
            text = { Text(stringResource(R.string.reminders_delete_text, reminder.displayName())) },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.delete(reminder.id)
                    deleteId = null
                }) { Text(stringResource(R.string.reminders_delete)) }
            },
            dismissButton = {
                TextButton(onClick = { deleteId = null }) { Text(stringResource(R.string.reminders_cancel)) }
            },
        )
    }
}

private fun ProgramReminder.displayName(): String = title.ifBlank { stationName }

@Composable
private fun ReminderRow(
    reminder: ProgramReminder,
    onEdit: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onDelete: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val name = reminder.displayName()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClickLabel = stringResource(R.string.reminders_edit_title), onClick = onEdit)
                .heightIn(min = 56.dp)
                .padding(vertical = 8.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = reminderWhenText(reminder),
                style = MaterialTheme.typography.bodySmall,
                color = if (reminder.missedAtMs != null) colors.error else colors.onSurfaceVariant,
            )
            if (name != reminder.stationName) {
                Text(
                    text = reminder.stationName,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Switch(
            checked = reminder.enabled,
            onCheckedChange = onEnabledChange,
            modifier = Modifier
                .padding(start = 8.dp)
                .semantics { contentDescription = name },
        )
        IconButton(onClick = onDelete) {
            Icon(
                imageVector = Icons.Filled.DeleteOutline,
                contentDescription = stringResource(R.string.reminders_delete_named, name),
                tint = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun HintText(text: String, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = color,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

@Composable
private fun AccessHint(text: String, action: String, color: Color, onClick: () -> Unit) {
    HintText(text = text, color = color)
    OutlinedButton(
        onClick = onClick,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
    ) {
        Text(action)
    }
}
