// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.savedtracks

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.MusicApp
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.SavedTracksExport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

/**
 * Backs the "Saved songs" button/dialog, the player's "Save song" button and the search in the
 * chosen music app.
 */
@HiltViewModel
class SavedTracksViewModel @Inject constructor(
    private val repository: SavedTracksRepository,
    settingsRepository: SettingsRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val _hasError = MutableStateFlow(false)
    val hasError: StateFlow<Boolean> = _hasError.asStateFlow()

    val tracks: StateFlow<List<SavedTrack>> = repository.tracks
        .onEach { _hasError.value = false }
        .catch {
            _hasError.value = true
            emit(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Service for the song search (Settings). */
    val musicApp: StateFlow<MusicApp> = settingsRepository.data
        .map { it.musicApp }
        .distinctUntilChanged()
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            settingsRepository.initialSnapshotBlocking().musicApp,
        )

    private val exportChannel = Channel<Boolean>(Channel.BUFFERED)

    /** One value per finished export: true if the file was written. */
    val exportResults: Flow<Boolean> = exportChannel.receiveAsFlow()

    /** Writes the saved songs as CSV to a document the user just created. */
    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            val written = try {
                val csv = SavedTracksExport.toCsv(repository.tracks.first())
                withContext(Dispatchers.IO) {
                    // "wt": an existing, longer file must not keep its old end.
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(csv.toByteArray(Charsets.UTF_8)) }
                        ?: throw IOException("openOutputStream returned null")
                }
                true
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Storage full, document gone, unreadable list … the user gets a message either way.
                false
            }
            exportChannel.send(written)
        }
    }

    fun save(title: String, artist: String?, stationName: String) {
        launchSafely { repository.save(title, artist, stationName) }
    }

    fun remove(id: String) {
        launchSafely { repository.remove(id) }
    }

    fun clearAll() {
        launchSafely { repository.clear() }
    }

    private fun launchSafely(block: suspend () -> Unit): Job = viewModelScope.launch {
        try {
            block()
            _hasError.value = false
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _hasError.value = true
        }
    }
}
