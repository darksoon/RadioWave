// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import android.app.Notification
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.model.NowPlayingTitleParser

/**
 * Reads the song from Pixel "Now Playing" notifications (opt-in, see [NowPlayingSupport]).
 *
 * Android hands a notification listener every notification; this one looks only at the
 * package name and returns at once for anything that is not a Now Playing app. From a Now
 * Playing notification it reads only the title ("<song> by <artist>") and keeps the parsed
 * song in memory ([ExternalTrackSource]). Nothing is logged, stored or sent; no microphone
 * is used — the phone recognises the music itself.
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
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val packageName = sbn?.packageName
        if (!NowPlayingSupport.isSourcePackage(packageName)) return
        val notification = sbn!!.notification ?: return
        if (!NowPlayingSupport.isRecognitionNotification(packageName!!, notification.channelId, notification.flags)) return
        val title = notification.extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val format = formats.getOrPut(packageName) { NowPlayingSupport.songFormat(this, packageName) }
        val song = NowPlayingTitleParser.parse(title, format) ?: return
        source.publish(song.title, song.artist, SystemClock.elapsedRealtime())
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        // Deliberately ignored: Now Playing removes or the user swipes away the notification
        // while the song may still play. The player drops a recognised song after
        // RecognizedTitlePolicy.MAX_AGE_MS without a new one.
    }
}
