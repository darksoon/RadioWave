// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.widget

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.LocalContext
import androidx.glance.LocalSize
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.GlanceAppWidgetReceiver
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.action.actionStartActivity
import androidx.glance.appwidget.action.actionStartService
import androidx.glance.appwidget.appWidgetBackground
import androidx.glance.appwidget.components.CircleIconButton
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.lazy.GridCells
import androidx.glance.appwidget.lazy.LazyColumn
import androidx.glance.appwidget.lazy.LazyVerticalGrid
import androidx.glance.appwidget.lazy.items
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxHeight
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.material3.ColorProviders
import androidx.glance.semantics.contentDescription
import androidx.glance.semantics.semantics
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextAlign
import androidx.glance.text.TextStyle
import de.darksoon.radiowave.core.player.PlaybackServiceIntents
import de.darksoon.radiowave.core.ui.theme.RadioWaveDarkColorScheme
import de.darksoon.radiowave.core.ui.theme.RadioWaveLightColorScheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/** Registered in the manifest; Glance does the AppWidgetProvider plumbing. */
class FavoritesWidgetReceiver : GlanceAppWidgetReceiver() {
    override val glanceAppWidget: GlanceAppWidget = FavoritesWidget()
}

/**
 * Home-screen widget: now-playing row with play/pause on top, the favorites (app order)
 * below as a list or, on wide widgets, as logo tiles. A tap on a favorite starts it.
 *
 * Starting playback uses a foreground-service PendingIntent to the Media3 playback service
 * (see [PlaybackServiceIntents]) so the tap itself starts the `mediaPlayback` service —
 * that is what Android 17's background-audio rules require. Pausing needs no foreground
 * start and goes through a plain callback.
 */
class FavoritesWidget : GlanceAppWidget() {

    override val sizeMode: SizeMode = SizeMode.Responsive(
        setOf(COMPACT_SIZE, LIST_SIZE, GRID_3_SIZE, GRID_4_SIZE, GRID_5_SIZE),
    )

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        val entryPoint = context.widgetEntryPoint()
        val content = FavoritesWidgetData.content(context, entryPoint)
        val initial = content.first()
        provideContent {
            val current by content.collectAsState(initial = initial)
            val colors = if (current.state.useDynamicColors) {
                GlanceTheme.colors
            } else {
                BrandColors
            }
            GlanceTheme(colors = colors) {
                WidgetBody(current.state, current.logos)
            }
        }
    }

    companion object {
        val COMPACT_SIZE = DpSize(110.dp, 48.dp)
        val LIST_SIZE = DpSize(180.dp, 120.dp)
        val GRID_3_SIZE = DpSize(250.dp, 120.dp)
        val GRID_4_SIZE = DpSize(340.dp, 120.dp)
        val GRID_5_SIZE = DpSize(430.dp, 120.dp)
    }
}

/** App colors (violet accent) for light/dark; dynamic colors when the user enabled them in the app. */
private val BrandColors by lazy {
    ColorProviders(light = RadioWaveLightColorScheme, dark = RadioWaveDarkColorScheme)
}

/** Pause from the widget: no audio focus or foreground start needed, so a callback is enough. */
class PausePlaybackAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        val manager = context.widgetEntryPoint().radioPlayerManager()
        withContext(Dispatchers.Main) {
            // The widget frame may be a moment old — only pause what really plays.
            if (FavoritesWidgetStateMapper.isActive(manager.currentAudibleState)) {
                manager.togglePlayPause()
            }
        }
    }
}

@Composable
private fun WidgetBody(state: FavoritesWidgetState, logos: Map<String, Bitmap>) {
    val size = LocalSize.current
    val layout = FavoritesWidgetLayout.layoutFor(size.width.value, size.height.value)
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .appWidgetBackground()
            .background(GlanceTheme.colors.background)
            .cornerRadius(20.dp)
            // A one-row widget has little height to spare for the 48 dp button.
            .padding(if (layout == WidgetLayout.COMPACT) 2.dp else 8.dp),
    ) {
        NowPlayingRow(state)
        if (layout == WidgetLayout.COMPACT) return@Column
        Spacer(GlanceModifier.height(6.dp))
        when {
            state.isEmpty -> EmptyState()
            layout == WidgetLayout.GRID -> FavoritesGrid(
                favorites = state.favorites,
                logos = logos,
                columns = FavoritesWidgetLayout.gridColumns(size.width.value),
            )
            else -> FavoritesList(state.favorites, logos)
        }
    }
}

