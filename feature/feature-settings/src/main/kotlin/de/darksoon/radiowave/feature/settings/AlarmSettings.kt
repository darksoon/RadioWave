// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateFormat
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.MissedAlarmReason
import de.darksoon.radiowave.core.player.MissedAlarms
import java.time.DayOfWeek
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.util.Date

/**
 * Radio alarm ("Wecker"): on/off, time, days, station, fade-in, volume, snooze, speaker.
 * [onOpenReliability] opens the "Background & alarm" page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlarmSettings(
    viewModel: SettingsViewModel,
    settings: AppSettingsState,
    onOpenReliability: () -> Unit,
) {
    val context = LocalContext.current
    var canSchedule by remember { mutableStateOf(viewModel.canScheduleExactAlarms()) }
    var canFullScreen by remember { mutableStateOf(viewModel.canUseFullScreenAlarm()) }
    var missed by remember { mutableStateOf(viewModel.missedAlarm()) }
    // The access is granted in system settings: re-check when the user comes back.
    var notificationsAllowed by remember { mutableStateOf(notificationsGranted(context)) }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> notificationsAllowed = granted || notificationsGranted(context) }
    LifecycleResumeEffect(Unit) {
        canSchedule = viewModel.canScheduleExactAlarms()
        canFullScreen = viewModel.canUseFullScreenAlarm()
        missed = viewModel.missedAlarm()
        notificationsAllowed = notificationsGranted(context)
        onPauseOrDispose { }
    }

    missed?.let { info ->
        MissedAlarmCard(
            info = info,
            onOpenReliability = onOpenReliability,
            onDismiss = {
                viewModel.dismissMissedAlarm()
                missed = null
            },
        )
    }

    SettingToggleRow(
        title = stringResource(R.string.settings_alarm_title),
        subtitle = if (settings.alarmEnabled) {
            nextAlarmText(settings)
        } else {
            stringResource(R.string.settings_alarm_subtitle)
        },
        checked = settings.alarmEnabled,
        onCheckedChange = { checked ->
            viewModel.setAlarmEnabled(checked)
            // The stop button of the fallback tone lives in a notification.
            if (checked && !notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
            }
        },
    )

    if (settings.alarmEnabled && !notificationsAllowed) {
        Text(
            text = stringResource(R.string.settings_alarm_notifications_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
        )
    }

    if (settings.alarmEnabled && !canSchedule) {
        SettingActionRow(
            title = stringResource(R.string.settings_alarm_permission_title),
            subtitle = stringResource(R.string.settings_alarm_permission_subtitle),
            actionLabel = stringResource(R.string.settings_alarm_permission_action),
            onActionClick = {
                viewModel.exactAlarmSettingsIntent()?.let { intent ->
                    runCatching { context.startActivity(intent) }
                }
            },
        )
    }

    if (settings.alarmEnabled && canSchedule && !canFullScreen) {
        SettingActionRow(
            title = stringResource(R.string.settings_alarm_fullscreen_title),
            subtitle = stringResource(R.string.settings_alarm_fullscreen_subtitle),
            actionLabel = stringResource(R.string.settings_reliability_allow),
            onActionClick = {
                viewModel.fullScreenAlarmSettingsIntent()?.let { intent ->
                    runCatching { context.startActivity(intent) }
                }
            },
        )
    }

    var showTimePicker by rememberSaveable { mutableStateOf(false) }
    SettingActionRow(
        title = stringResource(R.string.settings_alarm_time_title),
        subtitle = formatTime(context, settings.alarmHour, settings.alarmMinute),
        actionLabel = stringResource(R.string.settings_alarm_time_change),
        onActionClick = { showTimePicker = true },
    )
    if (showTimePicker) {
        val state = rememberTimePickerState(
            initialHour = settings.alarmHour,
            initialMinute = settings.alarmMinute,
            is24Hour = DateFormat.is24HourFormat(context),
        )
        AlertDialog(
            onDismissRequest = { showTimePicker = false },
            confirmButton = {
                TextButton(onClick = {
                    viewModel.setAlarmTime(state.hour, state.minute)
                    showTimePicker = false
                }) { Text(stringResource(R.string.settings_alarm_time_ok)) }
            },
            dismissButton = {
                TextButton(onClick = { showTimePicker = false }) {
                    Text(stringResource(R.string.settings_cancel))
                }
            },
            text = { TimePicker(state = state) },
        )
    }

    AlarmDaysRow(
        daysMask = settings.alarmDays,
        onDaysChange = { mask -> viewModel.setAlarmDays(mask) },
    )

    val favorites by viewModel.alarmStations.collectAsStateWithLifecycle()
    val lastStationLabel = stringResource(R.string.settings_alarm_station_last)
    val options = remember(favorites, lastStationLabel) {
        listOf(ChoiceOption("", lastStationLabel)) +
            favorites.distinctBy { it.uuid }.map { ChoiceOption(it.uuid, it.name) }
    }
    val selected = settings.alarmStationUuid?.takeIf { uuid -> favorites.any { it.uuid == uuid } } ?: ""
    SettingChoiceRow(
        title = stringResource(R.string.settings_alarm_station_title),
        options = options,
        selectedValue = selected,
        onSelected = { value -> viewModel.setAlarmStationUuid(value.ifBlank { null }) },
        hint = stringResource(R.string.settings_alarm_station_hint),
    )

    SettingToggleRow(
        title = stringResource(R.string.settings_alarm_ramp_title),
        subtitle = stringResource(R.string.settings_alarm_ramp_subtitle),
        checked = settings.alarmRampUp,
        onCheckedChange = { checked -> viewModel.setAlarmRampUp(checked) },
    )

    val volumeOptions = AlarmSchedule.VOLUME_PERCENTS.map { percent ->
        ChoiceOption(percent.toString(), stringResource(R.string.settings_alarm_volume_value, percent))
    }
    SettingChoiceRow(
        title = stringResource(R.string.settings_alarm_volume_title),
        options = volumeOptions,
        selectedValue = settings.alarmVolumePercent.toString(),
        onSelected = { value -> value.toIntOrNull()?.let(viewModel::setAlarmVolumePercent) },
        hint = stringResource(R.string.settings_alarm_volume_hint),
    )

    SettingToggleRow(
        title = stringResource(R.string.settings_alarm_speaker_title),
        subtitle = stringResource(R.string.settings_alarm_speaker_subtitle),
        checked = settings.alarmSpeaker,
        onCheckedChange = { checked -> viewModel.setAlarmSpeaker(checked) },
    )

    val snoozeOptions = AlarmSchedule.SNOOZE_MINUTES.map { minutes ->
        ChoiceOption(
            minutes.toString(),
            pluralStringResource(R.plurals.settings_alarm_snooze_value, minutes, minutes),
        )
    }
    SettingChoiceRow(
        title = stringResource(R.string.settings_alarm_snooze_title),
        options = snoozeOptions,
        selectedValue = settings.alarmSnoozeMinutes.toString(),
        onSelected = { value -> value.toIntOrNull()?.let(viewModel::setAlarmSnoozeMinutes) },
        hint = stringResource(R.string.settings_alarm_snooze_hint),
    )

    SettingActionRow(
        title = stringResource(R.string.settings_alarm_reliability_title),
        subtitle = stringResource(R.string.settings_alarm_reliability_subtitle),
        actionLabel = stringResource(R.string.settings_alarm_reliability_action),
        onActionClick = onOpenReliability,
    )
}

/** "Your alarm at 07:00 did not ring" with a way to the help page. */
@Composable
private fun MissedAlarmCard(info: MissedAlarms.Missed, onOpenReliability: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val time = DateFormat.getTimeFormat(context).format(Date(info.triggerAtMs))
    Card(
        colors = CardDefaults.cardColors(containerColor = colors.errorContainer),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Text(
                text = stringResource(R.string.settings_alarm_missed_title),
                style = MaterialTheme.typography.titleSmall,
                color = colors.onErrorContainer,
            )
            Text(
                text = stringResource(MissedAlarms.textFor(info.reason), time),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onErrorContainer,
                modifier = Modifier.padding(top = 4.dp),
            )
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                if (info.reason != MissedAlarmReason.DEVICE_OFF && info.reason != MissedAlarmReason.REBOOTED) {
                    Button(onClick = onOpenReliability) {
                        Text(stringResource(R.string.settings_alarm_reliability_action))
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text(stringResource(R.string.settings_alarm_missed_dismiss))
                }
            }
        }
    }
}

