// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec

/**
 * Lets the player read a [TimeshiftSession] from the audible moment on. To the player this is an
 * endless stream that begins at 0; [Opening.baseUs] is the media time of that 0.
 *
 * The moment is looked up when the stream is opened, not before: Media3 also opens it again by
 * itself (play after an error, "seek to live") and then has to go on where the user is.
 */
@UnstableApi
internal class TimeshiftStream(
    val session: TimeshiftSession,
    private val generation: Int,
) : DataSource.Factory {
    class Opening(val baseUs: Long, val baseOffset: Long, val atMs: Long)

    @Volatile private var opening: Opening? = null

    fun offsetFor(position: Long): Long {
        val current = opening
        if (position != 0L && current != null) return current.baseOffset + position
        val start = session.buffer.positionAt(session.heardUs)
        val next = Opening(start.us, start.offset, session.clock())
        opening = next
        session.onOpened(next, generation)
        return next.baseOffset + position
    }

    override fun createDataSource(): DataSource = TimeshiftDataSource(this)
}

@UnstableApi
private class TimeshiftDataSource(private val stream: TimeshiftStream) : BaseDataSource(/* isNetwork = */ false) {
    private var reader: TimeshiftBuffer.Reader? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        reader = stream.session.buffer.openReader(
            startOffset = stream.offsetFor(dataSpec.position),
            heardUs = { stream.session.heardUs },
        )
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(reader).read(buffer, offset, length).also { bytesTransferred(it) }

    override fun getUri(): Uri? = reader?.let { Uri.parse(stream.session.streamUrl) }

    override fun close() {
        if (reader == null) return
        reader = null
        transferEnded()
    }
}
