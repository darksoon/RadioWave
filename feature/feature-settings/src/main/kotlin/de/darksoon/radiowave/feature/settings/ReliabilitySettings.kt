// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.darksoon.radiowave.core.player.AlarmScheduler
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Requests from outside the settings screen to open one of its pages: the missed-alarm
 * notification opens "Background & alarm", the card on Home the alarm or the reminders.
 */
object SettingsPageRequests {
    internal enum class Page { RELIABILITY, ALARM, REMINDERS }

    private val _requested = MutableStateFlow<Page?>(null)
    internal val requested: StateFlow<Page?> = _requested.asStateFlow()

    fun openReliability() {
        _requested.value = Page.RELIABILITY
    }

    fun openAlarm() {
        _requested.value = Page.ALARM
    }

    fun openReminders() {
        _requested.value = Page.REMINDERS
    }

    internal fun consume() {
        _requested.value = null
    }
}

/**
 * Manufacturer-specific background killers. Only the brands with well-known extra settings;
 * the guides on dontkillmyapp.com are maintained by the community, the app only links them.
 */
internal object ManufacturerHint {
    private const val BASE_URL = "https://dontkillmyapp.com/"

    /** dontkillmyapp.com page for [manufacturer] (Build.MANUFACTURER), or null. */
    fun slugFor(manufacturer: String?): String? = when (manufacturer?.trim()?.lowercase()) {
        "xiaomi", "redmi", "poco" -> "xiaomi"
        "huawei", "honor" -> "huawei"
        "samsung" -> "samsung"
        "oneplus" -> "oneplus"
        else -> null
    }

    fun urlFor(slug: String): String = BASE_URL + slug

    fun hintRes(slug: String): Int = when (slug) {
        "xiaomi" -> R.string.settings_reliability_vendor_xiaomi
        "huawei" -> R.string.settings_reliability_vendor_huawei
        "samsung" -> R.string.settings_reliability_vendor_samsung
        else -> R.string.settings_reliability_vendor_oneplus
    }
}

/**
 * "Background & alarm": what can keep the radio alarm and background playback from working,
 * each with its status and a button to the matching system page. Only reads the status and
 * opens system settings; nothing is changed behind the user's back.
 *
 * Battery optimization deliberately opens the system list (ACTION_IGNORE_BATTERY_OPTIMIZATION_
 * SETTINGS) instead of the direct exemption dialog: that dialog needs the
 * REQUEST_IGNORE_BATTERY_OPTIMIZATIONS permission, which Google Play allows only for apps
 * whose core function breaks without it. The alarm itself does not need it (setAlarmClock
 * runs through Doze); the exemption only helps against aggressive manufacturer task killers.
 */
