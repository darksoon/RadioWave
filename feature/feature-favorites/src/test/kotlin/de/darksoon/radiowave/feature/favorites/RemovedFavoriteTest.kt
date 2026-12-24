// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.favorites

import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.model.Station
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RemovedFavoriteTest {
    private var favorites = listOf<Station>()
    private var folder: Pair<String, Long?>? = null

    @Suppress("UNCHECKED_CAST")
    private val repository = Proxy.newProxyInstance(
        FavoriteRepository::class.java.classLoader,
        arrayOf(FavoriteRepository::class.java),
    ) { _, method, args ->
        when (method.name) {
            "getFavorites" -> flowOf(favorites)
            "toggleFavorite" -> {
                val station = args[0] as Station
                favorites = if (station in favorites) favorites - station else favorites + station
            }
            "reorderFavorites" -> favorites = (args[0] as List<String>).map { id -> favorites.first { it.uuid == id } }
            "setFavoriteFolder" -> folder = args[0] as String to args[1] as Long?
            else -> error("Unexpected call: ${method.name}")
        }.let { if (method.name == "getFavorites") it else Unit }
    } as FavoriteRepository

    private fun station(uuid: String) = Station(uuid = uuid, name = uuid, streamUrl = "https://example.org/$uuid", addedAt = 0)

    @Test
    fun `undo puts the favorite back to its place and folder`() = runTest {
        favorites = listOf(station("a"), station("c"), station("new"))
        repository.restore(RemovedFavorite(station("b"), order = listOf("a", "b", "c", "gone"), folderId = 7))
        assertEquals(listOf("a", "b", "c", "new"), favorites.map { it.uuid })
        assertEquals("b" to 7L, folder)
    }

    @Test
    fun `undo does nothing when the station is a favorite again`() = runTest {
        favorites = listOf(station("a"), station("b"))
        repository.restore(RemovedFavorite(station("b"), order = listOf("b", "a"), folderId = 7))
        assertEquals(listOf("a", "b"), favorites.map { it.uuid })
        assertTrue(folder == null)
    }
}
