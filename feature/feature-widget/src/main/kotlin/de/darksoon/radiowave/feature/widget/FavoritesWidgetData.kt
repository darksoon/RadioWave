// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.widget

import android.content.Context
import android.graphics.Bitmap
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import de.darksoon.radiowave.core.data.repository.FavoriteRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.player.RadioPlayerManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.mapLatest
import java.util.concurrent.ConcurrentHashMap

/** Widget code runs outside Hilt-injected classes (Glance receiver, callbacks). */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface FavoritesWidgetEntryPoint {
    fun favoriteRepository(): FavoriteRepository
    fun settingsRepository(): SettingsRepository
    fun radioPlayerManager(): RadioPlayerManager
}

internal fun Context.widgetEntryPoint(): FavoritesWidgetEntryPoint =
    EntryPointAccessors.fromApplication(applicationContext, FavoritesWidgetEntryPoint::class.java)

/** Everything a widget frame needs, logos included. */
data class FavoritesWidgetContent(
    val state: FavoritesWidgetState,
    val logos: Map<String, Bitmap>,
)

internal object FavoritesWidgetData {
    /**
     * Favorites (app order) + player state + color setting, deduplicated: the player state
     * ticks for things the widget does not show (played duration, …), only real changes of
     * the mapped state get through.
     */
    fun state(
        favoriteRepository: FavoriteRepository,
        settingsRepository: SettingsRepository,
        radioPlayerManager: RadioPlayerManager,
    ): Flow<FavoritesWidgetState> = combine(
        favoriteRepository.getFavorites(),
        radioPlayerManager.audibleState,
        settingsRepository.dynamicColors,
    ) { favorites, player, dynamicColors ->
        FavoritesWidgetStateMapper.map(favorites, player, dynamicColors)
    }.distinctUntilChanged()

    fun content(context: Context, entryPoint: FavoritesWidgetEntryPoint): Flow<FavoritesWidgetContent> =
        state(
            entryPoint.favoriteRepository(),
            entryPoint.settingsRepository(),
            entryPoint.radioPlayerManager(),
        ).mapLatest { state ->
            FavoritesWidgetContent(state, CachedLogoLoader.load(context, state.favorites))
        }
}

/**
 * Station logos for the widget, taken ONLY from the image cache the app already filled
 * (memory or disk). Network reads are disabled: the widget never downloads anything by
 * itself, stations without a cached logo get their initials instead.
 */
internal object CachedLogoLoader {
    private const val LOGO_SIZE_PX = 96
    private const val MAX_LOGOS = 30

    // Small per-process cache so recompositions reuse the same Bitmap instances.
    private val decoded = ConcurrentHashMap<String, Bitmap>()

    suspend fun load(context: Context, favorites: List<WidgetFavorite>): Map<String, Bitmap> {
        val urls = favorites.mapNotNull { it.logoUrl }.distinct().take(MAX_LOGOS)
        if (urls.isEmpty()) return emptyMap()
        val loader = SingletonImageLoader.get(context)
        val result = LinkedHashMap<String, Bitmap>(urls.size)
        for (url in urls) {
            val cached = decoded[url]
            if (cached != null) {
                result[url] = cached
                continue
            }
            val request = ImageRequest.Builder(context)
                .data(url)
                .size(LOGO_SIZE_PX)
                .memoryCachePolicy(CachePolicy.ENABLED)
                .diskCachePolicy(CachePolicy.READ_ONLY)
                .networkCachePolicy(CachePolicy.DISABLED)
                // RemoteViews must parcel the bitmap — hardware bitmaps can't be.
                .allowHardware(false)
                .build()
            val bitmap = (loader.execute(request) as? SuccessResult)?.image?.toBitmap() ?: continue
            decoded[url] = bitmap
            result[url] = bitmap
        }
        // Forget logos of stations that are no longer favorites.
        decoded.keys.retainAll(urls.toSet())
        return result
    }
}
