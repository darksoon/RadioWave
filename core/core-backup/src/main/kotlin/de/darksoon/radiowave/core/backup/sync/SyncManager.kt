// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import android.util.Log
import de.darksoon.radiowave.core.backup.BackupReader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.security.SecureRandom

enum class SyncResult {
    OK,

    /** No connection or a server error; tried again later. */
    FAILED,

    /** The server takes no more today. */
    BUSY,

    /** More data than fits into a box. */
    TOO_LARGE,

    /** Another device has a newer app; this one has to be updated first. */
    NEEDS_UPDATE,

    /** The box holds something no paired device wrote, or an older state. Nothing was changed here. */
    NOT_TRUSTED,

    /** Another device ended the sync, or the box was not used for a year. Now off here; all data stays. */
    ENDED,

    /** When pairing: not a code, or there is no box for it. */
    UNKNOWN_CODE,
    OFF,
}

sealed interface SyncStatus {
    /** Not read yet. */
    data object Unknown : SyncStatus
    data object Off : SyncStatus

    /** [lastResult] is null until the first sync of this process. */
    data class On(val syncedAtMs: Long, val isRunning: Boolean, val lastResult: SyncResult?) : SyncStatus
}

/**
 * Keeps the devices of one user in step through an encrypted box on the server. One sync: load the
 * box, merge it with what changed here ([SyncMerge]), store the result, take it over on this
 * device. Any step may fail or be repeated: nothing is lost, the next sync continues from the last
 * complete one.
 */
