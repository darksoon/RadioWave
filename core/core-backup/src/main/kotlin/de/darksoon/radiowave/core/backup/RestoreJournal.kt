// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import android.util.AtomicFile
import android.util.Log
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** A restore that has begun: what is to be stored and what was there before. */
@Serializable
internal data class RestoreJournalEntry(
    val contents: BackupFile,
    val before: BackupFile,
    val mode: RestoreMode,
    /** Restoring failed: put [before] back instead of finishing it. */
    val undo: Boolean = false,
    /** How often a later app start has tried to finish it. */
    val attempts: Int = 0,
)

/**
 * The stores have no common transaction, so the plan is written down before the first of them is
 * changed. If the process dies in between, the next app start finishes the restore from here.
 */
internal class RestoreJournal(private val file: File) {
    private val atomicFile = AtomicFile(file)

    @Throws(IOException::class)
    fun write(entry: RestoreJournalEntry) {
        file.parentFile?.mkdirs()
        val stream = atomicFile.startWrite()
        try {
            stream.write(BackupReader.JSON.encodeToString(RestoreJournalEntry.serializer(), entry).toByteArray(Charsets.UTF_8))
            atomicFile.finishWrite(stream)
        } catch (e: IOException) {
            atomicFile.failWrite(stream)
            throw e
        }
    }

    fun read(): RestoreJournalEntry? = try {
        BackupReader.JSON.decodeFromString(RestoreJournalEntry.serializer(), atomicFile.readFully().toString(Charsets.UTF_8))
    } catch (_: FileNotFoundException) {
        // Died while writing the plan, so nothing was restored yet. The leftover has to go: it
        // looks like an unfinished restore, and the sync waits for that.
        clear()
        null
    } catch (e: IOException) {
        Log.w(LOG_TAG, "Restore journal unreadable", e)
        // Perhaps readable at the next start, but it must not block the sync forever.
        if (System.currentTimeMillis() - file.lastModified() > GIVE_UP_AFTER_MS) clear()
        null
    } catch (e: IllegalArgumentException) {
        // Never half written (AtomicFile); only possible from another app version.
        Log.w(LOG_TAG, "Restore journal not understood (${e.javaClass.simpleName})")
        clear()
        null
    }

    fun clear() = atomicFile.delete()

    private companion object {
        const val LOG_TAG = "RadioWaveBackup"
        const val GIVE_UP_AFTER_MS = 7 * 24 * 60 * 60 * 1000L
    }
}
