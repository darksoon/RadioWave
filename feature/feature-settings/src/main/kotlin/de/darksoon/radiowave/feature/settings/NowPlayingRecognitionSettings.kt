// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import de.darksoon.radiowave.core.player.nowplaying.NowPlayingSupport

/** Shown only on phones with a genuine Pixel "Now Playing", or while the opt-in is still on. */
internal fun nowPlayingSettingVisible(context: Context): Boolean =
    NowPlayingSupport.isSupported(context) || NowPlayingSupport.isEnabled(context)

/** What the disclosure dialog leads to when the user continues. */
private enum class PendingAccessStep { ENABLE, OPEN_ACCESS_PAGE }

/**
 * Opt-in for titles from Pixel "Now Playing": the switch enables the notification listener,
 * the access itself is granted (and can be revoked) on the system page. Before the system
 * page opens, a disclosure dialog says what is read and why (Play policy for notification
 * access).
 */
@Composable
internal fun NowPlayingRecognitionSettings(onlineCoverLookup: Boolean) {
    val context = LocalContext.current
    var enabled by remember { mutableStateOf(NowPlayingSupport.isEnabled(context)) }
    var hasAccess by remember { mutableStateOf(NowPlayingSupport.hasNotificationAccess(context)) }
    var supported by remember { mutableStateOf(NowPlayingSupport.isSupported(context)) }
    var pendingStep by rememberSaveable { mutableStateOf<PendingAccessStep?>(null) }
    // Access is granted in system settings: re-check when the user comes back.
    LifecycleResumeEffect(Unit) {
        enabled = NowPlayingSupport.isEnabled(context)
        hasAccess = NowPlayingSupport.hasNotificationAccess(context)
        supported = NowPlayingSupport.isSupported(context)
        onPauseOrDispose { }
    }
    val openAccessSettings = {
        runCatching { context.startActivity(NowPlayingSupport.accessSettingsIntent(context)) }
            .recoverCatching { context.startActivity(NowPlayingSupport.accessListSettingsIntent()) }
        Unit
    }

    SettingToggleRow(
        title = stringResource(R.string.settings_now_playing_title),
        subtitle = stringResource(R.string.settings_now_playing_subtitle),
        checked = enabled,
        onCheckedChange = { checked ->
            if (checked) {
                pendingStep = PendingAccessStep.ENABLE
            } else {
                NowPlayingSupport.setEnabled(context, false)
                enabled = false
            }
        },
        // Can always be turned off; turning on needs a Now Playing app.
        enabled = supported || enabled,
        disabledHint = stringResource(R.string.settings_now_playing_unsupported),
    )

    val restricted = NowPlayingSupport.mayNeedRestrictedSettings(context)
    when {
        enabled && !supported -> NoteText(stringResource(R.string.settings_now_playing_unsupported), isWarning = true)
        enabled && !hasAccess -> SettingActionRow(
            title = stringResource(R.string.settings_now_playing_access_title),
            subtitle = if (restricted) {
                stringResource(R.string.settings_now_playing_access_missing) + "\n\n" +
                    stringResource(R.string.settings_now_playing_restricted_hint)
            } else {
                stringResource(R.string.settings_now_playing_access_missing)
            },
            actionLabel = stringResource(R.string.settings_now_playing_grant_access),
            onActionClick = { pendingStep = PendingAccessStep.OPEN_ACCESS_PAGE },
            secondaryActionLabel = if (restricted) stringResource(R.string.settings_now_playing_app_info) else null,
            onSecondaryActionClick = if (restricted) {
                {
                    runCatching { context.startActivity(NowPlayingSupport.appInfoIntent(context)) }
                    Unit
                }
            } else {
                null
            },
        )
        enabled -> NoteText(stringResource(R.string.settings_now_playing_active), isWarning = false)
        hasAccess -> SettingActionRow(
            title = stringResource(R.string.settings_now_playing_access_title),
            subtitle = stringResource(R.string.settings_now_playing_access_unused),
            actionLabel = stringResource(R.string.settings_now_playing_revoke_access),
            onActionClick = openAccessSettings,
        )
    }

    val step = pendingStep
    if (step != null) {
        AlertDialog(
            onDismissRequest = { pendingStep = null },
            title = { Text(stringResource(R.string.settings_now_playing_disclosure_title)) },
            text = {
                Text(
                    text = stringResource(R.string.settings_now_playing_disclosure_text) +
                        if (onlineCoverLookup) "\n\n" + stringResource(R.string.settings_now_playing_disclosure_covers) else "",
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingStep = null
                    if (step == PendingAccessStep.ENABLE) {
                        NowPlayingSupport.setEnabled(context, true)
                        enabled = true
                    }
                    if (!NowPlayingSupport.hasNotificationAccess(context)) openAccessSettings()
                }) { Text(stringResource(R.string.settings_now_playing_disclosure_continue)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingStep = null }) { Text(stringResource(R.string.settings_cancel)) }
            },
        )
    }
}

@Composable
private fun NoteText(text: String, isWarning: Boolean) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = if (isWarning) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
    )
}
