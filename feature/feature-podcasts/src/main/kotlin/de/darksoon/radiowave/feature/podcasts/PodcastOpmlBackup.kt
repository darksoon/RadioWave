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
import de.darksoon.radiowave.core.podcast.data.OpmlImportEvent
import de.darksoon.radiowave.core.podcast.data.PodcastOpmlImporter
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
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

internal sealed interface OpmlExportEvent {
    data object Exported : OpmlExportEvent
    data object ExportFailed : OpmlExportEvent
}

@HiltViewModel
class PodcastOpmlViewModel @Inject constructor(
    private val repository: PodcastRepository,
    private val importer: PodcastOpmlImporter,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    private val exportChannel = Channel<OpmlExportEvent>(Channel.BUFFERED)
    internal val exportEvents: Flow<OpmlExportEvent> = exportChannel.receiveAsFlow()

    /** Import results come from the app-wide importer (the import outlives this screen). */
    val importEvents: Flow<OpmlImportEvent> = importer.events

    fun exportTo(uri: Uri) {
        viewModelScope.launch {
            val ok = try {
                val opml = repository.exportOpml()
                withContext(Dispatchers.IO) {
                    // "wt": a longer file that is overwritten must not keep its old end.
                    context.contentResolver.openOutputStream(uri, "wt")?.use { it.write(opml.toByteArray(Charsets.UTF_8)) }
                        ?: throw IOException("openOutputStream returned null")
                }
                true
            } catch (e: IOException) {
                false
            } catch (e: SecurityException) {
                false
            }
            exportChannel.send(if (ok) OpmlExportEvent.Exported else OpmlExportEvent.ExportFailed)
        }
    }

    fun importFrom(uri: Uri) = importer.import(uri)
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
        viewModel.exportEvents.collect { event ->
            val text = when (event) {
                OpmlExportEvent.Exported -> resources.getString(R.string.podcasts_opml_export_success)
                OpmlExportEvent.ExportFailed -> resources.getString(R.string.podcasts_opml_export_failed)
            }
            Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
        }
    }
    LaunchedEffect(viewModel) {
        viewModel.importEvents.collect { event ->
            val (text, long) = when (event) {
                OpmlImportEvent.Started -> resources.getString(R.string.podcasts_opml_import_running) to false
                is OpmlImportEvent.Finished -> resources.getString(
                    R.string.podcasts_opml_import_result,
                    event.result.added,
                    event.result.alreadySubscribed,
                    event.result.failed,
                ) to true
                OpmlImportEvent.Invalid -> resources.getString(R.string.podcasts_opml_import_invalid) to true
                OpmlImportEvent.ReadFailed -> resources.getString(R.string.podcasts_opml_read_failed) to false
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
