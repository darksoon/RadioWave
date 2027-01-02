// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import android.util.Log
import de.darksoon.radiowave.core.backup.BackupReader
import de.darksoon.radiowave.core.backup.StoresLock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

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
    /** A restore of a backup was interrupted and is not finished yet. */
    private val isRestoring: () -> Boolean = { false },
    /** After switching on or off, and once when the state is first known. */
    private val onSwitched: () -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
    private val random: SecureRandom = SecureRandom(),
) {
    private val mutex = Mutex()
    private val mutableStatus = MutableStateFlow<SyncStatus>(SyncStatus.Unknown)
    val status: StateFlow<SyncStatus> = mutableStatus.asStateFlow()

    /** Reads at the app start whether the sync is on. */
    suspend fun loadStatus() = locked {
        try {
            show(stateFile.read(), null)
        } catch (e: IOException) {
            showUnreadable(e)
        }
    }

    /** The code for another device; null when the sync is off. */
    suspend fun pairingCode(): String? = code ?: locked { stateFile.read()?.code }

    // Known without waiting for a sync that is just running.
    @Volatile private var code: String? = null

    /** Switches the sync on with a new box that holds the data of this device. */
    suspend fun create(): SyncResult = start(SyncSecret.create(random), isNew = true)

    /** Switches the sync on with the box of another device. The data of both is put together. */
    suspend fun join(code: String): SyncResult = SyncSecret.fromCode(code)?.let { start(it, isNew = false) } ?: SyncResult.UNKNOWN_CODE

    private suspend fun start(secret: SyncSecret, isNew: Boolean): SyncResult = withContext(NonCancellable) {
        // To the end, also when the screen that started it goes away: half set up is no state to stop in.
        locked {
            // A file that can't be read would otherwise keep the sync from ever being set up again.
            runCatching { stateFile.read() }.getOrNull()?.let { state ->
                show(state, null)
                return@locked if (isNew || state.code == secret.code) SyncResult.OK else SyncResult.FAILED
            }
            val state = SyncState(secret.code, isNew = isNew)
            // Remembered first: should the process die after the box was made, the next sync finds it.
            if (isNew) stateFile.write(state)
            val result = run(state, secret)
            if (result != SyncResult.OK) {
                if (isNew) server.delete(secret)
                stateFile.delete()
            }
            show(stateFile.read(), result)
            if (result == SyncResult.ENDED) SyncResult.UNKNOWN_CODE else result
        }
    }

    suspend fun sync(): SyncResult = locked {
        val state = try {
            stateFile.read()
        } catch (e: IOException) {
            showUnreadable(e)
            return@locked SyncResult.FAILED
        }
        val secret = state?.let { SyncSecret.fromCode(it.code) }
        if (state == null || secret == null) {
            // Perhaps the rest of a file that was never written completely: it looks like switched on.
            if (state == null) stateFile.delete()
            show(null, null)
            return@locked SyncResult.OFF
        }
        mutableStatus.value = SyncStatus.On(state.syncedAtMs, isRunning = true, lastResult = null)
        var result: SyncResult? = null
        try {
            result = run(state, secret)
            if (result == SyncResult.ENDED) stateFile.delete()
        } finally {
            // Also when it was stopped halfway.
            show(runCatching { stateFile.read() }.getOrDefault(state), result)
        }
        result ?: SyncResult.FAILED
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

    private suspend fun run(start: SyncState, secret: SyncSecret): SyncResult = try {
        exchange(start, secret)
    } catch (e: CancellationException) {
        throw e
    } catch (e: SyncContentException) {
        Log.w(LOG_TAG, "Box refused: ${e.message}")
        SyncResult.NOT_TRUSTED
    } catch (e: Exception) {
        // Only the kind: messages of parsers quote the contents.
        Log.w(LOG_TAG, "Sync failed (${e.javaClass.simpleName})")
        SyncResult.FAILED
    } catch (_: OutOfMemoryError) {
        SyncResult.FAILED
    }

    private suspend fun exchange(first: SyncState, secret: SyncSecret): SyncResult {
        var start = first
        val cipher = SyncCipher(secret, random)
        val marks = local.marks()
        // A store that was damaged and started anew is empty, but nobody emptied it: then get
        // everything back from the box, as if this device had just joined.
        var lastBase = start.base?.takeIf { start.marks == marks }
        var pending = start.pending?.takeIf { start.marks == marks }
        repeat(MAX_ROUNDS) {
            var base = lastBase
            var version = 0L
            var blocks = start.blocks
            val remote = when (val answer = server.load(secret, start.version.takeIf { lastBase != null })) {
                is SyncAnswer.Block -> {
                    version = answer.version
                    val box = open(cipher, answer) ?: return SyncResult.NEEDS_UPDATE
                    blocks = (box.previous + fingerprint(answer.bytes)).takeLast(SyncBox.MAX_PREVIOUS)
                    checkHistory(start, answer.version, blocks)
                    // The answer to the last attempt was lost, but the box took it: finish that sync
                    // first. What came later, here or from others, is then merged like any other news.
                    pending?.takeIf { it.block in blocks }?.let { sent ->
                        val place = blocks.indexOf(sent.block)
                        val sentVersion = answer.version - (blocks.lastIndex - place)
                        withContext(NonCancellable) {
                            val held = undisturbed { local.apply(sent.local, sent.remote) }
                            start = SyncState(
                                secret.code, sentVersion, held, sent.remote,
                                syncedAtMs = start.syncedAtMs, blocks = blocks.take(place + 1), marks = marks,
                            )
                            stateFile.write(start)
                        }
                        lastBase = start.base
                        base = lastBase
                        pending = null
                    }
                    box.document
                }
                SyncAnswer.NotModified -> {
                    version = start.version
                    lastBase!!.remote
                }
                SyncAnswer.Missing -> if (start.isNew) null else return SyncResult.ENDED
                else -> return answer.toResult()
            }
            val snapshot = undisturbed { local.read() }
            var merged = SyncMerge.merge(base.takeIf { remote != null }, snapshot, remote ?: SyncDocument())
            // Nothing is left out without a word: the user has to make room.
            if (!merged.isWithinLimits()) return SyncResult.TOO_LARGE
            var block: ByteArray? = null
            var episodes = merged.episodes.size
            while (merged != remote) {
                val box = SyncBox(SyncDocument.CURRENT_VERSION, blocks, merged)
                block = cipher.encrypt(BackupReader.JSON.encodeToString(SyncBox.serializer(), box), version + 1)
                if (SyncServer.fits(block) || episodes <= MIN_EPISODES) break
                episodes = SyncMerge.fewerEpisodes(episodes)
                merged = SyncMerge.withLatestEpisodes(merged, episodes)
                block = null
            }
            if (block != null) {
                val sent = SyncPending(fingerprint(block), snapshot, merged)
                pending = sent
                stateFile.write(start.copy(baseLocal = lastBase?.local, baseRemote = lastBase?.remote, marks = marks, pending = sent))
                when (val answer = server.store(secret, block, replaces = version)) {
                    is SyncAnswer.Stored -> version = answer.version
                    SyncAnswer.Conflict -> return@repeat
                    SyncAnswer.Missing -> return if (start.isNew) SyncResult.FAILED else SyncResult.ENDED
                    else -> return answer.toResult()
                }
                blocks = (blocks + sent.block).takeLast(SyncBox.MAX_PREVIOUS)
            }
            // From here on to the end, also when the screen that started it goes away.
            withContext(NonCancellable) {
                val before = base
                val baseLocal = if (before != null && snapshot == before.local && merged == before.remote) {
                    snapshot
                } else {
                    undisturbed { local.apply(snapshot, merged) }
                }
                stateFile.write(
                    SyncState(secret.code, version, baseLocal, merged, syncedAtMs = now(), blocks = blocks, marks = marks),
                )
            }
            return SyncResult.OK
        }
        return SyncResult.FAILED
    }

    /** Not while a backup is being restored: half of it would look like changes of the user. */
    private suspend fun <T> undisturbed(block: suspend () -> T): T = StoresLock.mutex.withLock {
        if (isRestoring()) throw IOException("restore not finished")
        block()
    }

    /**
     * The server can't make a block, but it could hand out an old one or one of two with the same
     * number. So the block seen last has to be the newest one still, or its place in the history
     * of the new one. After more than [SyncBox.MAX_PREVIOUS] changes that can't be told any more.
     */
    private fun checkHistory(start: SyncState, version: Long, blocks: List<String>) {
        val last = start.blocks.lastOrNull() ?: return
        val newer = version - start.version
        if (newer < 0) throw SyncContentException("older than before")
        if (newer < SyncBox.MAX_PREVIOUS && blocks.getOrNull(blocks.lastIndex - newer.toInt()) != last) {
            throw SyncContentException("another history")
        }
    }

    private fun fingerprint(block: ByteArray): String =
        Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(block).copyOf(FINGERPRINT_BYTES))

    /** Null when a newer app wrote it. */
    private fun open(cipher: SyncCipher, answer: SyncAnswer.Block): SyncBox? = try {
        val text = cipher.decrypt(answer.bytes, answer.version)
        val version = BackupReader.JSON.decodeFromString(Header.serializer(), text).version
        if (version > SyncDocument.CURRENT_VERSION) {
            null
        } else {
            BackupReader.JSON.decodeFromString(SyncBox.serializer(), text).also {
                // Before the merge: it takes long with lists no app would write.
                if (!it.document.isWithinLimits() || it.previous.size > SyncBox.MAX_PREVIOUS) throw SyncContentException("too many entries")
            }
        }
    } catch (e: IllegalArgumentException) {
        throw SyncContentException("not understood (${e.javaClass.simpleName})")
    } catch (_: StackOverflowError) {
        throw SyncContentException("nested too deeply")
    } catch (_: OutOfMemoryError) {
        throw SyncContentException("too large")
    }

    @kotlinx.serialization.Serializable
    private class Header(val version: Int)

    private fun SyncAnswer.toResult() = when (this) {
        SyncAnswer.Busy -> SyncResult.BUSY
        SyncAnswer.TooLarge -> SyncResult.TOO_LARGE
        else -> SyncResult.FAILED
    }

    /** Still on, but it can only be ended or set up again. */
    private fun showUnreadable(e: IOException) {
        Log.w(LOG_TAG, "State not readable (${e.javaClass.simpleName})")
        mutableStatus.value = SyncStatus.On(0L, isRunning = false, lastResult = SyncResult.FAILED)
    }

    private fun show(state: SyncState?, result: SyncResult?) {
        code = state?.code
        mutableStatus.value = if (state == null) SyncStatus.Off else SyncStatus.On(state.syncedAtMs, isRunning = false, lastResult = result)
        val isOn = state != null
        if (isOn != wasOn) onSwitched()
        wasOn = isOn
    }

    private var wasOn: Boolean? = null

    private suspend fun <T> locked(block: suspend () -> T): T = withContext(Dispatchers.IO) { mutex.withLock { block() } }

    private companion object {
        const val LOG_TAG = "RadioWaveSync"

        /** Several devices at the same moment; whoever loses starts over with the new state. */
        const val MAX_ROUNDS = 5
        const val MIN_EPISODES = 200
        const val FINGERPRINT_BYTES = 16
    }
}
