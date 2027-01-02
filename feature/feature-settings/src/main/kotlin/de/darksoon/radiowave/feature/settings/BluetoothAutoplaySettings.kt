// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import de.darksoon.radiowave.core.data.bluetooth.BluetoothAutoplayStore
import de.darksoon.radiowave.core.model.Station
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

@HiltViewModel
class BluetoothAutoplayViewModel @Inject constructor(
    private val store: BluetoothAutoplayStore,
) : ViewModel() {
    val state: StateFlow<BluetoothAutoplayStore.State> =
        store.states.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), store.state)

    fun setEnabled(enabled: Boolean) = store.setEnabled(enabled)

    fun setDeviceAllowed(device: PairedAudioDevice, allowed: Boolean) =
        store.setDeviceAllowed(device.address, device.name, allowed)

    fun setStationUuid(uuid: String?) = store.setStationUuid(uuid)
}

/** A paired Bluetooth device that can play audio. */
data class PairedAudioDevice(val address: String, val name: String, val kind: Kind) {
    enum class Kind { HEADPHONES, SPEAKER, CAR, OTHER }
}

/**
 * Bluetooth autoplay: master switch (asks for "Nearby devices" on Android 12+ only when it is
 * turned on), one switch per paired audio device, and the station to start.
 */
@Composable
internal fun BluetoothAutoplaySettings(
    favorites: List<Station>,
    viewModel: BluetoothAutoplayViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val state by viewModel.state.collectAsStateWithLifecycle()
    var permissionGranted by remember { mutableStateOf(hasConnectPermission(context)) }
    var devices by remember { mutableStateOf<List<PairedAudioDevice>?>(null) }
    var resumeCount by remember { mutableIntStateOf(0) }
    var permissionDenied by remember { mutableStateOf(false) }
    var notificationsAllowed by remember { mutableStateOf(notificationsEnabled(context)) }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        permissionGranted = granted
        // Denied (also "don't ask again", where Android returns at once without a dialog):
        // explain and offer the app settings instead of silently flipping back.
        permissionDenied = !granted
        if (granted) viewModel.setEnabled(true)
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { notificationsAllowed = notificationsEnabled(context) }
    LifecycleResumeEffect(Unit) {
        // Permissions and pairings change in system settings; re-check on return.
        permissionGranted = hasConnectPermission(context)
        if (permissionGranted) permissionDenied = false
        notificationsAllowed = notificationsEnabled(context)
        resumeCount++
        onPauseOrDispose { }
    }
    val active = state.enabled && permissionGranted
    LaunchedEffect(active, resumeCount) {
        devices = if (active) withContext(Dispatchers.IO) { pairedAudioDevices(context) } else null
    }

    SettingToggleRow(
        title = stringResource(R.string.settings_bt_autoplay_title),
        subtitle = stringResource(R.string.settings_bt_autoplay_subtitle),
        checked = active,
        onCheckedChange = { checked ->
            if (checked && !permissionGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                runCatching { permissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT) }
            } else {
                viewModel.setEnabled(checked)
            }
        },
    )

    if ((state.enabled || permissionDenied) && !permissionGranted) {
        HintText(stringResource(R.string.settings_bt_autoplay_permission), isError = true)
        SettingActionRow(
            title = stringResource(R.string.settings_bt_autoplay_open_app_settings),
            subtitle = stringResource(R.string.settings_bt_autoplay_open_app_settings_subtitle),
            actionLabel = stringResource(R.string.settings_bt_autoplay_open_app_settings_action),
            onActionClick = { openAppSettings(context) },
        )
        return
    }
    if (!active) return

    // From Android 12 on the start usually comes as a notification to tap — without
    // notifications nothing visible would happen.
    if (!notificationsAllowed && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        HintText(stringResource(R.string.settings_bt_autoplay_notifications_off), isError = true)
        SettingActionRow(
            title = stringResource(R.string.settings_bt_autoplay_notifications_title),
            subtitle = stringResource(R.string.settings_bt_autoplay_notifications_subtitle),
            actionLabel = stringResource(R.string.settings_bt_autoplay_open_app_settings_action),
            onActionClick = {
                val canAsk = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                if (canAsk) {
                    runCatching { notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS) }
                        .onFailure { openAppSettings(context) }
                } else {
                    openAppSettings(context)
                }
            },
        )
    }

    val paired = devices ?: return
    if (paired.isEmpty()) {
        HintText(stringResource(R.string.settings_bt_autoplay_no_devices))
    }
    paired.forEach { device ->
        SettingToggleRow(
            title = device.name,
            subtitle = stringResource(
                when (device.kind) {
                    PairedAudioDevice.Kind.HEADPHONES -> R.string.settings_bt_device_headphones
                    PairedAudioDevice.Kind.SPEAKER -> R.string.settings_bt_device_speaker
                    PairedAudioDevice.Kind.CAR -> R.string.settings_bt_device_car
                    PairedAudioDevice.Kind.OTHER -> R.string.settings_bt_device_other
                },
            ),
            checked = device.address in state.deviceAddresses,
            onCheckedChange = { checked -> viewModel.setDeviceAllowed(device, checked) },
        )
    }

    val lastStationLabel = stringResource(R.string.settings_alarm_station_last)
    val options = remember(favorites, lastStationLabel) {
        listOf(ChoiceOption("", lastStationLabel)) +
            favorites.distinctBy { it.uuid }.map { ChoiceOption(it.uuid, it.name) }
    }
    SettingChoiceRow(
        title = stringResource(R.string.settings_bt_autoplay_station_title),
        options = options,
        selectedValue = state.stationUuid?.takeIf { uuid -> favorites.any { it.uuid == uuid } } ?: "",
        onSelected = { value -> viewModel.setStationUuid(value.ifBlank { null }) },
    )
    HintText(stringResource(R.string.settings_bt_autoplay_limits))
}

