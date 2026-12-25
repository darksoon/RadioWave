// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.extractor.metadata.id3.Id3Decoder
import de.darksoon.radiowave.core.player.StreamTitleExtractor
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException

/**
 * One station stream while rewinding is on: a single network connection writes into [buffer],
 * the player only ever reads from there, also live. So nothing is downloaded twice, and a lost
 * connection does not touch what is already buffered.
 *
 * Reconnects like the direct way does (1, 2, 3 s). After [READER_VISIBLE_ATTEMPTS] failures a
 * player waiting at the end gets the error and runs its own recovery, which calls [connect];
 * while the user listens further back, the retries go on unnoticed.
 *
 * [connect], [disconnect] and [close] are called on the main thread and never block.
 */
@UnstableApi
internal class TimeshiftSession(
    val streamUrl: String,
    val buffer: TimeshiftBuffer,
    val titles: TitleTimeline,
    private val dataSourceFactory: DataSource.Factory,
    val clock: () -> Long,
    /** Asked right before every connection (network thread). */
    private val mayConnect: () -> Boolean = { true },
) {
    @Volatile private var worker: Worker? = null
    @Volatile private var closed = false

    // Held while a worker touches the buffer, so a replaced one can never write after its successor.
    private val writeLock = Any()

    /** The audible moment; the player starts there whenever it opens the stream. */
    @Volatile var heardUs: Long = 0L

    /** What the player plays right now; null until it has opened the current source. */
    @Volatile var playing: TimeshiftStream.Opening? = null
        private set

    /** Tells the current source of the player from those it is about to drop. */
    @Volatile var generation = 0
        private set

    /** The player gets a new source: positions of the old one do not count any more. */
    fun expectNewSource() = synchronized(this) {
        generation++
        playing = null
    }

    /** Loading thread. Other entries of the playlist may have the same address, but are never opened. */
    fun onOpened(opening: TimeshiftStream.Opening, generation: Int) = synchronized(this) {
        if (generation == this.generation) playing = opening
    }

    /** Audio is arriving right now. */
    private val isReceiving: Boolean
        get() = worker?.let { it.isAlive && it.receiving && clock() - it.lastDataAt < STALLED_AFTER_MS } == true

    private val isConnecting: Boolean
        get() = worker?.let { it.isAlive && it.connecting && clock() - it.connectingSince < STALLED_AFTER_MS } == true
    val isRunning: Boolean get() = worker?.isAlive == true

    /** The current connection has delivered audio, so the end of the buffer is the live moment. */
    val hasLiveAudio: Boolean get() = worker?.let { it.isAlive && it.delivered } == true

    /** Starts the connection; one that delivers or has just begun is left alone, a stalled or waiting one replaced. */
    fun connect() {
        if (closed || isReceiving || isConnecting) return
        val previous = worker
        buffer.clearFailure()
        val next = Worker()
        // Assigned first: a worker ends as soon as it is not the current one.
        worker = next
        next.start()
        previous?.interrupt()
    }

    /** Drops the connection; what is buffered stays. */
    fun disconnect() {
        val previous = worker
        worker = null
        previous?.interrupt()
    }

    /** Forgets the audio (not while connected); the session goes on with the next [connect]. */
    fun discard() {
        val files = buffer.discard()
        Thread({ files.close() }, "RewindCleanup").start()
    }

    /** Ends the session for good and frees its space in the background. */
    fun close() {
        closed = true
        disconnect()
        buffer.close()
        Thread({ synchronized(writeLock) { buffer.deleteFiles() } }, "RewindCleanup").start()
    }

    private inner class Worker : Thread("RewindStream") {
        @Volatile var receiving = false
        @Volatile var delivered = false
        @Volatile var lastDataAt = 0L

        // From the beginning, so a second connect() right after the first changes nothing.
        @Volatile var connecting = true
        @Volatile var connectingSince = clock()
        private var attempts = 0
        private var untitledFromUs: Long? = null

        init {
            isDaemon = true
        }

        private val isCurrent: Boolean get() = worker === this && !closed

        override fun run() {
            while (isCurrent) {
                val error = try {
                    if (!mayConnect()) return
                    connectingSince = clock()
                    connecting = true
                    receive()
                    return
                } catch (error: IOException) {
                    error
                } catch (error: RuntimeException) {
                    IOException(error)
                } finally {
                    connecting = false
                    receiving = false
                    delivered = false
                }
                if (!isCurrent) return
                attempts++
                val fatal = isFatal(error)
                if (fatal || attempts >= READER_VISIBLE_ATTEMPTS) buffer.fail(error)
                if (fatal || attempts >= MAX_ATTEMPTS) return
                try {
                    sleep(minOf(attempts * RETRY_STEP_MS, MAX_RETRY_DELAY_MS))
                } catch (_: InterruptedException) {
                    return
                }
            }
        }

        private fun isFatal(error: IOException): Boolean = when (error) {
            is TimeshiftException -> true
            is HttpDataSource.InvalidResponseCodeException ->
                error.responseCode in 400..499 && error.responseCode != 408 && error.responseCode != 429
            else -> false
        }

        /** Runs until the connection ends; returns only when this worker was replaced. */
        private fun receive() {
            val source = dataSourceFactory.createDataSource()
            try {
                val length = source.open(
                    DataSpec.Builder()
                        .setUri(Uri.parse(streamUrl))
                        .setHttpRequestHeaders(mapOf(ICY_REQUEST_HEADER to "1"))
                        .build(),
                )
                // A file with an end is no live stream. (Some servers announce an absurd length instead of none.)
                if (length != C.LENGTH_UNSET.toLong() && length < ENDLESS_LENGTH_BYTES) {
                    throw TimeshiftException(TimeshiftException.Reason.UNSUPPORTED, "not a live stream")
                }
                lastDataAt = clock()
                receiving = true
                connecting = false
                copy(source)
            } finally {
                runCatching { source.close() }
            }
        }

        private fun copy(source: DataSource) {
            val scanner = FrameScanner(sink)
            val demuxer = IcyDemuxer(
                interval = icyInterval(source.responseHeaders),
                onAudio = scanner::feed,
                onMetadata = ::onIcyMetadata,
            )
            val chunk = ByteArray(CHUNK_BYTES)
            val startedAt = clock()
            var startedUs: Long? = null
            while (true) {
                val read = source.read(chunk, 0, chunk.size)
                if (read == C.RESULT_END_OF_INPUT) throw EOFException("stream ended")
                lastDataAt = clock()
                val receivedUs = synchronized(writeLock) {
                    if (!isCurrent) return
                    val before = startedUs ?: buffer.writePositionUs.also {
                        startedUs = it
                        untitledFromUs = it
                        buffer.beginConnection()
                    }
                    demuxer.feed(chunk, read)
                    buffer.commit()
                    delivered = buffer.writePositionUs > before
                    buffer.writePositionUs - before
                }
                val elapsedMs = lastDataAt - startedAt
                // A connection that breaks right after its first burst counts as a failure.
                if (elapsedMs > STABLE_AFTER_MS) attempts = 0
                if (receivedUs / 1_000L - elapsedMs > MAX_AHEAD_MS) pauseReading()
            }
        }

        /** Far ahead of real time: let the server wait, as Media3 does with a full buffer. */
        private fun pauseReading() {
            try {
                sleep(THROTTLE_MS)
            } catch (_: InterruptedException) {
                throw InterruptedIOException()
            }
        }

        private val sink = object : FrameScanner.Sink {
            override fun onFrame(data: ByteArray, offset: Int, length: Int, durationUs: Long, signature: Int) =
                buffer.appendFrame(data, offset, length, durationUs, signature)

            override fun onId3(tag: ByteArray) {
                val title = runCatching { Id3Decoder().decode(tag, tag.size) }.getOrNull()
                    ?.let(StreamTitleExtractor::fromMetadata) ?: return
                addTitle(title)
            }
        }

        /** The first title of a connection names what has been playing since it began. */
        private fun addTitle(title: String) {
            titles.add(untitledFromUs ?: buffer.writePositionUs, title)
            untitledFromUs = null
        }

        private fun onIcyMetadata(text: String) {
            val title = StreamTitleExtractor.streamTitleFromRaw(text) ?: return
            addTitle(title)
        }

        private fun icyInterval(headers: Map<String, List<String>>): Int =
            headers.entries.firstOrNull { it.key.equals(ICY_INTERVAL_HEADER, ignoreCase = true) }
                ?.value?.firstOrNull()?.trim()?.toIntOrNull()?.takeIf { it > 0 } ?: 0
    }

    internal companion object {
        /** Same number as the load retries of the direct way. */
        const val READER_VISIBLE_ATTEMPTS = 4

        /** About ten minutes, like the slow retry of the player. */
        private const val MAX_ATTEMPTS = 80
        private const val RETRY_STEP_MS = 1_000L
        private const val MAX_RETRY_DELAY_MS = 8_000L
        private const val STALLED_AFTER_MS = 3_000L
        private const val STABLE_AFTER_MS = 10_000L
        private const val MAX_AHEAD_MS = 120_000L
        private const val THROTTLE_MS = 500L
        private const val CHUNK_BYTES = 4 * 1024
        private const val ENDLESS_LENGTH_BYTES = 1L shl 30
        private const val ICY_REQUEST_HEADER = "Icy-MetaData"
        private const val ICY_INTERVAL_HEADER = "icy-metaint"
    }
}
