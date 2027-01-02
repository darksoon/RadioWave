// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.util.Log
import dagger.hilt.android.AndroidEntryPoint
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.player.RadioPlayerManager
import de.darksoon.radiowave.core.ui.shortcut.StationShortcuts
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Quick-settings tile: play/pause of the current or last station. Label = station name,
 * active while the radio plays.
 *
 * Pausing happens directly. Starting goes through [PlaybackTrampolineActivity] via
 * startActivityAndCollapse (a PendingIntent from Android 14 on): a tile click does not
 * reliably allow a foreground-service start from the background, and Android 17 only lets
 * a service play audio in the background when it was started while the app was visible.
 */
@AndroidEntryPoint
class PlaybackTileService : TileService() {
    @Inject
    lateinit var radioPlayerManager: RadioPlayerManager

    @Inject
    lateinit var settingsRepository: SettingsRepository

    private var listeningScope: CoroutineScope? = null

    override fun onStartListening() {
        super.onStartListening()
        listeningScope?.cancel()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        listeningScope = scope
        scope.launch {
            combine(
                radioPlayerManager.audibleState,
                settingsRepository.data.map { it.lastStationName }.distinctUntilChanged(),
            ) { state, lastName -> TileContent.from(state, lastName) }
                .distinctUntilChanged()
                .collect(::render)
        }
    }

    override fun onStopListening() {
        listeningScope?.cancel()
        listeningScope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        val state = radioPlayerManager.currentAudibleState
        if (state.isActiveRadio()) {
            radioPlayerManager.togglePlayPause()
            return
        }
        startPlayback()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    private fun startPlayback() {
        val intent = StationShortcuts.resumeIntent(this)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val pending = PendingIntent.getActivity(
                    this,
                    REQUEST_RESUME,
                    intent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                )
                startActivityAndCollapse(pending)
            } else {
                @Suppress("DEPRECATION")
                startActivityAndCollapse(intent)
            }
        } catch (error: RuntimeException) {
            Log.w(TAG, "Could not start playback from the tile", error)
        }
    }

    private fun render(content: TileContent) {
        val tile = qsTile ?: return
        tile.label = content.stationName ?: getString(R.string.tile_label)
        tile.state = if (content.active) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                content.active -> getString(R.string.tile_playing)
                content.stationName == null -> null
                else -> getString(R.string.tile_paused)
            }
        }
        tile.contentDescription = content.stationName ?: getString(R.string.tile_label)
        tile.updateTile()
    }

    private data class TileContent(val stationName: String?, val active: Boolean) {
        companion object {
            fun from(state: PlayerState, lastName: String?): TileContent = TileContent(
                stationName = (state.currentStation?.name ?: lastName)?.trim()?.takeIf { it.isNotEmpty() },
                active = state.isActiveRadio(),
            )
        }
    }

    companion object {
        private const val TAG = "PlaybackTile"
        private const val REQUEST_RESUME = 7301

        /** Lets System UI refresh the tile after a playback change outside of it. */
        fun requestUpdate(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, PlaybackTileService::class.java))
            }
        }
    }
}

private fun PlayerState.isActiveRadio(): Boolean = isPlaying || isLoading || isBuffering
