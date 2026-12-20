package de.darksoon.radiowave.auto

import de.darksoon.radiowave.core.model.FavoriteFolder
import de.darksoon.radiowave.core.model.GroupedFavorites
import de.darksoon.radiowave.core.model.Station
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FavoriteFolderBrowseTest {

    // Fixed addedAt: the default is the current time, which made equal stations differ by a millisecond.
    private fun station(id: String) = Station(uuid = id, name = id, streamUrl = "https://stream.example/$id", addedAt = 0L)

    private val favorites = listOf(station("a"), station("b"), station("c"), station("d"))
    private val car = FavoriteFolder(id = 1, name = "Auto", sortOrder = 0)
    private val work = FavoriteFolder(id = 2, name = "Arbeit", sortOrder = 1)
    private val sleep = FavoriteFolder(id = 3, name = "Einschlafen", sortOrder = 2)

    @Test
    fun `without folders the favorites stay a flat list`() {
        val grouped = GroupedFavorites.from(favorites, emptyList(), emptyMap())

        val entries = FavoriteFolderBrowse.favoritesEntries(grouped, maxChildren = 50)

        assertEquals(favorites.map { FavoriteFolderBrowse.Entry.StationEntry(it) }, entries)
    }

    @Test
    fun `only empty folders also keep the flat list`() {
        val grouped = GroupedFavorites.from(favorites, listOf(car, work), emptyMap())

        val entries = FavoriteFolderBrowse.favoritesEntries(grouped, maxChildren = 50)

        assertEquals(favorites.map { FavoriteFolderBrowse.Entry.StationEntry(it) }, entries)
    }

    @Test
    fun `non-empty folders come first in folder order, then unfiled favorites`() {
        val grouped = GroupedFavorites.from(
            favorites,
            listOf(work, sleep, car),
            mapOf("a" to car.id, "c" to car.id, "d" to work.id),
        )

        val entries = FavoriteFolderBrowse.favoritesEntries(grouped, maxChildren = 50)

        assertEquals(
            listOf(
                FavoriteFolderBrowse.Entry.Folder(car, 2),
                FavoriteFolderBrowse.Entry.Folder(work, 1),
                FavoriteFolderBrowse.Entry.StationEntry(station("b")),
            ),
            entries,
        )
    }

    @Test
    fun `assignments to unknown folders count as unfiled`() {
        val grouped = GroupedFavorites.from(favorites, listOf(car), mapOf("a" to car.id, "b" to 99L))

        assertEquals(listOf("b", "c", "d"), grouped.unfiled.map { it.uuid })
    }

    @Test
    fun `folder children keep the favorites order and unknown folders return null`() {
        val grouped = GroupedFavorites.from(favorites, listOf(car), mapOf("d" to car.id, "b" to car.id))

        assertEquals(listOf("b", "d"), FavoriteFolderBrowse.folderStations(grouped, car.id, 50)?.map { it.uuid })
        assertNull(FavoriteFolderBrowse.folderStations(grouped, 42L, 50))
    }

    @Test
    fun `queue stays inside the folder of the started station`() {
        val grouped = GroupedFavorites.from(favorites, listOf(car), mapOf("a" to car.id, "c" to car.id))

        assertEquals(listOf("a", "c"), FavoriteFolderBrowse.queueFor(grouped, station("c"))?.map { it.uuid })
        assertEquals(listOf("b", "d"), FavoriteFolderBrowse.queueFor(grouped, station("b"))?.map { it.uuid })
        assertNull(FavoriteFolderBrowse.queueFor(grouped, station("unknown")))
    }

    @Test
    fun `queue is untouched without folders`() {
        val grouped = GroupedFavorites.from(favorites, emptyList(), emptyMap())

        assertNull(FavoriteFolderBrowse.queueFor(grouped, station("a")))
    }

    @Test
    fun `folder media ids round-trip`() {
        assertEquals(7L, FavoriteFolderBrowse.parseFolderId(FavoriteFolderBrowse.folderMediaId(7L)))
        assertNull(FavoriteFolderBrowse.parseFolderId("genre:rock"))
        assertNull(FavoriteFolderBrowse.parseFolderId("favorite_folder:abc"))
    }
}
