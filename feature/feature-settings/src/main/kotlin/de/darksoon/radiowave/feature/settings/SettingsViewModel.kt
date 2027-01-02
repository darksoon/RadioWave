// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.playlist.PlaylistParser
import de.darksoon.radiowave.core.data.policy.StationInputValidator
import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.data.repository.CoverArtRepository
import de.darksoon.radiowave.core.data.repository.CustomStationRepository
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.OfflineFirstStationRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.SongHistoryRepository
import de.darksoon.radiowave.core.data.repository.StationMirrorRepository
import de.darksoon.radiowave.core.model.FavoritesImportOutcome
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.MissedAlarms
import de.darksoon.radiowave.core.model.MusicApp
import de.darksoon.radiowave.core.data.update.WhatsNew
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.update.AppVersion
import java.io.BufferedReader
import java.io.StringReader
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Outcome of a playlist import, used to summarize the result to the user. */
data class PlaylistImportResult(
    val imported: Int,
    /** All skipped entries (invalid, duplicate, over the cap), including [blocked]. */
    val skipped: Int,
    val totalFound: Int,
    /** Subset of [skipped] rejected by the content-policy blocklist. */
    val blocked: Int = 0,
)

/** Outcome of writing a favorites backup. */
enum class FavoritesExportResult {
    SAVED,

    /** Everything but the saved songs: their list can't be read. */
    SAVED_WITHOUT_SONGS,
    FAILED,
}