@Composable
private fun AlarmDaysRow(daysMask: Int, onDaysChange: (Int) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    Text(
        text = stringResource(R.string.settings_alarm_days_title),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp),
    )
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        DayOfWeek.entries.forEach { day ->
            val bit = AlarmSchedule.dayBit(day)
            FilterChip(
                selected = daysMask and bit != 0,
                onClick = { onDaysChange(daysMask xor bit) },
                label = { Text(day.getDisplayName(TextStyle.SHORT, locale)) },
            )
        }
    }
    Text(
        text = stringResource(
            if (AlarmSchedule.isRepeating(daysMask)) R.string.settings_alarm_days_repeat else R.string.settings_alarm_days_once,
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 12.dp),
    )
}

@Composable
private fun nextAlarmText(settings: AppSettingsState): String {
    val context = LocalContext.current
    val next = AlarmSchedule.nextTrigger(
        ZonedDateTime.now(),
        settings.alarmHour,
        settings.alarmMinute,
        settings.alarmDays,
    )
    val date = Date(next.toInstant().toEpochMilli())
    val pattern = DateFormat.getBestDateTimePattern(
        LocalConfiguration.current.locales[0],
        if (DateFormat.is24HourFormat(context)) "EEEHHmm" else "EEEhmma",
    )
    return stringResource(R.string.settings_alarm_next, DateFormat.format(pattern, date).toString())
}

private fun notificationsGranted(context: android.content.Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled() &&
        (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED)

internal fun formatTime(context: android.content.Context, hour: Int, minute: Int): String {
    val pattern = DateFormat.getBestDateTimePattern(
        context.resources.configuration.locales[0],
        if (DateFormat.is24HourFormat(context)) "HHmm" else "hmma",
    )
    val time = java.util.Calendar.getInstance().apply {
        set(java.util.Calendar.HOUR_OF_DAY, hour)
        set(java.util.Calendar.MINUTE, minute)
    }
    return DateFormat.format(pattern, time).toString()
}
