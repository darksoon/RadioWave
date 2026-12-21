// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import android.app.Notification
import de.darksoon.radiowave.core.player.nowplaying.NowPlayingSupport.PACKAGE_AMBIENT_SERVICES
import de.darksoon.radiowave.core.player.nowplaying.NowPlayingSupport.PACKAGE_NOW_PLAYING_APP
import de.darksoon.radiowave.core.player.nowplaying.NowPlayingSupport.PACKAGE_SYSTEM_INTELLIGENCE
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NowPlayingSupportTest {

    private val ambientChannel = "com.google.intelligence.sense.ambientmusic.MusicNotificationChannel"

    @Test
    fun `other apps are never recognition notifications`() {
        assertFalse(NowPlayingSupport.isRecognitionNotification("com.example.chat", ambientChannel, 0))
        assertFalse(NowPlayingSupport.isRecognitionNotification("com.google.android.as.fake", ambientChannel, 0))
        assertFalse(NowPlayingSupport.isSourcePackage(null))
    }

    @Test
    fun `system packages need the ambient music channel`() {
        for (pkg in listOf(PACKAGE_SYSTEM_INTELLIGENCE, PACKAGE_AMBIENT_SERVICES)) {
            assertTrue(NowPlayingSupport.isRecognitionNotification(pkg, ambientChannel, 0))
            assertFalse(NowPlayingSupport.isRecognitionNotification(pkg, "smart_reply", 0))
            assertFalse(NowPlayingSupport.isRecognitionNotification(pkg, null, 0))
        }
    }

    @Test
    fun `standalone app is accepted on any channel`() {
        assertTrue(NowPlayingSupport.isRecognitionNotification(PACKAGE_NOW_PLAYING_APP, "recognition", 0))
        assertTrue(NowPlayingSupport.isRecognitionNotification(PACKAGE_NOW_PLAYING_APP, null, 0))
    }

    @Test
    fun `ongoing is allowed, group summaries are not`() {
        assertTrue(NowPlayingSupport.isRecognitionNotification(PACKAGE_SYSTEM_INTELLIGENCE, ambientChannel, Notification.FLAG_ONGOING_EVENT))
        assertTrue(NowPlayingSupport.isRecognitionNotification(PACKAGE_NOW_PLAYING_APP, null, Notification.FLAG_FOREGROUND_SERVICE))
        assertFalse(NowPlayingSupport.isRecognitionNotification(PACKAGE_SYSTEM_INTELLIGENCE, ambientChannel, Notification.FLAG_GROUP_SUMMARY))
        assertFalse(NowPlayingSupport.isRecognitionNotification(PACKAGE_NOW_PLAYING_APP, null, Notification.FLAG_GROUP_SUMMARY))
    }
}
