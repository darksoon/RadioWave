// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lets the player read a [TimeshiftSession] from [start] on. To the player this is an endless
 * stream that begins at 0; [baseUs] is the media time of that 0.
 *
 * When Media3 opens it again by itself (play after an error, "seek to live"), it goes on at the
 * last audible position instead of jumping back to [start].
 */
@UnstableApi
internal class TimeshiftStream(
    val session: TimeshiftSession,
    private val start: TimeshiftPosition,
) : DataSource.Factory {
    @Volatile var baseUs: Long = start.us
        private set
    @Volatile private var baseOffset = start.offset
    private val opened = AtomicBoolean(false)

    fun offsetFor(position: Long): Long {
        if (position == 0L && opened.getAndSet(true)) {
            val next = session.buffer.positionAt(session.heardUs)
            baseOffset = next.offset
            baseUs = next.us
        }
        return baseOffset + position
    }

    override fun createDataSource(): DataSource = TimeshiftDataSource(this)
}

@UnstableApi
private class TimeshiftDataSource(private val stream: TimeshiftStream) : BaseDataSource(/* isNetwork = */ false) {
    private var reader: TimeshiftBuffer.Reader? = null

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        reader = stream.session.buffer.openReader(stream.offsetFor(dataSpec.position))
        transferStarted(dataSpec)
        return C.LENGTH_UNSET.toLong()
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        checkNotNull(reader).read(buffer, offset, length).also { bytesTransferred(it) }

    override fun getUri(): Uri? = reader?.let { Uri.parse(stream.session.streamUrl) }

    override fun close() {
        reader?.let {
            reader = null
            it.close()
            transferEnded()
        }
    }
}
