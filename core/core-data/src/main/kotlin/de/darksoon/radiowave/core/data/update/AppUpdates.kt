// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.update

import android.app.Activity
import android.util.Log
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

data class AvailableUpdate(
    /** Identifies the version; closing the hint applies to this id only. */
    val id: String,
    val phase: Phase = Phase.AVAILABLE,
) {
    enum class Phase {
        AVAILABLE,

        /** The user agreed; the download runs in the background. */
        LOADING,

        /** Downloaded. Installing restarts the app, so only the user starts it. */
        READY,
    }
}

/**
 * Where this edition of the app gets its updates from. Each distribution flavor of the app
 * module has its own implementation; the Play edition contains no other way than Google Play.
 */
interface UpdateSource {
    /** The newer version known right now, or null. */
    val update: Flow<AvailableUpdate?>

    /** Looks for a new version, as often as the source allows. Failures change nothing. */
    suspend fun refresh()

    /** The user tapped the button of the hint. */
    suspend fun start(activity: Activity)
}

/** The "new version" hint on the home screen. */
@Singleton
class AppUpdates @Inject constructor(
    private val source: UpdateSource,
    private val store: UpdateStore,
    private val settingsRepository: SettingsRepository,
) {
    /** What the hint shows; null = no hint. */
    val hint: Flow<AvailableUpdate?> = combine(
        source.update,
        store.state.map { it.dismissedId }.distinctUntilChanged(),
        settingsRepository.data.map { it.updateHints }.distinctUntilChanged(),
    ) { update, dismissedId, enabled ->
        update.takeIf { enabled && it?.id != dismissedId }
    }.distinctUntilChanged()

    /** The app was opened. Asks nobody while the hint is turned off. */
    suspend fun refresh() = quietly("Looking for a new version failed") {
        if (settingsRepository.data.first().updateHints) source.refresh()
    }

    /** ✕: no more hint for this version. */
    suspend fun dismiss(update: AvailableUpdate) = quietly("Could not remember the closed hint") {
        store.update { it.copy(dismissedId = update.id) }
    }

    suspend fun start(activity: Activity) = quietly("Could not start the update") { source.start(activity) }

    private suspend fun quietly(message: String, block: suspend () -> Unit) {
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w("RadioWave", message, error)
        }
    }
}
