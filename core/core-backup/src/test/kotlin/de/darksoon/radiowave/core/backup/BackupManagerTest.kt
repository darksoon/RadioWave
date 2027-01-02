// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** All or nothing across several stores, also when one fails or the process dies in between. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupManagerTest {

    private class Killed : Error()

    private class FavoritesFake(var stations: BackupFavorites) : BackupStore {
        override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean) =
            if (BackupSection.FAVORITES in sections) file.copy(favorites = stations) else file

        override suspend fun write(file: BackupFile, mode: RestoreMode): Int {
            file.favorites?.let { stations = it }
            return 2
        }
    }

    private class HistoryFake(var history: BackupHistory) : BackupStore {
        var failure: (RestoreMode) -> Throwable? = { null }
        val writes = mutableListOf<RestoreMode>()
        override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean) =
            if (BackupSection.HISTORY in sections) file.copy(history = history) else file

        override suspend fun write(file: BackupFile, mode: RestoreMode): Int {
            writes += mode
            failure(mode)?.let { throw it }
            file.history?.let { history = it }
            return 1
        }
    }

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val journal = RestoreJournal(File(context.noBackupFilesDir, "test/journal.json"))
    private val oldFavorites = BackupFavorites(folders = listOf("old"))
    private val oldHistory = BackupHistory(songs = listOf(BackupPlayedSong("s", "S", "r", null, "old", 1)))
    private val favorites = FavoritesFake(oldFavorites)
    private val history = HistoryFake(oldHistory)
    private var planned = 0
    private val backup = BackupFile(favorites = BackupFavorites(folders = listOf("new")), history = BackupHistory())

    private fun manager() = BackupManager(listOf(favorites, history), journal, "1.1.0", onRestored = { planned++ }, now = { 9L })

    @Test fun `a restore changes every store, plans the alarm and leaves no journal`() = runBlocking {
        assertEquals(RestoreResult.Restored(notAdded = 3), manager().restore(backup, RestoreMode.REPLACE))
        assertEquals(backup.favorites, favorites.stations)
        assertEquals(backup.history, history.history)
        assertEquals(1, planned)
        assertNull(journal.read())
    }

    @Test fun `an error in a later store puts the earlier ones back`() = runBlocking {
        history.failure = { mode -> IllegalStateException("disk full").takeIf { mode != RestoreMode.UNDO } }
        assertEquals(RestoreResult.Unchanged, manager().restore(backup, RestoreMode.REPLACE))
        assertEquals(oldFavorites, favorites.stations)
        assertEquals(oldHistory, history.history)
        assertNull(journal.read())
    }

    @Test fun `killed half way, the next start completes it`() = runBlocking {
        history.failure = { Killed() }
        runCatching { manager().restore(backup, RestoreMode.REPLACE) }
        assertEquals("half way", backup.favorites, favorites.stations)
        assertEquals(oldHistory, history.history)

        history.failure = { null }
        manager().finishInterrupted()
        assertEquals(backup.favorites, favorites.stations)
        assertEquals(backup.history, history.history)
        assertNull(journal.read())
        manager().finishInterrupted() // nothing left to do
        assertEquals(1, planned)
    }

    @Test fun `a plan that was never written completely leaves nothing behind`() = runBlocking {
        val folder = File(context.noBackupFilesDir, "test").apply { mkdirs() }
        File(folder, "journal.json.new").writeText("{\"contents\":")
        manager().finishInterrupted()
        assertEquals(emptyList<String>(), folder.list()!!.toList())
        assertEquals(oldFavorites, favorites.stations)
    }

    @Test fun `if undoing fails as well, the next start undoes it`() = runBlocking {
        history.failure = { IllegalStateException("disk full") }
        assertEquals(RestoreResult.Pending, manager().restore(backup, RestoreMode.REPLACE))
        assertTrue(journal.read()!!.undo)

        history.failure = { null }
        history.writes.clear()
        manager().finishInterrupted()
        assertEquals(listOf(RestoreMode.UNDO), history.writes)
        assertEquals(oldFavorites, favorites.stations)
        assertNull(journal.read())
    }

    @Test fun `a restore that kills the app every time is undone`() = runBlocking {
        history.failure = { mode -> Killed().takeIf { mode != RestoreMode.UNDO } }
        runCatching { manager().restore(backup, RestoreMode.REPLACE) }
        repeat(3) { runCatching { manager().finishInterrupted() } }
        assertEquals("still half way", backup.favorites, favorites.stations)

        manager().finishInterrupted()
        assertEquals(oldFavorites, favorites.stations)
        assertEquals(oldHistory, history.history)
        assertNull(journal.read())
    }

    @Test fun `the app does not crash at every start forever`() = runBlocking {
        history.failure = { Killed() }
        runCatching { manager().restore(backup, RestoreMode.REPLACE) }
        repeat(6) { runCatching { manager().finishInterrupted() } }
        assertNotNull(journal.read())
        history.writes.clear()
        manager().finishInterrupted()
        assertTrue(history.writes.isEmpty())
        assertNull(journal.read())
    }

    @Test fun `when the state before can't be read nothing is touched`() = runBlocking {
        val broken = object : BackupStore {
            override suspend fun read(file: BackupFile, sections: Set<BackupSection>, complete: Boolean) = error("unreadable")
            override suspend fun write(file: BackupFile, mode: RestoreMode) = 0
        }
        val manager = BackupManager(listOf(favorites, broken), journal, "", onRestored = {})
        assertEquals(RestoreResult.Unchanged, manager.restore(backup, RestoreMode.REPLACE))
        assertEquals(oldFavorites, favorites.stations)
        assertEquals(BackupCreateResult.Failed, manager.create(BackupSection.entries.toSet()))
    }

    @Test fun `only chosen parts are written into the file`() = runBlocking {
        val created = manager().create(setOf(BackupSection.FAVORITES)) as BackupCreateResult.Created
        assertFalse(created.withoutSongs)
        assertFalse("history only on request", "history" in created.json)
        val read = BackupReader({ 9L }).read(created.json) as BackupReadResult.Ready
        assertEquals(setOf(BackupSection.FAVORITES), read.contents.sections)
        assertEquals("1.1.0", read.contents.appVersion)
        assertEquals(9L, read.contents.createdAtMs)
        assertEquals(setOf(BackupSection.FAVORITES), backup.only(setOf(BackupSection.FAVORITES, BackupSection.SETTINGS)).sections)
    }

    @Test fun `files that can't be opened`() = runBlocking {
        assertEquals(BackupReadResult.Unreadable, manager().read { null })
        assertEquals(BackupReadResult.Unreadable, manager().read { throw java.io.FileNotFoundException() })
        assertEquals(BackupReadResult.Unreadable, manager().read { throw IllegalStateException("provider is broken") })
    }
}
