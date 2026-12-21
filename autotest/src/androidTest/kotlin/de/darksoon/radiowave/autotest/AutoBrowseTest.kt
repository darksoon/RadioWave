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
import android.support.v4.media.session.MediaControllerCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.SessionError
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.util.concurrent.ListenableFuture
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.FileInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Drives RadioWave's media library service the way Android Auto does: a separate app binds to
 * it (cold start of the RadioWave process), connects with Android Auto's root hints, walks the
 * whole browse tree, searches and starts playback — once through the legacy MediaBrowserCompat
 * protocol (what Android Auto uses) and once through a Media3 MediaBrowser.
 *
 * Fails on: a crash or restart of the RadioWave process, a connection refused, a node that does
 * not load (error or timeout — Android Auto then shows "content could not be loaded"), invalid
 * items (no id, browsable and playable at once, bitmaps over the binder, unsupported artwork
 * URIs) and an empty root. Every node and timing is logged with the tag "AutoBrowseTest".
 *
 * Instrumentation arguments: `scenario` (online/offline/slow, only for the log) and
 * `expectNetwork` (true/false: whether playback is expected to reach buffering/playing).
 */
@RunWith(AndroidJUnit4::class)
class AutoBrowseTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext
    private val args: Bundle = InstrumentationRegistry.getArguments()
    private val scenario = args.getString("scenario") ?: "default"
    private val expectNetwork = args.getString("expectNetwork")?.toBoolean() ?: true
    private val failures = mutableListOf<String>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var targetPid: String = ""

    @Before
    fun coldStart() {
        // Android Auto binds to a process that is usually not running.
        shell("am force-stop $TARGET_PACKAGE")
        SystemClock.sleep(500)
        log("=== scenario=$scenario expectNetwork=$expectNetwork sdk=${android.os.Build.VERSION.SDK_INT} locale=${java.util.Locale.getDefault()}")
    }

    @After
    fun reportFailures() {
        val pidNow = pidOfTarget()
        if (targetPid.isNotEmpty() && pidNow != targetPid) {
            fail("RadioWave process died or restarted during the test (pid $targetPid -> '${pidNow}')")
        }
        failures.forEach { log("FAILURE: $it") }
        assertTrue("Android Auto browse test failed:\n" + failures.joinToString("\n"), failures.isEmpty())
    }

    // ---------------------------------------------------------------------------------------
    // Legacy protocol (MediaBrowserCompat), as used by Android Auto
    // ---------------------------------------------------------------------------------------

    @Test
    fun compatBrowseSearchAndPlay() {
        val browser = connectCompat("compat-1") ?: return
        try {
            targetPid = pidOfTarget()
            log("compat connected root='${browser.root}' extras=${browser.extras?.keySet()} pid=$targetPid")
            walkCompatTree(browser, browser.root)
            compatSearch(browser, "")
            compatSearch(browser, "swr3")
            compatGetItem(browser, browser.root)
            compatPlayback(browser)
        } finally {
            onMain { browser.disconnect() }
        }
        // Android Auto restarts / reconnects (e.g. phone reconnected to the car).
        SystemClock.sleep(1_000)
        val again = connectCompat("compat-2") ?: return
        try {
            val children = loadCompatChildren(again, again.root, "reconnect root")
            if (children != null && children.isEmpty()) fail("root empty after reconnect")
        } finally {
            onMain { again.disconnect() }
        }
    }

    private fun connectCompat(label: String): MediaBrowserCompat? {
        val connected = CountDownLatch(1)
        val outcome = AtomicReference("timeout")
        val browserRef = AtomicReference<MediaBrowserCompat>()
        val started = SystemClock.elapsedRealtime()
        onMain {
            val browser = MediaBrowserCompat(
                context,
                SERVICE,
                object : MediaBrowserCompat.ConnectionCallback() {
                    override fun onConnected() {
                        outcome.set("connected"); connected.countDown()
                    }

                    override fun onConnectionFailed() {
                        outcome.set("failed"); connected.countDown()
                    }

                    override fun onConnectionSuspended() {
                        log("$label: connection suspended (service died?)")
                    }
                },
                androidAutoRootHints(),
            )
            browserRef.set(browser)
            browser.connect()
        }
        connected.await(CONNECT_TIMEOUT_S, TimeUnit.SECONDS)
        val ms = SystemClock.elapsedRealtime() - started
        log("$label: connect ${outcome.get()} in $ms ms")
        if (outcome.get() != "connected") {
            fail("$label: MediaBrowserCompat connection ${outcome.get()} after $ms ms")
            return null
        }
        if (ms > SLOW_MS) fail("$label: connecting took $ms ms")
        return browserRef.get()
    }

    private fun walkCompatTree(browser: MediaBrowserCompat, rootId: String) {
        val queue = ArrayDeque<Pair<String, Int>>()
        queue += rootId to 0
        var nodes = 0
        while (queue.isNotEmpty() && nodes < MAX_NODES) {
            val (parentId, depth) = queue.removeFirst()
            nodes++
            val children = loadCompatChildren(browser, parentId, "depth $depth") ?: continue
            if (parentId == rootId && children.isEmpty()) fail("root has no children")
            if (parentId == rootId) {
                // Android Auto: at most four tabs, browsable root children only.
                if (children.size > ROOT_TAB_LIMIT) fail("root has ${children.size} children, Android Auto shows $ROOT_TAB_LIMIT tabs")
                children.filterNot { it.isBrowsable }.forEach { fail("root child '${it.mediaId}' is not browsable") }
            }
            if (depth < MAX_DEPTH) {
                children.filter { it.isBrowsable }.take(MAX_EXPAND_PER_NODE).forEach { child ->
                    queue += (child.mediaId ?: return@forEach) to depth + 1
                }
            }
        }
    }

    private fun loadCompatChildren(
        browser: MediaBrowserCompat,
        parentId: String,
        label: String,
    ): List<MediaBrowserCompat.MediaItem>? {
        val done = CountDownLatch(1)
        val result = AtomicReference<List<MediaBrowserCompat.MediaItem>?>()
        val error = AtomicReference<String?>()
        val callback = object : MediaBrowserCompat.SubscriptionCallback() {
            override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowserCompat.MediaItem>) {
                result.set(children.toList()); done.countDown()
            }

            override fun onChildrenLoaded(parentId: String, children: MutableList<MediaBrowserCompat.MediaItem>, options: Bundle) {
                result.set(children.toList()); done.countDown()
            }

            override fun onError(parentId: String) {
                error.set("onError"); done.countDown()
            }

            override fun onError(parentId: String, options: Bundle) {
                error.set("onError"); done.countDown()
            }
        }
        val started = SystemClock.elapsedRealtime()
        onMain { browser.subscribe(parentId, callback) }
        val finished = done.await(LOAD_TIMEOUT_S, TimeUnit.SECONDS)
        val ms = SystemClock.elapsedRealtime() - started
        onMain { runCatching { browser.unsubscribe(parentId, callback) } }
        if (!finished) {
            fail("compat children of '$parentId' ($label): no answer within ${LOAD_TIMEOUT_S}s")
            return null
        }
        if (error.get() != null) {
            fail("compat children of '$parentId' ($label): ${error.get()} after $ms ms")
            return null
        }
        val children = result.get().orEmpty()
        log("compat children '$parentId' ($label): ${children.size} items in $ms ms")
        if (ms > SLOW_MS) fail("compat children of '$parentId' took $ms ms")
        children.forEach { checkCompatItem(parentId, it) }
        return children
    }

    private fun checkCompatItem(parentId: String, item: MediaBrowserCompat.MediaItem) {
        val d = item.description
        log("  - id='${d.mediaId}' title='${d.title}' sub='${d.subtitle}' browsable=${item.isBrowsable} playable=${item.isPlayable} icon=${d.iconUri} extras=${d.extras?.keySet()}")
        if (d.mediaId.isNullOrBlank()) fail("item without mediaId under '$parentId' (title='${d.title}')")
        if (d.title.isNullOrBlank()) fail("item '${d.mediaId}' under '$parentId' has no title")
        if (item.isBrowsable && item.isPlayable) fail("item '${d.mediaId}' is browsable AND playable")
        if (d.iconBitmap != null) fail("item '${d.mediaId}' sends a bitmap over the binder")
        val scheme = d.iconUri?.scheme?.lowercase()
        if (scheme != null && scheme !in setOf("http", "https", "content", "android.resource")) {
            fail("item '${d.mediaId}' has an unsupported artwork URI ${d.iconUri}")
        }
    }

    private fun compatSearch(browser: MediaBrowserCompat, query: String) {
        val done = CountDownLatch(1)
        val outcome = AtomicReference<String>()
        val started = SystemClock.elapsedRealtime()
        if (query.isEmpty()) {
            // MediaBrowserCompat refuses an empty query on the client side already.
            log("compat search '': rejected by the client")
            return
        }
        onMain {
            browser.search(query, Bundle(), object : MediaBrowserCompat.SearchCallback() {
                override fun onSearchResult(query: String, extras: Bundle?, items: MutableList<MediaBrowserCompat.MediaItem>) {
                    items.forEach { checkCompatItem("search:$query", it) }
                    outcome.set("${items.size} results: " + items.take(5).joinToString { "${it.description.title}" })
                    done.countDown()
                }

                override fun onError(query: String, extras: Bundle?) {
                    outcome.set("onError"); done.countDown()
                }
            })
        }
        val finished = done.await(LOAD_TIMEOUT_S, TimeUnit.SECONDS)
        val ms = SystemClock.elapsedRealtime() - started
        log("compat search '$query': ${if (finished) outcome.get() else "timeout"} in $ms ms")
        if (!finished) {
            fail("compat search '$query': no answer within ${LOAD_TIMEOUT_S}s")
        } else if (query.isNotBlank() && outcome.get() == "onError") {
            fail("compat search '$query' failed")
        }
    }

    private fun compatGetItem(browser: MediaBrowserCompat, mediaId: String) {
        val done = CountDownLatch(1)
        val outcome = AtomicReference<String>()
        onMain {
            browser.getItem(mediaId, object : MediaBrowserCompat.ItemCallback() {
                override fun onItemLoaded(item: MediaBrowserCompat.MediaItem?) {
                    outcome.set("item=${item?.description?.title}"); done.countDown()
                }

                override fun onError(itemId: String) {
                    outcome.set("onError"); done.countDown()
                }
            })
        }
        val finished = done.await(LOAD_TIMEOUT_S, TimeUnit.SECONDS)
        log("compat getItem '$mediaId': ${if (finished) outcome.get() else "timeout"}")
        if (!finished) fail("compat getItem '$mediaId': no answer")
    }

    private fun compatPlayback(browser: MediaBrowserCompat) {
        val controller = onMainResult { MediaControllerCompat(context, browser.sessionToken) }
        // A station from the browse tree: Top stations (network) or anything playable.
        val playable = findCompatPlayable(browser)
        if (playable == null) {
            log("compat playback: no playable item found (expected without network on a fresh install)")
        } else {
            log("compat playback: playFromMediaId('$playable')")
            onMain { controller.transportControls.playFromMediaId(playable, Bundle()) }
            awaitCompatPlayback(controller, "playFromMediaId")
            onMain { controller.transportControls.stop() }
            SystemClock.sleep(1_000)
        }
        log("compat playback: playFromSearch('swr3')")
        onMain { controller.transportControls.playFromSearch("swr3", Bundle()) }
        awaitCompatPlayback(controller, "playFromSearch", requirePlaying = false)
        onMain { controller.transportControls.stop() }
        SystemClock.sleep(1_000)
    }

    private fun findCompatPlayable(browser: MediaBrowserCompat): String? {
        for (parent in listOf("top_stations", browser.root)) {
            val items = loadCompatChildren(browser, parent, "find playable") ?: continue
            items.firstOrNull { it.isPlayable }?.mediaId?.let { return it }
        }
        return null
    }

    private fun awaitCompatPlayback(controller: MediaControllerCompat, label: String, requirePlaying: Boolean = expectNetwork) {
        val deadline = SystemClock.elapsedRealtime() + PLAYBACK_TIMEOUT_MS
        var last: PlaybackStateCompat? = null
        while (SystemClock.elapsedRealtime() < deadline) {
            last = onMainResult { controller.playbackState }
            val state = last?.state
            if (state == PlaybackStateCompat.STATE_PLAYING || state == PlaybackStateCompat.STATE_BUFFERING) break
            if (state == PlaybackStateCompat.STATE_ERROR) break
            SystemClock.sleep(250)
        }
        log("compat $label: state=${last?.state} error=${last?.errorCode}/'${last?.errorMessage}' meta='${onMainResult { controller.metadata?.description?.title }}'")
        val state = last?.state
        if (state == PlaybackStateCompat.STATE_ERROR && last?.errorMessage.isNullOrBlank()) {
            fail("compat $label: error state without a message for the driver")
        }
        if (requirePlaying && state != PlaybackStateCompat.STATE_PLAYING && state != PlaybackStateCompat.STATE_BUFFERING) {
            fail("compat $label: playback did not start (state=$state)")
        }
    }

    // ---------------------------------------------------------------------------------------
    // Media3 MediaBrowser
    // ---------------------------------------------------------------------------------------

    @Test
    fun media3BrowseSearchAndPlay() {
        val errors = mutableListOf<String>()
        val started = SystemClock.elapsedRealtime()
        val future = onMainResult {
            MediaBrowser.Builder(context, SessionToken(context, SERVICE))
                .setConnectionHints(androidAutoRootHints())
                .setListener(object : MediaBrowser.Listener {
                    override fun onError(controller: MediaController, sessionError: SessionError) {
                        synchronized(errors) { errors += "${sessionError.code}:${sessionError.message}" }
                        log("media3 session error ${sessionError.code} '${sessionError.message}'")
                    }
                })
                .buildAsync()
        }
        val browser = runCatching { future.get(CONNECT_TIMEOUT_S, TimeUnit.SECONDS) }.getOrElse {
            fail("media3 MediaBrowser connection failed after ${SystemClock.elapsedRealtime() - started} ms: $it")
            return
        }
        try {
            targetPid = pidOfTarget()
            log("media3 connected in ${SystemClock.elapsedRealtime() - started} ms pid=$targetPid")
            val params = MediaLibraryService.LibraryParams.Builder().setExtras(androidAutoRootHints()).build()
            val root = await("media3 root") { browser.getLibraryRoot(params) }?.value
            if (root == null) {
                fail("media3 root not available")
                return
            }
            val queue = ArrayDeque<Pair<String, Int>>()
            queue += root.mediaId to 0
            var nodes = 0
            var firstPlayable: MediaItem? = null
            while (queue.isNotEmpty() && nodes < MAX_NODES) {
                val (parentId, depth) = queue.removeFirst()
                nodes++
                val children = await("media3 children '$parentId'") {
                    browser.getChildren(parentId, 0, PAGE_SIZE, params)
                }?.value ?: continue
                log("media3 children '$parentId' (depth $depth): ${children.size}")
                if (parentId == root.mediaId && children.isEmpty()) fail("media3 root has no children")
                if (parentId == root.mediaId) {
                    if (children.size > ROOT_TAB_LIMIT) fail("media3 root has ${children.size} children")
                    children.filter { it.mediaMetadata.isBrowsable != true || it.mediaMetadata.isPlayable == true }
                        .forEach { fail("media3 root child '${it.mediaId}' is not a browsable folder") }
                }
                children.forEach { item ->
                    val md = item.mediaMetadata
                    log("  - id='${item.mediaId}' title='${md.title}' browsable=${md.isBrowsable} playable=${md.isPlayable} art=${md.artworkUri} data=${md.artworkData?.size}")
                    if (item.mediaId.isBlank() || item.mediaId == MediaItem.DEFAULT_MEDIA_ID) fail("media3 item without id under '$parentId'")
                    if (md.isBrowsable == true && md.isPlayable == true) fail("media3 item '${item.mediaId}' browsable AND playable")
                    if (md.artworkData != null) fail("media3 item '${item.mediaId}' sends artwork bytes over the binder")
                    if (firstPlayable == null && md.isPlayable == true && parentId == "top_stations") firstPlayable = item
                }
                if (depth < MAX_DEPTH) {
                    children.filter { it.mediaMetadata.isBrowsable == true }.take(MAX_EXPAND_PER_NODE)
                        .forEach { queue += it.mediaId to depth + 1 }
                }
            }
            // An empty query is refused by the Media3 client itself (IllegalArgumentException).
            runCatching { await("media3 search ''") { browser.search("", params) } }
                .onFailure { log("media3 search '': rejected by the client ($it)") }
            for (query in listOf("swr3")) {
                val searched = await("media3 search '$query'") { browser.search(query, params) }
                if (searched != null) {
                    val results = await("media3 search result '$query'") {
                        browser.getSearchResult(query, 0, PAGE_SIZE, params)
                    }?.value.orEmpty()
                    log("media3 search '$query': ${results.size} results: " + results.take(5).joinToString { "${it.mediaMetadata.title}" })
                }
            }
            val item = firstPlayable
            if (item != null) {
                log("media3 playback: setMediaItem('${item.mediaId}') + play")
                onMain {
                    browser.setMediaItem(MediaItem.Builder().setMediaId(item.mediaId).build())
                    browser.prepare()
                    browser.play()
                }
                awaitMedia3Playback(browser, "setMediaItem")
                onMain { browser.stop() }
            } else {
                log("media3 playback: no playable station (expected without network)")
            }
            // Play with nothing loaded: Media3 asks onPlaybackResumption (fresh install: nothing).
            onMain {
                browser.clearMediaItems()
                browser.play()
            }
            SystemClock.sleep(3_000)
            log("media3 play() on empty player: state=${onMainResult { browser.playbackState }} error=${onMainResult { browser.playerError?.message }}")
            onMain { browser.stop() }
        } finally {
            onMain { browser.release() }
        }
        synchronized(errors) { log("media3 session errors: $errors") }
    }

    private fun awaitMedia3Playback(browser: MediaBrowser, label: String) {
        val deadline = SystemClock.elapsedRealtime() + PLAYBACK_TIMEOUT_MS
        var state = Player.STATE_IDLE
        var playing = false
        while (SystemClock.elapsedRealtime() < deadline) {
            state = onMainResult { browser.playbackState }
            playing = onMainResult { browser.isPlaying }
            if (playing || state == Player.STATE_BUFFERING) break
            if (onMainResult { browser.playerError } != null) break
            SystemClock.sleep(250)
        }
        val error = onMainResult { browser.playerError }
        log("media3 $label: state=$state playing=$playing error=${error?.errorCodeName}/'${error?.message}'")
        if (expectNetwork && !playing && state != Player.STATE_BUFFERING) {
            fail("media3 $label: playback did not start (state=$state, error=${error?.message})")
        }
    }

    private fun <T> await(label: String, call: () -> ListenableFuture<LibraryResult<T>>): LibraryResult<T>? {
        val started = SystemClock.elapsedRealtime()
        val future = onMainResult(call)
        val result = runCatching { future.get(LOAD_TIMEOUT_S, TimeUnit.SECONDS) }.getOrElse {
            fail("$label: no result within ${LOAD_TIMEOUT_S}s ($it)")
            return null
        }
        val ms = SystemClock.elapsedRealtime() - started
        if (ms > SLOW_MS) fail("$label took $ms ms")
        if (result.resultCode != LibraryResult.RESULT_SUCCESS) {
            fail("$label: result code ${result.resultCode} after $ms ms")
            return null
        }
        return result
    }

    // ---------------------------------------------------------------------------------------

    /** Root hints Android Auto sends (tab limit, browsable-only root, artwork size, styles). */
    private fun androidAutoRootHints(): Bundle = Bundle().apply {
        putInt(androidx.media.utils.MediaConstants.BROWSER_ROOT_HINTS_KEY_ROOT_CHILDREN_LIMIT, ROOT_TAB_LIMIT)
        putInt(
            androidx.media.utils.MediaConstants.BROWSER_ROOT_HINTS_KEY_ROOT_CHILDREN_SUPPORTED_FLAGS,
            MediaBrowserCompat.MediaItem.FLAG_BROWSABLE,
        )
        putInt(androidx.media.utils.MediaConstants.BROWSER_ROOT_HINTS_KEY_MEDIA_ART_SIZE_PIXELS, 256)
        putBoolean("android.media.browse.CONTENT_STYLE_SUPPORTED", true)
        putBoolean("android.media.browse.SEARCH_SUPPORTED", true)
    }

    private fun fail(message: String) {
        log("FAIL: $message")
        synchronized(failures) { failures += message }
    }

    private fun log(message: String) {
        Log.i(TAG, "[$scenario] $message")
    }

    private fun onMain(block: () -> Unit) {
        onMainResult(block)
    }

    private fun <T> onMainResult(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        val result = AtomicReference<Result<T>>()
        val done = CountDownLatch(1)
        mainHandler.post {
            result.set(runCatching(block)); done.countDown()
        }
        check(done.await(MAIN_TIMEOUT_S, TimeUnit.SECONDS)) { "main thread blocked" }
        return result.get().getOrThrow()
    }

    private fun pidOfTarget(): String = shell("pidof $TARGET_PACKAGE").trim()

    private fun shell(command: String): String {
        val pfd: ParcelFileDescriptor = instrumentation.uiAutomation.executeShellCommand(command)
        return ParcelFileDescriptor.AutoCloseInputStream(pfd).use { stream: FileInputStream ->
            stream.readBytes().toString(Charsets.UTF_8)
        }
    }

    private companion object {
        const val TAG = "AutoBrowseTest"
        const val TARGET_PACKAGE = "de.darksoon.radiowave"
        val SERVICE = ComponentName(TARGET_PACKAGE, "de.darksoon.radiowave.auto.RadioWaveAutoService")
        const val CONNECT_TIMEOUT_S = 20L
        const val LOAD_TIMEOUT_S = 20L
        const val MAIN_TIMEOUT_S = 10L
        /** Android Auto expects content quickly; anything slower is reported. */
        const val SLOW_MS = 10_000L
        const val PLAYBACK_TIMEOUT_MS = 20_000L
        const val ROOT_TAB_LIMIT = 4
        const val MAX_DEPTH = 3
        const val MAX_EXPAND_PER_NODE = 4
        const val MAX_NODES = 40
        const val PAGE_SIZE = 100
    }
}
