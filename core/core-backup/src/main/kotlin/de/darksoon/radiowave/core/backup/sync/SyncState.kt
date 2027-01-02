// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import android.util.AtomicFile
import de.darksoon.radiowave.core.backup.BackupReader
import kotlinx.serialization.Serializable
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/** What this device remembers between two syncs. Without a file the sync is off. */
@Serializable
internal data class SyncState(
    /** The pairing code, see [SyncSecret]. */
    val code: String,
    /** Newest version seen. The server must never offer an older one. */
    val version: Long = 0L,
    /** [SyncBase]; null until the first sync is complete. */
    val baseLocal: SyncDocument? = null,
    val baseRemote: SyncDocument? = null,
    /** End of the first and every later complete sync. */
    val syncedAtMs: Long = 0L,
    /** The box may not be there yet: this device makes it. */
    val isNew: Boolean = false,
    /** Fingerprints of the blocks up to [version], see [SyncBox.previous]. */
    val blocks: List<String> = emptyList(),
    /** See [SyncLocalData.marks]: whether these are still the stores that [baseLocal] is about. */
    val marks: List<Int> = emptyList(),
    val pending: SyncPending? = null,
) {
    val base: SyncBase? get() = if (baseLocal != null && baseRemote != null) SyncBase(baseLocal, baseRemote) else null
}

/**
 * A block on its way to the server. When the answer is lost, the next sync finds out with it that
 * the block arrived, and that what it finds in the box are its own changes.
 */
@Serializable
internal data class SyncPending(val block: String, val local: SyncDocument, val remote: SyncDocument)

/** In the app's private folder that Android never backs up: the code must not leave the device unnoticed. */
internal class SyncStateFile(private val file: File) {
    private val atomicFile = AtomicFile(file)

    /** Null when the sync is off. Throws [IOException] when the file is there but can't be read. */
    @Throws(IOException::class)
    fun read(): SyncState? = try {
        BackupReader.JSON.decodeFromString(SyncState.serializer(), atomicFile.readFully().toString(Charsets.UTF_8))
    } catch (_: FileNotFoundException) {
        null
    } catch (e: IllegalArgumentException) {
        // Without the message: it would quote the contents.
        throw IOException("Sync state not understood (${e.javaClass.simpleName})")
    }

    @Throws(IOException::class)
    fun write(state: SyncState) {
        file.parentFile?.mkdirs()
        val stream = atomicFile.startWrite()
        try {
            stream.write(BackupReader.JSON.encodeToString(SyncState.serializer(), state).toByteArray(Charsets.UTF_8))
            atomicFile.finishWrite(stream)
        } catch (e: IOException) {
            atomicFile.failWrite(stream)
            throw e
        }
    }

    fun delete() = atomicFile.delete()
}
