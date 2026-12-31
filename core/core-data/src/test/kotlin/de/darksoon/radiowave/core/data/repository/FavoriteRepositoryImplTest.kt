// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.repository

import de.darksoon.radiowave.core.data.policy.StationInputValidator
import de.darksoon.radiowave.core.database.dao.CustomStationDao
import de.darksoon.radiowave.core.database.dao.FavoriteDao
import de.darksoon.radiowave.core.database.dao.FavoriteFolderDao
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.FavoriteFolderEntity
import de.darksoon.radiowave.core.model.FavoritesExport
import de.darksoon.radiowave.core.model.FavoritesExportFolder
import de.darksoon.radiowave.core.model.FavoritesImportOutcome
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

private val testJson = Json { ignoreUnknownKeys = true; coerceInputValues = true }

private class FakeSavedTracks(
    private val tracks: List<SavedTrack> = emptyList(),
    private val result: SavedTracksBackup.MergeResult = SavedTracksBackup.MergeResult(added = 0, notAdded = 0),
) : SavedTracksBackup {
    var merged: List<SavedTrack>? = null

    override suspend fun allTracks(): List<SavedTrack> = tracks
    override suspend fun merge(tracks: List<SavedTrack>): SavedTracksBackup.MergeResult {
        merged = tracks
        return result
    }
}

class FavoriteRepositoryImplTest {

    @Test
    fun `getFavorites prefers custom station details and sets favorite flag`() = runBlocking {
        val favoriteDao = FakeFavoriteDao(
            initialFavorites = listOf(
                FavoriteEntity(
                    stationUuid = "uuid-1",
                    stationName = "Favorite Name",
                    streamUrl = "https://favorite.stream",
                    tags = "rock,pop",
                ),
            ),
        )
        val customStationDao = FakeCustomStationDao(
            initialCustomStations = listOf(
                CustomStationEntity(
                    uuid = "uuid-1",
                    name = "Custom Name",
                    streamUrl = "https://custom.stream",
                    genre = "indie",
                ),
            ),
        )
        val repository = FavoriteRepositoryImpl(favoriteDao, customStationDao, FakeFavoriteFolderDao(), testJson, FakeSavedTracks())

        val favorites = repository.getFavorites().first()

        assertEquals(1, favorites.size)
        assertEquals("Custom Name", favorites.first().name)
        assertEquals("https://custom.stream", favorites.first().streamUrl)
        assertTrue(favorites.first().isFavorite)
        assertTrue(favorites.first().isCustom)
    }

    @Test
    fun `getFavorites builds station from favorite entity with parsed tags`() = runBlocking {
        val favoriteDao = FakeFavoriteDao(
            initialFavorites = listOf(
                FavoriteEntity(
                    stationUuid = "uuid-2",
                    stationName = "Entity Station",
                    streamUrl = "https://entity.stream",
                    tags = " rock, pop , ,jazz ",
                ),
            ),
        )
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())

        val station = repository.getFavorites().first().first()

