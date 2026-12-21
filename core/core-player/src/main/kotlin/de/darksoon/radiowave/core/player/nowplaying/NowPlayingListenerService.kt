// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.model.NowPlayingTitleParser

/**
 * Reads the song from Pixel "Now Playing" notifications (opt-in, see [NowPlayingSupport]).
 *
 * Android hands a notification listener every notification; this one looks only at the
 * package name and returns at once for anything that is not a Now Playing app. From a
 * genuine Now Playing notification it reads only the title ("<song> by <artist>") and keeps
 * the parsed song in memory ([ExternalTrackSource]). Nothing is logged, stored or sent; no
 * microphone is used by RadioWave — the phone recognizes the music itself.
 */
class NowPlayingListenerService : NotificationListenerService() {

    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface ListenerEntryPoint {
        fun externalTrackSource(): ExternalTrackSource
    }

    private val source: ExternalTrackSource by lazy {
        EntryPointAccessors.fromApplication(applicationContext, ListenerEntryPoint::class.java).externalTrackSource()
    }

    /** Format strings per source package, read once per connection. */
    private val formats = HashMap<String, String?>()

    override fun onListenerConnected() {
        formats.clear()
        // Opt-in turned off while still bound: stop receiving anything.
        if (!NowPlayingSupport.isEnabled(this)) {
            runCatching { requestUnbind() }
            return
        }
        // A song recognized before the listener was (re)bound: take the newest one with its
        // real time, so the player can tell it predates the current station.
        val newest = runCatching { activeNotifications }.getOrNull()
            ?.filter { NowPlayingSupport.isSourcePackage(it.packageName) }
            ?.maxByOrNull { it.postTime }
            ?: return
        handlePosted(newest)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (!NowPlayingSupport.isSourcePackage(sbn?.packageName)) return
        handlePosted(sbn!!)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?, rankingMap: RankingMap?, reason: Int) {
        if (!NowPlayingSupport.isSourcePackage(sbn?.packageName)) return
        // Now Playing withdrew its notification (song over) → the song is no longer current.
        // A user swiping it away says nothing about the music and is ignored.
        if (reason != REASON_APP_CANCEL && reason != REASON_APP_CANCEL_ALL && reason != REASON_TIMEOUT) return
        runCatching {
            val song = parse(sbn!!) ?: return
            val current = source.track.value ?: return
            if (current.title == song.title && current.artist == song.artist) source.clear()
        }.onFailure { logSkipped(it) }
    }

    private fun handlePosted(sbn: StatusBarNotification) {
        runCatching {
            val song = parse(sbn) ?: return
            source.publish(song.title, song.artist, elapsedRealtimeOf(sbn.postTime))
        }.onFailure { logSkipped(it) }
    }

    /** The song of a genuine Now Playing notification, or null. */
    private fun parse(sbn: StatusBarNotification): NowPlayingTitleParser.Song? {
        val packageName = sbn.packageName ?: return null
        val notification = sbn.notification ?: return null
        if (!NowPlayingSupport.isRecognitionNotification(packageName, notification.channelId, notification.flags)) return null
        if (!NowPlayingSupport.isTrustedSource(this, packageName)) return null
        val title = notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return null
        val format = formats.getOrPut(packageName) { NowPlayingSupport.songFormat(this, packageName) }
        return NowPlayingTitleParser.parse(title, format)
    }

    /** Converts a wall-clock [postTimeMs] to the elapsedRealtime clock the player uses. */
    private fun elapsedRealtimeOf(postTimeMs: Long): Long {
        val ageMs = (System.currentTimeMillis() - postTimeMs).coerceAtLeast(0L)
        return SystemClock.elapsedRealtime() - ageMs
    }

    private fun logSkipped(error: Throwable) {
        // Never the notification's content — only what went wrong.
        Log.w(TAG, "Now Playing notification skipped: ${error.javaClass.simpleName}")
    }

    private companion object {
        const val TAG = "NowPlayingListener"
    }
}
