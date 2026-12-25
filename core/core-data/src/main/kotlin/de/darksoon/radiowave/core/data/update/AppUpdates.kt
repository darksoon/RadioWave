// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.update

import android.app.Activity
import android.util.Log
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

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
class AppUpdates internal constructor(
    private val source: UpdateSource,
    private val store: UpdateStore,
    private val settingsRepository: SettingsRepository,
    /** Lives as long as the process. */
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(source: UpdateSource, store: UpdateStore, settingsRepository: SettingsRepository) :
        this(source, store, settingsRepository, CoroutineScope(SupervisorJob() + Dispatchers.IO))

    /** Closed while the update was loading or ready: hidden until the app is left. */
    private val hiddenId = MutableStateFlow<String?>(null)

    /** What the hint shows; null = no hint. */
    val hint: Flow<AvailableUpdate?> = combine(
        source.update,
        store.state.map { it.dismissedId }.distinctUntilChanged(),
        settingsRepository.data.map { it.updateHints }.distinctUntilChanged(),
        hiddenId,
    ) { update, dismissedId, enabled, hiddenId ->
        update.takeIf { enabled && it?.id != dismissedId && it?.id != hiddenId }
    }.distinctUntilChanged()

    /**
     * The app was opened. Asks nobody while the hint is turned off. Goes on when the caller is
     * cancelled (app left, device turned): a source with a daily limit has used up its day by
     * then, so its answer must not be lost.
     */
    suspend fun refresh() {
        scope.launch {
            quietly("Looking for a new version failed") {
                if (settingsRepository.data.first().updateHints) source.refresh()
            }
        }.join()
    }

    /** The app is no longer visible. */
    fun onAppLeft() {
        hiddenId.value = null
    }

    /**
     * ✕: no more hint for this version. Once the user has agreed to the download it only hides
     * the hint for now; otherwise nothing would ever offer to install what was downloaded.
     */
    suspend fun dismiss(update: AvailableUpdate) = quietly("Could not remember the closed hint") {
        if (update.phase == AvailableUpdate.Phase.AVAILABLE) {
            store.update { it.copy(dismissedId = update.id) }
        } else {
            hiddenId.value = update.id
        }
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
