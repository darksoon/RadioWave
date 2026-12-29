// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.autotest

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.support.v4.media.MediaBrowserCompat
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * A dead spot while driving: a station plays through the Android Auto protocol, the network goes
 * away, stations are tapped without success, the network returns. From then on every tap has to
 * start its station.
 *
 * Instrumentation arguments: `offlineS` (length of the dead spot), `tapOffline` (tap meanwhile),
 * `mode`: `off` (no network at all), `blackhole` (the caller drops RadioWave's packets between the
 * two "--- network" log lines, Android still sees a working network) or `car` (the network stays,
 * the connection to the car is lost and comes back).
 */
@RunWith(AndroidJUnit4::class)
class AutoNetworkReturnTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val offlineS = args.getString("offlineS")?.toLong() ?: 60L
    private val tapOffline = args.getString("tapOffline")?.toBoolean() ?: true
    private val mode = args.getString("mode") ?: "off"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val started = SystemClock.elapsedRealtime()

    @After
    fun restoreNetwork() = network(true)

    @Test
    fun stationsStartAfterTheNetworkReturned() {
        network(true)
        shell("am force-stop $TARGET_PACKAGE")
        var browser = connect()
        var controller = onMain { MediaControllerCompat(context, browser.sessionToken) }
        onMain { controller.registerCallback(logger) }
        val stations = playableStations(browser)
        assertTrue("needs stations, got $stations", stations.size >= MIN_STATIONS)
        // Only stations that work here count; they also fill the quick access list (the queue).
        val working = stations.take(MAX_TRIES).filter { play(controller, it) }.take(MIN_STATIONS)
        assertTrue("needs $MIN_STATIONS working stations, got $working", working.size == MIN_STATIONS)

        log("--- network off for $offlineS s, mode $mode")
        if (mode == "off") network(false)
        if (mode == "car") onMain { browser.disconnect() }
        val offlineUntil = SystemClock.elapsedRealtime() + offlineS * 1_000
        var next = 0
        while (SystemClock.elapsedRealtime() < offlineUntil) {
            SystemClock.sleep(OFFLINE_TAP_INTERVAL_MS)
            if (tapOffline && mode != "car") tap(controller, working[next++ % working.size])
        }
        log("--- network on")
        if (mode == "off") network(true)
        if (mode == "car") {
            browser = connect()
            controller = onMain { MediaControllerCompat(context, browser.sessionToken) }
            onMain { controller.registerCallback(logger) }
        }
        SystemClock.sleep(if (mode == "car") 1_000 else NETWORK_SETTLE_MS)
        val failed = (working + working).filterNot { play(controller, it) }
        log("--- done, not started: $failed")
        onMain { controller.transportControls.stop(); browser.disconnect() }
        assertTrue("not started after the network returned: $failed", failed.isEmpty())
    }

    private val logger = object : MediaControllerCompat.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackStateCompat?) =
            log("state=${state?.state} error=${state?.errorCode}/'${state?.errorMessage}'")

        override fun onMetadataChanged(metadata: MediaMetadataCompat?) = log("title='${metadata?.description?.title}'")
    }

    private fun tap(controller: MediaControllerCompat, id: String) {
        log("tap $id")
        onMain { controller.transportControls.playFromMediaId(id, Bundle()) }
    }

    /** True once [id] itself plays and goes on doing so for a moment. */
    private fun play(controller: MediaControllerCompat, id: String): Boolean {
        tap(controller, id)
        val deadline = SystemClock.elapsedRealtime() + START_TIMEOUT_MS
        var playingSince = 0L
        // The previous station may go on for an instant.
        SystemClock.sleep(1_000)
        while (SystemClock.elapsedRealtime() < deadline) {
            val playing = onMain { controller.playbackState }?.state == PlaybackStateCompat.STATE_PLAYING
            val now = SystemClock.elapsedRealtime()
            if (!playing) playingSince = 0L else if (playingSince == 0L) playingSince = now
            if (playing && now - playingSince >= STABLE_MS) {
                log("plays: $id")
                return true
            }
            SystemClock.sleep(200)
        }
        log("DOES NOT PLAY: $id state=${onMain { controller.playbackState }?.state}")
        return false
    }

    private fun connect(): MediaBrowserCompat {
        val done = CountDownLatch(1)
        val connected = AtomicReference(false)
        val ref = AtomicReference<MediaBrowserCompat>()
        onMain {
            ref.set(
                MediaBrowserCompat(
                    context,
                    SERVICE,
                    object : MediaBrowserCompat.ConnectionCallback() {
                        override fun onConnected() { connected.set(true); done.countDown() }
                        override fun onConnectionFailed() = done.countDown()
                        override fun onConnectionSuspended() = log("connection suspended (service died?)")
                    },
                    null,
                ).also { it.connect() },
            )
        }
        done.await(20, TimeUnit.SECONDS)
        assertTrue("not connected", connected.get())
        return ref.get()
    }

    private fun playableStations(browser: MediaBrowserCompat): List<String> {
        val done = CountDownLatch(1)
        val ids = AtomicReference<List<String>>(emptyList())
        onMain {
            browser.subscribe(
                "top_stations",
                object : MediaBrowserCompat.SubscriptionCallback() {
                    override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowserCompat.MediaItem>) {
                        ids.set(children.filter { it.isPlayable }.mapNotNull { it.mediaId })
                        done.countDown()
                    }

                    override fun onError(parentId: String) = done.countDown()
                },
            )
        }
        done.await(20, TimeUnit.SECONDS)
        return ids.get()
    }

    private fun network(on: Boolean) {
        shell("cmd connectivity airplane-mode ${if (on) "disable" else "enable"}")
        shell("svc wifi ${if (on) "enable" else "disable"}")
        shell("svc data ${if (on) "enable" else "disable"}")
    }

    private fun log(message: String) {
        Log.i(TAG, "${(SystemClock.elapsedRealtime() - started) / 1_000}s $message")
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<Result<T>>()
        val done = CountDownLatch(1)
        mainHandler.post { result.set(runCatching(block)); done.countDown() }
        check(done.await(10, TimeUnit.SECONDS)) { "main thread blocked" }
        return result.get().getOrThrow()
    }

    private fun shell(command: String): String =
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes().toString(Charsets.UTF_8) }

    private companion object {
        const val TAG = "AutoNetworkReturn"
        const val TARGET_PACKAGE = "de.darksoon.radiowave"
        val SERVICE = ComponentName(TARGET_PACKAGE, "de.darksoon.radiowave.auto.RadioWaveAutoService")
        const val MIN_STATIONS = 3
        const val MAX_TRIES = 6
        const val START_TIMEOUT_MS = 25_000L
        const val STABLE_MS = 3_000L
        const val OFFLINE_TAP_INTERVAL_MS = 12_000L
        const val NETWORK_SETTLE_MS = 10_000L
    }
}
