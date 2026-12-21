// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.shortcut

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.util.Log
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.StationShortcutIds
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.ui.components.asSafeHttpImageUrl
import de.darksoon.radiowave.core.ui.logo.HomepageLogo
import kotlinx.coroutines.CancellationException

/**
 * Launcher shortcuts that start a station directly: pinned ones ("Add to home screen") and
 * dynamic ones for the last played stations (long-press on the app icon).
 *
 * The shortcut opens an invisible trampoline activity in the app module, which starts the
 * playback service from the foreground — the start counts as user-initiated, so the
 * `mediaPlayback` service may start and gets while-in-use rights (Android 12+/17 rules).
 * The shortcut carries the station description, so stations that are not favourites play
 * as well; the per-install service token is added by the trampoline, never stored in the
 * launcher.
 */
object StationShortcuts {
    private const val TAG = "StationShortcuts"

    /** Action of the shortcut intent (handled by the trampoline activity). */
    const val ACTION_PLAY_STATION = "de.darksoon.radiowave.action.SHORTCUT_PLAY_STATION"

    /** Action of the quick-settings tile's start request (handled by the trampoline). */
    const val ACTION_RESUME = "de.darksoon.radiowave.action.SHORTCUT_RESUME"

    /** Lives in the app module; referenced by name because core-ui can't see it. */
    const val TRAMPOLINE_CLASS = "de.darksoon.radiowave.PlaybackTrampolineActivity"

    const val ID_PREFIX = StationShortcutIds.PREFIX
    const val MAX_RECENT = 4
    private const val ICON_PX = 216
    private const val LOGO_FRACTION = 0.58f

    fun shortcutId(uuid: String) = StationShortcutIds.forStation(uuid)

    fun isPinSupported(context: Context): Boolean =
        runCatching { ShortcutManagerCompat.isRequestPinShortcutSupported(context) }.getOrDefault(false)

    fun playIntent(context: Context, station: Station): Intent =
        PlaybackServiceIntents.putStationExtras(
            target = Intent(ACTION_PLAY_STATION).setClassName(context.packageName, TRAMPOLINE_CLASS),
            uuid = station.uuid,
            name = station.name,
            streamUrl = station.streamUrl,
            faviconUrl = station.faviconUrl,
            homepageUrl = station.homepageUrl,
            country = station.country,
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

    fun resumeIntent(context: Context): Intent =
        Intent(ACTION_RESUME)
            .setClassName(context.packageName, TRAMPOLINE_CLASS)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

    /** Asks the launcher to pin a shortcut for [station]; false if the launcher can't. */
    suspend fun requestPin(context: Context, station: Station): Boolean {
        if (!isPinSupported(context) || !isPlayable(station)) return false
        return try {
            ShortcutManagerCompat.requestPinShortcut(context, build(context, station, rank = 0), null)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Pin request failed", error)
            false
        }
    }

    /**
     * Dynamic shortcuts for the last played stations (newest first, at most [MAX_RECENT]).
     * Other dynamic shortcuts of the app are left alone; pinned copies stay pinned.
     */
    suspend fun publishRecent(context: Context, recentStations: List<Station>) {
        val recent = recentStations.filter(::isPlayable).distinctBy { it.uuid }.take(MAX_RECENT)
        val keep = recent.map { shortcutId(it.uuid) }.toSet()
        try {
            val stale = ShortcutManagerCompat.getDynamicShortcuts(context)
                .map { it.id }
                .filter { it.startsWith(ID_PREFIX) && it !in keep }
            if (stale.isNotEmpty()) ShortcutManagerCompat.removeDynamicShortcuts(context, stale)
            // Oldest first, so the newest push wins if the launcher limit is reached.
            for (index in recent.indices.reversed()) {
                ShortcutManagerCompat.pushDynamicShortcut(context, build(context, recent[index], rank = index))
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Log.w(TAG, "Updating recent-station shortcuts failed", error)
        }
    }

    private fun isPlayable(station: Station): Boolean =
        station.uuid.isNotBlank() && station.name.isNotBlank() &&
            (station.streamUrl.startsWith("https://", ignoreCase = true) ||
                station.streamUrl.startsWith("http://", ignoreCase = true))

    private suspend fun build(context: Context, station: Station, rank: Int): ShortcutInfoCompat {
        val name = station.name.trim()
        return ShortcutInfoCompat.Builder(context, shortcutId(station.uuid))
            .setShortLabel(name.take(SHORT_LABEL_MAX))
            .setLongLabel(name.take(LONG_LABEL_MAX))
            .setIcon(icon(context, station))
            .setIntent(playIntent(context, station))
            .setRank(rank)
            .build()
    }

    private suspend fun icon(context: Context, station: Station): IconCompat {
        val logo = loadLogo(context, station.faviconUrl.asSafeHttpImageUrl())
            ?: station.homepageUrl.asSafeHttpImageUrl()?.let { loadLogo(context, HomepageLogo(it)) }
        return if (logo != null) {
            IconCompat.createWithAdaptiveBitmap(adaptiveBitmap(logo))
        } else {
            IconCompat.createWithResource(context, context.applicationInfo.icon)
        }
    }

    private suspend fun loadLogo(context: Context, model: Any?): Bitmap? {
        model ?: return null
        val request = ImageRequest.Builder(context)
            .data(model)
            .size(ICON_PX)
            // Shortcut icons are parcelled to the launcher: no hardware bitmaps.
            .allowHardware(false)
            .build()
        return (SingletonImageLoader.get(context).execute(request) as? SuccessResult)?.image?.toBitmap()
    }

    /** Logo centred on white inside the adaptive-icon safe zone (launchers mask the edges). */
    private fun adaptiveBitmap(logo: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        val box = ICON_PX * LOGO_FRACTION
        val scale = minOf(box / logo.width, box / logo.height)
        val w = logo.width * scale
        val h = logo.height * scale
        val left = (ICON_PX - w) / 2f
        val top = (ICON_PX - h) / 2f
        canvas.drawBitmap(
            logo,
            Rect(0, 0, logo.width, logo.height),
            RectF(left, top, left + w, top + h),
            Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG),
        )
        return out
    }

    private const val SHORT_LABEL_MAX = 25
    private const val LONG_LABEL_MAX = 60
}
