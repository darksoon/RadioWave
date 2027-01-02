// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import android.content.Context
import android.os.Looper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import de.darksoon.radiowave.core.backup.BackupReader
import de.darksoon.radiowave.core.data.repository.SavedTracksRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.database.RadioWaveDatabase
import de.darksoon.radiowave.core.database.entity.CustomStationEntity
import de.darksoon.radiowave.core.database.entity.FavoriteEntity
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.player.PlayerController
import de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator
import de.darksoon.radiowave.core.podcast.backup.PodcastBackupStore
import de.darksoon.radiowave.core.podcast.data.EpisodeQueue
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.db.EpisodeEntity
import de.darksoon.radiowave.core.podcast.db.EpisodeStateEntity
import de.darksoon.radiowave.core.podcast.db.PodcastDatabase
import de.darksoon.radiowave.core.podcast.db.PodcastEntity
import de.darksoon.radiowave.core.podcast.discover.DiscoverSettings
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
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.util.Base64

/** Phones with real databases and a server that behaves like functions/sync.js, or misbehaves. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SyncManagerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val settings = SettingsRepository(context)
    private val songs = SavedTracksRepository(context)
    private val server = FakeServer()
    private val phones = ArrayList<Phone>()

    private class Box(val token: String, var version: Long, var data: String)

    private class FakeServer : Interceptor {
        val boxes = HashMap<String, Box>()
        val requests = ArrayList<String>()

        /** Called before a request is handled; may throw or return an answer of its own. */
        var before: (method: String) -> Pair<Int, String>? = { null }
        var loseNextAnswer = false
        var withHeader = true

        /** Sends the block also to somebody who has this version already. */
        var always200 = false

        override fun intercept(chain: Interceptor.Chain): Response = synchronized(this) {
            val request = chain.request()
            val sent = request.body?.let { body -> Buffer().also(body::writeTo).readUtf8() }.orEmpty()
            requests += "${request.method} ${request.url} ${request.headers} $sent"
            val id = request.header("X-Sync-Box")!!
            val token = request.header("Authorization")!!.removePrefix("Bearer ")
            val own = before(request.method)
            val box = boxes[id]?.takeIf { it.token == token }
            var etag: Long? = null
            val (code, text) = own ?: when (request.method) {
                "GET" -> when {
                    box == null -> 404 to ""
                    !always200 && request.header("If-None-Match") == "\"${box.version}\"" -> 304 to ""
                    else -> { etag = box.version; 200 to box.data }
                }
                "PUT" -> {
                    val expected = request.header("If-Match")!!.trim('"').toLong()
                    when {
                        box == null && expected == 0L -> { boxes[id] = Box(token, 1, sent); 200 to "{}" }
                        box == null -> 404 to ""
                        box.version != expected -> 412 to "{}"
                        else -> { box.version++; box.data = sent; 200 to "{}" }
                    }
                }
                else -> if (boxes.remove(id) != null) 204 to "" else 404 to ""
            }
            if (loseNextAnswer) { loseNextAnswer = false; throw IOException("lost") }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("x")
                .apply { if (withHeader) header("X-Sync", "1"); etag?.let { header("ETag", "\"$it\"") } }
                .body(text.toResponseBody()).build()
        }
    }

    private inner class Phone(name: String) {
        val radio = Room.inMemoryDatabaseBuilder(context, RadioWaveDatabase::class.java).allowMainThreadQueries().build()
        val podcasts = Room.inMemoryDatabaseBuilder(context, PodcastDatabase::class.java).allowMainThreadQueries().build()
        val dao = podcasts.podcastDao()
        private val files = DownloadFiles(File(context.filesDir, "sync_$name"))
        private val queue = EpisodeQueue(context, dao)
        private val downloadSettings = DownloadSettings(context)
        val repository = PodcastRepository(
            dao,
            object : FeedFetcher {
                override suspend fun fetch(url: String, etag: String?, lastModified: String?) = FeedFetchResult.NetworkError(IOException("offline"))
            },
        )
        private val radioPlayer = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(PlayerController::class.java)) { _, method, _ ->
            if (method.name == "getPlayerState") MutableStateFlow(PlayerState()) else null
        } as PlayerController
        private val player = PodcastPlayer(
            context, repository, OkHttpClient(), PlaybackCoordinator(), radioPlayer, settings, files, EpisodeInUse(), queue,
        )
        private val podcastStore = PodcastBackupStore(
            podcasts.podcastBackupDao(), dao, repository, PodcastDownloadManager(context, dao, files, downloadSettings), files,
            downloadSettings, DiscoverSettings(context), queue, player,
        )
        private val file = File(context.noBackupFilesDir, "sync_test/$name/state.json").also { it.parentFile?.deleteRecursively() }
        val local = SyncLocalData(
            radio.radioBackupDao(), songs, settings, podcastStore, databaseMarks = { listOf(radio.syncMark(), podcasts.syncMark()) },
        )
        var isRestoring = false
        val state get() = SyncStateFile(file).read()
        val manager get() = SyncManager(local, SyncServer(OkHttpClient.Builder().addInterceptor(server).build()), SyncStateFile(file), { isRestoring })

        init { phones += this }

        suspend fun favorite(vararg ids: String) = ids.forEach {
            radio.favoriteDao().addFavorite(FavoriteEntity(it, it.uppercase(), "https://$it.example/live", addedAt = 5, sortOrder = favorites().size))
        }
        suspend fun remove(id: String) = radio.favoriteDao().deleteByUuid(id)
        suspend fun favorites() = local.read().favorites.map { it.station.uuid }
        suspend fun podcast(url: String = FEED, vararg guids: String): List<Long> {
            val id = dao.insertPodcast(PodcastEntity(feedUrl = url, title = "Show", subscribedAtMs = 5))
            return dao.insertEpisodes(guids.map { EpisodeEntity(podcastId = id, guid = it, title = it, audioUrl = "https://cdn.example/$it.mp3") })
        }
    }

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

    @Before fun clear() = await {
        songs.clear()
        settings.storeValues(emptyMap(), reset = SyncSettings.rules.keys)
    }

    @After fun close() = phones.forEach { it.radio.close(); it.podcasts.close() }

    private suspend fun paired(fill: suspend (Phone) -> Unit = {}): Pair<Phone, Phone> {
        val a = Phone("a").also { fill(it) }
        val b = Phone("b")
        assertEquals(SyncResult.OK, a.manager.create())
        assertEquals(SyncResult.OK, b.manager.join(a.manager.pairingCode()!!))
        return a to b
    }

    private suspend fun ok(vararg order: Phone) = order.forEach { assertEquals(SyncResult.OK, it.manager.sync()) }

    private fun secretOf(phone: Phone) = SyncSecret.fromCode(phone.state!!.code)!!

    /** Writes into the box what another device would have written. */
    private fun inject(phone: Phone, document: SyncDocument) {
        val box = server.boxes.values.single()
        val last = Base64.getDecoder().decode(box.data)
        val text = SyncCipher(secretOf(phone)).decrypt(last, box.version)
        val previous = BackupReader.JSON.decodeFromString(SyncBox.serializer(), text).previous
        val print = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(last).copyOf(16))
        injectText(phone, BackupReader.JSON.encodeToString(SyncBox.serializer(), SyncBox(document.version, previous + print, document)))
    }

    private fun injectText(phone: Phone, text: String) {
        val box = server.boxes.values.single()
        box.version++
        box.data = Base64.getEncoder().encodeToString(SyncCipher(secretOf(phone)).encrypt(text, box.version))
    }

    private suspend fun Phone.episode(guid: String) =
        dao.getEpisodeEntities(dao.getPodcasts().single().id).first { it.guid == guid }.id

    @Test fun `pairing puts both together, later changes and deletions go both ways`() = await {
        val a = Phone("a").apply { favorite("one", "two") }
        val b = Phone("b").apply { favorite("two", "three") }
        a.manager.create()
        assertEquals(SyncResult.OK, b.manager.join(a.manager.pairingCode()!!.lowercase()))
        ok(a)
        assertEquals(setOf("one", "two", "three"), a.favorites().toSet())
        assertEquals(a.favorites(), b.favorites())

        a.remove("two")
        b.favorite("four")
        ok(a, b, a)
        assertEquals(setOf("one", "three", "four"), a.favorites().toSet())
        assertEquals(a.local.read(), b.local.read())
    }

    @Test fun `folders, order and own stations`() = await {
        val (a, b) = paired { it.favorite("one", "two", "three") }
        val car = a.radio.favoriteFolderDao().createFolder("Auto")
        a.radio.favoriteDao().setFolder("one", car)
        b.radio.customStationDao().insertCustomStation(CustomStationEntity("own", "Mein", "http://own.example:8000/x", genre = "talk", addedAt = 3))
        ok(a, b, a)
        assertEquals("Auto", b.local.read().favorites.first { it.station.uuid == "one" }.folder)
        assertEquals(listOf("own"), a.local.read().customStations.map { it.uuid })
        b.radio.openHelper.writableDatabase.execSQL("UPDATE favorite_folders SET name = 'Unterwegs'")
        b.radio.customStationDao().deleteByUuid("own")
        ok(b, a)
        assertEquals(b.local.read(), a.local.read())
        assertEquals(emptyList<Station>(), a.local.read().customStations)
    }

    @Test fun `progress, not played again, queue and unfollowing`() = await {
        val (a, b) = paired { phone ->
            val (x, y) = phone.podcast(FEED, "x", "y")
            phone.dao.upsertState(EpisodeStateEntity(x, positionMs = 60_000, updatedAtMs = 100))
            phone.dao.upsertState(EpisodeStateEntity(y, played = true, updatedAtMs = 100))
            phone.dao.replaceQueue(listOf(y, x))
        }
        assertEquals(a.local.read(), b.local.read())
        assertEquals(listOf("y", "x"), b.local.read().upNext.map { it.guid })

        b.repository.setPlayed(b.episode("y"), false)
        b.repository.savePosition(b.episode("x"), 90_000, null)
        ok(b, a)
        assertEquals(false, a.dao.getState(a.episode("y"))!!.played)
        assertEquals(90_000L, a.dao.getState(a.episode("x"))!!.positionMs)
        ok(a, b, a)
        assertEquals("stays so", false, b.dao.getState(b.episode("y"))!!.played)

        a.dao.deletePodcast(a.dao.getPodcastByFeedUrl(FEED)!!.id)
        ok(a, b)
        assertEquals(emptyList<PodcastEntity>(), b.dao.getPodcasts())
        ok(a)
        assertEquals(emptyList<PodcastEntity>(), a.dao.getPodcasts())
    }

    @Test fun `a feed that moved keeps its rows on the other device`() = await {
        val (a, b) = paired { phone ->
            val (x) = phone.podcast(FEED, "x")
            phone.dao.upsertState(EpisodeStateEntity(x, positionMs = 60_000, updatedAtMs = 100))
        }
        val before = b.dao.getPodcasts().single().id
        a.podcasts.openHelper.writableDatabase.execSQL("UPDATE podcasts SET feedUrl = 'https://new.example/feed'")
        ok(a, b)
        assertEquals(before to "https://new.example/feed", b.dao.getPodcasts().single().let { it.id to it.feedUrl })
    }

    @Test fun `a moved feed loses neither progress nor the podcast`() = await {
        val (a, b) = paired { phone ->
            val (x) = phone.podcast(FEED, "x", "y")
            phone.dao.upsertState(EpisodeStateEntity(x, positionMs = 60_000, updatedAtMs = 100))
        }
        b.dao.insertEpisodes(listOf(EpisodeEntity(podcastId = b.dao.getPodcasts().single().id, guid = "y", title = "y", audioUrl = "https://cdn.example/y.mp3")))
        val before = b.dao.getPodcasts().single().id
        a.podcasts.openHelper.writableDatabase.execSQL("UPDATE podcasts SET feedUrl = 'https://new.example/feed'")
        ok(a)
        b.repository.savePosition(b.episode("x"), 90_000, null)
        b.repository.savePosition(b.episode("y"), 30_000, null)
        b.dao.replaceQueue(listOf(b.episode("y")))
        ok(b, a)
        assertEquals(before to "https://new.example/feed", b.dao.getPodcasts().single().let { it.id to it.feedUrl })
        for (phone in listOf(a, b)) {
            assertEquals(90_000L, phone.dao.getState(phone.episode("x"))!!.positionMs)
            assertEquals(30_000L, phone.dao.getState(phone.episode("y"))!!.positionMs)
            assertEquals(listOf("y"), phone.local.read().upNext.map { it.guid })
        }
    }

    @Test fun `a paused player does not bring back its old position`() = await {
        val (a, b) = paired { phone ->
            val (x) = phone.podcast(FEED, "x")
            phone.dao.upsertState(EpisodeStateEntity(x, positionMs = 60_000, updatedAtMs = 100))
        }
        b.repository.savePosition(b.episode("x"), 90_000, null)
        ok(b)
        a.repository.savePosition(a.episode("x"), 60_000, null)
        assertEquals(100L, a.dao.getState(a.episode("x"))!!.updatedAtMs)
        ok(a, b)
        assertEquals(90_000L, a.dao.getState(a.episode("x"))!!.positionMs)
        assertEquals(90_000L, b.dao.getState(b.episode("x"))!!.positionMs)
    }

    @Test fun `an episode with another guid here keeps its later progress`() = await {
        val a = Phone("a")
        a.podcast(FEED, "here")
        a.manager.create()
        val other = SyncEpisode(FEED, "there", "there", "https://cdn.example/here.mp3", positionMs = 10_000, updatedAtMs = 100)
        inject(a, a.state!!.baseRemote!!.copy(episodes = listOf(other)))
        ok(a)
        assertEquals(10_000L, a.dao.getState(a.episode("here"))!!.positionMs)
        a.repository.savePosition(a.episode("here"), 50_000, null)
        a.favorite("one")
        ok(a, a)
        assertEquals(50_000L, a.dao.getState(a.episode("here"))!!.positionMs)
        assertEquals(1, a.dao.getEpisodeEntities(a.dao.getPodcasts().single().id).size)
    }

    @Test fun `too many songs for one list are refused, not deleted`() = await {
        songs.save("Waterloo", "ABBA", "A")
        val a = Phone("a")
        a.manager.create()
        val many = (1..SavedTracksRepository.MAX_TRACKS).map {
            SavedTrack(SavedTracksRepository.idOf("Song $it", "B")!!, "Song $it", "B", "S", savedAt = it.toLong())
        }
        inject(a, a.state!!.baseRemote!!.copy(songs = many))
        // Changed here as well, so it is not taken for deleted.
        songs.save("Fernando", "ABBA", "A")
        assertEquals(SyncResult.TOO_LARGE, a.manager.sync())
        assertEquals(setOf("Waterloo", "Fernando"), songs.allTracks().map { it.title }.toSet())
        songs.remove(SavedTracksRepository.idOf("Fernando", "ABBA")!!)
        ok(a)
    }

    @Test fun `a database that had to start anew is filled again, not emptied everywhere`() = await {
        val (a, b) = paired { it.favorite("one", "two"); it.podcast(FEED, "x") }
        b.radio.openHelper.writableDatabase.apply { execSQL("DELETE FROM favorites"); execSQL("PRAGMA application_id = 0") }
        ok(b, a)
        assertEquals(listOf("one", "two"), b.favorites())
        assertEquals(listOf("one", "two"), a.favorites())
        // From then on deletions count again.
        b.remove("one")
        ok(b, a)
        assertEquals(listOf("two"), a.favorites())
    }

    @Test fun `what this device holds already stays, whatever the check says`() = await {
        val a = Phone("a")
        a.radio.favoriteDao().addFavorite(FavoriteEntity("odd", "Odd", "rtsp://odd.example/live", addedAt = 5, sortOrder = 0))
        assertEquals(SyncResult.OK, a.manager.create())
        ok(a)
        assertEquals(listOf("odd"), a.favorites())
        val b = Phone("b")
        assertEquals(SyncResult.OK, b.manager.join(a.manager.pairingCode()!!))
        b.favorite("fine")
        ok(b, a, b)
        assertEquals(setOf("odd", "fine"), a.favorites().toSet())
        assertEquals(listOf("fine"), b.favorites())
    }

    @Test fun `no sync while a restore is not finished`() = await {
        val (a, _) = paired { it.favorite("one") }
        a.remove("one")
        a.isRestoring = true
        assertEquals(SyncResult.FAILED, a.manager.sync())
        assertEquals(1, a.state!!.baseRemote!!.favorites.size)
        a.isRestoring = false
        a.favorite("one")
        ok(a)
    }

    @Test fun `setting up is finished although the screen is gone`() = await {
        val a = Phone("a").apply { favorite("one") }
        var job: kotlinx.coroutines.Job? = null
        server.before = { method -> if (method == "PUT") job!!.cancel(); null }
        job = CoroutineScope(Dispatchers.IO).launch(start = kotlinx.coroutines.CoroutineStart.LAZY) { a.manager.create() }
        job.start()
        job.join()
        server.before = { null }
        assertTrue(a.state!!.syncedAtMs > 0L)
        ok(a)
    }

    @Test fun `two different blocks with the same number are noticed`() = await {
        val (a, b) = paired { it.favorite("one") }
        ok(a)
        val box = server.boxes.values.single()
        val fork = box.version to box.data
        a.favorite("fromA")
        ok(a)
        // The server tells both that they were first.
        box.version = fork.first
        box.data = fork.second
        b.favorite("fromB")
        ok(b)
        server.always200 = true
        assertEquals(SyncResult.NOT_TRUSTED, a.manager.sync())
        server.always200 = false
        b.favorite("later")
        ok(b)
        assertEquals(SyncResult.NOT_TRUSTED, a.manager.sync())
        assertEquals(listOf("one", "fromA"), a.favorites())
    }

    @Test fun `contents nobody would write are refused before they are used`() = await {
        val (a, _) = paired { it.favorite("one") }
        val box = server.boxes.values.single()
        val good = box.version to box.data
        val deep = "[".repeat(200_000) + "]".repeat(200_000)
        val long = (1..20_000).joinToString(",") { """{"feedUrl":"https://$it.example","title":"x"}""" }
        for (content in listOf(""""settings":{"a":$deep}""", """"settings":{"a":[1]}""", """"podcasts":[$long]""")) {
            injectText(a, """{"version":1,"previous":[],"document":{$content}}""")
            assertEquals(SyncResult.NOT_TRUSTED, a.manager.sync())
            box.version = good.first
            box.data = good.second
        }
        ok(a)
        assertEquals(listOf("one"), a.favorites())
    }

    @Test fun `songs and settings`() = await {
        // Both are files that exist once per process: the other device is played by inject().
        songs.save("Waterloo", "ABBA", "A")
        settings.setThemeMode(AppSettings.THEME_DARK)
        val a = Phone("a")
        a.manager.create()
        val box = a.state!!.baseRemote!!
        assertEquals("Waterloo", box.songs.single().title)
        assertEquals(JsonPrimitive("dark"), box.settings[AppSettings.KEY_THEME_MODE])
        val other = SavedTrack(SavedTracksRepository.idOf("Dancing", "ABBA")!!, "Dancing", "ABBA", "B", savedAt = 50)
        inject(a, box.copy(songs = listOf(other), settings = box.settings + (AppSettings.KEY_THEME_MODE to JsonPrimitive("light"))))
        songs.save("Fernando", "ABBA", "A")
        ok(a)
        assertEquals(setOf("Fernando", "Dancing"), songs.allTracks().map { it.title }.toSet())
        assertEquals(AppSettings.THEME_LIGHT, settings.data.first().themeMode)
    }

    @Test fun `contents of the box are checked like a foreign file`() = await {
        val a = Phone("a").apply { favorite("one") }
        a.manager.create()
        val box = a.state!!.baseRemote!!
        fun evil(id: String, url: String) = SyncFavorite(Station(id, id, url, addedAt = 1))
        inject(
            a,
            box.copy(
                favorites = box.favorites + evil("file", "file:///data/secret") + evil("js", "javascript:alert(1)") + evil("x".repeat(500), "https://x.example") + evil("fine", "https://fine.example"),
                podcasts = listOf(SyncPodcast("content://contacts", "x")),
                settings = mapOf(
                    AppSettings.KEY_REPORT_STATION_CLICKS to JsonPrimitive(true), AppSettings.KEY_ALARM_ENABLED to JsonPrimitive(true),
                    AppSettings.KEY_THEME_MODE to JsonPrimitive("nonsense"), "unknown" to JsonPrimitive(1),
                ),
            ),
        )
        val before = settings.data.first()
        ok(a, a)
        assertEquals(listOf("one", "fine"), a.favorites())
        assertEquals(emptyList<PodcastEntity>(), a.dao.getPodcasts())
        assertEquals(before, settings.data.first())
        // What this device can't use is not taken away from the others.
        assertTrue(a.state!!.baseRemote!!.favorites.any { it.station.uuid == "file" })
    }

    @Test fun `a server that cheats changes nothing`() = await {
        val (a, b) = paired { it.favorite("one") }
        val box = server.boxes.values.single()
        val old = box.version to box.data
        a.favorite("two")
        ok(a, b)
        val good = box.version to box.data
        val before = b.local.read()
        suspend fun refused(version: Long, data: String) {
            box.version = version
            box.data = data
            assertEquals(SyncResult.NOT_TRUSTED, b.manager.sync())
        }
        refused(old.first, old.second)
        refused(good.first + 1, old.second)
        refused(good.first + 1, good.second)
        refused(good.first + 1, good.second.replaceRange(40, 41, if (good.second[40] == 'A') "B" else "A"))
        refused(good.first + 1, "AAAA")
        assertEquals(before, b.local.read())
        box.version = good.first
        box.data = good.second
        ok(b)
    }

    @Test fun `an answer that is lost is no problem`() = await {
        val (a, b) = paired { it.favorite("one", "two") }
        a.remove("one")
        a.favorite("three")
        var put = false
        server.before = { method -> if (method == "PUT" && !put) { put = true; server.loseNextAnswer = true }; null }
        assertEquals(SyncResult.FAILED, a.manager.sync())
        ok(b, a, b)
        assertEquals(listOf("two", "three"), a.favorites())
        assertEquals(a.favorites(), b.favorites())
    }

    /** The box takes what [phone] sends, but it never learns that. */
    private suspend fun lost(phone: Phone) {
        server.before = { method -> if (method == "PUT") server.loseNextAnswer = true; null }
        assertEquals(SyncResult.FAILED, phone.manager.sync())
        server.before = { null }
    }

    @Test fun `after a lost answer the news of the others still arrive`() = await {
        val (a, b) = paired { it.favorite("one") }
        a.favorite("fromA")
        ok(a)
        b.favorite("fromB")
        lost(b)
        ok(b, a)
        assertEquals(setOf("one", "fromA", "fromB"), b.favorites().toSet())
        assertEquals(setOf("one", "fromA", "fromB"), a.favorites().toSet())
        val puts = server.requests.count { it.startsWith("PUT") }
        ok(a, b, a, b)
        assertEquals("settled", puts, server.requests.count { it.startsWith("PUT") })
    }

    @Test fun `a lost answer while a feed moves does not cost progress`() = await {
        val (a, b) = paired { phone ->
            val (x) = phone.podcast(FEED, "x")
            phone.dao.upsertState(EpisodeStateEntity(x, positionMs = 10_000, updatedAtMs = 100))
        }
        a.podcasts.openHelper.writableDatabase.execSQL("UPDATE podcasts SET feedUrl = 'https://new.example/feed'")
        ok(a)
        b.favorite("any")
        lost(b)
        b.repository.savePosition(b.episode("x"), 99_000, null)
        ok(b, a)
        for (phone in listOf(a, b)) {
            assertEquals("https://new.example/feed", phone.dao.getPodcasts().single().feedUrl)
            assertEquals(99_000L, phone.dao.getState(phone.episode("x"))!!.positionMs)
        }
    }

    @Test fun `deleted by another device after the answer was lost`() = await {
        val (a, b) = paired { it.favorite("one") }
        b.favorite("s")
        lost(b)
        ok(a)
        a.remove("s")
        ok(a, b, a)
        assertEquals(listOf("one"), b.favorites())
        assertEquals(listOf("one"), a.favorites())
    }

    @Test fun `a lost answer, then a deletion that does not get through at first`() = await {
        val (a, b) = paired { it.favorite("one") }
        b.favorite("s")
        lost(b)
        b.remove("s")
        server.before = { method -> if (method == "PUT") throw IOException("no connection"); null }
        assertEquals(SyncResult.FAILED, b.manager.sync())
        server.before = { null }
        ok(b, a)
        assertEquals(listOf("one"), b.favorites())
        assertEquals(listOf("one"), a.favorites())
    }

    @Test fun `a damaged database is filled again also when the answer was lost`() = await {
        val (a, b) = paired { it.favorite("one", "two") }
        b.radio.openHelper.writableDatabase.apply { execSQL("DELETE FROM favorites"); execSQL("PRAGMA application_id = 0") }
        b.favorite("new")
        lost(b)
        ok(b, a)
        assertEquals(setOf("one", "two", "new"), b.favorites().toSet())
        assertEquals(setOf("one", "two", "new"), a.favorites().toSet())
    }

    @Test fun `an own entry the check refuses stays when another device changes it`() = await {
        val odd = FavoriteEntity("odd", "Odd", "rtsp://odd.example/live", addedAt = 5, sortOrder = 0)
        val a = Phone("a").apply { radio.favoriteDao().addFavorite(odd) }
        val b = Phone("b").apply { radio.favoriteDao().addFavorite(odd) }
        a.manager.create()
        assertEquals(SyncResult.OK, b.manager.join(a.manager.pairingCode()!!))
        a.radio.favoriteDao().setFolder("odd", a.radio.favoriteFolderDao().createFolder("Auto"))
        ok(a, b, a, b)
        assertEquals(listOf("odd"), b.favorites())
        assertEquals("Auto", a.local.read().favorites.single().folder)
    }

    @Test fun `the rest of a state never written completely does not look like switched on`() = await {
        val a = Phone("a")
        val folder = File(context.noBackupFilesDir, "sync_test/a").apply { mkdirs() }
        File(folder, "state.json.new").writeText("{")
        assertEquals(SyncResult.OFF, a.manager.sync())
        assertEquals(emptyList<String>(), folder.list()!!.toList())
    }

    @Test fun `undone after the answer was lost`() = await {
        val (a, b) = paired { it.favorite("one", "two") }
        a.remove("one")
        server.before = { method -> if (method == "PUT") server.loseNextAnswer = true; null }
        assertEquals(SyncResult.FAILED, a.manager.sync())
        server.before = { null }
        a.favorite("one")
        ok(a, b)
        assertEquals(setOf("one", "two"), a.favorites().toSet())
        assertEquals(setOf("one", "two"), b.favorites().toSet())
    }

    @Test fun `somebody is faster, or the user changes something meanwhile`() = await {
        val (a, b) = paired { it.favorite("one") }
        b.favorite("fromB")
        a.favorite("fromA")
        var first = true
        server.before = { method ->
            if (method == "PUT" && first) {
                first = false
                412 to "{}"
            } else {
                if (method == "PUT") kotlinx.coroutines.runBlocking { b.favorite("late") }
                null
            }
        }
        ok(b)
        assertTrue("late" in b.favorites())
        server.before = { null }
        ok(a, b, a)
        assertEquals(setOf("one", "fromA", "fromB", "late"), a.favorites().toSet())
        assertEquals(a.favorites().toSet(), b.favorites().toSet())
    }

    @Test fun `ending for all leaves the data, a foreign 404 ends nothing`() = await {
        val (a, b) = paired { it.favorite("one") }
        server.withHeader = false
        server.before = { 404 to "<html>" }
        assertEquals(SyncResult.FAILED, b.manager.sync())
        assertFalse(a.manager.deleteEverywhere())
        assertNotNull(a.state)
        server.withHeader = true
        server.before = { null }
        assertTrue(a.manager.deleteEverywhere())
        assertEquals(SyncResult.ENDED, b.manager.sync())
        assertNull(b.state)
        assertEquals(listOf("one"), b.favorites())
        assertEquals(SyncResult.OFF, b.manager.sync())
        assertTrue(server.boxes.isEmpty())
    }

    @Test fun `wrong codes and failures while switching on leave it off`() = await {
        val a = Phone("a")
        assertEquals(SyncResult.UNKNOWN_CODE, a.manager.join("hello"))
        assertEquals(SyncResult.UNKNOWN_CODE, a.manager.join(SyncSecret.create().code))
        server.before = { 503 to "" }
        assertEquals(SyncResult.FAILED, a.manager.create())
        server.before = { 429 to "" }
        assertEquals(SyncResult.BUSY, a.manager.create())
        assertNull(a.state)
    }

    @Test fun `a newer format stops the sync without touching anything`() = await {
        val (a, _) = paired { it.favorite("one") }
        inject(a, SyncDocument(version = SyncDocument.CURRENT_VERSION + 1))
        assertEquals(SyncResult.NEEDS_UPDATE, a.manager.sync())
        assertEquals(listOf("one"), a.favorites())
    }

    @Test fun `the server never sees contents, code or key`() = await {
        val (a, b) = paired { it.favorite("geheimsender"); it.podcast(FEED, "x") }
        ok(a, b)
        val secret = secretOf(a)
        val key = secret.contentKey
        val all = server.requests.joinToString("\n")
        val blocks = server.boxes.values.joinToString { String(Base64.getDecoder().decode(it.data), Charsets.ISO_8859_1) }
        listOf("geheimsender", "feed.example", secret.code, secret.code.replace("-", ""), key.joinToString("") { "%02x".format(it) }, Base64.getEncoder().encodeToString(key))
            .forEach { assertFalse(it, all.contains(it, ignoreCase = true) || blocks.contains(it, ignoreCase = true)) }
        assertTrue(server.requests.all { it.split(" ")[1] == "https://radiowave.sven-neurath.de/sync" })
    }

    private companion object {
        const val FEED = "https://feed.example/one"
    }
}
