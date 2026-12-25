// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import de.darksoon.radiowave.core.model.AppSettings
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** A frame boundary in the buffer: byte [offset] and media time [us], both counted from the start of the session. */
internal data class TimeshiftPosition(val offset: Long, val us: Long)

/**
 * The last minutes of one stream as a ring of small files in the app's cache: written at the
 * end, the oldest file is freed once it is older than the window or the size limit is
 * reached. Offsets and media times only ever grow, so a position stays valid until it drops out.
 *
 * One writer thread ([appendFrame] … [commit]), any number of [Reader]s and callers of the
 * position functions. No file access happens while holding the lock, so the main thread never
 * waits for the disk.
 *
 * Temporary by design: every file is deleted right after it is created and only lives on as an
 * open file. So the system frees it when the process ends, however that happens, and at no time
 * is there anything to find, share or keep.
 */
internal class TimeshiftBuffer(
    private val directory: File,
    windowMs: Long,
    /** Monotonic clock (elapsedRealtime). */
    private val clock: () -> Long,
    private val freeBytes: () -> Long,
    private val segmentBytes: Int = SEGMENT_BYTES,
    private val reserveBytes: Long = RESERVE_BYTES,
    private val maxBytes: (windowMs: Long) -> Long = ::maxBytesFor,
) {
    private class Segment(private val data: RandomAccessFile, val startOffset: Long, val startUs: Long) : Closeable {
        // Guarded by the buffer's lock.
        var endOffset = startOffset
        var endUs = startUs

        // The file has one position for both; an interrupt (Media3 cancels loads that way) does
        // not close a RandomAccessFile, unlike a FileChannel.
        fun write(bytes: ByteArray, offset: Long) = synchronized(data) {
            data.seek(offset - startOffset)
            data.write(bytes)
        }

        fun read(offset: Long, target: ByteArray, targetOffset: Int, length: Int): Int = synchronized(data) {
            data.seek(offset - startOffset)
            data.read(target, targetOffset, length)
        }

        override fun close() = synchronized(data) { runCatching { data.close() }.let { } }
    }

    /**
     * Audio received over one connection. [anchorMs]: when its media time 0 was on air. Servers
     * send a burst first, so the earliest estimate is the right one.
     */
    private class Connection(val startUs: Long) {
        var anchorMs = Long.MAX_VALUE
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()

    // Guarded by lock.
    private val segments = ArrayDeque<Segment>()
    private val index = ArrayDeque<TimeshiftPosition>()
    private val connections = ArrayDeque<Connection>()
    private val formatChanges = ArrayDeque<TimeshiftPosition>()
    private var end = TimeshiftPosition(0L, 0L)
    private var failure: IOException? = null
    private var closed = false

    @Volatile var windowMs: Long = windowMs

    // Writer thread only.
    private val staging = ByteArrayOutputStream()
    private var stagedIndex = mutableListOf<TimeshiftPosition>()
    private var stagedUs = 0L
    private var writeEnd = TimeshiftPosition(0L, 0L)
    private var lastIndexUs = Long.MIN_VALUE
    private var lastSignature: Int? = null
    private var connectionPending = true

    /** Media time after everything appended so far, also what is not committed yet (writer thread). */
    val writePositionUs: Long get() = writeEnd.us + stagedUs

    // Writer ----------------------------------------------------------------------------------

    /** The next frame comes from a new connection: there may be a gap before it. */
    fun beginConnection() {
        connectionPending = true
    }

    fun appendFrame(data: ByteArray, offset: Int, length: Int, durationUs: Long, signature: Int) {
        val previous = lastSignature
        if (previous != null && previous != signature) {
            commit()
            lock.withLock { formatChanges.addLast(writeEnd) }
            lastIndexUs = Long.MIN_VALUE
        }
        lastSignature = signature
        if (connectionPending) {
            commit()
            lastIndexUs = Long.MIN_VALUE
        }
        val us = writePositionUs
        if (lastIndexUs == Long.MIN_VALUE || us - lastIndexUs >= INDEX_INTERVAL_US) {
            stagedIndex.add(TimeshiftPosition(writeEnd.offset + staging.size(), us))
            lastIndexUs = us
        }
        if (connectionPending) {
            connectionPending = false
            lock.withLock { connections.addLast(Connection(us)) }
        }
        staging.write(data, offset, length)
        stagedUs += durationUs
    }

    /** Writes the appended frames and hands them to the readers. */
    fun commit() {
        if (staging.size() == 0) return
        val segment = segmentForWriting()
        try {
            segment.write(staging.toByteArray(), writeEnd.offset)
        } catch (error: IOException) {
            throw TimeshiftException(TimeshiftException.Reason.STORAGE, error.message, cause = error)
        }
        writeEnd = TimeshiftPosition(writeEnd.offset + staging.size(), writePositionUs)
        staging.reset()
        stagedUs = 0L
        val now = clock()
        val outdated = lock.withLock {
            segment.endOffset = writeEnd.offset
            segment.endUs = writeEnd.us
            index.addAll(stagedIndex)
            end = writeEnd
            connections.last().let { it.anchorMs = minOf(it.anchorMs, now - end.us / 1_000L) }
            failure = null
            changed.signalAll()
            trimLocked(now)
        }
        stagedIndex = mutableListOf()
        outdated.forEach { it.close() }
    }

    private fun segmentForWriting(): Segment {
        val current = lock.withLock { segments.lastOrNull() }
        if (current != null && current.endOffset - current.startOffset < segmentBytes) return current
        makeRoom()
        val segment = Segment(createFile(), writeEnd.offset, writeEnd.us)
        lock.withLock {
            if (!closed) {
                segments.addLast(segment)
                return segment
            }
        }
        segment.close()
        throw TimeshiftException(TimeshiftException.Reason.CLOSED)
    }

    /** An open file that has no name any more, see the class comment. */
    private fun createFile(): RandomAccessFile {
        val file = File(directory, "${writeEnd.offset}.part")
        try {
            directory.mkdirs()
            val data = RandomAccessFile(file, "rw")
            if (file.delete()) return data
            data.close()
        } catch (error: IOException) {
            throw TimeshiftException(TimeshiftException.Reason.STORAGE, error.message, cause = error)
        }
        throw TimeshiftException(TimeshiftException.Reason.STORAGE, "buffer file cannot be deleted")
    }

    /** Keeps [reserveBytes] free for the phone: gives up old audio first, then the buffer. */
    private fun makeRoom() {
        var free = freeBytes()
        while (free < reserveBytes) {
            val oldest = lock.withLock { if (segments.size > MIN_SEGMENTS) dropOldestLocked() else null }
                ?: throw TimeshiftException(TimeshiftException.Reason.STORAGE, "not enough free storage")
            free += oldest.endOffset - oldest.startOffset
            oldest.close()
        }
    }

    private fun trimLocked(now: Long): List<Segment> {
        val files = mutableListOf<Segment>()
        val limit = maxBytes(windowMs)
        while (segments.size > 1) {
            val oldest = segments.first()
            val tooOld = broadcastAtLocked(oldest.endUs) < now - windowMs - WINDOW_SLACK_MS
            if (!tooOld && end.offset - oldest.startOffset <= limit) break
            files += dropOldestLocked()
        }
        return files
    }

    private fun dropOldestLocked(): Segment {
        val dropped = segments.removeFirst()
        val start = segments.first()
        while (index.isNotEmpty() && index.first().offset < start.startOffset) index.removeFirst()
        while (formatChanges.isNotEmpty() && formatChanges.first().offset <= start.startOffset) formatChanges.removeFirst()
        while (connections.size > 1 && connections[1].startUs <= start.startUs) connections.removeFirst()
        return dropped
    }

    /**
     * Forgets all audio, for a pause so long that none of it may be played any more. Only while
     * nothing is being written. Positions stay valid; the space is freed by closing the result
     * (file access).
     */
    fun discard(): Closeable = lock.withLock {
        val dropped = segments.toList()
        segments.clear()
        index.clear()
        formatChanges.clear()
        while (connections.size > 1) connections.removeFirst()
        Closeable { dropped.forEach { it.close() } }
    }

    /** No data will come for now: readers at the end get [error] instead of waiting. */
    fun fail(error: IOException) = lock.withLock {
        failure = error
        changed.signalAll()
    }

    /** A new attempt runs: readers wait again. */
    fun clearFailure() = lock.withLock { failure = null }

    /** Wakes up all readers for good. The space is freed by [deleteFiles]. */
    fun close() = lock.withLock {
        closed = true
        changed.signalAll()
    }

    /** Frees everything after [close] (file access; not on the main thread). */
    fun deleteFiles() {
        discard().close()
        directory.deleteRecursively()
    }

    // Positions -------------------------------------------------------------------------------

    /** Nothing was ever received. */
    val isEmpty: Boolean get() = lock.withLock { end.offset == 0L }

    /** Space in use. */
    val storedBytes: Long get() = lock.withLock { end.offset - (segments.firstOrNull()?.startOffset ?: end.offset) }

    /** How long until all of it is older than the window, if nothing is added. */
    fun expiresInMs(): Long = lock.withLock { broadcastAtLocked(end.us) + windowMs - clock() }

    fun end(): TimeshiftPosition = lock.withLock { end }

    /** Oldest position that is inside the window and still stored. */
    fun start(): TimeshiftPosition = lock.withLock { startLocked() }

    private fun startLocked(): TimeshiftPosition {
        val oldestAllowed = clock() - windowMs
        return index.firstOrNull { broadcastAtLocked(it.us) >= oldestAllowed } ?: end
    }

    /** Start of the newest connection: before it there may be a gap. */
    fun connectionStartUs(): Long = lock.withLock { connections.lastOrNull()?.startUs ?: 0L }

    /** The first frame boundary at or after [us], clamped to what is stored. */
    fun positionAt(us: Long): TimeshiftPosition = lock.withLock {
        val found = index.binarySearchBy(us) { it.us }
        val insertion = if (found >= 0) found else -found - 1
        index.getOrNull(insertion) ?: end
    }

    /** When the audio at [us] was on air ([clock] time). */
    fun broadcastAt(us: Long): Long = lock.withLock { broadcastAtLocked(us) }

    private fun broadcastAtLocked(us: Long): Long {
        val connection = connections.lastOrNull { it.startUs <= us && it.anchorMs != Long.MAX_VALUE }
            ?: connections.firstOrNull { it.anchorMs != Long.MAX_VALUE }
            ?: return clock()
        return connection.anchorMs + us / 1_000L
    }

    /** Media time that was on air at [broadcastMs]; inside a gap, the end of the audio before it. */
    fun usAt(broadcastMs: Long): Long = lock.withLock {
        val position = connections.indexOfLast { it.anchorMs != Long.MAX_VALUE && it.anchorMs + it.startUs / 1_000L <= broadcastMs }
        if (position < 0) return@withLock startLocked().us
        val limit = connections.getOrNull(position + 1)?.startUs ?: end.us
        ((broadcastMs - connections[position].anchorMs) * 1_000L).coerceAtMost(limit)
    }

    // Reader ----------------------------------------------------------------------------------

    /** [heardUs]: the audible moment, see [Reader]. */
    fun openReader(startOffset: Long, heardUs: () -> Long = { Long.MAX_VALUE }): Reader = Reader(startOffset, heardUs)

    /**
     * Reads forward from [startOffset] and waits at the end for new audio. One thread. While the
     * user still has more than [FAILURE_MARGIN_US] to listen to, a network error is not reported:
     * the connection may be back in time, and Media3 would not go on loading after an error.
     */
    inner class Reader(private val startOffset: Long, private val heardUs: () -> Long) {
        private var position = startOffset

        fun read(target: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            val (segment, available) = awaitData()
            val wanted = minOf(length.toLong(), available).toInt()
            try {
                val read = segment.read(position, target, offset, wanted)
                if (read <= 0) throw TimeshiftException(TimeshiftException.Reason.POSITION_LOST, "file is shorter")
                position += read
                return read
            } catch (error: TimeshiftException) {
                throw error
            } catch (error: IOException) {
                // Dropped meanwhile.
                throw TimeshiftException(TimeshiftException.Reason.POSITION_LOST, error.message, cause = error)
            }
        }

        /** The segment at [position] and how many bytes can be read from it. */
        private fun awaitData(): Pair<Segment, Long> {
            lock.lock()
            try {
                while (true) {
                    if (closed) throw TimeshiftException(TimeshiftException.Reason.CLOSED)
                    val change = formatChanges.firstOrNull { it.offset > startOffset }
                    if (change != null && position >= change.offset) {
                        throw TimeshiftException(TimeshiftException.Reason.FORMAT_CHANGE, positionUs = change.us)
                    }
                    if (position < end.offset) {
                        val segment = segments.lastOrNull { it.startOffset <= position }
                            ?: throw TimeshiftException(TimeshiftException.Reason.POSITION_LOST)
                        return segment to (minOf(segment.endOffset, change?.offset ?: Long.MAX_VALUE) - position)
                    }
                    val error = failure
                    if (error == null) {
                        changed.await()
                    } else {
                        if (end.us - heardUs() < FAILURE_MARGIN_US) throw error
                        changed.await(1, TimeUnit.SECONDS)
                    }
                }
            } catch (_: InterruptedException) {
                // Media3 cancels a load by interrupting its thread.
                Thread.currentThread().interrupt()
                throw InterruptedIOException()
            } finally {
                lock.unlock()
            }
        }
    }

    internal companion object {
        // Each one is an open file: at most about 160 of the 1024 an app may have.
        const val SEGMENT_BYTES = 1024 * 1024

        /** Always left free on the phone. */
        const val RESERVE_BYTES = 300L * 1024 * 1024
        private const val MIN_SEGMENTS = 2
        private const val INDEX_INTERVAL_US = 250_000L
        private const val WINDOW_SLACK_MS = 30_000L

        // More than the player wants to have before it goes on after a rebuffer (up to 8 s).
        private const val FAILURE_MARGIN_US = 10_000_000L

        /** Size limit of a window, as the settings promise it. */
        fun maxBytesFor(windowMs: Long): Long =
            AppSettings.rewindStorageMegabytes((windowMs / 60_000L).toInt()) * 1_000_000L - SEGMENT_BYTES
    }
}
