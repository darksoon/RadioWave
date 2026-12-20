// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.data

import android.content.Context
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.podcast.feed.FeedParseException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import javax.inject.Inject
import javax.inject.Singleton

sealed interface OpmlImportEvent {
    data object Started : OpmlImportEvent
    data class Finished(val result: OpmlImportResult) : OpmlImportEvent
    data object Invalid : OpmlImportEvent
    data object ReadFailed : OpmlImportEvent
}

/**
 * Runs OPML imports in a process-wide scope, so leaving the settings screen (and its view
 * model) does not cancel an import that is still fetching feeds. Results are buffered until
 * a screen collects [events].
 */
@Singleton
class PodcastOpmlImporter @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: PodcastRepository,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val eventChannel = Channel<OpmlImportEvent>(Channel.BUFFERED)
    val events: Flow<OpmlImportEvent> = eventChannel.receiveAsFlow()

    fun import(uri: Uri) {
        scope.launch {
            val bytes = try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { readBounded(it, MAX_OPML_BYTES) }
                }
            } catch (e: IOException) {
                null
            } catch (e: SecurityException) {
                null
            }
            if (bytes == null) {
                eventChannel.send(OpmlImportEvent.ReadFailed)
                return@launch
            }
            eventChannel.send(OpmlImportEvent.Started)
            val event = try {
                OpmlImportEvent.Finished(repository.importOpml(bytes))
            } catch (e: FeedParseException) {
                OpmlImportEvent.Invalid
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(LOG_TAG, "OPML import failed", e)
                OpmlImportEvent.Invalid
            }
            eventChannel.send(event)
        }
    }

    companion object {
        private const val LOG_TAG = "PodcastOpml"
        const val MAX_OPML_BYTES = 2 * 1024 * 1024

        /** Reads at most [limit] bytes; a larger stream is refused without buffering it. */
        fun readBounded(input: InputStream, limit: Int): ByteArray {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > limit) throw IOException("File larger than $limit bytes")
                out.write(buffer, 0, read)
            }
            return out.toByteArray()
        }
    }
}
