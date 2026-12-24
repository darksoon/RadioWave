// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import de.darksoon.radiowave.core.model.RewindSong
import de.darksoon.radiowave.core.model.RewindState
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID

/**
 * Rewinding for the radio player: owns the [TimeshiftSession] of the running station, knows
 * which moment is audible and moves the player to another one.
 *
 * Main thread only. As long as rewinding is off, [start] never creates a session, [sourceFor]
 * returns null and the player works exactly as without this class.
 */
@UnstableApi
internal class RewindController(
    private val cacheDirectory: File,
    private val scope: CoroutineScope,
    private val dataSourceFactory: DataSource.Factory,
    private val host: Host,
    private val clock: () -> Long,
    private val wallClock: () -> Long = System::currentTimeMillis,
    private val freeBytes: () -> Long = { cacheDirectory.usableSpace },
) {
    data class Config(
        val enabled: Boolean,
        val windowMinutes: Int,
        val bufferWhilePaused: Boolean,
    )

    interface Host {
        val config: Config
        val player: Player?

        /** Wi-Fi or cable without data limit; asked from any thread. */
        fun isUnmeteredNetwork(): Boolean

        /** Keeps the phone awake while buffering during a pause. */
        fun setPausedBuffering(active: Boolean)

        /** Sets the current media items again, so [sourceFor] is asked for the new position. */
        fun reloadPlayer()

        /** The station's title at the audible moment changed while listening on. */
        fun onTitle(raw: String)

        /** The audible moment changed by a jump; [raw] is the title there. */
        fun onJump(raw: String?)

        /** True while something is audible that was already audible before. */
        fun onReplayChanged(replay: Boolean)
    }

    private val directory = File(cacheDirectory, DIRECTORY)
    private val mutableState = MutableStateFlow(RewindState())
    val state: StateFlow<RewindState> = mutableState.asStateFlow()

    private var session: TimeshiftSession? = null
    private var station: Station? = null
    private var tracker = LiveTracker()
    private var ticker: Job? = null

    /** Frees the audio of a long pause, see [deleteWhenExpired]. */
    private var expiry: Job? = null
    private var reportedTitle: String? = null
    private var furthestHeardUs = 0L
    private var isReplay = false
    private var restartUs = -1L
    private var positionLostAtMs = -REPEATED_LOSS_MS

    // Read by the network thread.
    @Volatile private var pausedBuffering = false

    /** Streams that turned out to have another format; not tried again in this process. */
    private val unsupportedUrls = mutableSetOf<String>()

    /** Set when this playback must not (or cannot) use the buffer; cleared by [end]. */
    private var blockedStatus: RewindState.Status? = null

    val isActive: Boolean get() = session != null

    /** True when what is audible is the live moment (always without a session). */
    val isAtLive: Boolean get() = session == null || tracker.isLive

    // Life cycle ------------------------------------------------------------------------------

    /** Leftovers of an earlier process (killed app). [File access] */
    fun deleteLeftovers() {
        directory.listFiles()?.filterNot { it.name.startsWith(PROCESS_PREFIX) }?.forEach { it.deleteRecursively() }
    }

    /**
     * Called before the player (re)starts [station]: creates the session, or lets the existing
     * one reconnect and go on where the user was. [allowed] is false for the radio alarm, which
     * always takes the direct way.
     */
    fun start(station: Station, allowed: Boolean) {
        val config = host.config
        val enabled = config.enabled && allowed
        val running = session
        if (running != null && running.streamUrl == station.streamUrl && enabled) {
            this.station = station
            updateHeard(running)
            // The same moment twice in a row: something there cannot be played, go on after it.
            if (running.heardUs - restartUs < STUCK_US && restartUs >= 0L) {
                running.heardUs = running.buffer.end().us
                tracker.goLive()
            }
            restartUs = running.heardUs
            running.expectNewSource()
            expiry?.cancel()
            running.connect()
            startTicker()
            return
        }
        if (running != null) closeSession()
        if (!enabled || !canStart(station)) return
        this.station = station
        session = TimeshiftSession(
            streamUrl = station.streamUrl,
            buffer = TimeshiftBuffer(
                directory = File(directory, PROCESS_PREFIX + UUID.randomUUID()),
                windowMs = config.windowMinutes * MINUTE_MS,
                clock = clock,
                freeBytes = freeBytes,
            ),
            titles = TitleTimeline(),
            dataSourceFactory = dataSourceFactory,
            clock = clock,
            mayConnect = { !pausedBuffering || host.isUnmeteredNetwork() },
        ).also { it.connect() }
        mutableState.value = RewindState(status = RewindState.Status.PREPARING, windowMinutes = config.windowMinutes)
        startTicker()
    }

    /** False (and says why in [state]) when [station] has to go the direct way. */
    fun canStart(station: Station): Boolean {
        val status = blockedStatus ?: when {
            !isSupported(station) -> RewindState.Status.UNSUPPORTED
            freeBytes() < TimeshiftBuffer.RESERVE_BYTES + MIN_FREE_BYTES -> RewindState.Status.NO_SPACE
            else -> return true
        }
        mutableState.value = RewindState(status = status, windowMinutes = host.config.windowMinutes)
        return false
    }

    /** The station ends (switch, stop, setting off): deletes the buffer. */
    fun end() {
        blockedStatus = null
        closeSession()
        mutableState.value = RewindState()
    }

    private fun closeSession() {
        ticker?.cancel()
        ticker = null
        expiry?.cancel()
        expiry = null
        setPausedBuffering(false)
        session?.close()
        session = null
        station = null
        tracker = LiveTracker()
        reportedTitle = null
        furthestHeardUs = 0L
        restartUs = -1L
        setReplay(false)
    }

    fun setWindowMinutes(minutes: Int) {
        val running = session ?: return
        running.buffer.windowMs = minutes * MINUTE_MS
        tick()
    }

    private fun isSupported(station: Station): Boolean {
        if (station.streamUrl in unsupportedUrls) return false
        val codec = station.codec?.uppercase().orEmpty()
        if (UNSUPPORTED_CODECS.any { it in codec }) return false
        return Util.inferContentType(Uri.parse(station.streamUrl)) == C.CONTENT_TYPE_OTHER
    }

    // Player side -----------------------------------------------------------------------------

    /** The buffered source for [mediaItem], or null when it is played the direct way. */
    fun sourceFor(mediaItem: MediaItem): MediaSource? {
        val stream = streamFor(mediaItem) ?: return null
        return ProgressiveMediaSource.Factory(stream)
            .setLoadErrorHandlingPolicy(NoRetryPolicy)
            .createMediaSource(mediaItem)
    }

    fun streamFor(mediaItem: MediaItem): TimeshiftStream? {
        val running = session ?: return null
        if (mediaItem.localConfiguration?.uri != Uri.parse(running.streamUrl)) return null
        return TimeshiftStream(running, running.generation)
    }

    /**
     * Player error: true when it only concerns the buffer and playback goes on. [restartDirect]
     * has to start the station the direct way.
     */
    fun handleError(error: Throwable, restartDirect: () -> Unit): Boolean {
        val cause = TimeshiftException.find(error) ?: return false
        val running = session ?: return false
        when (cause.reason) {
            TimeshiftException.Reason.UNSUPPORTED -> {
                unsupportedUrls += running.streamUrl
                giveUp(RewindState.Status.UNSUPPORTED)
                restartDirect()
            }
            TimeshiftException.Reason.STORAGE -> {
                giveUp(RewindState.Status.NO_SPACE)
                restartDirect()
            }
            TimeshiftException.Reason.FORMAT_CHANGE -> {
                running.heardUs = cause.positionUs
                running.expectNewSource()
                host.reloadPlayer()
            }
            TimeshiftException.Reason.POSITION_LOST -> {
                val now = clock()
                if (now - positionLostAtMs < REPEATED_LOSS_MS) {
                    // The live end is gone as well: the buffer does not work on this phone.
                    giveUp(RewindState.Status.NO_SPACE)
                    restartDirect()
                } else {
                    positionLostAtMs = now
                    goLive()
                }
            }
            // The usual recovery starts the station afresh.
            TimeshiftException.Reason.CLOSED -> return false
        }
        return true
    }

    private fun giveUp(status: RewindState.Status) {
        closeSession()
        blockedStatus = status
        mutableState.value = RewindState(status = status, windowMinutes = host.config.windowMinutes)
    }

    /** No automatic recovery any more: stop trying in the background, too. */
    fun onPlaybackFailed() {
        setPausedBuffering(false)
        val running = session ?: return
        running.disconnect()
        deleteWhenExpired(running)
    }

    /** The network is back while the user listens on: fill the gap now, not after the next wait. */
    fun onNetworkReturned() {
        if (host.player?.playWhenReady == true) session?.connect()
    }

    /** [mayBuffer] is false when something else plays now (cast, podcast) or the car is gone. */
    fun onPaused(mayBuffer: Boolean) {
        val running = session ?: return
        updateHeard(running)
        val keep = mayBuffer && host.config.bufferWhilePaused && host.isUnmeteredNetwork() && running.isRunning
        setPausedBuffering(keep)
        if (!keep) {
            running.disconnect()
            deleteWhenExpired(running)
        }
        tick()
    }

    /**
     * Paused without buffering: once everything is older than the window, it cannot be played any
     * more and must not lie around until the user comes back.
     */
    private fun deleteWhenExpired(running: TimeshiftSession) {
        expiry?.cancel()
        if (running.buffer.isEmpty) return
        expiry = scope.launch {
            while (true) {
                val leftMs = running.buffer.expiresInMs()
                if (leftMs <= 0L) break
                delay(leftMs)
            }
            running.discard()
            tick()
        }
    }

    fun onResumed() {
        val running = session ?: return
        expiry?.cancel()
        // Still as "paused", so the length of the pause counts as behind live.
        publish(running, paused = true)
        setPausedBuffering(false)
        if (running.heardUs < running.buffer.start().us && !running.buffer.isEmpty) {
            // Paused for longer than the window: that moment is gone.
            goLive()
        }
        if (!running.isRunning) running.connect()
        startTicker()
    }

    private fun setPausedBuffering(active: Boolean) {
        if (pausedBuffering == active) return
        pausedBuffering = active
        host.setPausedBuffering(active)
    }

    // Moving ----------------------------------------------------------------------------------

    fun moveBy(deltaMs: Long) {
        val running = readySession() ?: return
        updateHeard(running)
        moveTo(running, running.heardUs + deltaMs * 1_000L)
    }

    /** [broadcastWallMs] as in [RewindState]. */
    fun moveToTime(broadcastWallMs: Long) {
        val running = readySession() ?: return
        moveTo(running, running.buffer.usAt(broadcastWallMs - wallClock() + clock() - tracker.liveDelayMs))
    }

    /** [songId] from [RewindState.songs]. */
    fun moveToSong(songId: Long) {
        val running = readySession() ?: return
        moveTo(running, songId)
    }

    /** Back to the live moment. */
    fun goLive() {
        val running = session ?: return
        tracker.goLive()
        jump(running, liveUs(running))
        if (host.player?.playWhenReady == true) running.connect()
    }

    private fun readySession(): TimeshiftSession? =
        session?.takeIf { mutableState.value.status == RewindState.Status.READY }

    private fun moveTo(running: TimeshiftSession, targetUs: Long) {
        if (targetUs >= liveUs(running)) {
            goLive()
            return
        }
        tracker.leaveLive()
        jump(running, targetUs.coerceAtLeast(running.buffer.start().us))
    }

    /**
     * Where live playback goes on: far enough before the end that it starts at once, but never
     * before a gap. Without a connection the end itself, where the next audio will arrive.
     */
    private fun liveUs(running: TimeshiftSession): Long {
        val end = running.buffer.end().us
        if (!running.hasLiveAudio) return end
        val reserveUs = (tracker.liveDelayMs * 1_000L).coerceIn(MIN_LIVE_RESERVE_US, MAX_LIVE_RESERVE_US)
        return (end - reserveUs).coerceAtLeast(running.buffer.connectionStartUs())
    }

    private fun jump(running: TimeshiftSession, targetUs: Long) {
        val position = running.buffer.positionAt(targetUs)
        running.heardUs = position.us
        restartUs = -1L
        running.expectNewSource()
        val title = running.titles.at(position.us)
        reportedTitle = title
        setReplay(position.us < furthestHeardUs)
        host.reloadPlayer()
        host.onJump(title)
        tick()
    }

    // Position --------------------------------------------------------------------------------

    private fun startTicker() {
        if (ticker?.isActive == true) return
        ticker = scope.launch {
            while (true) {
                delay(TICK_MS)
                tick()
                // Paused without buffering: nothing moves until onResumed().
                if (host.player?.playWhenReady != true && !pausedBuffering) return@launch
            }
        }
    }

    private fun tick() {
        val running = session ?: return
        val paused = host.player?.playWhenReady != true
        updateHeard(running)
        if (pausedBuffering) {
            val pausedMomentGone = running.heardUs < running.buffer.start().us
            val allowed = host.config.bufferWhilePaused && host.isUnmeteredNetwork()
            if (pausedMomentGone || !allowed || !running.isRunning) {
                setPausedBuffering(false)
                running.disconnect()
                deleteWhenExpired(running)
            }
        }
        publish(running, paused)
        if (paused) return
        furthestHeardUs = maxOf(furthestHeardUs, running.heardUs)
        setReplay(running.heardUs < furthestHeardUs - REPLAY_TOLERANCE_US)
        val title = running.titles.at(running.heardUs)
        if (title != null && title != reportedTitle) {
            reportedTitle = title
            host.onTitle(title)
        }
    }

    /** Takes the audible moment from the player, if it plays the current source. */
    private fun updateHeard(running: TimeshiftSession) {
        val opening = running.playing ?: return
        val player = host.player ?: return
        if (player.currentMediaItem?.localConfiguration?.uri != Uri.parse(running.streamUrl)) return
        val positionMs = player.currentPosition.coerceAtLeast(0L)
        // Right after Media3 opened the stream again, the player still tells the old position.
        val sinceOpenedMs = clock() - opening.atMs
        if (positionMs > sinceOpenedMs + sinceOpenedMs / 100 + POSITION_TOLERANCE_MS) return
        // Going back only happens in jump().
        val us = minOf(opening.baseUs + positionMs * 1_000L, running.buffer.end().us)
        running.heardUs = maxOf(running.heardUs, us)
    }

    private fun publish(running: TimeshiftSession, paused: Boolean) {
        val buffer = running.buffer
        val currentStation = station ?: return
        if (buffer.isEmpty) return
        val now = clock()
        val connectionStartUs = buffer.connectionStartUs()
        val afterGap = connectionStartUs > 0L &&
            running.heardUs >= connectionStartUs &&
            running.heardUs - connectionStartUs < AFTER_GAP_US &&
            buffer.end().us - running.heardUs < MAX_LIVE_RESERVE_US
        val behindMs = tracker.update(now - buffer.broadcastAt(running.heardUs), paused, afterGap)
        val start = buffer.start()
        running.titles.dropBefore(start.us)
        // The moment heard live counts as "now", although it is some seconds old.
        val toWall = wallClock() - now + tracker.liveDelayMs
        val live = wallClock()
        mutableState.value = RewindState(
            status = RewindState.Status.READY,
            windowMinutes = host.config.windowMinutes,
            startMs = (buffer.broadcastAt(start.us) + toWall).coerceAtMost(live),
            heardMs = live - behindMs,
            liveMs = live,
            isLive = tracker.isLive,
            songs = running.titles.songs(currentStation, start.us, buffer.end().us).map { song ->
                RewindSong(
                    id = song.startUs,
                    title = song.title,
                    artist = song.artist,
                    startedAtMs = (buffer.broadcastAt(song.startUs) + toWall).coerceAtMost(live),
                )
            },
        )
    }

    private fun setReplay(replay: Boolean) {
        if (isReplay == replay) return
        isReplay = replay
        host.onReplayChanged(replay)
    }

    /** Buffer errors go straight to the player; the session has done its retries already. */
    private object NoRetryPolicy : DefaultLoadErrorHandlingPolicy(/* minimumLoadableRetryCount = */ 0) {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long = C.TIME_UNSET
    }

    /** Hands the buffered station to [RewindController], everything else to [direct] unchanged. */
    class SourceFactory(
        private val rewind: RewindController,
        private val direct: MediaSource.Factory,
    ) : MediaSource.Factory {
        override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory = apply {
            direct.setDrmSessionManagerProvider(provider)
        }

        override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory = apply {
            direct.setLoadErrorHandlingPolicy(policy)
        }

        override fun getSupportedTypes(): IntArray = direct.supportedTypes

        override fun createMediaSource(mediaItem: MediaItem): MediaSource =
            rewind.sourceFor(mediaItem) ?: direct.createMediaSource(mediaItem)
    }

    internal companion object {
        const val DIRECTORY = "timeshift"

        /** Tells the folders of this process from leftovers. */
        private val PROCESS_PREFIX = "${UUID.randomUUID()}_"
        private const val TICK_MS = 1_000L
        private const val MINUTE_MS = 60_000L
        private const val REPEATED_LOSS_MS = 60_000L
        private const val STUCK_US = 1_000_000L
        private const val POSITION_TOLERANCE_MS = 2_000L
        private const val AFTER_GAP_US = 3_000_000L
        private const val REPLAY_TOLERANCE_US = 2_000_000L
        private const val MIN_LIVE_RESERVE_US = 5_000_000L
        private const val MAX_LIVE_RESERVE_US = 30_000_000L

        /** Needed on top of the reserve to begin at all. */
        private const val MIN_FREE_BYTES = 32L * 1024 * 1024
        private val UNSUPPORTED_CODECS = listOf("OGG", "OPUS", "VORBIS", "FLAC", "HLS", "H.264", "FLV")
    }
}
