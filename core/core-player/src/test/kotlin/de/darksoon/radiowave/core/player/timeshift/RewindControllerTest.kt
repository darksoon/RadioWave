// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.MediaSource
import de.darksoon.radiowave.core.model.RewindState
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.atomic.AtomicInteger

/** Session, position and pause rules together, with a scripted network and a fake player. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RewindControllerTest {
    @get:Rule val folder = TemporaryFolder()

    private val station = Station(uuid = "s", name = "Radio Beispiel", streamUrl = "https://example.com/s", codec = "MP3")
    private val item = MediaItem.fromUri(station.streamUrl)
    private val testScope = TestScope(StandardTestDispatcher())
    private val scope = CoroutineScope(testScope.coroutineContext)
    @Volatile private var now = 1_000_000L

    // Network: each connection takes chunks from here; an exception ends it.
    private val network = LinkedBlockingQueue<Any>()
    private val connections = AtomicInteger()
    private val takes = AtomicInteger()
    private var sent = 0
    @Volatile private var openError: IOException? = null
    private var openGate = CountDownLatch(0)
    private var headers: Map<String, List<String>> = emptyMap()

    private val factory = DataSource.Factory {
        object : BaseDataSource(true) {
            private var rest = ByteArray(0)

            override fun open(dataSpec: DataSpec): Long {
                connections.incrementAndGet()
                openGate.await()
                openError?.let { throw it }
                return C.LENGTH_UNSET.toLong()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (rest.isEmpty()) {
                    takes.incrementAndGet()
                    val next = try {
                        network.take()
                    } catch (_: InterruptedException) {
                        throw InterruptedIOException()
                    }
                    when (next) {
                        is ByteArray -> rest = next
                        is IOException -> throw next
                    }
                }
                val count = minOf(length, rest.size)
                rest.copyInto(buffer, offset, 0, count)
                rest = rest.copyOfRange(count, rest.size)
                return count
            }

            override fun getResponseHeaders() = headers
            override fun getUri(): Uri? = null
            override fun close() = Unit
        }
    }

    // Player
    private var positionMs = 0L
    private var playing = true
    private val fakePlayer = Proxy.newProxyInstance(Player::class.java.classLoader, arrayOf(Player::class.java)) { _, method, _ ->
        when (method.name) {
            "getPlayWhenReady" -> playing
            "getCurrentPosition" -> positionMs
            "getCurrentMediaItem" -> item
            else -> null
        }
    } as Player

    private val host = object : RewindController.Host {
        override var config = RewindController.Config(enabled = true, windowMinutes = 15, bufferWhilePaused = false)
        override val player: Player get() = fakePlayer
        var unmetered = true
        var keepsAwake = false
        val titles = mutableListOf<String>()
        val jumps = mutableListOf<String?>()
        var reloads = 0
        var replay = false

        override fun isUnmeteredNetwork() = unmetered
        override fun setPausedBuffering(active: Boolean) {
            keepsAwake = active
        }

        override fun reloadPlayer() {
            reloads++
            positionMs = 0L
            openSource()
        }

        override fun onTitle(raw: String) {
            titles += raw
        }

        override fun onJump(raw: String?) {
            jumps += raw
        }

        override fun onReplayChanged(replay: Boolean) {
            this.replay = replay
        }
    }

    private var free = Long.MAX_VALUE
    private val rewind: RewindController by lazy {
        RewindController(
            cacheDirectory = folder.root,
            scope = scope,
            dataSourceFactory = factory,
            host = host,
            clock = { now },
            wallClock = { now + WALL_OFFSET },
            freeBytes = { free },
        )
    }

    @After fun tearDown() {
        rewind.end()
        network.put(IOException("test over"))
        scope.cancel()
    }

    private fun waitFor(what: String, condition: () -> Boolean) {
        repeat(500) {
            if (condition()) return
            Thread.sleep(10)
        }
        throw AssertionError("timed out: $what")
    }

    /** [seconds] of audio in real time; the player plays along when [listening]. */
    private fun receive(seconds: Int, listening: Boolean = true) = repeat(seconds) {
        send(TestFrames.repeat(FRAMES_PER_SECOND) { TestFrames.mp3() })
        if (listening) positionMs += HEARD_PER_SECOND_MS
    }

    /** One second later, [data] arrives; returns once it is in the buffer. */
    private fun send(data: ByteArray) {
        now += 1_000L
        network.put(data)
        sent++
        // Asking for the next chunk means that this one is done.
        waitFor("chunk $sent") { takes.get() > sent }
    }

    private fun startStation() {
        rewind.start(station, allowed = true)
        openSource()
    }

    /** What Media3 does with the source: opens it at 0. */
    private fun openSource() {
        assertNotNull(rewind.sourceFor(item))
        checkNotNull(rewind.streamFor(item)).openAtZero()
    }

    private fun TimeshiftStream.openAtZero() {
        createDataSource().open(DataSpec(Uri.parse(station.streamUrl)))
    }

    private val session
        get() = RewindController::class.java.getDeclaredField("session")
            .apply { isAccessible = true }.get(rewind) as TimeshiftSession

    private fun tick() {
        testScope.advanceTimeBy(1_001L)
        testScope.runCurrent()
    }

    private val state get() = rewind.state.value

    @Test
    fun `switched off nothing is created and the direct source is used`() {
        host.config = host.config.copy(enabled = false)
        val directSource = Proxy.newProxyInstance(
            MediaSource::class.java.classLoader, arrayOf(MediaSource::class.java),
        ) { _, method, _ -> if (method.name == "hashCode") 1 else null } as MediaSource
        val direct = Proxy.newProxyInstance(
            MediaSource.Factory::class.java.classLoader, arrayOf(MediaSource.Factory::class.java),
        ) { _, method, _ -> if (method.name == "createMediaSource") directSource else null } as MediaSource.Factory

        rewind.start(station, allowed = true)
        rewind.onPaused(mayBuffer = true)
        rewind.onResumed()

        assertFalse(rewind.isActive)
        assertTrue(rewind.isAtLive)
        assertSame(directSource, RewindController.SourceFactory(rewind, direct).createMediaSource(item))
        assertEquals(RewindState(), state)
        assertEquals(0, connections.get())
        assertFalse(File(folder.root, RewindController.DIRECTORY).exists())
        assertFalse(rewind.handleError(IOException("x")) { throw AssertionError() })
    }

    @Test
    fun `the radio alarm takes the direct way`() {
        rewind.start(station, allowed = false)

        assertNull(rewind.sourceFor(item))
        assertEquals(RewindState.Status.OFF, state.status)
    }

    @Test
    fun `known other formats and full storage never connect`() {
        rewind.start(station.copy(codec = "OGG"), allowed = true)
        assertEquals(RewindState.Status.UNSUPPORTED, state.status)
        rewind.end()
        rewind.start(station.copy(streamUrl = "https://example.com/live.m3u8"), allowed = true)
        assertEquals(RewindState.Status.UNSUPPORTED, state.status)
        rewind.end()
        free = 1_000L
        rewind.start(station, allowed = true)
        assertEquals(RewindState.Status.NO_SPACE, state.status)
        assertNull(rewind.sourceFor(item))
        assertEquals(0, connections.get())
    }

    @Test
    fun `back, forward and live`() {
        startStation()
        receive(60)
        tick()
        assertEquals(RewindState.Status.READY, state.status)
        assertTrue(state.isLive)
        assertEquals(now + WALL_OFFSET, state.liveMs)

        rewind.moveBy(-20_000L)
        assertEquals(1, host.reloads)
        assertFalse(state.isLive)
        assertTrue(host.replay)
        assertTrue("${state.behindLiveMs}", state.behindLiveMs in 19_000L..20_500L)

        rewind.moveBy(10_000L)
        assertTrue("${state.behindLiveMs}", state.behindLiveMs in 9_000L..10_500L)

        // Further than the buffer reaches: its beginning.
        rewind.moveBy(-600_000L)
        assertTrue(state.behindLiveMs in 58_000L..61_000L)
        assertFalse(state.canGoBack)

        rewind.goLive()
        receive(1)
        tick()
        assertTrue(state.isLive)
        assertEquals(0L, state.behindLiveMs)
        assertEquals(1, connections.get())
    }

    @Test
    fun `titles follow the audible moment`() {
        headers = mapOf("icy-metaint" to listOf((FRAMES_PER_SECOND * TestFrames.MP3_BYTES).toString()))
        startStation()
        fun second(title: String?) {
            val meta = title?.let { "StreamTitle='$it';".toByteArray() } ?: ByteArray(0)
            val units = (meta.size + 15) / 16
            send(
                TestFrames.repeat(FRAMES_PER_SECOND) { TestFrames.mp3() } + byteArrayOf(units.toByte()) + meta.copyOf(units * 16),
            )
            positionMs += HEARD_PER_SECOND_MS
        }
        second("Mira Klang - Nachtlichter")
        repeat(29) { second(null) }
        tick()
        second("Lenn Hart - Wieder hier")
        repeat(29) { second(null) }
        tick()
        assertEquals(listOf("Mira Klang - Nachtlichter", "Lenn Hart - Wieder hier"), host.titles)
        assertEquals(listOf("Nachtlichter", "Wieder hier"), state.songs.map { it.title })

        rewind.moveToSong(state.songs.first().id)
        assertEquals("Mira Klang - Nachtlichter", host.jumps.last())
        rewind.moveToSong(state.songs.last().id)
        assertEquals("Lenn Hart - Wieder hier", host.jumps.last())
        assertTrue("${state.behindLiveMs}", state.behindLiveMs in 27_000L..31_000L)
        // Nothing was reported twice by the ticker.
        assertEquals(2, host.titles.size)
    }

    @Test
    fun `a pause disconnects and resuming goes on at the same moment`() {
        startStation()
        receive(30)
        tick()
        playing = false
        rewind.onPaused(mayBuffer = true)
        assertFalse(host.keepsAwake)
        val heard = positionMs
        now += 120_000L
        playing = true
        rewind.onResumed()

        assertEquals(0, host.reloads)
        assertEquals(heard, positionMs)
        assertFalse(state.isLive)
        assertEquals(120_000L, state.behindLiveMs)
        waitFor("reconnected") { connections.get() == 2 }
    }

    @Test
    fun `a pause longer than the window goes back to live`() {
        startStation()
        receive(30)
        tick()
        playing = false
        rewind.onPaused(mayBuffer = true)
        now += 16 * 60_000L
        playing = true
        rewind.onResumed()

        assertEquals(1, host.reloads)
    }

    @Test
    fun `a long pause frees the space before the user comes back`() {
        startStation()
        receive(30)
        tick()
        playing = false
        rewind.onPaused(mayBuffer = true)
        now += 14 * 60_000L
        testScope.advanceTimeBy(14 * 60_000L)
        assertTrue(session.buffer.storedBytes > 0L)
        now += 2 * 60_000L
        testScope.advanceTimeBy(2 * 60_000L)
        assertEquals(0L, session.buffer.storedBytes)

        playing = true
        rewind.onResumed()
        assertEquals(1, host.reloads)
        // The first connection was asking for a chunk as well when it was dropped.
        waitFor("reconnected") { takes.get() > sent + 1 }
        sent++
        receive(2)
        tick()
        assertTrue(state.isLive)
    }

    @Test
    fun `a dead station keeps no phone awake during a pause`() {
        host.config = host.config.copy(bufferWhilePaused = true)
        openError = HttpDataSource.InvalidResponseCodeException(
            404, null, null, emptyMap(), DataSpec(Uri.parse(station.streamUrl)), ByteArray(0),
        )
        startStation()
        waitForReaderError()
        waitFor("given up") { !session.isRunning }
        playing = false
        rewind.onPaused(mayBuffer = true)

        assertFalse(host.keepsAwake)
    }

    @Test
    fun `another playlist entry with the same address does not move the position`() {
        startStation()
        receive(60)
        tick()
        // Android Auto's queue is laid around the running station.
        assertNotNull(rewind.sourceFor(item))
        receive(10)
        tick()
        assertTrue(state.isLive)
        rewind.moveBy(-20_000L)

        assertTrue("${state.behindLiveMs}", state.behindLiveMs in 19_000L..20_500L)
    }

    @Test
    fun `reopening by Media3 goes on at the audible moment`() {
        startStation()
        val stream = checkNotNull(rewind.streamFor(item)).also { it.openAtZero() }
        receive(60)
        tick()
        rewind.moveBy(-30_000L)
        val reopened = checkNotNull(rewind.streamFor(item)).also { it.openAtZero() }
        receive(20)
        tick()
        val heard = session.heardUs
        // The player still tells the old position for a moment.
        reopened.openAtZero()
        tick()
        assertEquals(heard, session.heardUs)
        assertTrue("${state.behindLiveMs}", state.behindLiveMs in 29_000L..31_500L)
        positionMs = 0L
        receive(5)
        tick()
        assertTrue(session.heardUs - heard in 4_500_000L..5_500_000L)

        // A source the player has dropped has no say any more.
        val before = session.playing
        stream.openAtZero()
        assertSame(before, session.playing)
    }

    @Test
    fun `starting twice connects once`() {
        openGate = CountDownLatch(1)
        startStation()
        waitFor("first connection") { connections.get() == 1 }
        rewind.start(station, allowed = true)
        rewind.onResumed()
        Thread.sleep(100)
        openGate.countDown()

        assertEquals(1, connections.get())
    }

    @Test
    fun `a returning network ends the wait for the next attempt`() {
        openError = IOException("no network")
        startStation()
        // Failed at once and after 1 s; the third attempt comes 2 s later.
        waitFor("second attempt") { connections.get() == 2 }
        openError = null
        Thread.sleep(100)
        rewind.onNetworkReturned()
        Thread.sleep(700)

        assertEquals(3, connections.get())
    }

    @Test
    fun `buffering during a pause needs the setting and an unmetered network`() {
        host.config = host.config.copy(bufferWhilePaused = true)
        startStation()
        receive(30)
        tick()
        playing = false
        host.unmetered = false
        rewind.onPaused(mayBuffer = true)
        assertFalse(host.keepsAwake)

        host.unmetered = true
        playing = true
        rewind.onResumed()
        playing = false
        rewind.onPaused(mayBuffer = false)
        assertFalse(host.keepsAwake)

        playing = true
        rewind.onResumed()
        playing = false
        rewind.onPaused(mayBuffer = true)
        assertTrue(host.keepsAwake)
        tick()
        assertTrue(host.keepsAwake)
        // Wi-Fi is gone.
        host.unmetered = false
        tick()
        assertFalse(host.keepsAwake)

        // Switched off in the settings during the pause.
        host.unmetered = true
        playing = true
        rewind.onResumed()
        playing = false
        rewind.onPaused(mayBuffer = true)
        assertTrue(host.keepsAwake)
        host.config = host.config.copy(bufferWhilePaused = false)
        tick()
        assertFalse(host.keepsAwake)
        assertFalse(session.isRunning)
    }

    @Test
    fun `an unknown format falls back to the direct way and is remembered`() {
        network.put("OggS".toByteArray() + ByteArray(100))
        startStation()
        val error = waitForReaderError()
        var restarted = 0
        assertTrue(rewind.handleError(error) { restarted++ })

        assertEquals(1, restarted)
        assertEquals(RewindState.Status.UNSUPPORTED, state.status)
        assertNull(rewind.sourceFor(item))
        rewind.end()
        rewind.start(station, allowed = true)
        assertEquals(RewindState.Status.UNSUPPORTED, state.status)
        assertEquals(1, connections.get())
    }

    private fun waitForReaderError(): IOException {
        return try {
            session.buffer.openReader(0).read(ByteArray(1), 0, 1)
            throw AssertionError("no error")
        } catch (error: IOException) {
            error
        }
    }

    @Test
    fun `network errors reach the usual recovery unchanged`() {
        val notFound = HttpDataSource.InvalidResponseCodeException(
            404, null, null, emptyMap(), DataSpec(Uri.parse(station.streamUrl)), ByteArray(0),
        )
        openError = notFound
        startStation()
        val error = waitForReaderError()

        assertSame(notFound, error)
        assertFalse(rewind.handleError(error) { throw AssertionError() })
        assertTrue(rewind.isActive)
        // A client error is not retried.
        assertEquals(1, connections.get())
    }

    @Test
    fun `ending deletes the buffer`() {
        startStation()
        receive(5)
        val directory = File(folder.root, RewindController.DIRECTORY)
        assertEquals(1, directory.listFiles().orEmpty().size)
        rewind.end()
        network.put(IOException("closed"))

        waitFor("deleted") { directory.listFiles().orEmpty().isEmpty() }
        assertEquals(RewindState(), state)
    }

    @Test
    fun `leftovers of an earlier process are deleted, the running buffer is not`() {
        val leftover = File(folder.root, "${RewindController.DIRECTORY}/old").apply { mkdirs() }
        File(leftover, "0.part").writeBytes(ByteArray(10))
        startStation()
        receive(2)
        rewind.deleteLeftovers()

        assertFalse(leftover.exists())
        assertEquals(1, File(folder.root, RewindController.DIRECTORY).listFiles().orEmpty().size)
    }

    private companion object {
        const val WALL_OFFSET = 1_700_000_000_000L

        /** 38 frames of 26.12 ms: 0.993 s. */
        const val FRAMES_PER_SECOND = 38
        const val HEARD_PER_SECOND_MS = 990L
    }
}