class SyncManager internal constructor(
    private val local: SyncLocalData,
    private val server: SyncServer,
    private val stateFile: SyncStateFile,
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private val mutex = Mutex()
    private val mutableStatus = MutableStateFlow<SyncStatus>(SyncStatus.Unknown)
    val status: StateFlow<SyncStatus> = mutableStatus.asStateFlow()

    /** Reads at the app start whether the sync is on. */
    suspend fun loadStatus() = locked { show(stateFile.read(), null) }

    /** The code for another device; null when the sync is off. */
    suspend fun pairingCode(): String? = locked { stateFile.read()?.code }

    /** Switches the sync on with a new box that holds the data of this device. */
    suspend fun create(): SyncResult = start(SyncSecret.create(random), isNew = true)

    /** Switches the sync on with the box of another device. The data of both is put together. */
    suspend fun join(code: String): SyncResult = SyncSecret.fromCode(code)?.let { start(it, isNew = false) } ?: SyncResult.UNKNOWN_CODE

    private suspend fun start(secret: SyncSecret, isNew: Boolean): SyncResult = locked {
        // A file that can't be read would otherwise keep the sync from ever being set up again.
        if (runCatching { stateFile.read() }.getOrNull() != null) return@locked SyncResult.FAILED
        val state = SyncState(secret.code)
        // Remembered first: should the process die after the box was made, the next sync finds it.
        if (isNew) stateFile.write(state)
        val result = run(state, secret, isNew)
        if (result != SyncResult.OK && stateFile.read()?.base == null) {
            if (isNew) server.delete(secret)
            stateFile.delete()
        }
        show(stateFile.read(), result)
        if (result == SyncResult.ENDED) SyncResult.UNKNOWN_CODE else result
    }

    suspend fun sync(): SyncResult = locked {
        val state = stateFile.read()
        val secret = state?.let { SyncSecret.fromCode(it.code) }
        if (state == null || secret == null) {
            show(null, null)
            return@locked SyncResult.OFF
        }
        mutableStatus.value = SyncStatus.On(state.syncedAtMs, isRunning = true, lastResult = null)
        // No base: making the box was interrupted; it may or may not exist.
        val result = run(state, secret, isNew = state.base == null)
        if (result == SyncResult.ENDED) stateFile.delete()
        show(stateFile.read(), result)
        result
    }

    /** Switches the sync off on this device only. */
    suspend fun leave() = locked {
        stateFile.delete()
        show(null, null)
    }

    /** Deletes the box: ends the sync for all devices. Their data stays. False: no connection, still on. */
    suspend fun deleteEverywhere(): Boolean = locked {
        val secret = stateFile.read()?.let { SyncSecret.fromCode(it.code) }
        val isGone = secret == null || server.delete(secret) == SyncAnswer.Missing
        if (isGone) {
            stateFile.delete()
            show(null, null)
        }
        isGone
    }

    private suspend fun run(start: SyncState, secret: SyncSecret, isNew: Boolean): SyncResult = try {
        exchange(start, secret, isNew)
    } catch (e: CancellationException) {
        throw e
    } catch (e: SyncContentException) {
        Log.w(LOG_TAG, "Box refused: ${e.message}")
        SyncResult.NOT_TRUSTED
    } catch (e: Exception) {
        // Only the kind: messages of parsers quote the contents.
        Log.w(LOG_TAG, "Sync failed (${e.javaClass.simpleName})")
        SyncResult.FAILED
    }

    private suspend fun exchange(start: SyncState, secret: SyncSecret, isNew: Boolean): SyncResult {
        val cipher = SyncCipher(secret, random)
        repeat(MAX_ROUNDS) {
            val base = start.base
            var version = 0L
            val remote = when (val answer = server.load(secret, start.version.takeIf { base != null })) {
                is SyncAnswer.Block -> {
                    if (answer.version < start.version) throw SyncContentException("older than before")
                    version = answer.version
                    val text = cipher.decrypt(answer.bytes, answer.version)
                    parse(text) ?: return SyncResult.NEEDS_UPDATE
                }
                SyncAnswer.NotModified -> {
                    version = start.version
                    base!!.remote
                }
                SyncAnswer.Missing -> if (isNew) null else return SyncResult.ENDED
                else -> return answer.toResult()
            }
            val snapshot = local.read()
            val merged = if (remote == null) SyncMerge.merge(null, snapshot, SyncDocument()) else SyncMerge.merge(base, snapshot, remote)
            if (merged != remote) {
                val block = cipher.encrypt(BackupReader.JSON.encodeToString(SyncDocument.serializer(), merged), version + 1)
                when (val answer = server.store(secret, block, replaces = version)) {
                    is SyncAnswer.Stored -> version = answer.version
                    SyncAnswer.Conflict -> return@repeat
                    SyncAnswer.Missing -> return if (isNew) SyncResult.FAILED else SyncResult.ENDED
                    else -> return answer.toResult()
                }
            }
            // From here on to the end, also when the screen that started it goes away.
            withContext(NonCancellable) {
                val baseLocal = if (snapshot == base?.local && merged == base.remote) snapshot else local.apply(snapshot, merged)
                stateFile.write(SyncState(secret.code, version, baseLocal, merged, now()))
            }
            return SyncResult.OK
        }
        return SyncResult.FAILED
    }

    /** Null when a newer app wrote it. */
    private fun parse(text: String): SyncDocument? = try {
        val version = BackupReader.JSON.decodeFromString(Header.serializer(), text).version
        if (version > SyncDocument.CURRENT_VERSION) null else BackupReader.JSON.decodeFromString(SyncDocument.serializer(), text)
    } catch (e: IllegalArgumentException) {
        throw SyncContentException("not understood (${e.javaClass.simpleName})")
    }

    @kotlinx.serialization.Serializable
    private class Header(val version: Int)

    private fun SyncAnswer.toResult() = when (this) {
        SyncAnswer.Busy -> SyncResult.BUSY
        SyncAnswer.TooLarge -> SyncResult.TOO_LARGE
        else -> SyncResult.FAILED
    }

    private fun show(state: SyncState?, result: SyncResult?) {
        mutableStatus.value = if (state == null) SyncStatus.Off else SyncStatus.On(state.syncedAtMs, isRunning = false, lastResult = result)
    }

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private companion object {
        const val LOG_TAG = "RadioWaveSync"

        /** Several devices at the same moment; whoever loses starts over with the new state. */
        const val MAX_ROUNDS = 5
    }
}
