// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.widget

import de.darksoon.radiowave.core.model.PlayerError
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StreamMetadata
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FavoritesWidgetStateMapperTest {

    private fun station(uuid: String, name: String = "Station $uuid", url: String = "https://s/$uuid") =
        Station(uuid = uuid, name = name, streamUrl = url, faviconUrl = "https://logo/$uuid.png")

    @Test
    fun `keeps app order, drops duplicates and nameless entries`() {
        val favorites = listOf(station("b"), station("a"), station("b"), station("c", name = "  "))
        val state = FavoritesWidgetStateMapper.map(favorites, PlayerState(), useDynamicColors = false)
        assertEquals(listOf("b", "a"), state.favorites.map { it.uuid })
    }

    @Test
    fun `caps the list at the maximum`() {
        val favorites = (1..80).map { station("s$it") }
        val state = FavoritesWidgetStateMapper.map(favorites, PlayerState(), false, maxFavorites = 50)
        assertEquals(50, state.favorites.size)
        assertEquals("s1", state.favorites.first().uuid)
        assertEquals("s50", state.favorites.last().uuid)
    }

    @Test
    fun `empty favorites produce the empty state`() {
        val state = FavoritesWidgetStateMapper.map(emptyList(), PlayerState(), false)
        assertTrue(state.isEmpty)
        assertEquals(NowPlayingStatus.IDLE, state.nowPlaying.status)
        assertFalse(state.isPlaybackActive)
    }

    @Test
    fun `marks the playing favorite by uuid or by stream url`() {
        val favorites = listOf(station("a"), station("b", url = "https://stream/b"))
        val byUuid = FavoritesWidgetStateMapper.map(
            favorites,
            PlayerState(currentStation = station("a"), isPlaying = true),
            false,
        )
        assertEquals(listOf(true, false), byUuid.favorites.map { it.isCurrent })

        // A quality variant has its own uuid but the same stream URL.
        val variant = Station(uuid = "variant", name = "B HQ", streamUrl = "https://stream/b")
        val byUrl = FavoritesWidgetStateMapper.map(favorites, PlayerState(currentStation = variant), false)
        assertEquals(listOf(false, true), byUrl.favorites.map { it.isCurrent })
    }

    @Test
    fun `status follows the player state`() {
        val s = station("a")
        fun status(p: PlayerState) = FavoritesWidgetStateMapper.statusOf(p)
        assertEquals(NowPlayingStatus.IDLE, status(PlayerState()))
        assertEquals(NowPlayingStatus.PLAYING, status(PlayerState(currentStation = s, isPlaying = true)))
        assertEquals(NowPlayingStatus.CONNECTING, status(PlayerState(currentStation = s, isLoading = true)))
        assertEquals(NowPlayingStatus.CONNECTING, status(PlayerState(currentStation = s, isBuffering = true)))
        assertEquals(NowPlayingStatus.PAUSED, status(PlayerState(currentStation = s)))
        assertEquals(
            NowPlayingStatus.ERROR,
            status(PlayerState(currentStation = s, isLoading = true, error = PlayerError.Unknown("x"))),
        )
    }

    @Test
    fun `play pause shows pause while playing or connecting, not after an error`() {
        val s = station("a")
        assertTrue(FavoritesWidgetStateMapper.isActive(PlayerState(currentStation = s, isPlaying = true)))
        assertTrue(FavoritesWidgetStateMapper.isActive(PlayerState(currentStation = s, isBuffering = true)))
        assertFalse(FavoritesWidgetStateMapper.isActive(PlayerState(currentStation = s)))
        assertFalse(
            FavoritesWidgetStateMapper.isActive(
                PlayerState(currentStation = s, isLoading = true, error = PlayerError.Unknown("x")),
            ),
        )
        assertFalse(FavoritesWidgetStateMapper.isActive(PlayerState(isPlaying = true)))
    }

    @Test
    fun `track line only for a real song while playing`() {
        val s = station("a", name = "Radio Bob")
        val playing = PlayerState(
            currentStation = s,
            isPlaying = true,
            metadata = StreamMetadata(artist = "Queen", title = "Bohemian Rhapsody"),
        )
        assertEquals("Queen – Bohemian Rhapsody", FavoritesWidgetStateMapper.map(listOf(s), playing, false).nowPlaying.trackLine)

        val stationNameOnly = playing.copy(metadata = StreamMetadata(title = "radio bob"))
        assertNull(FavoritesWidgetStateMapper.map(listOf(s), stationNameOnly, false).nowPlaying.trackLine)

        val paused = playing.copy(isPlaying = false)
        assertNull(FavoritesWidgetStateMapper.map(listOf(s), paused, false).nowPlaying.trackLine)
    }

    @Test
    fun `only http logo urls are kept`() {
        val favorites = listOf(
            station("a").copy(faviconUrl = "content://evil/logo"),
            station("b").copy(faviconUrl = " HTTPS://logo/b.png "),
            station("c").copy(faviconUrl = null),
        )
        val state = FavoritesWidgetStateMapper.map(favorites, PlayerState(), false)
        assertEquals(listOf(null, "HTTPS://logo/b.png", null), state.favorites.map { it.logoUrl })
    }

    @Test
    fun `dynamic color setting is passed through`() {
        assertTrue(FavoritesWidgetStateMapper.map(emptyList(), PlayerState(), true).useDynamicColors)
    }

    @Test
    fun `initials for placeholders`() {
        assertEquals("RB", FavoritesWidgetStateMapper.initialsOf("Radio Bob"))
        assertEquals("1L", FavoritesWidgetStateMapper.initialsOf("1LIVE"))
        assertEquals("BR", FavoritesWidgetStateMapper.initialsOf("bayern-radio"))
        assertEquals("ÖR", FavoritesWidgetStateMapper.initialsOf("Ö3 Radio"))
        assertEquals("SW", FavoritesWidgetStateMapper.initialsOf("  SWR3 / Wellenreiter "))
        assertEquals(FavoritesWidgetStateMapper.FALLBACK_INITIALS, FavoritesWidgetStateMapper.initialsOf("+++"))
    }
}
