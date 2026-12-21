// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.EntryPointAccessors

/**
 * Pixel "Now Playing" (ambient music recognition) as a title source: which app posts its
 * notifications, whether it is installed, and the opt-in switch.
 *
 * The opt-in IS the enabled state of [NowPlayingListenerService]: the component ships
 * disabled (manifest), so Android never binds it and never offers it notifications until the
 * user turns the setting on. Notification access itself is granted by the user in system
 * settings; without it the enabled component stays unbound.
 */
object NowPlayingSupport {

    /**
     * Apps that post the "Now Playing" notification, newest first: the standalone Now Playing
     * app (2026), Android System Intelligence (Android 11+) and Pixel Ambient Services (older
     * Pixels). Every notification from any other app is ignored unread.
     */
    val SOURCE_PACKAGES: List<String> = listOf(
        "com.google.android.apps.pixel.nowplaying",
        "com.google.android.as",
        "com.google.intelligence.sense",
    )

    /** Android System Intelligence also posts unrelated notifications; Now Playing's channel id contains this. */
    private const val AMBIENT_MUSIC_CHANNEL_MARKER = "ambientmusic"
    private const val PACKAGE_STANDALONE_APP = "com.google.android.apps.pixel.nowplaying"

    /** Name of the localized "%1$s by %2$s" format in the Now Playing app's resources. */
    private const val SONG_FORMAT_RESOURCE = "song_format_string"

    fun isSourcePackage(packageName: String?): Boolean = packageName != null && packageName in SOURCE_PACKAGES

    /**
     * True when [packageName]'s notification on [channelId] can be a recognised song: any
     * channel of the standalone app, only the ambient-music channel of the system packages.
     * Ongoing notifications and group summaries never are.
     */
    fun isRecognitionNotification(packageName: String, channelId: String?, flags: Int): Boolean {
        if (flags and (Notification.FLAG_ONGOING_EVENT or Notification.FLAG_FOREGROUND_SERVICE or Notification.FLAG_GROUP_SUMMARY) != 0) {
            return false
        }
        if (packageName == PACKAGE_STANDALONE_APP) return true
        return channelId == null || channelId.contains(AMBIENT_MUSIC_CHANNEL_MARKER, ignoreCase = true)
    }

    /** The installed "Now Playing" source app, or null (not a Pixel / feature not present). */
    fun installedSourcePackage(context: Context): String? =
        SOURCE_PACKAGES.firstOrNull { pkg ->
            runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getApplicationInfo(pkg, 0).enabled
            }.getOrDefault(false)
        }

    fun isSupported(context: Context): Boolean = installedSourcePackage(context) != null

    /**
     * The app's own localized title format (e.g. "„%1$s“ von %2$s"), or null when it can't
     * be read. Read from the posting app's resources, so it fits the phone's language.
     */
    fun songFormat(context: Context, packageName: String): String? = runCatching {
        val res = context.packageManager.getResourcesForApplication(packageName)
        // Resource lookup by name is the only way to reach another app's string.
        @Suppress("DiscouragedApi")
        val id = res.getIdentifier(SONG_FORMAT_RESOURCE, "string", packageName)
        if (id == 0) null else res.getString(id)
    }.getOrNull()

    fun listenerComponent(context: Context): ComponentName =
        ComponentName(context, NowPlayingListenerService::class.java)

    /** The opt-in: whether the listener component is enabled. */
    fun isEnabled(context: Context): Boolean =
        context.packageManager.getComponentEnabledSetting(listenerComponent(context)) ==
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    /**
     * Turns the opt-in on or off. Off disables the listener (Android unbinds it) and forgets
     * the last recognised song at once.
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            listenerComponent(context),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        if (!enabled) {
            EntryPointAccessors
                .fromApplication(context.applicationContext, NowPlayingListenerService.ListenerEntryPoint::class.java)
                .externalTrackSource()
                .clear()
        }
    }

    /** Whether the user granted RadioWave notification access in system settings. */
    fun hasNotificationAccess(context: Context): Boolean =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    /**
     * System page to grant or revoke the access: RadioWave's own detail page on Android 11+,
     * otherwise the list of all apps with notification access.
     */
    fun accessSettingsIntent(context: Context): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listenerComponent(context).flattenToString())
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        }

    /** Fallback when the detail page is missing on a device. */
    fun accessListSettingsIntent(): Intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
}
