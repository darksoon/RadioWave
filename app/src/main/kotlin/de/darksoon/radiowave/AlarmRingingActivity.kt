// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.os.Build
import android.os.Bundle
import android.text.format.DateFormat
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AlarmOff
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Snooze
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import de.darksoon.radiowave.auto.AlarmRinging
import de.darksoon.radiowave.core.ui.theme.RadioWaveTheme
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The ringing radio alarm over the lock screen: time, station and big "Snooze" / "Off"
 * buttons. Opened by the full-screen intent of the alarm notification (screen off or locked)
 * or by tapping that notification. Does not unlock the phone; closes itself when the alarm
 * ends any other way (notification button, timeout). State and buttons: [AlarmRinging].
 */
class AlarmRingingActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        showOverLockScreen()
        if (AlarmRinging.state.value == null) {
            // Stale notification tap or recreated after the alarm ended.
            finish()
            return
        }
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.CREATED) {
                AlarmRinging.state.collect { if (it == null) finish() }
            }
        }
        setContent {
            RadioWaveTheme(darkTheme = true) {
                val state by AlarmRinging.state.collectAsStateWithLifecycle()
                state?.let { current ->
                    AlarmRingingScreen(
                        state = current,
                        onSnooze = {
                            AlarmRinging.snooze(this)
                            finish()
                        },
                        onOff = {
                            AlarmRinging.off(this)
                            finish()
                        },
                    )
                }
            }
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        // Only while this screen is visible; the alarm ends after 10 minutes at the latest.
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

@Composable
private fun AlarmRingingScreen(state: AlarmRinging.State, onSnooze: () -> Unit, onOff: () -> Unit) {
    val context = LocalContext.current
    val locale = LocalConfiguration.current.locales[0]
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(1_000L - now % 1_000L)
        }
    }
    val time = DateFormat.format(
        DateFormat.getBestDateTimePattern(locale, if (DateFormat.is24HourFormat(context)) "HHmm" else "hmm"),
        Date(now),
    ).toString()
    val date = DateFormat.format(DateFormat.getBestDateTimePattern(locale, "EEEEdMMMM"), Date(now)).toString()
    val colors = MaterialTheme.colorScheme
    val buttonsEnabled = state.phase != AlarmRinging.Phase.STARTING

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(colors.primaryContainer, colors.background, colors.background))),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 28.dp, vertical = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.weight(0.6f))
            Text(
                text = time,
                style = MaterialTheme.typography.displayLarge.copy(fontSize = 88.sp, fontWeight = FontWeight.Light),
                color = colors.onBackground,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = date,
                style = MaterialTheme.typography.titleMedium,
                color = colors.onSurfaceVariant,
            )
            Spacer(Modifier.height(40.dp))
            Icon(
                imageVector = Icons.Filled.Radio,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(40.dp),
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = when (state.phase) {
                    AlarmRinging.Phase.PLAYING -> state.stationName?.takeIf { it.isNotBlank() }
                        ?: stringResource(R.string.alarm_screen_title)
                    else -> stringResource(R.string.alarm_screen_title)
                },
                style = MaterialTheme.typography.headlineSmall,
                color = colors.onBackground,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = stringResource(
                    when (state.phase) {
                        AlarmRinging.Phase.STARTING -> R.string.alarm_screen_starting
                        AlarmRinging.Phase.PLAYING -> R.string.alarm_screen_playing
                        AlarmRinging.Phase.TONE -> R.string.alarm_screen_tone
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            if (state.phase == AlarmRinging.Phase.STARTING) {
                Spacer(Modifier.height(16.dp))
                LinearProgressIndicator(modifier = Modifier.width(160.dp))
            }
            Spacer(Modifier.weight(1f))
            FilledTonalButton(
                onClick = onSnooze,
                enabled = buttonsEnabled,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(76.dp),
            ) {
                Icon(Icons.Filled.Snooze, contentDescription = null, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.alarm_screen_snooze, state.snoozeMinutes),
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            Spacer(Modifier.height(14.dp))
            Button(
                onClick = onOff,
                enabled = buttonsEnabled,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(76.dp),
            ) {
                Icon(Icons.Filled.AlarmOff, contentDescription = null, modifier = Modifier.size(28.dp))
                Spacer(Modifier.width(12.dp))
                Text(
                    text = stringResource(R.string.alarm_screen_off),
                    style = MaterialTheme.typography.titleLarge,
                )
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}
