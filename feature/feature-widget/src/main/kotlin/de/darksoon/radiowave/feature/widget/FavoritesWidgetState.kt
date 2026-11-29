// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.widget

import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.TrackInfo

/** What the header line of the widget says about playback. */
enum class NowPlayingStatus { IDLE, CONNECTING, PLAYING, PAUSED, ERROR }

data class WidgetFavorite(
    val uuid: String,
    val name: String,
    val initials: String,
    /** http(s) logo URL; only ever looked up in the local image cache. */
    val logoUrl: String?,
    val isCurrent: Boolean,
)

data class WidgetNowPlaying(
    val stationName: String?,
    val status: NowPlayingStatus,
    /** "Artist – Title" when the station sends a real song, otherwise null. */
    val trackLine: String?,
)

data class FavoritesWidgetState(
    val favorites: List<WidgetFavorite>,
    val nowPlaying: WidgetNowPlaying,
    /** Play/pause button shows "pause" (playing or connecting) — same rule as the app. */
    val isPlaybackActive: Boolean,
    val useDynamicColors: Boolean,
) {
    val isEmpty: Boolean get() = favorites.isEmpty()

    companion object {
        val EMPTY = FavoritesWidgetState(
            favorites = emptyList(),
            nowPlaying = WidgetNowPlaying(null, NowPlayingStatus.IDLE, null),
            isPlaybackActive = false,
            useDynamicColors = false,
        )
    }
}

/**
 * Turns repository/player data into what the widget renders. Pure and Android-free so the
 * rules are unit-tested; the Glance layer only draws the result.
 */
object FavoritesWidgetStateMapper {
    /**
     * Upper bound for list entries. A RemoteViews collection keeps every item in the
     * launcher's memory, so a very long favorites list is cut here (in app order).
     */
    const val MAX_FAVORITES = 50

    fun map(
        favorites: List<Station>,
        player: PlayerState,
        useDynamicColors: Boolean,
        maxFavorites: Int = MAX_FAVORITES,
    ): FavoritesWidgetState {
        val current = player.currentStation
        val items = favorites
            .asSequence()
            .filter { it.uuid.isNotBlank() && it.name.isNotBlank() }
            .distinctBy { it.uuid }
            .take(maxFavorites.coerceAtLeast(0))
            .map { station ->
                WidgetFavorite(
                    uuid = station.uuid,
                    name = station.name.trim(),
                    initials = initialsOf(station.name),
                    logoUrl = station.faviconUrl.safeHttpUrl(),
                    isCurrent = current != null && isSameStation(station, current),
                )
            }
            .toList()
        val status = statusOf(player)
        val showTrack = status == NowPlayingStatus.PLAYING || status == NowPlayingStatus.CONNECTING
        return FavoritesWidgetState(
            favorites = items,
            nowPlaying = WidgetNowPlaying(
                stationName = current?.name?.trim()?.takeIf { it.isNotEmpty() },
                status = status,
                trackLine = if (showTrack) {
                    TrackInfo.fromMetadata(player.metadata, current?.name)?.displayLine
                } else {
                    null
                },
            ),
            isPlaybackActive = isActive(player),
            useDynamicColors = useDynamicColors,
        )
    }

    fun statusOf(player: PlayerState): NowPlayingStatus = when {
        player.currentStation == null -> NowPlayingStatus.IDLE
        player.error != null -> NowPlayingStatus.ERROR
        player.isPlaying -> NowPlayingStatus.PLAYING
        player.isLoading || player.isBuffering -> NowPlayingStatus.CONNECTING
        else -> NowPlayingStatus.PAUSED
    }

    fun isActive(player: PlayerState): Boolean =
        player.currentStation != null &&
            (player.isPlaying || (player.error == null && (player.isLoading || player.isBuffering)))

    /**
     * A favorite matches the playing station by uuid; quality variants of the same station
     * carry another uuid but the stream URL the user picked, so that counts as well.
     */
    fun isSameStation(favorite: Station, current: Station): Boolean =
        favorite.uuid == current.uuid ||
            (favorite.streamUrl.isNotBlank() && favorite.streamUrl == current.streamUrl)

    /**
     * Placeholder text for a station without a cached logo: the first letter or digit of the
     * first two words ("Radio Bob" -> "RB"), or the first two of a single word
     * ("1LIVE" -> "1L"). Falls back to a note sign when the name has neither.
     */
    fun initialsOf(name: String): String {
        val words = name.split(' ', '-', '_', '.', '/', '&', '+')
            .map { word -> word.filter(Char::isLetterOrDigit) }
            .filter { it.isNotEmpty() }
        val initials = when {
            words.isEmpty() -> return FALLBACK_INITIALS
            words.size == 1 -> words[0].take(2)
            else -> "${words[0].first()}${words[1].first()}"
        }
        return initials.uppercase()
    }

    private fun String?.safeHttpUrl(): String? {
        val url = this?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val lower = url.lowercase()
        return url.takeIf { lower.startsWith("https://") || lower.startsWith("http://") }
    }

    const val FALLBACK_INITIALS = "♪"
}
