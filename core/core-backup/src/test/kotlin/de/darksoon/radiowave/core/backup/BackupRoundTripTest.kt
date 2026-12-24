// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.data.repository.DataStoreProgramReminderStore
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.database.RadioWaveDatabase
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.database.entity.ListeningDayEntity
import de.darksoon.radiowave.core.database.entity.ListeningSongEntity
import de.darksoon.radiowave.core.database.entity.RecentEntity
import de.darksoon.radiowave.core.database.entity.SongHistoryEntity
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.SettingsBackupSchema
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.player.reminder.ProgramReminders
import de.darksoon.radiowave.core.podcast.backup.PodcastBackupStore
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.db.EpisodeDownloadEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeStateEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.discover.DiscoverSettings
import de.darksoon.radiowave.core.podcast.download.CleanupRules
import de.darksoon.radiowave.core.podcast.download.DownloadFiles
import de.darksoon.radiowave.core.podcast.download.DownloadSettings
import de.darksoon.radiowave.core.podcast.download.EpisodeInUse
import de.darksoon.radiowave.core.podcast.download.PodcastDownloadManager
import de.darksoon.radiowave.core.podcast.feed.FeedFetchResult
import de.darksoon.radiowave.core.podcast.feed.FeedFetcher
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

/** The real stores and databases: back up, a new phone, restore. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupRoundTripTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsRepository(context)
    private val songs = SavedTracksRepository(context)
    private val reminders = ProgramReminders(context, DataStoreProgramReminderStore(context))
    private val everything = BackupSection.entries.toSet()
    private val files = DownloadFiles(File(context.filesDir, "backup_test"))

    /** The databases of one phone; settings, songs and reminders are files that are cleared instead. */
    private inner class Phone {
        val radio = Room.inMemoryDatabaseBuilder(context, RadioWaveDatabase::class.java).allowMainThreadQueries().build()
        val podcasts = Room.inMemoryDatabaseBuilder(context, PodcastDatabase::class.java).allowMainThreadQueries().build()
        val dao = podcasts.podcastDao()
        val queue = EpisodeQueue(context, dao)
        val downloadSettings = DownloadSettings(context)
        val downloads = PodcastDownloadManager(context, dao, files, downloadSettings)
        private val repository = PodcastRepository(
            dao,
            object : FeedFetcher {
                override suspend fun fetch(url: String, etag: String?, lastModified: String?) =
                    FeedFetchResult.NetworkError(IOException("offline"))
            },
        )
        private val radioPlayer = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PlayerController::class.java)) { _, method, _ ->
            if (method.name == "getPlayerState") MutableStateFlow(PlayerState()) else null
        } as PlayerController
        val player = PodcastPlayer(
            context, repository, OkHttpClient(), PlaybackCoordinator(), radioPlayer, settings, files, EpisodeInUse(), queue,
        )
        private val podcastStore = PodcastBackupStore(
            podcasts.podcastBackupDao(), dao, repository, downloads, files, downloadSettings, DiscoverSettings(context), queue, player,
        )
        val manager = BackupManager(
            listOf(
                RadioDatabaseStore(radio.radioBackupDao(), settings), SavedSongsStore(songs), SettingsStore(settings, podcastStore),
                AlarmStore(settings, reminders), PodcastStore(podcastStore),
            ),
            RestoreJournal(File(context.noBackupFilesDir, "roundtrip/journal.json")),
            appVersion = "1.1.0",
            onRestored = {},
        )

        suspend fun backup(): String = (manager.create(everything) as BackupCreateResult.Created).json

        fun close() {
            radio.close()
            podcasts.close()
        }
    }

    /** The stores hop to the main thread, so it has to keep running while they work. */
    private fun <T> await(block: suspend () -> T): T {
        val result = CoroutineScope(Dispatchers.IO).async { block() }
        val deadline = System.nanoTime() + 60_000_000_000L
        while (!result.isCompleted) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "timed out" }
            Thread.sleep(2)
        }
        return result.getCompleted()
    }

    private suspend fun clearFiles() {
        settings.storeValues(emptyMap(), reset = SettingsBackupSchema.settings.keys + SettingsBackupSchema.alarm.keys)
        settings.setListeningStatsEnabled(false)
        songs.clear()
        reminders.edit { emptyList() }
        DownloadSettings(context).setCleanupRules(CleanupRules())
    }

    private fun read(json: String) = BackupReader().read(json) as BackupReadResult.Ready

    /** Without what differs from one backup to the next anyway. */
    private fun comparable(json: String): BackupFile {
        val contents = read(json).also { assertEquals("own backups are valid", 0, it.skipped) }.contents
        return contents.copy(
            createdAtMs = 0,
            podcasts = contents.podcasts?.let { backup -> backup.copy(podcasts = backup.podcasts.sortedBy { it.feedUrl }) },
        )
    }

    private fun reminder(id: String, title: String) = ProgramReminder(
        id = id, title = title, hour = 20, minute = 15, days = 64, stationUuid = "a", stationName = "A", streamUrl = "https://a.example/live",
    )

    private suspend fun fill(phone: Phone) {
        val now = System.currentTimeMillis()
        val today = java.time.LocalDate.now().toEpochDay()
        val work = phone.radio.favoriteFolderDao().createFolder("Arbeit")
        phone.radio.favoriteFolderDao().createFolder("Leer")
        phone.radio.customStationDao().insertCustomStation(CustomStationEntity("custom-1", "Mein Sender", "http://own.example:8000/x", genre = "talk", addedAt = 3))
        phone.radio.favoriteDao().apply {
            addFavorite(FavoriteEntity("b", "B", "https://b.example/live", tags = "pop,rock", bitrate = 128, codec = "MP3", addedAt = 1, sortOrder = 0))
            addFavorite(FavoriteEntity("custom-1", "Mein Sender", "http://own.example:8000/x", addedAt = 2, sortOrder = 1, folderId = work))
            addFavorite(FavoriteEntity("a", "A", "https://a.example/live", faviconUrl = "https://a.example/i.png", countryCode = "DE", addedAt = 9, sortOrder = 2, folderId = work))
        }
        phone.radio.recentDao().upsertRecent(RecentEntity("a", "A", "https://a.example/live", lastPlayedAt = now - 50, playCount = 4))
        phone.radio.songHistoryDao().insert(SongHistoryEntity(stationUuid = "a", stationName = "A", rawTitle = "X - Y", artist = "X", title = "Y", playedAt = now - 60))
        phone.radio.listeningStatsDao().add(
            listOf(ListeningDayEntity(today, "a", "A", 90_000)),
            listOf(ListeningSongEntity(today, "x", "y", "X", "Y", 3)),
        )
        songs.save("Waterloo", "ABBA", "A")
        settings.setThemeMode(AppSettings.THEME_DARK)
        settings.setConfirmRemoveFavorite(true)
        settings.setListeningStatsEnabled(true)
        settings.setAlarmTime(6, 30)
        settings.setAlarmStationUuid("a")
        settings.setAlarmEnabled(true)
        reminders.save(reminder("r1", "Tatort"))

        val show = phone.dao.insertPodcast(PodcastEntity(feedUrl = "https://feed.example/one", title = "One", artworkUrl = "https://feed.example/1.jpg", subscribedAtMs = 5, autoDownload = true))
        phone.dao.insertPodcast(PodcastEntity(feedUrl = "https://feed.example/two", title = "Two", subscribedAtMs = 6))
        val (started, heard, next, _) = phone.dao.insertEpisodes(
            listOf("started", "heard", "next", "untouched").map {
                EpisodeEntity(podcastId = show, guid = it, title = "Folge $it", description = "long text", audioUrl = "https://cdn.example/$it.mp3", durationMs = 3_600_000)
            },
        )
        phone.dao.upsertState(EpisodeStateEntity(started, positionMs = 60_000, updatedAtMs = 100))
        phone.dao.upsertState(EpisodeStateEntity(heard, played = true, updatedAtMs = 90))
        phone.dao.replaceQueue(listOf(next, started))
        phone.downloadSettings.setCleanupRules(CleanupRules(deletePlayed = true, keepPerPodcast = 3))
    }

    // One test for all steps: the settings files exist once per process.
    @Test fun `back up, restore on a new phone, merge, replace, undo`() {
        val old = Phone()
        await { clearFiles(); fill(old) }
        val json = await { old.backup() }
        val original = comparable(json)
        assertEquals(everything, original.sections)
        assertFalse("nothing about downloads or descriptions", "long text" in json || "fileName" in json)
        assertEquals(setOf("next", "started", "heard"), original.podcasts!!.podcasts.first().episodes.map { it.guid }.toSet())
        assertEquals(listOf("next", "started"), original.podcasts!!.upNext.map { it.guid })

        // A new phone.
        await { clearFiles() }
        val new = Phone()
        assertEquals(RestoreResult.Restored(0), await { new.manager.restore(read(json).contents, RestoreMode.MERGE) })
        assertEquals(original, comparable(await { new.backup() }))
        val state = await { settings.data.first() }
        assertEquals(AppSettings.THEME_DARK, state.themeMode)
        assertTrue(state.alarmEnabled && state.listeningStatsEnabled)
        assertEquals(6 to 30, state.alarmHour to state.alarmMinute)
        val planned = await { reminders.reminders.first() }.single()
        assertTrue("planned with Android again", planned.enabled && planned.plannedAtMs!! > System.currentTimeMillis())
        assertEquals("no downloads", 0, await { new.dao.getDownloads() }.size)
        // The feed brings the rest later and keeps the progress: same guid, same row.
        val episodes = await { new.dao.getEpisodeEntities(new.dao.getPodcastByFeedUrl("https://feed.example/one")!!.id) }
        assertEquals(setOf("started", "heard", "next"), episodes.map { it.guid }.toSet())

        // Merging the same backup again changes nothing.
        await { new.manager.restore(read(json).contents, RestoreMode.MERGE) }
        assertEquals(original, comparable(await { new.backup() }))

        // Merging keeps what is there: own folder, later progress, the alarm that is on.
        await {
            val home = new.radio.favoriteFolderDao().createFolder("Zuhause")
            new.radio.favoriteDao().setFolder("a", home)
            new.radio.favoriteDao().deleteByUuid("b")
            new.radio.favoriteDao().addFavoriteIfAbsent(FavoriteEntity("c", "C", "https://c.example/live", addedAt = 4))
            settings.setAlarmTime(9, 0)
            settings.setThemeMode(AppSettings.THEME_LIGHT)
            val started = new.dao.getQueueIds()[1]
            new.dao.upsertState(EpisodeStateEntity(started, positionMs = 99_000, updatedAtMs = 200))
            new.manager.restore(read(json).contents, RestoreMode.MERGE)
        }
        val merged = comparable(await { new.backup() })
        assertEquals(setOf("a", "b", "c", "custom-1"), merged.favorites!!.stations.map { it.uuid }.toSet())
        assertEquals("Zuhause", merged.favorites!!.stationFolders["a"])
        assertEquals(99_000L, merged.podcasts!!.podcasts.first().episodes.first { it.guid == "started" }.positionMs)
        assertEquals(9, await { settings.data.first() }.alarmHour)
        assertEquals("settings come from the backup", AppSettings.THEME_DARK, await { settings.data.first() }.themeMode)

        // Replacing: only what is in the backup is left, downloads of dropped podcasts go.
        val extra = await {
            val podcast = new.dao.insertPodcast(PodcastEntity(feedUrl = "https://feed.example/extra", title = "Extra", subscribedAtMs = 1))
            val episode = new.dao.insertEpisodes(listOf(EpisodeEntity(podcastId = podcast, guid = "e", title = "e", audioUrl = "https://cdn.example/e.mp3"))).single()
            files.ensureDirectory()
            File(files.directory, "$episode.mp3").writeBytes(ByteArray(3))
            new.dao.upsertDownload(EpisodeDownloadEntity(episode, "COMPLETED", 3, 3, "$episode.mp3", "x", updatedAtMs = 1))
            songs.save("Dancing Queen", "ABBA", "A")
            reminders.save(reminder("r2", "Tagesschau"))
            new.downloadSettings.setCleanupRules(CleanupRules())
            new.manager.restore(read(json).contents, RestoreMode.REPLACE)
            episode
        }
        val replaced = comparable(await { new.backup() })
        assertEquals("a restore must not delete downloads unasked", 0, replaced.podcastSettings!!.cleanupKeepPerPodcast)
        assertEquals(original.copy(podcastSettings = null), replaced.copy(podcastSettings = null))
        assertFalse(File(files.directory, "$extra.mp3").exists())
        assertNull(await { new.dao.getPodcastByFeedUrl("https://feed.example/extra") })

        // An error in the last store: everything before it is put back.
        val other = BackupFile(
            settings = kotlinx.serialization.json.JsonObject(emptyMap()), alarm = kotlinx.serialization.json.JsonObject(emptyMap()),
            favorites = BackupFavorites(), savedTracks = emptyList(), reminders = emptyList(),
            podcasts = de.darksoon.radiowave.core.podcast.backup.BackupPodcasts(
                // The same feed twice, which the reader never lets through: the database refuses it.
                List(2) { de.darksoon.radiowave.core.podcast.backup.BackupPodcast("https://feed.example/twice", "x") },
            ),
        )
        assertEquals(RestoreResult.Unchanged, await { new.manager.restore(other, RestoreMode.REPLACE) })
        assertEquals(replaced, comparable(await { new.backup() }))

        old.close()
        new.close()
    }
}