@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val recentRepository: RecentRepository,
    private val stationRepository: OfflineFirstStationRepository,
    private val settingsRepository: SettingsRepository,
    private val favoriteRepository: FavoriteRepository,
    private val customStationRepository: CustomStationRepository,
    private val coverArtRepository: CoverArtRepository,
    private val stationMirrorRepository: StationMirrorRepository,
    private val songHistoryRepository: SongHistoryRepository,
    whatsNew: WhatsNew,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    /** Version before the last update; "What's new" lists the same points as after it. */
    val updatedFrom: StateFlow<AppVersion?> = whatsNew.updatedFrom
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Live progress of the local station-directory mirror sync (settings UI). */
    val mirrorSyncState: StateFlow<StationMirrorRepository.SyncState> = stationMirrorRepository.syncState

    /** Snapshot of all settings — observed reactively by the UI. */
    val settings: StateFlow<AppSettingsState> = settingsRepository.data
        .stateIn(viewModelScope, SharingStarted.Eagerly, settingsRepository.initialSnapshotBlocking())

    // Setters — thin wrappers around SettingsRepository. UI dispatches onChange events here.
    fun setVisualizerEnabled(v: Boolean) = viewModelScope.launch { settingsRepository.setVisualizerEnabled(v) }
    fun setPauseForNavigation(v: Boolean) = viewModelScope.launch { settingsRepository.setPauseForNavigation(v) }
    fun setWifiAudioQuality(v: String) = viewModelScope.launch { settingsRepository.setWifiAudioQuality(v) }
    fun setMobileAudioQuality(v: String) = viewModelScope.launch { settingsRepository.setMobileAudioQuality(v) }
    fun setThemeMode(v: String) = viewModelScope.launch { settingsRepository.setThemeMode(v) }
    fun setAppLanguage(v: String) = viewModelScope.launch { settingsRepository.setAppLanguage(v) }
    fun setDynamicColors(v: Boolean) = viewModelScope.launch { settingsRepository.setDynamicColors(v) }
    fun setShowMiniplayerMetadata(v: Boolean) = viewModelScope.launch { settingsRepository.setShowMiniplayerMetadata(v) }
    fun setKeepScreenOnFullscreen(v: Boolean) = viewModelScope.launch { settingsRepository.setKeepScreenOnFullscreen(v) }
    fun setShowQuickToasts(v: Boolean) = viewModelScope.launch { settingsRepository.setShowQuickToasts(v) }
    fun setShowInsecureStreams(v: Boolean) = viewModelScope.launch { settingsRepository.setShowInsecureStreams(v) }
    fun setNotificationShowPlayPause(v: Boolean) = viewModelScope.launch { settingsRepository.setNotificationShowPlayPause(v) }
    fun setNotificationShowStop(v: Boolean) = viewModelScope.launch { settingsRepository.setNotificationShowStop(v) }
    fun setNotificationShowPrevious(v: Boolean) = viewModelScope.launch { settingsRepository.setNotificationShowPrevious(v) }
    fun setNotificationShowNext(v: Boolean) = viewModelScope.launch { settingsRepository.setNotificationShowNext(v) }
    fun setNotificationShowSaveSong(v: Boolean) = viewModelScope.launch { settingsRepository.setNotificationShowSaveSong(v) }
    fun setMusicApp(v: MusicApp) = viewModelScope.launch { settingsRepository.setMusicApp(v) }
    fun setDefaultAudioQuality(v: String) = viewModelScope.launch { settingsRepository.setDefaultAudioQuality(v) }
    fun setEqPreset(v: String) = viewModelScope.launch { settingsRepository.setEqPreset(v) }
    fun setAllowMobileData(v: Boolean) = viewModelScope.launch { settingsRepository.setAllowMobileData(v) }
    fun setBufferProfile(v: String) = viewModelScope.launch { settingsRepository.setBufferProfile(v) }
    fun setRewindEnabled(v: Boolean) = viewModelScope.launch { settingsRepository.setRewindEnabled(v) }
    fun setRewindWindowMinutes(v: Int) = viewModelScope.launch { settingsRepository.setRewindWindowMinutes(v) }
    fun setRewindWhilePaused(v: Boolean) = viewModelScope.launch { settingsRepository.setRewindWhilePaused(v) }
    fun setTimeshiftGuard(v: Boolean) = viewModelScope.launch { settingsRepository.setTimeshiftGuard(v) }
    fun setThermalMode(v: Boolean) = viewModelScope.launch { settingsRepository.setThermalMode(v) }
    fun setPreloadNeighbors(v: Boolean) = viewModelScope.launch { settingsRepository.setPreloadNeighbors(v) }
    fun setAutoPlayOnAndroidAutoConnect(v: Boolean) = viewModelScope.launch { settingsRepository.setAutoPlayOnAndroidAutoConnect(v) }
    fun setResumeOnMediaButton(v: Boolean) = viewModelScope.launch { settingsRepository.setResumeOnMediaButton(v) }

    // Radio alarm ("Wecker"). Registration with AlarmManager follows the settings (RadioWaveApp).
    /** Favorites to choose the alarm station from. */
    val alarmStations: StateFlow<List<Station>> = favoriteRepository.getFavorites()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    fun setAlarmEnabled(v: Boolean) = viewModelScope.launch {
        switchAlarm(context, v, settingsRepository::setAlarmEnabled)
    }
    fun setAlarmTime(hour: Int, minute: Int) = viewModelScope.launch { settingsRepository.setAlarmTime(hour, minute) }
    fun setAlarmDays(mask: Int) = viewModelScope.launch { settingsRepository.setAlarmDays(mask) }
    fun setAlarmStationUuid(uuid: String?) = viewModelScope.launch { settingsRepository.setAlarmStationUuid(uuid) }
    fun setAlarmRampUp(v: Boolean) = viewModelScope.launch { settingsRepository.setAlarmRampUp(v) }
    fun setAlarmSnoozeMinutes(minutes: Int) = viewModelScope.launch { settingsRepository.setAlarmSnoozeMinutes(minutes) }
    fun setAlarmVolumePercent(percent: Int) = viewModelScope.launch { settingsRepository.setAlarmVolumePercent(percent) }
    fun setAlarmSpeaker(v: Boolean) = viewModelScope.launch { settingsRepository.setAlarmSpeaker(v) }
    fun canScheduleExactAlarms(): Boolean = AlarmScheduler.canScheduleExact(context)
    fun canUseFullScreenAlarm(): Boolean = AlarmScheduler.canUseFullScreenIntent(context)
    fun fullScreenAlarmSettingsIntent(): android.content.Intent? = AlarmScheduler.fullScreenIntentSettingsIntent(context)

    /** A radio alarm that did not ring and the user hasn't acknowledged yet. */
    fun missedAlarm(): MissedAlarms.Missed? = MissedAlarms.missed(context)
    fun dismissMissedAlarm() = MissedAlarms.dismiss(context)
    fun exactAlarmSettingsIntent(): android.content.Intent? = AlarmScheduler.exactAlarmSettingsIntent(context)
    fun setAutoPlayOnAppStart(v: Boolean) = viewModelScope.launch { settingsRepository.setAutoPlayOnAppStart(v) }
    fun setRestoreLastView(v: Boolean) = viewModelScope.launch { settingsRepository.setRestoreLastView(v) }
    fun setLimitAndroidAutoQuality(v: Boolean) = viewModelScope.launch { settingsRepository.setLimitAndroidAutoQuality(v) }
    fun setConfirmRemoveFavorite(v: Boolean) = viewModelScope.launch { settingsRepository.setConfirmRemoveFavorite(v) }
    fun setUpdateHints(v: Boolean) = viewModelScope.launch { settingsRepository.setUpdateHints(v) }
    fun setReportStationClicks(v: Boolean) = viewModelScope.launch { settingsRepository.setReportStationClicks(v) }
    fun setOnlineCoverLookup(v: Boolean) = viewModelScope.launch { settingsRepository.setOnlineCoverLookup(v) }
    fun setAskAfterCrash(v: Boolean) = viewModelScope.launch { settingsRepository.setAskAfterCrash(v) }
    fun setHomepageLogoLookup(v: Boolean) = viewModelScope.launch { settingsRepository.setHomepageLogoLookup(v) }
    fun setSongHistoryEnabled(v: Boolean) = viewModelScope.launch { settingsRepository.setSongHistoryEnabled(v) }

    /** Deletes the whole local song history (all stations). */
    fun clearSongHistory() = viewModelScope.launch { songHistoryRepository.clear() }
    fun setStationMirrorEnabled(v: Boolean) = viewModelScope.launch {
        settingsRepository.setStationMirrorEnabled(v)
        // First enable → kick off the initial download right away so the user sees
        // the mirror fill instead of waiting for the next app start.
        if (v) stationMirrorRepository.syncNow()
    }
    fun setStationMirrorIntervalHours(v: Int) = viewModelScope.launch { settingsRepository.setStationMirrorIntervalHours(v) }
    fun setStationMirrorWifiOnly(v: Boolean) = viewModelScope.launch { settingsRepository.setStationMirrorWifiOnly(v) }
    fun syncStationMirrorNow() = viewModelScope.launch { stationMirrorRepository.syncNow() }

    fun clearHistory() {
        viewModelScope.launch {
            recentRepository.clearHistory()
        }
    }

    fun clearStationCache() {
        viewModelScope.launch {
            stationMirrorRepository.clearCachedStations()
            // Also clear the in-memory search cache so results are visibly gone
            stationRepository.clearSearchCache()
            // ... and the in-memory cover-art cache (was never wired here — audit
            // 2026-07-18, M1).
            coverArtRepository.clearCache()
        }
    }

    /**
     * Writes a backup of the favorites to [uri], the file the user just created. Finished even
     * when the screen is rotated or left meanwhile: an empty file would pass for a backup.
     */
    fun exportFavorites(uri: Uri, onResult: (FavoritesExportResult) -> Unit) {
        viewModelScope.launch {
            withContext(NonCancellable) { onResult(writeFavorites(uri)) }
        }
    }

    private suspend fun writeFavorites(uri: Uri): FavoritesExportResult = try {
        val backup = favoriteRepository.exportFavorites()
        withContext(Dispatchers.IO) {
            // "wt": a longer file that is overwritten must not keep its old end.
            context.contentResolver.openOutputStream(uri, "wt")?.use { stream ->
                stream.write(backup.json.toByteArray(Charsets.UTF_8))
            } ?: error("openOutputStream returned null")
        }
        if (backup.savedTracksMissing) FavoritesExportResult.SAVED_WITHOUT_SONGS else FavoritesExportResult.SAVED
    } catch (e: Exception) {
        Log.w("RadioWave", "Favorites could not be exported", e)
        FavoritesExportResult.FAILED
    }

    /** Parses and merges [json] (read by the caller from the SAF `OpenDocument` result). */
    fun importFavorites(json: String, onResult: (FavoritesImportOutcome) -> Unit) {
        viewModelScope.launch {
            onResult(favoriteRepository.importFavoritesJson(json))
        }
    }

    /**
     * Reads a picked import file as text, or null if it can't be opened or exceeds
     * [StationInputValidator.MAX_IMPORT_BYTES] (enforced while reading, so a huge file
     * is never buffered completely). Blocking — call from an IO dispatcher.
     */
    fun readImportText(uri: Uri): String? = runCatching {
        context.contentResolver.openInputStream(uri)?.use { StationInputValidator.readBoundedText(it) }
    }.getOrNull()

    /**
     * Imports custom stations from an M3U/M3U8/PLS playlist file picked via SAF.
     * Every entry goes through [StationInputValidator] — the same gate as the manual
     * "add custom station" flow and the favorites JSON import — and is skipped
     * individually if invalid or blocked. Dedupes both within the playlist itself and
     * against custom stations and favorites that already exist; at most
     * [StationInputValidator.MAX_IMPORT_ENTRIES] entries are imported.
     *
     * Never throws — file I/O and parsing errors (including an oversized file) are
     * treated as "no entries found" so a bad file can't crash the caller.
     */
    suspend fun importPlaylist(uri: Uri): PlaylistImportResult {
        val entries = withContext(Dispatchers.IO) {
            runCatching {
                readImportText(uri)?.let { text ->
                    PlaylistParser.parse(queryFileName(uri), BufferedReader(StringReader(text)))
                }
            }.getOrNull().orEmpty()
        }

        if (entries.isEmpty()) {
            return PlaylistImportResult(imported = 0, skipped = 0, totalFound = 0)
        }

        val existingUrls = (customStationRepository.getCustomStations().first() + favoriteRepository.getFavorites().first())
            .map { it.streamUrl }
            .toSet()
        val seenUrlsInBatch = mutableSetOf<String>()
        var imported = 0
        var skipped = (entries.size - StationInputValidator.MAX_IMPORT_ENTRIES).coerceAtLeast(0)
        var blocked = 0
        for (entry in entries.take(StationInputValidator.MAX_IMPORT_ENTRIES)) {
            val candidate = Station(
                uuid = "custom-${UUID.randomUUID()}",
                name = entry.name,
                streamUrl = entry.streamUrl,
            )
            val station = when (val result = StationInputValidator.validate(candidate)) {
                is StationInputValidator.Result.Valid -> result.station
                StationInputValidator.Result.Invalid -> {
                    skipped++
                    continue
                }
                StationInputValidator.Result.Blocked -> {
                    skipped++
                    blocked++
                    continue
                }
            }
            if (!seenUrlsInBatch.add(station.streamUrl) || station.streamUrl in existingUrls) {
                skipped++
                continue
            }
            customStationRepository.addCustomStation(station)
            favoriteRepository.toggleFavorite(station.copy(isFavorite = false))
            imported++
        }
        return PlaylistImportResult(imported = imported, skipped = skipped, totalFound = entries.size, blocked = blocked)
    }

    /** Best-effort display name lookup for a SAF `Uri`, used for format detection by extension. */
    private fun queryFileName(uri: Uri): String? {
        if (uri.scheme != "content") return uri.lastPathSegment
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                val nameIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (nameIndex >= 0 && cursor.moveToFirst()) cursor.getString(nameIndex) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }
}
