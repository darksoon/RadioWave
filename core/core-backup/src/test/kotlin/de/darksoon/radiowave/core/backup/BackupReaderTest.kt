// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup

import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.podcast.backup.BackupEpisode
import de.darksoon.radiowave.core.podcast.backup.BackupEpisodeRef
import de.darksoon.radiowave.core.podcast.backup.BackupPodcast
import de.darksoon.radiowave.core.podcast.backup.BackupPodcastSettings
import de.darksoon.radiowave.core.podcast.backup.BackupPodcasts
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.InputStream
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupReaderTest {

    private val zone = ZoneId.of("Europe/Berlin")
    private val now = ZonedDateTime.of(2026, 12, 25, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
    private val reader = BackupReader({ now }, { zone })

    private fun json(file: BackupFile) = BackupReader.JSON.encodeToString(BackupFile.serializer(), file)
    private fun ready(text: String) = reader.read(text) as BackupReadResult.Ready
    private fun ready(file: BackupFile) = ready(json(file))
    private fun station(uuid: String, url: String = "https://stream.example.com/$uuid") = Station(uuid = uuid, name = uuid, streamUrl = url, addedAt = 5)

    @Test fun `anything that is no backup is refused`() {
        val refused = listOf(
            "", " ", "null", "[]", "42", "\"text\"", "{}", "{", "not json", "<opml/>", "\u0000\u0001",
            """{"version":1}""",
            """{"kind":"other-app","version":1,"stations":[]}""",
            """{"kind":"radiowave-backup"}""",
            """{"kind":"radiowave-backup","version":0}""",
            """{"kind":"radiowave-backup","version":"x"}""",
            """{"kind":"radiowave-backup","version":1,"favorites":{"stations":"none"}}""",
            """{"stations":[{"name":"without address"}]}""",
        )
        for (text in refused) assertEquals(text, BackupReadResult.NotABackup, reader.read(text))
    }

    @Test fun `a file that was cut off is refused as a whole`() {
        val text = json(BackupFile(createdAtMs = 1, favorites = BackupFavorites(stations = List(50) { station("s$it") })))
        for (length in listOf(text.length - 1, text.length / 2, 60)) {
            assertEquals(BackupReadResult.NotABackup, reader.read(text.take(length)))
        }
        assertEquals(50, ready(text).contents.favorites!!.stations.size)
    }

    @Test fun `newer versions are recognised, whatever else is in them`() {
        assertEquals(BackupReadResult.NewerVersion, reader.read("""{"kind":"radiowave-backup","version":2,"favorites":[1,2]}"""))
        assertEquals(BackupReadResult.NewerVersion, reader.read("""{"version":2,"exportedAt":1,"stations":[{"new":"format"}]}"""))
    }

    @Test fun `new keys in the same version are ignored`() {
        val result = ready("""{"kind":"radiowave-backup","version":1,"mood":{"a":[1]},"favorites":{"stations":[],"stars":3}}""")
        assertEquals(setOf(BackupSection.FAVORITES), result.contents.sections)
    }

    @Test fun `huge input stops at the limit`() {
        var delivered = 0L
        val endless = object : InputStream() {
            override fun read(): Int = ' '.code
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                delivered += len
                b.fill(' '.code.toByte(), off, off + len)
                return len
            }
        }
        assertEquals(BackupReadResult.TooLarge, reader.read(endless))
        assertTrue(delivered <= BackupReader.MAX_BYTES + 1_000_000)
    }

    @Test fun `deeply nested input does no harm`() {
        val nested = "[".repeat(200_000)
        assertEquals(BackupReadResult.NotABackup, reader.read("""{"kind":"radiowave-backup","version":1,"x":$nested"""))
        assertEquals(BackupReadResult.NotABackup, reader.read("""{"kind":"radiowave-backup","version":1,"settings":{"a":$nested"""))
        assertEquals(BackupReadResult.NotABackup, reader.read("""{"stations":$nested"""))
    }

    /** As 1.0.x writes it: without the version number, which was never in the file. */
    @Test fun `favorites backups of older versions are read`() {
        val result = ready(
            """{"exportedAt":1700000000000,"stations":[
                {"uuid":"a","name":"SWR3","streamUrl":"https://swr.example/3","tags":["pop"],"isFavorite":true,"addedAt":7},
                {"uuid":"custom-1","name":"Mein Sender","streamUrl":"http://radio.example:8000/live","isCustom":true,"addedAt":8}],
                "folders":[{"name":"Auto"},{"name":"Leer"}],"stationFolders":{"a":"auto"},
                "savedTracks":[{"id":"x","title":"Waterloo","artist":"ABBA","stationName":"SWR3","savedAt":9},{"broken":1}]}""",
        )
        assertTrue(result.favoritesOnly)
        assertEquals("the broken song", 1, result.skipped)
        val contents = result.contents
        assertEquals(setOf(BackupSection.FAVORITES, BackupSection.SAVED_SONGS), contents.sections)
        assertEquals(1_700_000_000_000, contents.createdAtMs)
        val favorites = contents.favorites!!
        assertEquals(listOf("a", "custom-1"), favorites.stations.map { it.uuid })
        assertEquals(listOf("Auto", "Leer"), favorites.folders)
        assertEquals(mapOf("a" to "auto"), favorites.stationFolders)
        assertEquals(listOf("custom-1"), favorites.customStations.map { it.uuid })
        assertEquals("Waterloo", contents.savedTracks!!.single().title)

        // The first versions had neither folders nor songs.
        val first = ready("""{"version":1,"exportedAt":1,"stations":[{"uuid":"a","name":"A","streamUrl":"https://a.example"}]}""")
        assertEquals(setOf(BackupSection.FAVORITES), first.contents.sections)
    }

    @Test fun `stream and picture addresses are checked like typed ones`() {
        val bad = listOf(
            "javascript:alert(1)", "file:///data/data/x", "content://x/y", "intent://x#Intent;end", "ftp://a.example/x",
            "https://", "//no.scheme", "", "https://a.example/\u0000", "https://a.example/" + "x".repeat(3_000),
        )
        val result = ready(
            BackupFile(
                favorites = BackupFavorites(
                    stations = bad.mapIndexed { index, url -> station("bad$index", url) } +
                        station("ok").copy(faviconUrl = "file:///x", homepageUrl = "javascript:1", name = "A\u0007B"),
                    customStations = bad.mapIndexed { index, url -> station("custom$index", url) },
                ),
                podcasts = BackupPodcasts(
                    podcasts = bad.map { BackupPodcast(feedUrl = it, title = "x") } + BackupPodcast(
                        feedUrl = "https://feed.example/rss", title = "P", artworkUrl = "file:///x", websiteUrl = "content://x",
                        episodes = bad.mapIndexed { index, url -> BackupEpisode("bad$index", "t", url, played = true) } +
                            BackupEpisode("ok", "t", "https://cdn.example/1.mp3", positionMs = 5),
                    ),
                ),
                history = BackupHistory(stations = bad.map { BackupRecentStation(station("h", it), 1) }),
                reminders = bad.mapIndexed { index, url ->
                    ProgramReminder(id = "r$index", hour = 1, minute = 1, days = 127, stationUuid = "s", stationName = "s", streamUrl = url)
                },
            ),
        )
        val favorites = result.contents.favorites!!
        val kept = favorites.stations.single()
        assertEquals("ok", kept.uuid)
        assertEquals("AB", kept.name)
        assertNull(kept.faviconUrl)
        assertNull(kept.homepageUrl)
        assertTrue(favorites.customStations.isEmpty())
        val podcast = result.contents.podcasts!!.podcasts.single()
        assertNull(podcast.artworkUrl)
        assertNull(podcast.websiteUrl)
        assertEquals(listOf("ok"), podcast.episodes.map { it.guid })
        assertTrue(result.contents.history!!.stations.isEmpty())
        assertTrue(result.contents.reminders!!.isEmpty())
        assertEquals(6 * bad.size, result.skipped)
    }

    @Test fun `duplicates and out of range values`() {
        val result = ready(
            BackupFile(
                createdAtMs = now + 99_999,
                favorites = BackupFavorites(
                    folders = listOf("Auto", " auto ", "", "Arbeit"),
                    stations = listOf(station("a"), station("a"), station("b").copy(addedAt = Long.MAX_VALUE)),
                    stationFolders = mapOf("a" to "Neu", "unknown" to "Geist"),
                ),
                podcasts = BackupPodcasts(
                    podcasts = listOf(
                        BackupPodcast(
                            "https://feed.example/rss", "P",
                            episodes = listOf(
                                BackupEpisode("1", "t", "https://cdn.example/1.mp3", positionMs = -5, updatedAtMs = Long.MAX_VALUE),
                                BackupEpisode("2", "t", "https://cdn.example/2.mp3", positionMs = 7, played = true, durationMs = -1),
                            ),
                        ),
                        BackupPodcast("https://feed.example/rss", "again"),
                    ),
                    upNext = listOf(BackupEpisodeRef("https://feed.example/rss", "2"), BackupEpisodeRef("https://feed.example/rss", "gone")),
                ),
                podcastSettings = BackupPodcastSettings(speed = 99f, cleanupKeepPerPodcast = -3, cleanupMaxBytes = 1),
            ),
        )
        val contents = result.contents
        assertEquals(now, contents.createdAtMs)
        val favorites = contents.favorites!!
        assertEquals(listOf("Auto", "Arbeit", "Neu"), favorites.folders)
        assertEquals(mapOf("a" to "Neu"), favorites.stationFolders)
        assertEquals(listOf(5L, now), favorites.stations.map { it.addedAt })
        val podcasts = contents.podcasts!!
        val (one, two) = podcasts.podcasts.single().episodes
        assertEquals(0L, one.positionMs)
        assertEquals(now, one.updatedAtMs)
        assertEquals(0L, two.positionMs)
        assertNull(two.durationMs)
        assertEquals(listOf("2"), podcasts.upNext.map { it.guid })
        assertEquals(BackupPodcastSettings(), contents.podcastSettings)
        assertEquals("station a, podcast, queue entry", 3, result.skipped)
    }

    @Test fun `history and statistics outside of what the app keeps are left out`() {
        fun song(at: Long, title: String = "T") = BackupPlayedSong("s", "S", "raw", null, title, at)
        val today = java.time.LocalDate.of(2026, 12, 25).toEpochDay()
        val result = ready(
            BackupFile(
                history = BackupHistory(
                    songs = listOf(song(now - 1), song(now + 1), song(now - TimeUnit.DAYS.toMillis(31)), song(now - 2, title = " ")),
                ),
                statistics = BackupStatistics(
                    enabled = true,
                    days = listOf(
                        BackupListeningDay(today, "s", "S", 1_000),
                        BackupListeningDay(today + 1, "s", "S", 1_000),
                        BackupListeningDay(today, "t", "T", Long.MAX_VALUE),
                    ),
                    songs = listOf(BackupListeningSong(today, "A", "T", 2), BackupListeningSong(today, "A", "T", -2)),
                ),
            ),
        )
        assertEquals(listOf(now - 1), result.contents.history!!.songs.map { it.playedAtMs })
        assertEquals(1, result.contents.statistics!!.days.size)
        assertEquals(1, result.contents.statistics!!.songs.size)
        assertEquals(6, result.skipped)
    }

    private fun alarm(days: Int, createdAt: Long, hour: Int = 7) = ready(
        BackupFile(
            createdAtMs = createdAt,
            alarm = JsonObject(
                mapOf(
                    "alarm_enabled" to JsonPrimitive(true), "alarm_hour" to JsonPrimitive(hour),
                    "alarm_days" to JsonPrimitive(days), "theme_mode" to JsonPrimitive("dark"),
                ),
            ),
        ),
    ).contents.alarm!!.jsonObject

    @Test fun `a one-time alarm from the past does not ring again`() {
        val yesterday = now - TimeUnit.DAYS.toMillis(1) - 1
        assertEquals(JsonPrimitive(false), alarm(days = 0, createdAt = yesterday)["alarm_enabled"])
        assertEquals("tomorrow at 7", JsonPrimitive(true), alarm(days = 0, createdAt = now - 60_000)["alarm_enabled"])
        assertEquals("every day", JsonPrimitive(true), alarm(days = 127, createdAt = 0)["alarm_enabled"])
        assertNull("no alarm setting", alarm(days = 127, createdAt = 0)["theme_mode"])
    }

    @Test fun `reminders are planned anew and a missed one-time reminder stays off`() {
        fun reminder(id: String, days: Int, plannedAt: Long?) = ProgramReminder(
            id = id, title = "Tatort", hour = 20, minute = 15, days = days, plannedAtMs = plannedAt, plannedDate = "2026-12-20",
            missedAtMs = 5, stationUuid = "s", stationName = "S", streamUrl = "https://s.example/live",
        )
        val reminders = ready(
            BackupFile(
                reminders = listOf(
                    reminder("weekly", days = 64, plannedAt = now - 5), reminder("ahead", days = 0, plannedAt = now + 5),
                    reminder("over", days = 0, plannedAt = now - 5), reminder("../../evil id", days = 1, plannedAt = null),
                    reminder("never", days = 1, plannedAt = null).copy(hour = 24),
                ),
            ),
        ).contents.reminders!!
        assertEquals(listOf(true, true, false, true), reminders.map { it.enabled })
        assertTrue(reminders.all { it.plannedAtMs == null && it.plannedDate == null && it.missedAtMs == null })
        assertFalse(reminders[3].id.contains("/"))
    }

    @Test fun `songs get the id the app would give them`() {
        val tracks = ready(
            BackupFile(
                savedTracks = listOf(
                    SavedTrack("wrong", "Waterloo", "ABBA", "S", 1), SavedTrack("other", "waterloo", "abba", "S", 2),
                    SavedTrack("empty", " ", null, "S", 3),
                ),
            ),
        )
        assertEquals(1, tracks.contents.savedTracks!!.size)
        assertEquals(2, tracks.skipped)
    }
}
