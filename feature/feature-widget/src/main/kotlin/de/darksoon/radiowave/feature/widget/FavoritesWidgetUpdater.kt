// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.widget

import android.content.Context
import android.util.Log
import androidx.glance.appwidget.GlanceAppWidgetManager
import androidx.glance.appwidget.updateAll
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Pushes favorites and playback changes to placed widgets. Event-driven, no polling: it
 * listens to the same flows the app UI uses and only calls into Glance when the mapped
 * widget state really changed and at least one widget is on the home screen.
 *
 * While a Glance session is open the widget composition also collects the state itself;
 * this updater covers the time after the session went idle (and the first frame after a
 * process start, which replaces a possibly stale "playing" header).
 */
@Singleton
class FavoritesWidgetUpdater @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val favoriteRepository: FavoriteRepository,
    private val settingsRepository: SettingsRepository,
    private val radioPlayerManager: RadioPlayerManager,
) {
    private var job: Job? = null

    fun start(scope: CoroutineScope) {
        if (job?.isActive == true) return
        job = scope.launch {
            FavoritesWidgetData.state(favoriteRepository, settingsRepository, radioPlayerManager)
                // Station start goes idle -> connecting -> playing within a second; one
                // widget update for the burst is enough.
                .debounce(UPDATE_DEBOUNCE_MS)
                .collect { updateIfPlaced() }
        }
    }

    private suspend fun updateIfPlaced() {
        runCatching {
            val ids = GlanceAppWidgetManager(context).getGlanceIds(FavoritesWidget::class.java)
            if (ids.isNotEmpty()) FavoritesWidget().updateAll(context)
        }.onFailure { error -> Log.w(TAG, "Widget update skipped", error) }
    }

    private companion object {
        const val TAG = "FavoritesWidget"
        const val UPDATE_DEBOUNCE_MS = 600L
    }
}
