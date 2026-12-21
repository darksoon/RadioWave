// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.nowplaying

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.core.app.NotificationManagerCompat
import dagger.hilt.android.EntryPointAccessors
import java.util.concurrent.ConcurrentHashMap

/**
 * Pixel "Now Playing" (ambient music recognition) as a title source: which app posts its
 * notifications, whether it is genuine, and the opt-in switch.
 *
 * The opt-in IS the enabled state of [NowPlayingListenerService]: the component ships
 * disabled (manifest), so Android never binds it and never offers it notifications until the
 * user turns the setting on. Notification access itself is granted by the user in system
 * settings; without it the enabled component stays unbound.
 */
object NowPlayingSupport {

    /** Standalone Now Playing app (2026). */
    const val PACKAGE_NOW_PLAYING_APP = "com.google.android.apps.pixel.nowplaying"

    /** Android System Intelligence (Android 11+); also installed on some non-Pixel phones. */
    const val PACKAGE_SYSTEM_INTELLIGENCE = "com.google.android.as"

    /** Pixel Ambient Services (older Pixels). */
    const val PACKAGE_AMBIENT_SERVICES = "com.google.intelligence.sense"

    /** Apps that post the "Now Playing" notification. Every other app is ignored unread. */
    val SOURCE_PACKAGES: List<String> = listOf(
        PACKAGE_NOW_PLAYING_APP,
        PACKAGE_SYSTEM_INTELLIGENCE,
        PACKAGE_AMBIENT_SERVICES,
    )

    /** The system packages post other notifications too; Now Playing's channel id contains this. */
    private const val AMBIENT_MUSIC_CHANNEL_MARKER = "ambientmusic"

    /** Name of the localized "%1$s by %2$s" format in the Now Playing app's resources. */
    private const val SONG_FORMAT_RESOURCE = "song_format_string"

    /** Google's own signing certificate is checked against these (Play services, the Play Store). */
    private val GOOGLE_REFERENCE_PACKAGES = listOf("com.google.android.gms", "com.android.vending")

    fun isSourcePackage(packageName: String?): Boolean = packageName != null && packageName in SOURCE_PACKAGES

    /**
     * True when a notification of [packageName] on [channelId] can be a recognized song: any
     * channel of the standalone app, only the ambient-music channel of the system packages (no
     * channel → rejected). Group summaries never are; ongoing notifications are allowed.
     */
    fun isRecognitionNotification(packageName: String, channelId: String?, flags: Int): Boolean {
        if (!isSourcePackage(packageName)) return false
        if (flags and Notification.FLAG_GROUP_SUMMARY != 0) return false
        if (packageName == PACKAGE_NOW_PLAYING_APP) return true
        return channelId != null && channelId.contains(AMBIENT_MUSIC_CHANNEL_MARKER, ignoreCase = true)
    }

    private val trustCache = ConcurrentHashMap<String, Boolean>()

    /**
     * True when [packageName] is the real Google app, not something installed under the same
     * name: a (possibly updated) system app, or signed with Google's certificate (same signer
     * as Play services or the Play Store). Cached per process.
     */
    fun isTrustedSource(context: Context, packageName: String): Boolean {
        if (!isSourcePackage(packageName)) return false
        return trustCache.getOrPut(packageName) { checkTrusted(context.packageManager, packageName) }
    }

    private fun checkTrusted(pm: PackageManager, packageName: String): Boolean = runCatching {
        @Suppress("DEPRECATION")
        val info = pm.getApplicationInfo(packageName, 0)
        if (!info.enabled) return@runCatching false
        val systemFlags = ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP
        if (info.flags and systemFlags != 0) return@runCatching true
        GOOGLE_REFERENCE_PACKAGES.any { ref -> pm.checkSignatures(packageName, ref) == PackageManager.SIGNATURE_MATCH }
    }.getOrDefault(false)

    /**
     * The installed, genuine "Now Playing" app that ships the song format — i.e. the feature
     * exists on this phone. Android System Intelligence alone (non-Pixel phones) doesn't count.
     */
    fun installedSourcePackage(context: Context): String? =
        SOURCE_PACKAGES.firstOrNull { pkg -> isTrustedSource(context, pkg) && songFormat(context, pkg) != null }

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
     * Turns the opt-in on or off. On asks Android to bind the listener right away if access was
     * granted before. Off disables the listener (Android unbinds it) and forgets the last
     * recognized song at once.
     */
    fun setEnabled(context: Context, enabled: Boolean) {
        context.packageManager.setComponentEnabledSetting(
            listenerComponent(context),
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP,
        )
        if (enabled) {
            if (hasNotificationAccess(context)) {
                runCatching { NotificationListenerService.requestRebind(listenerComponent(context)) }
            }
        } else {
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

    /**
     * Android 13+ blocks notification access for apps not installed from an app store
     * ("restricted setting") until the user allows it under App info → ⋮. True when that
     * may apply to this install.
     */
    fun mayNeedRestrictedSettings(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val installer = runCatching {
            context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
        }.getOrNull()
        return installer != "com.android.vending"
    }

    /** RadioWave's App info page (where "Allow restricted settings" lives). */
    fun appInfoIntent(context: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
}
