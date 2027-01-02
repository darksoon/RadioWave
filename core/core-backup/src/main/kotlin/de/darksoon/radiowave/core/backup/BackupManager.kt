// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.InputStream

sealed interface BackupCreateResult {
    /** [withoutSongs]: the saved songs can't be read and are not in the file. */
    class Created(val json: String, val withoutSongs: Boolean) : BackupCreateResult

    /** More than this app would read back. */
    data object TooLarge : BackupCreateResult
    data object Failed : BackupCreateResult
}

sealed interface RestoreResult {
    /** [notAdded]: valid entries for which there was no room. */
    data class Restored(val notAdded: Int) : RestoreResult

    /** Nothing has changed. */
    data object Unchanged : RestoreResult

    /** Neither finished nor undone, e.g. storage full: the next app start does it. */
    data object Pending : RestoreResult
}

/**
 * Creates and restores full backups. A restore happens completely or not at all: each store
 * changes in one step, the state before is kept, and an error puts it back. Should the process
 * die in between, [finishInterrupted] completes it (see [RestoreJournal]).
 */
class BackupManager internal constructor(
    /** In this order; the podcast store last, since deleted podcasts can't be brought back in full. */
    private val stores: List<BackupStore>,
    private val journal: RestoreJournal,
    private val appVersion: String,
    /** Alarm and the like follow the restored settings. */
    private val onRestored: suspend () -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val mutex get() = StoresLock.mutex

    suspend fun create(sections: Set<BackupSection>): BackupCreateResult = withContext(Dispatchers.IO) {
        try {
            var withoutSongs = false
            var file = BackupFile(createdAtMs = now(), appVersion = appVersion)
            for (store in stores) {
                file = try {
                    store.read(file, sections, complete = false)
                } catch (e: Exception) {
                    // A damaged list of saved songs must not prevent the backup of everything else.
                    if (e is CancellationException || store !is SavedSongsStore) throw e
                    withoutSongs = true
                    file
                }
            }
            val json = BackupReader.JSON.encodeToString(BackupFile.serializer(), file)
            if (json.toByteArray(Charsets.UTF_8).size > BackupReader.MAX_BYTES) {
                BackupCreateResult.TooLarge
            } else {
                BackupCreateResult.Created(json, withoutSongs)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Could not create the backup", e)
            BackupCreateResult.Failed
        }
    }

    /** Checks a file and tells what is in it; changes nothing. */
    suspend fun read(open: () -> InputStream?): BackupReadResult = withContext(Dispatchers.IO) {
        try {
            open()?.use { BackupReader(now).read(it) } ?: BackupReadResult.Unreadable
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Whatever the app behind the file throws (gone, no permission, broken provider).
            Log.w(LOG_TAG, "Backup file not readable (${e.javaClass.simpleName})")
            BackupReadResult.Unreadable
        }
    }

    /** [contents] from [read]; not cancelled when the screen goes away. */
    suspend fun restore(contents: BackupFile, mode: RestoreMode): RestoreResult =
        withContext(NonCancellable + Dispatchers.IO) {
            mutex.withLock {
                val entry = try {
                    val before = stores.fold(BackupFile()) { file, store -> store.read(file, contents.sections, complete = true) }
                    RestoreJournalEntry(contents, before, mode).also(journal::write)
                } catch (e: Exception) {
                    Log.w(LOG_TAG, "Restore not started", e)
                    runCatching { journal.clear() }
                    return@withLock RestoreResult.Unchanged
                }
                carryOut(entry)
            }
        }

    /** At app start: completes a restore (or its undoing) the process did not survive. */
    suspend fun finishInterrupted() = withContext(NonCancellable + Dispatchers.IO) {
        mutex.withLock {
            val entry = journal.read() ?: return@withLock
            if (entry.attempts >= 2 * MAX_ATTEMPTS) {
                // Neither way works; better a start that works than an app that crashes forever.
                Log.w(LOG_TAG, "Giving up on an interrupted restore")
                journal.clear()
                return@withLock
            }
            // Counted first: should this very restore crash the app again and again, go back to
            // the state before instead of trying to finish it.
            val counted = entry.copy(attempts = entry.attempts + 1, undo = entry.undo || entry.attempts >= MAX_ATTEMPTS)
            if (runCatching { journal.write(counted) }.isFailure) return@withLock
            if (counted.undo) undo(counted) else carryOut(counted)
        }
    }

    private suspend fun carryOut(entry: RestoreJournalEntry): RestoreResult {
        val notAdded = try {
            stores.sumOf { it.write(entry.contents, entry.mode) }
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Restore failed, putting everything back", e)
            return undo(entry)
        }
        journal.clear()
        afterwards()
        return RestoreResult.Restored(notAdded)
    }

    private suspend fun undo(entry: RestoreJournalEntry): RestoreResult = try {
        stores.asReversed().forEach { it.write(entry.before, RestoreMode.UNDO) }
        journal.clear()
        afterwards()
        RestoreResult.Unchanged
    } catch (e: Exception) {
        Log.w(LOG_TAG, "Could not put everything back yet", e)
        runCatching { journal.write(entry.copy(undo = true)) }
        RestoreResult.Pending
    }

    private suspend fun afterwards() {
        runCatching { onRestored() }.onFailure { Log.w(LOG_TAG, "Alarm not planned after the restore", it) }
    }

    private companion object {
        const val LOG_TAG = "RadioWaveBackup"
        const val MAX_ATTEMPTS = 3
    }
}