@Composable
private fun NowPlayingRow(state: FavoritesWidgetState) {
    val context = LocalContext.current
    val nowPlaying = state.nowPlaying
    val title = nowPlaying.stationName ?: context.getString(R.string.widget_app_name)
    val status = statusText(context, nowPlaying)
    val openAction = actionStartActivity(
        appIntent(context, if (nowPlaying.stationName != null) ACTION_OPEN_PLAYER else ACTION_OPEN_FAVORITES),
    )
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .background(GlanceTheme.colors.surfaceVariant)
            .cornerRadius(16.dp)
            .padding(start = 12.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            // No fixed height: with large font scaling both lines must be able to grow;
            // the 48 dp play button keeps the row a full touch target.
            modifier = GlanceModifier
                .defaultWeight()
                .fillMaxHeight()
                .clickable(openAction)
                .semantics {
                    contentDescription = context.getString(R.string.widget_cd_open_app, title, status)
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = title,
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
            Text(
                text = status,
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 13.sp,
                ),
            )
        }
        Spacer(GlanceModifier.width(4.dp))
        PlayPauseButton(state.isPlaybackActive)
    }
}

@Composable
private fun PlayPauseButton(isActive: Boolean) {
    val context = LocalContext.current
    val action: Action = if (isActive) {
        actionRunCallback<PausePlaybackAction>()
    } else {
        actionStartService(PlaybackServiceIntents.resume(context), isForegroundService = true)
    }
    CircleIconButton(
        imageProvider = ImageProvider(if (isActive) R.drawable.ic_widget_pause else R.drawable.ic_widget_play),
        contentDescription = context.getString(if (isActive) R.string.widget_cd_pause else R.string.widget_cd_play),
        onClick = action,
        backgroundColor = GlanceTheme.colors.primary,
        contentColor = GlanceTheme.colors.onPrimary,
        modifier = GlanceModifier.size(48.dp),
    )
}

@Composable
private fun FavoritesList(favorites: List<WidgetFavorite>, logos: Map<String, Bitmap>) {
    LazyColumn(modifier = GlanceModifier.fillMaxSize()) {
        items(favorites, itemId = { it.uuid.hashCode().toLong() }) { favorite ->
            FavoriteRow(favorite, logos[favorite.logoUrl])
        }
    }
}