        assertEquals("Entity Station", station.name)
        assertEquals(listOf("rock", "pop", "jazz"), station.tags)
        assertTrue(station.isFavorite)
    }

    @Test
    fun `toggleFavorite adds and removes station`() = runBlocking {
        val favoriteDao = FakeFavoriteDao()
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val station = Station(
            uuid = "uuid-toggle",
            name = "Toggle",
            streamUrl = "https://toggle.stream",
        )

        repository.toggleFavorite(station)
        assertEquals(1, favoriteDao.currentFavorites().size)
        assertTrue(favoriteDao.currentFavorites().any { it.stationUuid == "uuid-toggle" })

        repository.toggleFavorite(station)
        assertEquals(0, favoriteDao.currentFavorites().size)
    }

    @Test
    fun `reorderFavorites updates sort order by given ids`() = runBlocking {
        val favoriteDao = FakeFavoriteDao(
            initialFavorites = listOf(
                FavoriteEntity(stationUuid = "a", stationName = "A", streamUrl = "https://a", sortOrder = 0),
                FavoriteEntity(stationUuid = "b", stationName = "B", streamUrl = "https://b", sortOrder = 1),
            ),
        )
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())

        repository.reorderFavorites(listOf("b", "a"))

        val sorted = favoriteDao.currentFavorites().sortedBy { it.sortOrder }
        assertEquals(listOf("b", "a"), sorted.map { it.stationUuid })
        assertEquals(listOf(0, 1), sorted.map { it.sortOrder })
    }

    @Test
    fun `exportFavorites serializes current favorites in display order`() = runBlocking {
        val favoriteDao = FakeFavoriteDao(
            initialFavorites = listOf(
                FavoriteEntity(stationUuid = "a", stationName = "A", streamUrl = "https://a", sortOrder = 0),
                FavoriteEntity(stationUuid = "b", stationName = "B", streamUrl = "https://b", sortOrder = 1),
            ),
        )
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())

        val exportedJson = repository.exportFavorites().json
        val export = testJson.decodeFromString(FavoritesExport.serializer(), exportedJson)

        assertEquals(FavoritesExport.CURRENT_VERSION, export.version)
        assertEquals(listOf("a", "b"), export.stations.map { it.uuid })
    }

    @Test
    fun `own stations survive a backup, favorite or not`() = runBlocking {
        val own = CustomStationEntity(uuid = "custom-1", name = "Own", streamUrl = "https://own.example/live")
        val ownFavorite = CustomStationEntity(uuid = "custom-2", name = "Own fav", streamUrl = "https://fav.example/live")
        val source = FavoriteRepositoryImpl(
            FakeFavoriteDao(listOf(FavoriteEntity(stationUuid = "custom-2", stationName = "Own fav", streamUrl = "https://fav.example/live"))),
            FakeCustomStationDao(listOf(own, ownFavorite)), FakeFavoriteFolderDao(), testJson, FakeSavedTracks(),
        )
        val backup = source.exportFavorites().json

        val favoriteDao = FakeFavoriteDao()
        val customDao = FakeCustomStationDao()
        val target = FavoriteRepositoryImpl(favoriteDao, customDao, FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val outcome = target.importFavoritesJson(backup) as FavoritesImportOutcome.Success

        assertEquals(1, outcome.imported)
        assertEquals(2, outcome.customStationsAdded)
        assertEquals(setOf("custom-1", "custom-2"), customDao.getAllCustomStations().first().map { it.uuid }.toSet())
        assertEquals(listOf("custom-2"), favoriteDao.currentFavorites().map { it.stationUuid })
        // Importing again changes nothing.
        val again = target.importFavoritesJson(backup) as FavoritesImportOutcome.Success
        assertEquals(0, again.customStationsAdded)
        assertEquals(2, customDao.getAllCustomStations().first().size)
    }

    @Test
    fun `own stations come back from an older backup, but never take over a directory id`() = runBlocking {
        val customDao = FakeCustomStationDao()
        val repository = FavoriteRepositoryImpl(FakeFavoriteDao(), customDao, FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val export = FavoritesExport(
            exportedAt = 0L,
            stations = listOf(
                Station(uuid = "custom-1", name = "Own", streamUrl = "https://own.example/live", isCustom = true),
                Station(uuid = "directory-id", name = "Odd", streamUrl = "https://odd.example/live", isCustom = true),
                Station(uuid = "custom-3", name = "Bad", streamUrl = "file:///sdcard/a.mp3", isCustom = true),
            ),
        )

        val outcome = repository.importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), export))

        assertEquals(1, (outcome as FavoritesImportOutcome.Success).customStationsAdded)
        assertEquals(listOf("custom-1"), customDao.getAllCustomStations().first().map { it.uuid })
    }

    @Test
    fun `importFavoritesJson adds only stations not already favorited`() = runBlocking {
        val favoriteDao = FakeFavoriteDao(
            initialFavorites = listOf(
                FavoriteEntity(stationUuid = "existing", stationName = "Existing", streamUrl = "https://existing"),
            ),
        )
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val export = FavoritesExport(
            exportedAt = 0L,
            stations = listOf(
                Station(uuid = "existing", name = "Existing (renamed)", streamUrl = "https://existing-renamed"),
                Station(uuid = "new", name = "New", streamUrl = "https://new"),
            ),
        )

        val outcome = repository.importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), export))

        assertTrue(outcome is FavoritesImportOutcome.Success)
        val success = outcome as FavoritesImportOutcome.Success
        assertEquals(1, success.imported)
        assertEquals(1, success.skippedExisting)
        assertEquals(0, success.skippedInvalid)
        // The pre-existing favorite must be untouched, not overwritten by the import.
        assertEquals("Existing", favoriteDao.currentFavorites().first { it.stationUuid == "existing" }.stationName)
        assertTrue(favoriteDao.currentFavorites().any { it.stationUuid == "new" })
    }

    @Test
    fun `importFavoritesJson skips stations with blank streamUrl`() = runBlocking {
        val favoriteDao = FakeFavoriteDao()
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val export = FavoritesExport(
            exportedAt = 0L,
            stations = listOf(
                Station(uuid = "valid", name = "Valid", streamUrl = "https://valid"),
                Station(uuid = "invalid", name = "Invalid", streamUrl = ""),
            ),
        )

        val outcome = repository.importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), export))

        assertTrue(outcome is FavoritesImportOutcome.Success)
        val success = outcome as FavoritesImportOutcome.Success
        assertEquals(1, success.imported)
        assertEquals(0, success.skippedExisting)
        assertEquals(1, success.skippedInvalid)
        assertEquals(1, favoriteDao.currentFavorites().size)
    }

    @Test
    fun `importFavoritesJson applies the shared url validation and the blocklist`() = runBlocking {
        val favoriteDao = FakeFavoriteDao()
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val export = FavoritesExport(
            exportedAt = 0L,
            stations = listOf(
                Station(uuid = "ok", name = "  OK  ", streamUrl = " https://ok.example/live "),
                Station(uuid = "file", name = "File", streamUrl = "file:///sdcard/a.mp3"),
                Station(uuid = "nohost", name = "No host", streamUrl = "https://"),
                Station(uuid = "blocked", name = "Blocked", streamUrl = "https://stream.alnour.com.lb/live"),
            ),
        )

        val outcome = repository.importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), export))

        assertEquals(
            FavoritesImportOutcome.Success(imported = 1, skippedExisting = 0, skippedInvalid = 3, skippedBlocked = 1),
            outcome,
        )
        val stored = favoriteDao.currentFavorites().single()
        assertEquals("OK", stored.stationName)
        assertEquals("https://ok.example/live", stored.streamUrl)
    }

    @Test
    fun `importFavoritesJson caps the number of imported entries`() = runBlocking {
        val favoriteDao = FakeFavoriteDao()
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val total = StationInputValidator.MAX_IMPORT_ENTRIES + 3
        val export = FavoritesExport(
            exportedAt = 0L,
            stations = List(total) { Station(uuid = "id-$it", name = "S$it", streamUrl = "https://s$it.example") },
        )

        val outcome = repository.importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), export))

        val success = outcome as FavoritesImportOutcome.Success
        assertEquals(StationInputValidator.MAX_IMPORT_ENTRIES, success.imported)
        assertEquals(3, success.skippedInvalid)
        assertEquals(StationInputValidator.MAX_IMPORT_ENTRIES, favoriteDao.currentFavorites().size)
    }

    @Test
    fun `importFavoritesJson rejects oversized input without parsing`() = runBlocking {
        val repository = FavoriteRepositoryImpl(FakeFavoriteDao(), FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val oversized = """{"version":1,"exportedAt":0,"stations":[]}""" +
            " ".repeat(StationInputValidator.MAX_IMPORT_BYTES)

        assertEquals(FavoritesImportOutcome.ParseError, repository.importFavoritesJson(oversized))
    }

    @Test
    fun `importFavoritesJson returns ParseError for lists nested without end`() = runBlocking {
        val favoriteDao = FakeFavoriteDao()
        val repository = FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val depth = 500_000
        val nested = "[".repeat(depth) + "]".repeat(depth)
        val station = """{"uuid":"x","name":"X","streamUrl":"https://x"}"""

        val outcome = repository.importFavoritesJson("""{"version":1,"exportedAt":0,"stations":[$station],"savedTracks":$nested}""")

        assertEquals(FavoritesImportOutcome.ParseError, outcome)
        assertTrue(favoriteDao.currentFavorites().isEmpty())
    }

    @Test
    fun `importFavoritesJson returns ParseError for malformed json`() = runBlocking {
        val repository = FavoriteRepositoryImpl(FakeFavoriteDao(), FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())

        val outcome = repository.importFavoritesJson("{ not valid json ")

        assertEquals(FavoritesImportOutcome.ParseError, outcome)
    }

    @Test
    fun `importFavoritesJson returns UnsupportedVersion for a newer format`() = runBlocking {
        val repository = FavoriteRepositoryImpl(FakeFavoriteDao(), FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, FakeSavedTracks())
        val futureJson = """{"version":999,"exportedAt":0,"stations":[]}"""

        val outcome = repository.importFavoritesJson(futureJson)

        assertEquals(FavoritesImportOutcome.UnsupportedVersion(999), outcome)
    }

    // --- Favorite folders ---------------------------------------------------------------

    private fun folderFixture(
        favorites: List<FavoriteEntity> = listOf(
            FavoriteEntity(stationUuid = "a", stationName = "A", streamUrl = "https://a", sortOrder = 0),
            FavoriteEntity(stationUuid = "b", stationName = "B", streamUrl = "https://b", sortOrder = 1),
            FavoriteEntity(stationUuid = "c", stationName = "C", streamUrl = "https://c", sortOrder = 2),
        ),
    ): Triple<FakeFavoriteDao, FakeFavoriteFolderDao, FavoriteRepositoryImpl> {
        val favoriteDao = FakeFavoriteDao(initialFavorites = favorites)
        val folderDao = FakeFavoriteFolderDao(favoriteDao)
        return Triple(favoriteDao, folderDao, FavoriteRepositoryImpl(favoriteDao, FakeCustomStationDao(), folderDao, testJson, FakeSavedTracks()))
    }

    @Test
    fun `createFolder appends folders in order and normalizes the name`() = runBlocking {
        val (_, _, repository) = folderFixture()

        val car = repository.createFolder("  Auto \n ")
        val work = repository.createFolder("Arbeit")

        val folders = repository.getFolders().first()
        assertEquals(listOf("Auto", "Arbeit"), folders.map { it.name })
        assertEquals(listOf(car, work), folders.map { it.id })
        assertEquals(listOf(0, 1), folders.map { it.sortOrder })
    }

    @Test
    fun `createFolder rejects blank names and reuses an existing folder with the same name`() = runBlocking {
        val (_, folderDao, repository) = folderFixture()

        assertNull(repository.createFolder("   "))
        val first = repository.createFolder("Auto")
        val again = repository.createFolder("auto")

        assertEquals(first, again)
        assertEquals(1, folderDao.current().size)
    }

    @Test
    fun `renameFolder refuses blank names and names used by another folder`() = runBlocking {
        val (_, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        repository.createFolder("Arbeit")

        assertFalse(repository.renameFolder(car, " "))
        assertFalse(repository.renameFolder(car, "ARBEIT"))
        assertTrue(repository.renameFolder(car, "Auto (lang)"))
        // Changing only the case of its own name is fine.
        assertTrue(repository.renameFolder(car, "auto (lang)"))

        assertEquals(listOf("auto (lang)", "Arbeit"), repository.getFolders().first().map { it.name })
    }

    @Test
    fun `setFavoriteFolder assigns, moves and clears the folder of a favorite`() = runBlocking {
        val (favoriteDao, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        val work = repository.createFolder("Arbeit")!!

        repository.setFavoriteFolder("a", car)
        assertEquals(car, favoriteDao.folderOf("a"))

        // One folder per favorite: assigning another folder moves it.
        repository.setFavoriteFolder("a", work)
        assertEquals(work, favoriteDao.folderOf("a"))

        repository.setFavoriteFolder("a", null)
        assertNull(favoriteDao.folderOf("a"))
    }

    @Test
    fun `setFavoriteFolder ignores folders that do not exist`() = runBlocking {
        val (favoriteDao, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        repository.setFavoriteFolder("a", car)

        repository.setFavoriteFolder("a", 4711L)
        repository.setFavoriteFolder("b", 4711L)

        assertEquals(car, favoriteDao.folderOf("a"))
        assertNull(favoriteDao.folderOf("b"))
    }

    @Test
    fun `deleteFolder keeps its favorites without a folder`() = runBlocking {
        val (favoriteDao, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        repository.setFavoriteFolder("a", car)
        repository.setFavoriteFolder("b", car)

        repository.deleteFolder(car)

        assertTrue(repository.getFolders().first().isEmpty())
        assertEquals(3, favoriteDao.currentFavorites().size)
        assertTrue(favoriteDao.currentFavorites().all { it.folderId == null })
    }

    @Test
    fun `reorderFolders stores the given order`() = runBlocking {
        val (_, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        val work = repository.createFolder("Arbeit")!!
        val sleep = repository.createFolder("Einschlafen")!!

        repository.reorderFolders(listOf(sleep, car, work))

        assertEquals(listOf("Einschlafen", "Auto", "Arbeit"), repository.getFolders().first().map { it.name })
    }

    @Test
    fun `getGroupedFavorites groups by folder and keeps the favorites order`() = runBlocking {
        val (_, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        val empty = repository.createFolder("Leer")!!
        repository.setFavoriteFolder("c", car)
        repository.setFavoriteFolder("a", car)

        val grouped = repository.getGroupedFavorites().first()

        assertTrue(grouped.hasFolders)
        assertEquals(listOf(car, empty), grouped.folders.map { it.folder.id })
        assertEquals(listOf("a", "c"), grouped.folders[0].stations.map { it.uuid })
        assertTrue(grouped.folders[1].stations.isEmpty())
        assertEquals(listOf("b"), grouped.unfiled.map { it.uuid })
    }

    @Test
    fun `reorderFavorites keeps the folder of every favorite`() = runBlocking {
        val (favoriteDao, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        repository.setFavoriteFolder("b", car)

        repository.reorderFavorites(listOf("c", "b", "a"))

        assertEquals(car, favoriteDao.folderOf("b"))
        assertEquals(listOf("c", "b", "a"), favoriteDao.currentFavorites().sortedBy { it.sortOrder }.map { it.stationUuid })
    }

    @Test
    fun `exportFavorites includes folders and station assignments`() = runBlocking {
        val (_, _, repository) = folderFixture()
        val car = repository.createFolder("Auto")!!
        repository.createFolder("Arbeit")
        repository.setFavoriteFolder("b", car)

        val export = testJson.decodeFromString(FavoritesExport.serializer(), repository.exportFavorites().json)

        assertEquals(FavoritesExport.CURRENT_VERSION, export.version)
        assertEquals(listOf("Auto", "Arbeit"), export.folders.map { it.name })
        assertEquals(mapOf("b" to "Auto"), export.stationFolders)
    }

    @Test
    fun `importFavoritesJson restores folders and assigns new favorites`() = runBlocking {
        val (favoriteDao, _, repository) = folderFixture(favorites = emptyList())
        val export = FavoritesExport(
            exportedAt = 0L,
            stations = listOf(
                Station(uuid = "a", name = "A", streamUrl = "https://a"),
                Station(uuid = "b", name = "B", streamUrl = "https://b"),
            ),
            folders = listOf(FavoritesExportFolder("Auto"), FavoritesExportFolder("Leer")),
            stationFolders = mapOf("a" to "Auto"),
        )

        val outcome = repository.importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), export))

        assertEquals(2, (outcome as FavoritesImportOutcome.Success).foldersCreated)
        val folders = repository.getFolders().first()
        assertEquals(listOf("Auto", "Leer"), folders.map { it.name })
        assertEquals(folders.first().id, favoriteDao.folderOf("a"))
        assertNull(favoriteDao.folderOf("b"))
    }

    @Test
    fun `importFavoritesJson reuses existing folders and never moves a filed favorite`() = runBlocking {
        val (favoriteDao, _, repository) = folderFixture()
        val car = repository.createFolder("auto")!!
        val work = repository.createFolder("Arbeit")!!
        repository.setFavoriteFolder("a", work)
        val export = FavoritesExport(
            exportedAt = 0L,
            stations = listOf(
                Station(uuid = "a", name = "A", streamUrl = "https://a"),
                Station(uuid = "b", name = "B", streamUrl = "https://b"),
            ),
            folders = listOf(FavoritesExportFolder("Auto")),
            stationFolders = mapOf("a" to "Auto", "b" to "Auto"),
        )

        val outcome = repository.importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), export))

        assertEquals(0, (outcome as FavoritesImportOutcome.Success).foldersCreated)
        assertEquals(2, repository.getFolders().first().size)
        // "a" was already in "Arbeit" and stays there; unfiled "b" joins the matching folder.
        assertEquals(work, favoriteDao.folderOf("a"))
        assertEquals(car, favoriteDao.folderOf("b"))
    }

    private fun song(title: String) =
        SavedTrack(id = title, title = title, artist = "ABBA", stationName = "Radio Bob", savedAt = 1L)

    private fun repositoryWith(songs: SavedTracksBackup) =
        FavoriteRepositoryImpl(FakeFavoriteDao(), FakeCustomStationDao(), FakeFavoriteFolderDao(), testJson, songs)

    @Test
    fun `backup carries the saved songs and import hands them to the merge`() = runBlocking {
        val exported = repositoryWith(FakeSavedTracks(listOf(song("Waterloo"), song("SOS")))).exportFavorites().json
        val target = FakeSavedTracks(result = SavedTracksBackup.MergeResult(added = 1, notAdded = 1))

        val outcome = repositoryWith(target).importFavoritesJson(exported)

        assertEquals(listOf("Waterloo", "SOS"), target.merged?.map { it.title })
        assertEquals(
            FavoritesImportOutcome.Success(
                imported = 0,
                skippedExisting = 0,
                skippedInvalid = 0,
                savedTracksAdded = 1,
                savedTracksNotAdded = 1,
            ),
            outcome,
        )
    }

    @Test
    fun `backup without saved songs leaves the list alone`() = runBlocking {
        val target = FakeSavedTracks()
        repositoryWith(target).importFavoritesJson("""{"version":1,"exportedAt":0,"stations":[]}""")
        assertNull(target.merged)
    }

    @Test
    fun `older app versions still read a backup with saved songs`() = runBlocking {
        val exported = repositoryWith(FakeSavedTracks(listOf(song("Waterloo")))).exportFavorites().json
        assertTrue(exported.contains("\"savedTracks\""))
        // To a version without saved songs the key is unknown; the format version must not rise.
        val seenByOldVersion = exported.replace("\"savedTracks\"", "\"unknownKey\"")
        val outcome = repositoryWith(FakeSavedTracks()).importFavoritesJson(seenByOldVersion)
        assertEquals(FavoritesImportOutcome.Success(imported = 0, skippedExisting = 0, skippedInvalid = 0), outcome)
        assertEquals(1, FavoritesExport.CURRENT_VERSION)
    }

    @Test
    fun `broken songs in a backup are counted, everything else is imported`() = runBlocking {
        fun backup(songs: String) =
            """{"version":1,"exportedAt":0,"stations":[{"uuid":"x","name":"X","streamUrl":"https://x"}],"savedTracks":$songs}"""
        val good = """{"id":"1","title":"SOS","artist":null,"stationName":"Bob","savedAt":1}"""
        val target = FakeSavedTracks(result = SavedTracksBackup.MergeResult(added = 1, notAdded = 0))

        val outcome = repositoryWith(target)
            .importFavoritesJson(backup("""[{"id":"2","artist":"ABBA"},$good,"text",null,{"id":"3","title":"A","stationName":"B","savedAt":"soon"}]"""))
        assertEquals(listOf("SOS"), target.merged?.map { it.title })
        assertEquals(
            FavoritesImportOutcome.Success(
                imported = 1,
                skippedExisting = 0,
                skippedInvalid = 0,
                savedTracksAdded = 1,
                savedTracksNotAdded = 4,
            ),
            outcome,
        )

        val noList = repositoryWith(FakeSavedTracks()).importFavoritesJson(backup("""{"a":1}"""))
        assertEquals(1, (noList as FavoritesImportOutcome.Success).imported)
        assertEquals(1, noList.savedTracksNotAdded)
    }

    @Test
    fun `unreadable saved songs do not break export or import of the favorites`() = runBlocking {
        val broken = object : SavedTracksBackup {
            override suspend fun allTracks(): List<SavedTrack> = throw IllegalArgumentException("broken")
            override suspend fun merge(tracks: List<SavedTrack>): SavedTracksBackup.MergeResult =
                throw IllegalArgumentException("broken")
        }
        val exported = repositoryWith(broken).exportFavorites()
        assertTrue("the user is told", exported.savedTracksMissing)
        assertTrue(testJson.decodeFromString(FavoritesExport.serializer(), exported.json).savedTracks.isEmpty())
        assertFalse(repositoryWith(FakeSavedTracks()).exportFavorites().savedTracksMissing)

        val backup = FavoritesExport(exportedAt = 0, stations = emptyList(), savedTracks = listOf(song("SOS")))
        val outcome = repositoryWith(broken).importFavoritesJson(testJson.encodeToString(FavoritesExport.serializer(), backup))
        assertEquals(1, (outcome as FavoritesImportOutcome.Success).savedTracksNotAdded)
    }

    @Test
    fun `importFavoritesJson accepts backups from before folders existed`() = runBlocking {
        val (favoriteDao, _, repository) = folderFixture(favorites = emptyList())
        val legacyJson = """{"version":1,"exportedAt":0,"stations":[{"uuid":"x","name":"X","streamUrl":"https://x"}]}"""

        val outcome = repository.importFavoritesJson(legacyJson)

        assertEquals(
            FavoritesImportOutcome.Success(imported = 1, skippedExisting = 0, skippedInvalid = 0),
            outcome,
        )
        assertTrue(repository.getFolders().first().isEmpty())
        assertNull(favoriteDao.folderOf("x"))
    }
}

private class FakeFavoriteDao(
    initialFavorites: List<FavoriteEntity> = emptyList(),
) : FavoriteDao {
    private val favoritesFlow = MutableStateFlow(initialFavorites)

    override fun getAllFavorites(): Flow<List<FavoriteEntity>> = favoritesFlow

    override suspend fun addFavorite(favorite: FavoriteEntity) {
        val existing = favoritesFlow.value.filterNot { it.stationUuid == favorite.stationUuid }
        favoritesFlow.value = existing + favorite
    }

    override suspend fun removeFavorite(favorite: FavoriteEntity) {
        favoritesFlow.value = favoritesFlow.value.filterNot { it.stationUuid == favorite.stationUuid }
    }

    override fun isFavorite(uuid: String): Flow<Boolean> {
        return MutableStateFlow(favoritesFlow.value.any { it.stationUuid == uuid })
    }

    override suspend fun isFavoriteOnce(uuid: String): Boolean {
        return favoritesFlow.value.any { it.stationUuid == uuid }
    }

    override suspend fun deleteByUuid(uuid: String) {
        favoritesFlow.value = favoritesFlow.value.filterNot { it.stationUuid == uuid }
    }

    override suspend fun getMaxSortOrder(): Int? {
        return favoritesFlow.value.maxOfOrNull { it.sortOrder }
    }

    override suspend fun updateSortOrder(uuid: String, sortOrder: Int) {
        favoritesFlow.value = favoritesFlow.value.map {
            if (it.stationUuid == uuid) it.copy(sortOrder = sortOrder) else it
        }
    }

    override suspend fun setFolder(uuid: String, folderId: Long?) {
        favoritesFlow.value = favoritesFlow.value.map {
            if (it.stationUuid == uuid) it.copy(folderId = folderId) else it
        }
    }

    override suspend fun setFolderIfUnfiled(uuid: String, folderId: Long) {
        favoritesFlow.value = favoritesFlow.value.map {
            if (it.stationUuid == uuid && it.folderId == null) it.copy(folderId = folderId) else it
        }
    }

    fun clearFolder(folderId: Long) {
        favoritesFlow.value = favoritesFlow.value.map {
            if (it.folderId == folderId) it.copy(folderId = null) else it
        }
    }

    fun folderOf(uuid: String): Long? = favoritesFlow.value.first { it.stationUuid == uuid }.folderId

    fun currentFavorites(): List<FavoriteEntity> = favoritesFlow.value
}

private class FakeFavoriteFolderDao(
    private val favoriteDao: FakeFavoriteDao? = null,
) : FavoriteFolderDao {
    private val foldersFlow = MutableStateFlow<List<FavoriteFolderEntity>>(emptyList())
    private var nextId = 1L

    private fun sorted() = foldersFlow.value.sortedWith(compareBy({ it.sortOrder }, { it.id }))

    override fun getAllFolders(): Flow<List<FavoriteFolderEntity>> = foldersFlow.map { sorted() }

    override suspend fun getAllFoldersOnce(): List<FavoriteFolderEntity> = sorted()

    override suspend fun insertFolder(folder: FavoriteFolderEntity): Long {
        val id = nextId++
        foldersFlow.value = foldersFlow.value + folder.copy(id = id)
        return id
    }

    override suspend fun renameFolder(id: Long, name: String) {
        foldersFlow.value = foldersFlow.value.map { if (it.id == id) it.copy(name = name) else it }
    }

    override suspend fun updateSortOrder(id: Long, sortOrder: Int) {
        foldersFlow.value = foldersFlow.value.map { if (it.id == id) it.copy(sortOrder = sortOrder) else it }
    }

    override suspend fun getMaxSortOrder(): Int? = foldersFlow.value.maxOfOrNull { it.sortOrder }

    override suspend fun deleteFolderRow(id: Long) {
        foldersFlow.value = foldersFlow.value.filterNot { it.id == id }
    }

    override suspend fun clearFolderFromFavorites(folderId: Long) {
        favoriteDao?.clearFolder(folderId)
    }

    fun current(): List<FavoriteFolderEntity> = sorted()
}

private class FakeCustomStationDao(
    initialCustomStations: List<CustomStationEntity> = emptyList(),
) : CustomStationDao {
    private val stationsFlow = MutableStateFlow(initialCustomStations)

    override fun getAllCustomStations(): Flow<List<CustomStationEntity>> = stationsFlow

    override suspend fun insertCustomStation(station: CustomStationEntity) {
        val existing = stationsFlow.value.filterNot { it.uuid == station.uuid }
        stationsFlow.value = existing + station
    }

    override suspend fun deleteCustomStation(station: CustomStationEntity) {
        stationsFlow.value = stationsFlow.value.filterNot { it.uuid == station.uuid }
    }

    override suspend fun deleteByUuid(uuid: String) {
        stationsFlow.value = stationsFlow.value.filterNot { it.uuid == uuid }
    }

    override suspend fun getByUuid(uuid: String): CustomStationEntity? {
        return stationsFlow.value.firstOrNull { it.uuid == uuid }
    }
}

