// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamQualityResolverTest {
    private val original = Station(uuid = "one", name = "Radio", streamUrl = "https://example.test/high", bitrate = 192)

    @Test fun `playback selects cached quality without contacting directory`() = runTest {
        val low = original.copy(uuid = "two", streamUrl = "https://example.test/low", bitrate = 64)
        val repository = object : PlaybackTestStations() {
            override suspend fun getStationVariants(station: Station): List<Station> = error("Network must not be used for playback")
            override suspend fun getCachedStationVariants(station: Station) = listOf(original, low)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_LOW) } }
        assertEquals(low.streamUrl, StreamQualityResolver(repository, settings).resolve(original, false).streamUrl)
    }

    @Test fun `without cached variants the directory is asked once per station`() = runTest {
        val low = original.copy(uuid = "two", streamUrl = "https://example.test/low", bitrate = 64)
        var lookups = 0
        val repository = object : PlaybackTestStations() {
            override suspend fun getStationVariants(station: Station): List<Station> { lookups++; return listOf(original, low) }
            override suspend fun getCachedStationVariants(station: Station) = listOf(original)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_LOW) } }
        val resolver = StreamQualityResolver(repository, settings)
        assertEquals(low.streamUrl, resolver.resolve(original, false).streamUrl)
        resolver.resolve(original, false)
        assertEquals(1, lookups)
    }

    @Test fun `after a timeout or error the directory is asked again, but not at once`() = runTest {
        val low = original.copy(uuid = "two", streamUrl = "https://example.test/low", bitrate = 64)
        val answers = mutableListOf<suspend () -> List<Station>?>(
            { delay(60_000); null },
            { error("unreachable") },
            { null },
            { listOf(original, low) },
        )
        var lookups = 0
        val repository = object : PlaybackTestStations() {
            override suspend fun findStationVariants(station: Station): List<Station>? { lookups++; return answers.removeAt(0).invoke() }
            override suspend fun getCachedStationVariants(station: Station) = listOf(original)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_LOW) } }
        var now = 1_000L
        val resolver = StreamQualityResolver(repository, settings, clock = { now })
        repeat(3) { failed ->
            assertEquals(original.streamUrl, resolver.resolve(original, false).streamUrl)
            now += 30_000
            assertEquals(original.streamUrl, resolver.resolve(original, false).streamUrl)
            assertEquals("not at once", failed + 1, lookups)
            now += 30_000
        }
        assertEquals(low.streamUrl, resolver.resolve(original, false).streamUrl)
        now += 10 * 60_000
        resolver.resolve(original, false)
        assertEquals("answered, so never again", 4, lookups)
    }

    @Test fun `hanging directory does not block a known stream`() = runTest {
        val repository = object : PlaybackTestStations() {
            override suspend fun getStationVariants(station: Station): List<Station> { delay(60_000); error("unreachable") }
            override suspend fun getCachedStationVariants(station: Station) = listOf(original)
        }
        assertEquals(original, StreamQualityResolver(repository, PlaybackTestSettings()).resolve(original, false))
        assertTrue("lookup must give up after its short timeout", testScheduler.currentTime < 5_000)
    }

    @Test fun `custom station is never substituted by matching directory name`() = runTest {
        val custom = original.copy(isCustom = true)
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station): List<Station> = error("Custom URL must be used directly")
        }
        assertEquals(custom, StreamQualityResolver(repository, PlaybackTestSettings()).resolve(custom, false))
    }

    @Test fun `cache failure still allows known stream to start`() = runTest {
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station): List<Station> = error("Cache unavailable")
        }
        assertEquals(original, StreamQualityResolver(repository, PlaybackTestSettings()).resolve(original, false))
    }

    @Test(expected = CancellationException::class)
    fun `cancelled selection does not start an obsolete station`() = runTest {
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station): List<Station> = throw CancellationException()
        }
        StreamQualityResolver(repository, PlaybackTestSettings()).resolve(original, false)
    }

    // Auto quality: metered network uses mobileAudioQuality, otherwise wifiAudioQuality.
    @Test fun `auto quality uses mobile preference on metered network`() = runTest {
        val low = original.copy(uuid = "two", streamUrl = "https://example.test/low", bitrate = 64)
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station) = listOf(original, low)
        }
        val settings = PlaybackTestSettings().apply {
            update { it.copy(defaultAudioQuality = AppSettings.QUALITY_AUTO, wifiAudioQuality = AppSettings.QUALITY_HIGH, mobileAudioQuality = AppSettings.QUALITY_LOW) }
        }
        assertEquals(low.streamUrl, StreamQualityResolver(repository, settings) { true }.resolve(original, false).streamUrl)
        assertEquals(original.streamUrl, StreamQualityResolver(repository, settings) { false }.resolve(original, false).streamUrl)
    }

    @Test fun `https station is never switched to an http variant`() = runTest {
        val insecure = original.copy(uuid = "two", streamUrl = "http://example.test/low", bitrate = 64)
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station) = listOf(original, insecure)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_LOW) } }
        assertEquals(original.streamUrl, StreamQualityResolver(repository, settings).resolve(original, false).streamUrl)
    }

    @Test fun `selected variant keeps identity of the played station`() = runTest {
        val low = Station(uuid = "mirror", name = "Mirror name", streamUrl = "https://example.test/low", bitrate = 64, codec = "AAC")
        val repository = object : PlaybackTestStations() {
            override suspend fun getCachedStationVariants(station: Station) = listOf(original, low)
        }
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_LOW) } }
        val resolved = StreamQualityResolver(repository, settings).resolve(original, false)
        assertEquals(original.copy(streamUrl = low.streamUrl, codec = "AAC", bitrate = 64), resolved)
    }
    private val carVariants = listOf(
        original,
        original.copy(uuid = "two", streamUrl = "https://example.test/128", bitrate = 128),
        original.copy(uuid = "three", streamUrl = "https://example.test/96", bitrate = 96),
        original.copy(uuid = "four", streamUrl = "https://example.test/64", bitrate = 64),
    )
    private val carRepository = object : PlaybackTestStations() {
        override suspend fun getCachedStationVariants(station: Station) = carVariants
    }

    @Test fun `default mobile quality in the car is 128 kbps`() = runTest {
        assertEquals(AppSettings.QUALITY_MEDIUM, PlaybackTestSettings().data.value.mobileAudioQuality)
        val resolved = StreamQualityResolver(carRepository, PlaybackTestSettings()) { true }.resolve(original, true)
        assertEquals(128, resolved.bitrate)
    }

    @Test fun `medium quality targets 128 kbps in the car too`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_MEDIUM) } }
        assertEquals(128, StreamQualityResolver(carRepository, settings).resolve(original, true).bitrate)
    }

    @Test fun `explicit low mobile quality is respected in the car`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(mobileAudioQuality = AppSettings.QUALITY_LOW) } }
        assertEquals(64, StreamQualityResolver(carRepository, settings) { true }.resolve(original, true).bitrate)
    }

    @Test fun `android auto limit caps high quality at 128 kbps`() = runTest {
        val settings = PlaybackTestSettings().apply { update { it.copy(defaultAudioQuality = AppSettings.QUALITY_HIGH) } }
        assertEquals(128, StreamQualityResolver(carRepository, settings).resolve(original, true).bitrate)
        settings.update { it.copy(limitAndroidAutoQuality = false) }
        assertEquals(192, StreamQualityResolver(carRepository, settings).resolve(original, true).bitrate)
    }

    // Three directory entries of one station; the settings would always take the middle one.
    private fun stream(kbps: Int, name: String = "Sender X", home: String = "https://sender-x.example", url: String = "https://sender-x.example/$kbps") =
        Station(uuid = "x$kbps", name = name, streamUrl = url, homepageUrl = home, countryCode = "DE", bitrate = kbps)
    private val streams = listOf(stream(64), stream(128), stream(320))
    private val streamRepository = object : PlaybackTestStations() {
        override suspend fun getCachedStationVariants(station: Station) = (listOf(station) + streams).distinctBy { it.streamUrl }
    }

    @Test fun `a stream picked by hand is the one that plays, for the whole station`() = runTest {
        val resolver = StreamQualityResolver(streamRepository, PlaybackTestSettings()) { false }
        assertEquals("the settings decide first", 128, resolver.resolve(streams[2], false).bitrate)
        for (picked in listOf(streams[2], streams[0])) {
            resolver.choose(picked, streams)
            // Whichever entry of the station is started next: list, favourite, widget.
            for (started in streams) assertEquals(picked.streamUrl, resolver.resolve(started, false).streamUrl)
        }
        val namesake = stream(256, home = "https://other.example", url = "https://other.example/live")
        assertEquals("another station keeps its own", namesake, StreamQualityResolver(PlaybackTestStations(), PlaybackTestSettings()) { false }
            .also { it.choose(streams[0], streams) }.resolve(namesake, false))
    }

    @Test fun `a choice made on wifi does not raise mobile data use later`() = runTest {
        var metered = false
        val resolver = StreamQualityResolver(streamRepository, PlaybackTestSettings()) { metered }
        resolver.choose(streams[2], streams)
        metered = true
        assertEquals(128, resolver.resolve(streams[2], false).bitrate)
        metered = false
        assertEquals("back on wifi it counts again", 320, resolver.resolve(streams[2], false).bitrate)

        metered = true
        resolver.choose(streams[2], streams)
        assertEquals("chosen on mobile data it counts there", 320, resolver.resolve(streams[1], false).bitrate)

        metered = false
        resolver.choose(streams[0], streams)
        metered = true
        assertEquals("a smaller one always does", 64, resolver.resolve(streams[1], false).bitrate)
    }

    @Test fun `the limit for android auto stays above an earlier choice`() = runTest {
        val settings = PlaybackTestSettings()
        val resolver = StreamQualityResolver(streamRepository, settings) { false }
        resolver.choose(streams[2], streams)
        assertEquals(128, resolver.resolve(streams[2], true).bitrate)
        settings.update { it.copy(limitAndroidAutoQuality = false) }
        assertEquals(320, resolver.resolve(streams[2], true).bitrate)
    }

    @Test fun `an insecure choice ends when the setting forbids it`() = runTest {
        val settings = PlaybackTestSettings()
        val resolver = StreamQualityResolver(streamRepository, settings) { false }
        val insecure = stream(192, url = "http://sender-x.example/192")
        resolver.choose(insecure, streams + insecure)
        assertEquals(insecure.streamUrl, resolver.resolve(streams[1], false).streamUrl)
        settings.update { it.copy(showInsecureStreams = false) }
        assertEquals(streams[1].streamUrl, resolver.resolve(streams[1], false).streamUrl)
    }

    @Test fun `the manager hands a picked stream to the player unchanged`() = runTest {
        val played = mutableListOf<Station>()
        val controller = java.lang.reflect.Proxy.newProxyInstance(
            PlayerController::class.java.classLoader,
            arrayOf(PlayerController::class.java),
        ) { _, method, args ->
            when (method.name) {
                "getPlayerState" -> kotlinx.coroutines.flow.MutableStateFlow(de.darksoon.radiowave.core.model.PlayerState())
                "playStation" -> played.add(args[0] as Station).let { }
                else -> error("Unexpected call: ${method.name}")
            }
        } as PlayerController
        val manager = RadioPlayerManager(
            controller,
            StreamQualityResolver(streamRepository, PlaybackTestSettings()) { false },
            de.darksoon.radiowave.core.player.coordination.PlaybackCoordinator(),
        )
        manager.playStation(streams[2])
        manager.playStation(streams[2], pickedFrom = streams)
        manager.playStation(streams[1])
        assertEquals(listOf(128, 320, 320), played.map { it.bitrate })
    }
}
