// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

import android.content.Context
import androidx.core.content.edit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** One download the cleanup removed. */
@Serializable
data class CleanedDownload(
    val title: String,
    val podcastTitle: String,
    val bytes: Long,
    val reason: CleanupReason,
    val atMs: Long,
)

/** What the cleanup removed, newest first; [unseen] of them the user has not acknowledged yet. */
@Serializable
data class CleanupHistory(
    val entries: List<CleanedDownload> = emptyList(),
    val unseen: Int = 0,
) {
    val unseenEntries: List<CleanedDownload> get() = entries.take(unseen)
}

/** Keeps the last [MAX_ENTRIES] removed downloads, so the user can see what is gone and why. */
class CleanupLog(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true }
    private val _history = MutableStateFlow(read())
    val history: StateFlow<CleanupHistory> = _history.asStateFlow()

    @Synchronized
    fun add(removed: List<CleanedDownload>) {
        if (removed.isEmpty()) return
        val current = _history.value
        val entries = (removed + current.entries).take(MAX_ENTRIES)
        write(CleanupHistory(entries, unseen = (current.unseen + removed.size).coerceAtMost(entries.size)))
    }

    @Synchronized
    fun markSeen() {
        if (_history.value.unseen > 0) write(_history.value.copy(unseen = 0))
    }

    private fun write(history: CleanupHistory) {
        prefs.edit { putString(KEY_HISTORY, json.encodeToString(CleanupHistory.serializer(), history)) }
        _history.value = history
    }

    private fun read(): CleanupHistory = prefs.getString(KEY_HISTORY, null)
        ?.let { raw -> runCatching { json.decodeFromString(CleanupHistory.serializer(), raw) }.getOrNull() }
        ?: CleanupHistory()

    companion object {
        const val MAX_ENTRIES = 50
        private const val PREFS_NAME = "podcast_cleanup_log"
        private const val KEY_HISTORY = "history"
    }
}
