// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.savedtracks

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.darksoon.radiowave.core.model.MusicApp
import de.darksoon.radiowave.core.model.TrackInfo

/** Name of the service. Plain text only, no logos. */
val MusicApp.labelRes: Int
    @StringRes get() = when (this) {
        MusicApp.SPOTIFY -> R.string.music_app_spotify
        MusicApp.YOUTUBE_MUSIC -> R.string.music_app_youtube_music
        MusicApp.DEEZER -> R.string.music_app_deezer
        MusicApp.APPLE_MUSIC -> R.string.music_app_apple_music
        MusicApp.AMAZON_MUSIC -> R.string.music_app_amazon_music
        MusicApp.TIDAL -> R.string.music_app_tidal
    }

/**
 * Searches the song the station broadcast in the music app chosen in the settings. Shown only
 * for a real song ([TrackInfo.fromMetadata] drops bare station names). Nothing is contacted
 * until the tap: the tap opens a web link, which the service's app handles when installed,
 * otherwise the browser.
 */
@Composable
fun MusicSearchButton(
    artist: String?,
    title: String?,
    stationName: String?,
    tint: Color,
    modifier: Modifier = Modifier,
    viewModel: SavedTracksViewModel = hiltViewModel(),
) {
    val track = TrackInfo.fromMetadata(artist, title, stationName) ?: return
    val context = LocalContext.current
    val app by viewModel.musicApp.collectAsStateWithLifecycle()
    val appName = stringResource(app.labelRes)
    val description = stringResource(R.string.music_search_cd, track.displayLine, appName)
    TextButton(
        onClick = { openMusicSearch(context, app, track) },
        modifier = modifier.semantics { contentDescription = description },
    ) {
        Icon(imageVector = Icons.Filled.Search, contentDescription = null, tint = tint)
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = appName, color = tint)
    }
}

/** Icon-only variant for list rows (saved songs, recently played). */
@Composable
fun MusicSearchIconButton(track: TrackInfo, viewModel: SavedTracksViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val app by viewModel.musicApp.collectAsStateWithLifecycle()
    IconButton(onClick = { openMusicSearch(context, app, track) }) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = stringResource(R.string.music_search_cd, track.displayLine, stringResource(app.labelRes)),
        )
    }
}

private fun openMusicSearch(context: Context, app: MusicApp, track: TrackInfo) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(app.searchUrl(track)))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.music_search_no_app, Toast.LENGTH_SHORT).show()
    }
}