@Composable
private fun FavoriteRow(favorite: WidgetFavorite, logo: Bitmap?) {
    val context = LocalContext.current
    Row(
        modifier = GlanceModifier
            .fillMaxWidth()
            .height(56.dp)
            .cornerRadius(12.dp)
            .background(
                if (favorite.isCurrent) GlanceTheme.colors.secondaryContainer else GlanceTheme.colors.background,
            )
            .padding(horizontal = 8.dp)
            .clickable(playAction(context, favorite))
            .semantics { contentDescription = favoriteDescription(context, favorite) },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        StationLogo(favorite, logo, 40)
        Spacer(GlanceModifier.width(12.dp))
        Text(
            text = favorite.name,
            maxLines = 1,
            modifier = GlanceModifier.defaultWeight(),
            style = TextStyle(
                color = if (favorite.isCurrent) {
                    GlanceTheme.colors.onSecondaryContainer
                } else {
                    GlanceTheme.colors.onSurface
                },
                fontSize = 15.sp,
                fontWeight = if (favorite.isCurrent) FontWeight.Bold else FontWeight.Normal,
            ),
        )
        if (favorite.isCurrent) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_equalizer),
                contentDescription = null,
                colorFilter = ColorFilter.tint(GlanceTheme.colors.primary),
                modifier = GlanceModifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun FavoritesGrid(favorites: List<WidgetFavorite>, logos: Map<String, Bitmap>, columns: Int) {
    val context = LocalContext.current
    LazyVerticalGrid(gridCells = GridCells.Fixed(columns), modifier = GlanceModifier.fillMaxSize()) {
        items(favorites, itemId = { it.uuid.hashCode().toLong() }) { favorite ->
            Column(
                modifier = GlanceModifier
                    .fillMaxWidth()
                    .height(84.dp)
                    .cornerRadius(12.dp)
                    .background(
                        if (favorite.isCurrent) GlanceTheme.colors.secondaryContainer else GlanceTheme.colors.background,
                    )
                    .padding(4.dp)
                    .clickable(playAction(context, favorite))
                    .semantics { contentDescription = favoriteDescription(context, favorite) },
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                StationLogo(favorite, logos[favorite.logoUrl], 48)
                Spacer(GlanceModifier.height(4.dp))
                Text(
                    text = favorite.name,
                    maxLines = 1,
                    style = TextStyle(
                        color = GlanceTheme.colors.onSurface,
                        fontSize = 12.sp,
                        textAlign = TextAlign.Center,
                        fontWeight = if (favorite.isCurrent) FontWeight.Bold else FontWeight.Normal,
                    ),
                )
            }
        }
    }
}

@Composable
private fun StationLogo(favorite: WidgetFavorite, logo: Bitmap?, sizeDp: Int) {
    val modifier = GlanceModifier.size(sizeDp.dp).cornerRadius(10.dp)
    if (logo != null) {
        // Decorative: the row/tile already announces the station name.
        Image(provider = ImageProvider(logo), contentDescription = null, modifier = modifier)
    } else {
        Box(
            modifier = modifier.background(GlanceTheme.colors.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = favorite.initials,
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onPrimaryContainer,
                    fontSize = if (sizeDp >= 48) 17.sp else 15.sp,
                    fontWeight = FontWeight.Bold,
                ),
            )
        }
    }
}

@Composable
private fun EmptyState() {
    val context = LocalContext.current
    Column(
        modifier = GlanceModifier
            .fillMaxSize()
            .padding(horizontal = 12.dp)
            .clickable(actionStartActivity(appIntent(context, ACTION_OPEN_FAVORITES))),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = context.getString(R.string.widget_empty_title),
            style = TextStyle(
                color = GlanceTheme.colors.onSurface,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            ),
        )
        Spacer(GlanceModifier.height(4.dp))
        Text(
            text = context.getString(R.string.widget_empty_message),
            style = TextStyle(
                color = GlanceTheme.colors.onSurfaceVariant,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
            ),
        )
    }
}

private fun playAction(context: Context, favorite: WidgetFavorite): Action =
    actionStartService(PlaybackServiceIntents.playFavorite(context, favorite.uuid), isForegroundService = true)

private fun favoriteDescription(context: Context, favorite: WidgetFavorite): String =
    context.getString(
        if (favorite.isCurrent) R.string.widget_cd_favorite_current else R.string.widget_cd_favorite,
        favorite.name,
    )

private fun statusText(context: Context, nowPlaying: WidgetNowPlaying): String = when (nowPlaying.status) {
    NowPlayingStatus.PLAYING -> nowPlaying.trackLine ?: context.getString(R.string.widget_status_live)
    NowPlayingStatus.CONNECTING -> context.getString(R.string.widget_status_connecting)
    NowPlayingStatus.PAUSED -> context.getString(R.string.widget_status_paused)
    NowPlayingStatus.ERROR -> context.getString(R.string.widget_status_error)
    NowPlayingStatus.IDLE -> context.getString(R.string.widget_status_idle)
}

/** Opens the app on a shortcut target (handled by MainActivity like the launcher shortcuts). */
private fun appIntent(context: Context, action: String): Intent {
    val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
        ?: Intent().setPackage(context.packageName)
    return launch
        .setAction(action)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
}

private const val ACTION_OPEN_PLAYER = "de.darksoon.radiowave.action.OPEN_PLAYER"
private const val ACTION_OPEN_FAVORITES = "de.darksoon.radiowave.action.OPEN_FAVORITES"
