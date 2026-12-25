// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.reminders

import android.Manifest
import android.os.Build
import android.text.format.DateFormat
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.NotificationAdd
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.reminder.ProgramReminders
import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.format.TextStyle

private const val MAX_TITLE_LENGTH = 80

/** Player button: a new reminder for the current station. */
@Composable
fun ReminderButton(station: Station, tint: Color) {
    var showEditor by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { showEditor = true }) {
        Icon(imageVector = Icons.Outlined.NotificationAdd, contentDescription = null, tint = tint)
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = stringResource(R.string.reminders_add), color = tint)
    }
    if (showEditor) {
        // The station the user chose, even if another one starts while the dialog is open.
        val chosen = remember { station }
        ReminderEditorDialog(station = chosen, onDismiss = { showEditor = false })
    }
}

/**
 * Creates a reminder for [station], or changes [existing]. Asks for the notification permission
 * on saving, i.e. when the user knows what it is for; the reminder is kept either way.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReminderEditorDialog(
    station: Station,
    onDismiss: () -> Unit,
    existing: ProgramReminder? = null,
    viewModel: RemindersViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    // Without a given time: the next full hour, when most programmes start.
    val initialTime = remember {
        existing?.let { LocalTime.of(it.hour, it.minute) } ?: LocalTime.now().plusHours(1).withMinute(0)
    }
    val time = rememberTimePickerState(
        initialHour = initialTime.hour,
        initialMinute = initialTime.minute,
        is24Hour = DateFormat.is24HourFormat(context),
    )
    // Fixed for this dialog, so a double tap on "Save" does not create two reminders.
    val id = rememberSaveable { existing?.id ?: ProgramReminders.newId() }
    var title by rememberSaveable { mutableStateOf(existing?.title.orEmpty()) }
    var days by rememberSaveable { mutableIntStateOf(existing?.days ?: AlarmSchedule.DAYS_NONE) }

    val savedText = stringResource(R.string.reminders_saved)
    val savedSilentText = stringResource(R.string.reminders_saved_no_notifications)
    val finish = {
        val allowed = viewModel.canNotify()
        Toast.makeText(
            context,
            if (allowed) savedText else savedSilentText,
            if (allowed) Toast.LENGTH_SHORT else Toast.LENGTH_LONG,
        ).show()
        onDismiss()
    }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { finish() }
    val save = {
        val base = existing ?: ProgramReminder(
            id = id,
            hour = time.hour,
            minute = time.minute,
            stationUuid = station.uuid,
            stationName = station.name,
            streamUrl = station.streamUrl,
        ).withStation(station)
        viewModel.save(base.copy(title = title, hour = time.hour, minute = time.minute, days = days))
        val asked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !viewModel.hasNotificationPermission() &&
            runCatching { permission.launch(Manifest.permission.POST_NOTIFICATIONS) }.isSuccess
        if (!asked) finish()
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(stringResource(if (existing == null) R.string.reminders_new_title else R.string.reminders_edit_title))
        },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(text = station.name, style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(MAX_TITLE_LENGTH) },
                    label = { Text(stringResource(R.string.reminders_name_label)) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                // With AM/PM it is wider than the dialog on small phones.
                Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                    TimeInput(state = time)
                }
                DayChips(days = days, onDaysChange = { days = it })
                val next = AlarmSchedule.nextTrigger(ZonedDateTime.now(), time.hour, time.minute, days)
                val nextText = momentText(context, next.toInstant().toEpochMilli(), locale)
                Text(
                    text = stringResource(
                        if (AlarmSchedule.isRepeating(days)) R.string.reminders_next_weekly else R.string.reminders_next_once,
                        nextText,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (!viewModel.isOnTime()) {
                    Text(
                        text = stringResource(R.string.reminders_inexact_hint),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = save) { Text(stringResource(R.string.reminders_save)) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.reminders_cancel)) }
        },
    )
}

@Composable
private fun DayChips(days: Int, onDaysChange: (Int) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DayOfWeek.entries.forEach { day ->
            val bit = AlarmSchedule.dayBit(day)
            val fullName = day.getDisplayName(TextStyle.FULL, locale)
            FilterChip(
                selected = days and bit != 0,
                onClick = { onDaysChange(days xor bit) },
                label = {
                    Text(
                        text = day.getDisplayName(TextStyle.SHORT, locale),
                        modifier = Modifier.semantics { contentDescription = fullName },
                    )
                },
            )
        }
    }
}