@Composable
internal fun ReliabilitySettings() {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val status = remember { mutableStateOf(ReliabilityStatus.read(context)) }
    LifecycleResumeEffect(Unit) {
        // Back from a system page: show the new state.
        status.value = ReliabilityStatus.read(context)
        onPauseOrDispose { }
    }
    val current by status
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { status.value = ReliabilityStatus.read(context) }

    Text(
        text = stringResource(R.string.settings_reliability_intro),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
    )

    StatusRow(
        title = stringResource(R.string.settings_reliability_notifications_title),
        ok = current.notifications,
        okText = stringResource(R.string.settings_reliability_notifications_ok),
        problemText = stringResource(R.string.settings_reliability_notifications_problem),
        actionLabel = stringResource(R.string.settings_reliability_allow),
        onAction = {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }
                    .onFailure { openNotificationSettings(context) }
            } else {
                openNotificationSettings(context)
            }
        },
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        StatusRow(
            title = stringResource(R.string.settings_reliability_exact_title),
            ok = current.exactAlarms,
            okText = stringResource(R.string.settings_reliability_exact_ok),
            problemText = stringResource(R.string.settings_reliability_exact_problem),
            actionLabel = stringResource(R.string.settings_reliability_allow),
            onAction = { AlarmScheduler.exactAlarmSettingsIntent(context)?.let { startSafely(context, it) } },
        )
    }

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        StatusRow(
            title = stringResource(R.string.settings_reliability_fullscreen_title),
            ok = current.fullScreen,
            okText = stringResource(R.string.settings_reliability_fullscreen_ok),
            problemText = stringResource(R.string.settings_reliability_fullscreen_problem),
            actionLabel = stringResource(R.string.settings_reliability_allow),
            onAction = { AlarmScheduler.fullScreenIntentSettingsIntent(context)?.let { startSafely(context, it) } },
        )
    }

    StatusRow(
        title = stringResource(R.string.settings_battery_optimization_title),
        ok = current.batteryUnrestricted,
        okText = stringResource(R.string.settings_battery_optimization_disabled),
        problemText = stringResource(R.string.settings_reliability_battery_problem),
        actionLabel = stringResource(R.string.settings_battery_settings),
        onAction = {
            startSafely(
                context,
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) || openAppDetails(context)
        },
    )

    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        StatusRow(
            title = stringResource(R.string.settings_reliability_background_title),
            ok = !current.backgroundRestricted,
            okText = stringResource(R.string.settings_reliability_background_ok),
            problemText = stringResource(R.string.settings_reliability_background_problem),
            actionLabel = stringResource(R.string.settings_reliability_open_app_settings),
            onAction = { openAppDetails(context) },
        )
    }

    val slug = remember { ManufacturerHint.slugFor(Build.MANUFACTURER) }
    if (slug != null) {
        SettingActionRow(
            title = stringResource(R.string.settings_reliability_vendor_title, Build.MANUFACTURER.replaceFirstChar { it.uppercase() }),
            subtitle = stringResource(ManufacturerHint.hintRes(slug)),
            actionLabel = stringResource(R.string.settings_reliability_vendor_link),
            onActionClick = { runCatching { uriHandler.openUri(ManufacturerHint.urlFor(slug)) } },
        )
    }
    Text(
        text = stringResource(R.string.settings_reliability_footer),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
    )
}

/** Snapshot of everything the page shows; read again on every resume. */
internal data class ReliabilityStatus(
    val notifications: Boolean,
    val exactAlarms: Boolean,
    val fullScreen: Boolean,
    val batteryUnrestricted: Boolean,
    val backgroundRestricted: Boolean,
) {
    /**
     * Something that keeps the alarm from working at all: notifications off (no way to stop
     * it), no "Alarms & reminders" access, background restricted. Full screen and battery
     * optimization are only recommendations.
     */
    val hasBlocker: Boolean
        get() = !notifications || !exactAlarms || backgroundRestricted

    companion object {
        fun read(context: Context): ReliabilityStatus = ReliabilityStatus(
            notifications = notificationsAllowed(context),
            exactAlarms = AlarmScheduler.canScheduleExact(context),
            fullScreen = AlarmScheduler.canUseFullScreenIntent(context),
            batteryUnrestricted = context.getSystemService(PowerManager::class.java)
                ?.isIgnoringBatteryOptimizations(context.packageName) == true,
            backgroundRestricted = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
                context.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted == true,
        )

        private fun notificationsAllowed(context: Context): Boolean =
            NotificationManagerCompat.from(context).areNotificationsEnabled() &&
                (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED)
    }
}

@Composable
private fun StatusRow(
    title: String,
    ok: Boolean,
    okText: String,
    problemText: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 10.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.semantics(mergeDescendants = true) {},
        ) {
            Icon(
                imageVector = if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                // The text below says the same; the icon is decoration.
                contentDescription = null,
                tint = if (ok) colors.primary else colors.error,
                modifier = Modifier.size(22.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = if (ok) okText else problemText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (ok) colors.onSurfaceVariant else colors.error,
                )
            }
        }
        if (!ok) {
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = onAction, modifier = Modifier.padding(start = 34.dp)) {
                Text(actionLabel)
            }
        }
    }
}

private fun startSafely(context: Context, intent: Intent): Boolean =
    runCatching { context.startActivity(intent) }.isSuccess

private fun openAppDetails(context: Context): Boolean = startSafely(
    context,
    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
)

private fun openNotificationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (!startSafely(context, intent)) openAppDetails(context)
}