@Composable
private fun HintText(text: String, isError: Boolean = false) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
    )
}

private fun notificationsEnabled(context: Context): Boolean =
    NotificationManagerCompat.from(context).areNotificationsEnabled()

private fun openAppSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(intent) }
}

private fun hasConnectPermission(context: Context): Boolean =
    Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
        PackageManager.PERMISSION_GRANTED

/** Paired devices that can play audio (A2DP sinks: headphones, speakers, car radios). */
@SuppressLint("MissingPermission") // checked by hasConnectPermission()
private fun pairedAudioDevices(context: Context): List<PairedAudioDevice> {
    if (!hasConnectPermission(context)) return emptyList()
    val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return emptyList()
    return try {
        adapter.bondedDevices.orEmpty().mapNotNull { device ->
            val btClass = device.bluetoothClass
            val isAudio = btClass != null && (
                btClass.majorDeviceClass == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                    btClass.hasService(BluetoothClass.Service.AUDIO) ||
                    btClass.hasService(BluetoothClass.Service.RENDER)
                )
            if (!isAudio) return@mapNotNull null
            val kind = when (btClass.deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
                BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET,
                BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
                -> PairedAudioDevice.Kind.HEADPHONES
                BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
                BluetoothClass.Device.AUDIO_VIDEO_PORTABLE_AUDIO,
                -> PairedAudioDevice.Kind.SPEAKER
                BluetoothClass.Device.AUDIO_VIDEO_CAR_AUDIO -> PairedAudioDevice.Kind.CAR
                else -> PairedAudioDevice.Kind.OTHER
            }
            PairedAudioDevice(
                address = device.address,
                name = device.name?.takeIf { it.isNotBlank() } ?: device.address,
                kind = kind,
            )
        }.sortedBy { it.name.lowercase() }
    } catch (error: SecurityException) {
        emptyList()
    }
}
