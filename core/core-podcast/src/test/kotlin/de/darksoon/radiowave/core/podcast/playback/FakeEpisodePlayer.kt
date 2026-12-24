// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.playback

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** A player without sound: what [PodcastPlayer] asks of it, and an episode that ends on demand. */
internal class FakeEpisodePlayer : SimpleBasePlayer(Looper.getMainLooper()) {
    private var item: MediaItem? = null
    private var playing = false
    private var reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
    private var playback = Player.STATE_IDLE
    private var position = 0L
    private var parameters = PlaybackParameters.DEFAULT

    /** Every episode set on the player, with its start position. */
    val loaded = mutableListOf<Pair<Long, Long>>()

    val loadedId: Long? get() = item?.mediaId?.toLong()

    fun playToEnd() {
        check(playback == Player.STATE_READY && playing) { "not playing" }
        playback = Player.STATE_ENDED
        invalidateState()
    }

    override fun getState(): State = State.Builder()
        .setAvailableCommands(Player.Commands.Builder().addAllCommands().build())
        .setPlaylist(
            listOfNotNull(item).map {
                MediaItemData.Builder(it.mediaId).setMediaItem(it).setIsSeekable(true).setDurationUs(DURATION_MS * 1000).build()
            },
        )
        .setPlayWhenReady(playing, reason)
        .setPlaybackState(playback)
        .setContentPositionMs(position)
        .setPlaybackParameters(parameters)
        .build()

    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> {
        item = mediaItems.firstOrNull()
        item?.let { loaded += it.mediaId.toLong() to startPositionMs }
        position = startPositionMs.coerceAtLeast(0L)
        playback = if (playback == Player.STATE_IDLE || item == null) Player.STATE_IDLE else Player.STATE_READY
        return done()
    }

    // clearMediaItems()
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> {
        item = null
        playback = Player.STATE_IDLE
        position = 0L
        return done()
    }

    override fun handlePrepare(): ListenableFuture<*> {
        if (playback == Player.STATE_IDLE && item != null) playback = Player.STATE_READY
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        playing = playWhenReady
        reason = Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST
        return done()
    }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        position = positionMs.coerceAtLeast(0L)
        if (playback == Player.STATE_ENDED) playback = Player.STATE_READY
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        playback = Player.STATE_IDLE
        return done()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        parameters = playbackParameters
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> = done()

    private fun done(): ListenableFuture<*> = Futures.immediateVoidFuture()

    companion object {
        const val DURATION_MS = 3_600_000L
    }
}
