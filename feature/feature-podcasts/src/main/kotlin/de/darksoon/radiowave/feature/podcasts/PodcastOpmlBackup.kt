// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.podcasts

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.podcast.data.OpmlImportResult
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.feed.FeedParseException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import javax.inject.Inject

/** Launchers for the OPML rows in Settings (export / import of the podcast list). */
class PodcastOpmlActions(
    val exportOpml: () -> Unit,
    val importOpml: () -> Unit,
)

internal sealed interface OpmlEvent {
    data object Exported : OpmlEvent
    data object ExportFailed : OpmlEvent
    data object ImportStarted : OpmlEvent
    data class Imported(val result: OpmlImportResult) : OpmlEvent
    data object ImportInvalid : OpmlEvent
    data object ReadFailed : OpmlEvent
}

@HiltViewModel
class PodcastOpmlViewModel @Inject constructor(
    private val repository: PodcastRepository,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val eventChannel = Channel<OpmlEvent>(Channel.BUFFERED)
    internal val events: Flow<OpmlEvent> = eventChannel.receiveAsFlow()

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            val ok = try {
                val opml = repository.exportOpml()
                withContext(Dispatchers.IO) {
                    context.contentResolver.openOutputStream(uri)?.use { it.write(opml.toByteArray(Charsets.UTF_8)) }
                        ?: throw IOException("openOutputStream returned null")
                }
                true
            } catch (e: IOException) {
                false
            } catch (e: SecurityException) {
                false
            }
            eventChannel.send(if (ok) OpmlEvent.Exported else OpmlEvent.ExportFailed)
        }
    }

    fun importFrom(uri: Uri) {
        viewModelScope.launch {
            val bytes = try {
                withContext(Dispatchers.IO) {
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        // An OPML list is a few KB; refuse anything absurd.
                        val data = input.readBytes()
                        if (data.size > MAX_OPML_BYTES) throw IOException("OPML too large")
                        data
                    }
                }
            } catch (e: IOException) {
                null
            } catch (e: SecurityException) {
                null
            }
            if (bytes == null) {
                eventChannel.send(OpmlEvent.ReadFailed)
                return@launch
            }
            eventChannel.send(OpmlEvent.ImportStarted)
            try {
                eventChannel.send(OpmlEvent.Imported(repository.importOpml(bytes)))
            } catch (e: FeedParseException) {
                eventChannel.send(OpmlEvent.ImportInvalid)
            }
        }
    }

    private companion object {
        const val MAX_OPML_BYTES = 5 * 1024 * 1024
    }
}

/**
 * OPML export/import for the settings screen. Results are shown as toasts, like the
 * favourites backup next to it.
 */
@Composable
fun rememberPodcastOpmlActions(viewModel: PodcastOpmlViewModel = hiltViewModel()): PodcastOpmlActions {
    val context = LocalContext.current
    val resources = LocalResources.current
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/x-opml"),
    ) { uri -> uri?.let(viewModel::exportTo) }
    val importLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(viewModel::importFrom) }

    LaunchedEffect(viewModel) {
        viewModel.events.collect { event ->
            val (text, long) = when (event) {
                OpmlEvent.Exported -> resources.getString(R.string.podcasts_opml_export_success) to false
                OpmlEvent.ExportFailed -> resources.getString(R.string.podcasts_opml_export_failed) to false
                OpmlEvent.ImportStarted -> resources.getString(R.string.podcasts_opml_import_running) to false
                is OpmlEvent.Imported -> resources.getString(
                    R.string.podcasts_opml_import_result,
                    event.result.added,
                    event.result.alreadySubscribed,
                    event.result.failed,
                ) to true
                OpmlEvent.ImportInvalid -> resources.getString(R.string.podcasts_opml_import_invalid) to true
                OpmlEvent.ReadFailed -> resources.getString(R.string.podcasts_opml_read_failed) to false
            }
            Toast.makeText(context, text, if (long) Toast.LENGTH_LONG else Toast.LENGTH_SHORT).show()
        }
    }

    return PodcastOpmlActions(
        exportOpml = { exportLauncher.launch("radiowave-podcasts-${LocalDate.now()}.opml") },
        // Broad filter: OPML files arrive as text/xml, application/xml, text/x-opml or octet-stream.
        importOpml = { importLauncher.launch(arrayOf("*/*")) },
    )
}
