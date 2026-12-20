// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.savedtracks

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import de.darksoon.radiowave.core.model.TrackInfo

/**
 * "Search on Spotify" for a song the station broadcast. Shown only for a real song
 * ([TrackInfo.fromMetadata] drops bare station names). Nothing is contacted until the tap:
 * the tap opens an open.spotify.com search link, which the Spotify app handles when
 * installed, otherwise the browser.
 */
@Composable
fun SpotifySearchButton(
    artist: String?,
    title: String?,
    stationName: String?,
    tint: Color,
    modifier: Modifier = Modifier,
) {
    val track = TrackInfo.fromMetadata(artist, title, stationName) ?: return
    val context = LocalContext.current
    val description = stringResource(R.string.spotify_search_cd, track.displayLine)
    TextButton(
        onClick = { openSpotifySearch(context, track) },
        modifier = modifier.semantics { contentDescription = description },
    ) {
        Icon(imageVector = Icons.Filled.Search, contentDescription = null, tint = tint)
        Spacer(modifier = Modifier.width(6.dp))
        Text(text = stringResource(R.string.spotify_search_short), color = tint)
    }
}

/** Icon-only variant for list rows (saved songs, recently played). */
@Composable
fun SpotifySearchIconButton(track: TrackInfo) {
    val context = LocalContext.current
    IconButton(onClick = { openSpotifySearch(context, track) }) {
        Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = stringResource(R.string.spotify_search_cd, track.displayLine),
        )
    }
}

fun openSpotifySearch(context: Context, track: TrackInfo) {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(track.spotifySearchUrl))
        .addCategory(Intent.CATEGORY_BROWSABLE)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
        context.startActivity(intent)
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(context, R.string.spotify_search_no_app, Toast.LENGTH_SHORT).show()
    }
}
