// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.graphics.Brush
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Podcasts
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.annotation.StringRes
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dagger.hilt.android.AndroidEntryPoint
import de.darksoon.radiowave.core.cast.CastManager
import de.darksoon.radiowave.core.data.crash.CrashRecorder
import de.darksoon.radiowave.core.data.crash.CrashStep
import de.darksoon.radiowave.core.data.update.AppUpdates
import de.darksoon.radiowave.core.data.update.WhatsNew
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.PlayerState
import de.darksoon.radiowave.core.player.MissedAlarms
import de.darksoon.radiowave.core.ui.components.AmbientBackground
import de.darksoon.radiowave.core.ui.theme.AlwaysDarkTheme
import de.darksoon.radiowave.core.ui.theme.DarkBackground
import de.darksoon.radiowave.core.ui.theme.RadioWaveTheme
import de.darksoon.radiowave.feature.browse.BROWSE_ROUTE
import de.darksoon.radiowave.feature.browse.BrowseRequests
import de.darksoon.radiowave.feature.browse.browseDestinations
import de.darksoon.radiowave.feature.favorites.FavoritesScreen
import de.darksoon.radiowave.feature.home.HomeScreen
import de.darksoon.radiowave.feature.home.HomeUpcoming
import de.darksoon.radiowave.feature.home.HomeViewModel
import de.darksoon.radiowave.feature.player.FloatingPlayerBar
import de.darksoon.radiowave.feature.player.PlayerScreen
import de.darksoon.radiowave.feature.podcasts.PODCASTS_ROUTE
import de.darksoon.radiowave.feature.podcasts.openPodcast
import de.darksoon.radiowave.feature.podcasts.podcastsGraph
import de.darksoon.radiowave.feature.settings.SettingsPageRequests
import de.darksoon.radiowave.feature.settings.SettingsScreen
import de.darksoon.radiowave.feature.stats.LISTENING_STATS_ROUTE
import de.darksoon.radiowave.feature.stats.ListeningStatsScreen
import de.darksoon.radiowave.R
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : AppCompatActivity() {
    @javax.inject.Inject
    lateinit var castManager: CastManager

    @javax.inject.Inject
    lateinit var voicePlayIntentHandler: VoicePlayIntentHandler

    @javax.inject.Inject
    lateinit var appUpdates: AppUpdates

    @javax.inject.Inject
    lateinit var whatsNew: WhatsNew

    private var shortcutTarget by mutableStateOf<String?>(null)
    private var shortcutRequestNonce by mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        // Each intent counts once: not again after a rotation or a restored process (there only a
        // target not reached yet), and not when the app is opened from the recent apps.
        val isNewRequest = savedInstanceState == null && !intent.isFromRecents
        shortcutTarget = if (isNewRequest) intent.shortcutTarget else savedInstanceState?.getString(STATE_SHORTCUT_TARGET)
        // Only a fresh launcher start may auto-play — not rotation/process restore
        // (savedInstanceState) and not shortcuts, which carry their own intent.
        val isColdLauncherStart = savedInstanceState == null &&
            intent?.action == Intent.ACTION_MAIN &&
            shortcutTarget == null
        // "Hey Google, spiele SWR3 auf RadioWave" — only on a fresh start, not when the
        // activity is recreated with the same intent (rotation, process restore).
        if (isNewRequest && voicePlayIntentHandler.isVoicePlayIntent(intent)) {
            voicePlayIntentHandler.handle(intent)
        }
        enableEdgeToEdge()
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        setContent {
            val rootHomeViewModel: HomeViewModel = hiltViewModel()
            val appSettings by rootHomeViewModel.appSettings.collectAsStateWithLifecycle()
            val themeMode = appSettings.themeMode
            val dynamicColors = appSettings.dynamicColors
            val appLanguage = appSettings.appLanguage
            // "light" -> hell, "dark" -> dunkel, sonst System.
            val systemInDark = isSystemInDarkTheme()
            val useDarkTheme = when (themeMode) {
                AppSettings.THEME_LIGHT -> false
                AppSettings.THEME_DARK -> true
                else -> systemInDark
            }

            // Apply the language whenever it changes — replaces the OnSharedPreferenceChangeListener
            // that previously called AppLanguageManager.applyLanguage from MainActivity.
            LaunchedEffect(appLanguage) {
                AppLanguageManager.applyLanguage(appLanguage)
            }

            LaunchedEffect(Unit) {
                if (isColdLauncherStart) rootHomeViewModel.autoPlayOnAppStart()
            }

            // Result of a voice request: open the player on the station, or say what wasn't found.
            LaunchedEffect(Unit) {
                voicePlayIntentHandler.outcome.collect { outcome ->
                    if (outcome != null && !outcome.isFresh(SystemClock.elapsedRealtime())) {
                        voicePlayIntentHandler.consumeOutcome()
                        return@collect
                    }
                    when (outcome) {
                        null -> return@collect
                        is VoicePlayIntentHandler.Outcome.Playing -> {
                            shortcutTarget = ShortcutTarget.PLAYER
                            shortcutRequestNonce++
                        }
                        is VoicePlayIntentHandler.Outcome.NotFound -> {
                            val message = if (outcome.spokenText.isBlank()) {
                                getString(R.string.voice_nothing_to_resume)
                            } else {
                                getString(R.string.voice_no_station_for, outcome.spokenText)
                            }
                            Toast.makeText(this@MainActivity, message, Toast.LENGTH_LONG).show()
                        }
                    }
                    voicePlayIntentHandler.consumeOutcome()
                }
            }

            RadioWaveTheme(
                darkTheme = useDarkTheme,
                dynamicColor = dynamicColors,
            ) {
                // Notification permission moved inside RadioWaveMainScreen so it can
                // be deferred until after onboarding completes (less confusing UX).
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    RadioWaveMainScreen(
                        isColdLauncherStart = isColdLauncherStart,
                        shortcutTarget = shortcutTarget,
                        shortcutRequestNonce = shortcutRequestNonce,
                        onShortcutConsumed = { shortcutTarget = null },
                        castManager = castManager,
                        appUpdates = appUpdates,
                        whatsNew = whatsNew,
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (voicePlayIntentHandler.isVoicePlayIntent(intent)) {
            voicePlayIntentHandler.handle(intent)
            return
        }
        shortcutTarget = intent.shortcutTarget
        shortcutRequestNonce++
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(STATE_SHORTCUT_TARGET, shortcutTarget)
    }

    override fun onDestroy() {
        // Rotation keeps a running voice request; closing the app drops it and its result.
        if (isFinishing) voicePlayIntentHandler.onActivityFinishing()
        super.onDestroy()
    }

    private companion object {
        const val STATE_SHORTCUT_TARGET = "shortcut_target"
    }
}

sealed class BottomNavItem(
    val route: String,
    @StringRes val titleRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
) {
    object Home : BottomNavItem(
        route = "home",
        titleRes = R.string.nav_home,
        selectedIcon = Icons.Filled.Home,
        unselectedIcon = Icons.Outlined.Home,
    )

    object Browse : BottomNavItem(
        route = BROWSE_ROUTE,
        titleRes = R.string.nav_browse,
        selectedIcon = Icons.Filled.Search,
        unselectedIcon = Icons.Outlined.Search,
    )

    object Favorites : BottomNavItem(
        route = "favorites",
        titleRes = R.string.nav_favorites,
        selectedIcon = Icons.Filled.Favorite,
        unselectedIcon = Icons.Outlined.FavoriteBorder,
    )

    object Podcasts : BottomNavItem(
        route = PODCASTS_ROUTE,
        titleRes = R.string.nav_podcasts,
        selectedIcon = Icons.Filled.Podcasts,
        unselectedIcon = Icons.Outlined.Podcasts,
    )

    object Settings : BottomNavItem(
        route = "settings",
        titleRes = R.string.nav_settings,
        selectedIcon = Icons.Filled.Settings,
        unselectedIcon = Icons.Outlined.Settings,
    )
}

/**
 * Full-screen in-app car mode (big buttons, high contrast, screen stays on). Not a bottom-nav
 * tab: opened from Settings, closed with its own close button / back.
 * Route-String "car".
 */
const val CAR_MODE_ROUTE = "car"

val bottomNavItems = listOf(
    BottomNavItem.Home,
    BottomNavItem.Browse,
    BottomNavItem.Favorites,
    BottomNavItem.Podcasts,
    BottomNavItem.Settings,
)

private data class OnboardingStepContent(
    @StringRes val titleRes: Int,
    @StringRes val bodyRes: Int,
    val icon: ImageVector,
    val accentColor: Color,
    /** Renders the station-mirror opt-in switch under the body text. */
    val showsMirrorOptIn: Boolean = false,
)

@Composable
private fun OnboardingDialog(
    step: Int,
    onStepChange: (Int) -> Unit,
    onSkip: () -> Unit,
    onFinish: () -> Unit,
    mirrorOptIn: Boolean,
    onMirrorOptInChange: (Boolean) -> Unit,
) {
    val steps = listOf(
        OnboardingStepContent(
            titleRes = R.string.onboarding_step_welcome_title,
            bodyRes = R.string.onboarding_step_welcome_body,
            icon = Icons.Filled.Favorite,
            accentColor = Color(0xFF52E3D9),
        ),
        OnboardingStepContent(
            titleRes = R.string.onboarding_step_search_title,
            bodyRes = R.string.onboarding_step_search_body,
            icon = Icons.Filled.Search,
            accentColor = Color(0xFFCA4D95),
        ),
        OnboardingStepContent(
            titleRes = R.string.onboarding_step_player_title,
            bodyRes = R.string.onboarding_step_player_body,
            icon = Icons.Filled.PlayArrow,
            accentColor = Color(0xFF52E3D9),
        ),
        OnboardingStepContent(
            titleRes = R.string.onboarding_step_auto_title,
            bodyRes = R.string.onboarding_step_auto_body,
            icon = Icons.Filled.Star,
            accentColor = Color(0xFFCA4D95),
        ),
        OnboardingStepContent(
            titleRes = R.string.onboarding_step_mirror_title,
            bodyRes = R.string.onboarding_step_mirror_body,
            icon = Icons.Filled.Search,
            accentColor = Color(0xFF52E3D9),
            showsMirrorOptIn = true,
        ),
    )
    val safeStep = step.coerceIn(0, steps.lastIndex)
    val content = steps[safeStep]
    val isLast = safeStep >= steps.lastIndex

    Dialog(
        // Back key: one step back; on the first step like "Skip".
        onDismissRequest = { if (safeStep > 0) onStepChange(safeStep - 1) else onSkip() },
        properties = DialogProperties(
            dismissOnBackPress = true,
            dismissOnClickOutside = false,
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(DarkBackground)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            // Ambient gradient background
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.radialGradient(
                            colors = listOf(
                                content.accentColor.copy(alpha = 0.18f),
                                Color.Transparent,
                            ),
                            radius = 900f,
                        ),
                    ),
            )

            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
            Column(
                modifier = Modifier
                    .widthIn(max = 520.dp)
                    .fillMaxHeight()
                    .padding(horizontal = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // Everything but the buttons scrolls, so they stay reachable in landscape and with
                // large text.
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {

                // Icon with glowing circle
                Box(contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(120.dp)
                            .background(
                                brush = Brush.radialGradient(
                                    colors = listOf(
                                        content.accentColor.copy(alpha = 0.22f),
                                        Color.Transparent,
                                    ),
                                ),
                                shape = CircleShape,
                            ),
                    )
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .background(
                                color = content.accentColor.copy(alpha = 0.12f),
                                shape = CircleShape,
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        AnimatedContent(
                            targetState = content.icon,
                            transitionSpec = {
                                (fadeIn() + slideInHorizontally { it / 3 })
                                    .togetherWith(fadeOut() + slideOutHorizontally { -it / 3 })
                            },
                            label = "onboardingIcon",
                        ) { icon ->
                            Icon(
                                imageVector = icon,
                                contentDescription = null,
                                tint = content.accentColor,
                                modifier = Modifier.size(40.dp),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(36.dp))

                // Title
                AnimatedContent(
                    targetState = safeStep,
                    transitionSpec = {
                        (fadeIn() + slideInHorizontally { it / 4 })
                            .togetherWith(fadeOut() + slideOutHorizontally { -it / 4 })
                    },
                    label = "onboardingTitle",
                ) { s ->
                    Text(
                        text = stringResource(steps[s].titleRes),
                        style = MaterialTheme.typography.headlineMedium.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                        color = Color.White,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Body
                AnimatedContent(
                    targetState = safeStep,
                    transitionSpec = {
                        (fadeIn()).togetherWith(fadeOut())
                    },
                    label = "onboardingBody",
                ) { s ->
                    Text(
                        text = stringResource(steps[s].bodyRes),
                        style = MaterialTheme.typography.bodyLarge,
                        color = Color.White.copy(alpha = 0.65f),
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                    )
                }

                if (content.showsMirrorOptIn) {
                    Spacer(modifier = Modifier.height(24.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.onboarding_mirror_opt_in_label),
                            style = MaterialTheme.typography.bodyMedium,
                            color = Color.White.copy(alpha = 0.85f),
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Switch(
                            checked = mirrorOptIn,
                            onCheckedChange = onMirrorOptInChange,
                        )
                    }
                }
                }

                // Page dots
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    steps.indices.forEach { index ->
                        Box(
                            modifier = Modifier
                                .size(if (index == safeStep) 24.dp else 8.dp, 8.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(
                                    if (index == safeStep) content.accentColor
                                    else Color.White.copy(alpha = 0.25f),
                                ),
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Primary button
                Button(
                    onClick = { if (isLast) onFinish() else onStepChange(safeStep + 1) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp),
                    shape = RoundedCornerShape(16.dp),
                    colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                        containerColor = content.accentColor,
                        contentColor = DarkBackground,
                    ),
                ) {
                    Text(
                        text = stringResource(
                            if (isLast) R.string.onboarding_finish else R.string.onboarding_next,
                        ),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = FontWeight.Bold,
                        ),
                    )
                }

                Spacer(modifier = Modifier.height(8.dp))

                // Skip / Back row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (safeStep > 0) {
                        TextButton(onClick = { onStepChange(safeStep - 1) }) {
                            Text(
                                text = stringResource(R.string.onboarding_back),
                                color = Color.White.copy(alpha = 0.5f),
                            )
                        }
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                    if (!isLast) {
                        TextButton(onClick = onSkip) {
                            Text(
                                text = stringResource(R.string.onboarding_skip),
                                color = Color.White.copy(alpha = 0.5f),
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(8.dp))
            }
            }
        }
    }
}

@Composable
fun RadioWaveMainScreen(
    isColdLauncherStart: Boolean = false,
    shortcutTarget: String? = null,
    shortcutRequestNonce: Int = 0,
    onShortcutConsumed: () -> Unit = {},
    castManager: CastManager,
    appUpdates: AppUpdates,
    whatsNew: WhatsNew,
) {
    val navController = rememberNavController()
    val context = LocalContext.current
    val view = LocalView.current
    val homeViewModel: HomeViewModel = hiltViewModel()
    val crashReportViewModel: CrashReportViewModel = hiltViewModel()
    val playerState: PlayerState by homeViewModel.playerState.collectAsStateWithLifecycle()
    val favoriteStationIds by homeViewModel.favoriteStationIds.collectAsStateWithLifecycle()
    val isCasting by castManager.isCasting.collectAsStateWithLifecycle()
    val isRemotePlaying by castManager.isRemotePlaying.collectAsStateWithLifecycle()
    val appSettings by homeViewModel.appSettings.collectAsStateWithLifecycle()
    val showMiniPlayerMetadata = appSettings.showMiniplayerMetadata
    val keepScreenOnFullscreen = appSettings.keepScreenOnFullscreen
    val showQuickToasts = appSettings.showQuickToasts
    var showFullscreenPlayer by rememberSaveable { mutableStateOf(false) }
    // Source of truth lives in RadioPlayerManager (process-lifetime singleton), not here —
    // Activity-scoped rememberSaveable state is lost when the Activity is finished rather
    // than recreated (e.g. swiped away from Recents), which silently defeated the sleep
    // timer while the foreground playback service kept streaming. See setSleepTimer().
    val sleepTimerEndsAtElapsedMs by homeViewModel.sleepTimerEndsAtElapsedMs.collectAsStateWithLifecycle()
    val sleepTimerMode by homeViewModel.sleepTimerMode.collectAsStateWithLifecycle()
    // Local UI state — initialised from DataStore once, then driven by user
    // actions (Skip/Finish/RestartOnboarding). Re-keying on the flow value
    // would clobber the "Restart Onboarding" button: as soon as DataStore
    // emits another snapshot (still firstRunOnboardingDone=true) the
    // remember block would reset showOnboarding back to false.
    var showOnboarding by rememberSaveable {
        mutableStateOf(!appSettings.firstRunOnboardingDone)
    }
    var onboardingStep by rememberSaveable { mutableIntStateOf(0) }
    val effectivePlayerState = if (isCasting) {
        playerState.copy(
            isPlaying = isRemotePlaying,
            isBuffering = false,
            isLoading = false,
        )
    } else {
        playerState
    }
    val handlePlayPause = {
        if (castManager.isCastSessionActive()) {
            castManager.togglePlayback()
        } else {
            homeViewModel.togglePlayPause()
        }
    }

    // Pre-resolve toast strings at composable scope so the new
    // LocalContextGetResourceValueCall lint check (Compose 1.10+) is
    // satisfied — calling context.getString from inside a click callback
    // wouldn't re-resolve on Configuration changes, and lint now flags it.
    val shortcutPlayerUnavailableText = stringResource(R.string.shortcut_player_unavailable)
    val favoriteAddedText = stringResource(R.string.toast_favorite_added)
    val favoriteRemovedText = stringResource(R.string.toast_favorite_removed)
    val castLoadFailedText = stringResource(R.string.cast_load_failed)
    val sleepTrackEndUnavailableText = stringResource(R.string.sleep_timer_track_end_unavailable)

    // The receiver refused the stream; CastManager kept playback on the phone. Always
    // shown (not gated by showQuickToasts) — it explains why the TV stays silent.
    LaunchedEffect(castManager) {
        castManager.loadFailures.collect {
            Toast.makeText(context, castLoadFailedText, Toast.LENGTH_LONG).show()
        }
    }

    // "New version" hint on Home: looks when the app is opened, not before the introduction is done.
    val updateHint by appUpdates.hint.collectAsStateWithLifecycle(initialValue = null)
    val updateScope = rememberCoroutineScope()
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(showOnboarding, lifecycle) {
        if (showOnboarding) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            try {
                appUpdates.refresh()
                awaitCancellation()
            } finally {
                // Turning the device is not leaving the app.
                if (activity?.isChangingConfigurations != true) appUpdates.onAppLeft()
            }
        }
    }

    BackHandler(enabled = showFullscreenPlayer) {
        showFullscreenPlayer = false
    }

    DisposableEffect(showFullscreenPlayer, keepScreenOnFullscreen, view) {
        val shouldKeepOn = showFullscreenPlayer && keepScreenOnFullscreen
        if (shouldKeepOn) view.keepScreenOn = true
        onDispose {
            if (shouldKeepOn) view.keepScreenOn = false
        }
    }

    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = navBackStackEntry?.destination
    val isSettingsRoute = currentDestination
        ?.hierarchy
        ?.any { destination -> destination.route == BottomNavItem.Settings.route } == true
    // In the car mode the bottom bar and the mini player are hidden.
    val isCarRoute = currentDestination?.route == CAR_MODE_ROUTE
    // The podcasts tab shows its own mini player instead of the radio's.
    val isPodcastRoute = currentDestination
        ?.hierarchy
        ?.any { destination -> destination.route == PODCASTS_ROUTE } == true

    val screenStep = when {
        showFullscreenPlayer -> CrashStep.SCREEN_PLAYER
        isCarRoute -> CrashStep.SCREEN_CAR_MODE
        isPodcastRoute -> CrashStep.SCREEN_PODCASTS
        isSettingsRoute -> CrashStep.SCREEN_SETTINGS
        else -> when (currentDestination?.route?.substringBefore('?')) {
            BottomNavItem.Home.route -> CrashStep.SCREEN_HOME
            BottomNavItem.Browse.route -> CrashStep.SCREEN_BROWSE
            BottomNavItem.Favorites.route -> CrashStep.SCREEN_FAVORITES
            LISTENING_STATS_ROUTE -> CrashStep.SCREEN_STATISTICS
            else -> null
        }
    }
    LaunchedEffect(screenStep) { screenStep?.let(CrashRecorder::step) }

    val currentStation = playerState.currentStation
    val showPlayerBar = currentStation != null && !isSettingsRoute && !isPodcastRoute
    val isCurrentFavorite = currentStation?.uuid?.let { stationUuid ->
        stationUuid in favoriteStationIds
    } ?: false

    LaunchedEffect(showPlayerBar) {
        if (!showPlayerBar) {
            showFullscreenPlayer = false
        }
    }

    // Stopping playback is owned by RadioPlayerManager.setSleepTimer() now — it fires
    // reliably even if this Activity isn't alive to observe it. This effect just closes the
    // fullscreen sheet as a UI nicety when the Activity IS alive when the timer elapses; if
    // the app was relaunched after the timer already fired elsewhere, sleepTimerEndsAtElapsedMs
    // is already null by the time it's collected above, so this is a correct no-op.
    LaunchedEffect(sleepTimerEndsAtElapsedMs) {
        val endsAt = sleepTimerEndsAtElapsedMs ?: return@LaunchedEffect
        val delayMs = (endsAt - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
        kotlinx.coroutines.delay(delayMs)
        showFullscreenPlayer = false
    }

    val navigateToTopLevel: (String) -> Unit = { route ->
        // Close the statistics page first, otherwise the tab it was opened from would restore
        // it instead of its own start page.
        navController.popBackStack(LISTENING_STATS_ROUTE, inclusive = true)
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    val openListeningStats: () -> Unit = {
        navController.navigate(LISTENING_STATS_ROUTE) { launchSingleTop = true }
    }

    // "Reopen the last view" (asked for by car head-unit users): restore the tab and the
    // fullscreen player once per cold launcher start. Settings is never restored — users
    // would otherwise land there right after enabling the option.
    val restorableRoutes = remember {
        setOf(BottomNavItem.Home.route, BottomNavItem.Browse.route, BottomNavItem.Favorites.route)
    }
    var lastViewRestoreDone by rememberSaveable { mutableStateOf(!isColdLauncherStart) }
    var restorePlayerUntilElapsedMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) {
        if (lastViewRestoreDone) return@LaunchedEffect
        val lastView = if (showOnboarding) null else homeViewModel.lastViewToRestore()
        if (lastView != null) {
            if (lastView.route in restorableRoutes && lastView.route != BottomNavItem.Home.route) {
                navigateToTopLevel(lastView.route)
            }
            // The player needs a station; give auto-play a few seconds to provide one
            // instead of popping the player open much later on an unrelated tap.
            if (lastView.playerOpen) {
                restorePlayerUntilElapsedMs = SystemClock.elapsedRealtime() + 10_000L
            }
        }
        lastViewRestoreDone = true
    }
    LaunchedEffect(currentStation != null, restorePlayerUntilElapsedMs) {
        if (restorePlayerUntilElapsedMs == 0L || currentStation == null) return@LaunchedEffect
        if (SystemClock.elapsedRealtime() <= restorePlayerUntilElapsedMs) showFullscreenPlayer = true
        restorePlayerUntilElapsedMs = 0L
    }
    val restorableTopLevelRoute = currentDestination?.hierarchy
        ?.firstNotNullOfOrNull { destination ->
            destination.route?.substringBefore('?')?.takeIf { it in restorableRoutes }
        }
    LaunchedEffect(restorableTopLevelRoute, showFullscreenPlayer, lastViewRestoreDone, appSettings.restoreLastView) {
        // Not before the restore ran: the initial Home composition would overwrite the saved view.
        if (!lastViewRestoreDone || !appSettings.restoreLastView) return@LaunchedEffect
        val route = restorableTopLevelRoute ?: return@LaunchedEffect
        homeViewModel.rememberLastView(route, showFullscreenPlayer)
    }

    LaunchedEffect(shortcutRequestNonce, shortcutTarget, currentStation) {
        when (shortcutTarget) {
            ShortcutTarget.BROWSE -> {
                showFullscreenPlayer = false
                BrowseRequests.openKeyboard()
                navigateToTopLevel(BottomNavItem.Browse.route)
                onShortcutConsumed()
            }
            ShortcutTarget.FAVORITES -> {
                navigateToTopLevel(BottomNavItem.Favorites.route)
                onShortcutConsumed()
            }
            ShortcutTarget.SETTINGS -> {
                navigateToTopLevel(BottomNavItem.Settings.route)
                onShortcutConsumed()
            }
            // Missed-alarm notification: straight to "Background & alarm".
            ShortcutTarget.RELIABILITY -> {
                SettingsPageRequests.openReliability()
                navigateToTopLevel(BottomNavItem.Settings.route)
                onShortcutConsumed()
            }
            ShortcutTarget.PLAYER -> {
                if (currentStation != null) {
                    showFullscreenPlayer = true
                } else {
                    navigateToTopLevel(BottomNavItem.Home.route)
                    Toast.makeText(
                        context,
                        shortcutPlayerUnavailableText,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                onShortcutConsumed()
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = Color.Transparent,
        bottomBar = {
            if (!isCarRoute) {
                // Colours from the MaterialTheme so the light theme works too.
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surface,
                    tonalElevation = 0.dp,
                ) {
                    bottomNavItems.forEach { item ->
                        val title = stringResource(item.titleRes)
                        val selected = currentDestination
                            ?.hierarchy
                            ?.any { it.route?.substringBefore('?') == item.route } == true
                        NavigationBarItem(
                            selected = selected,
                            onClick = {
                                navigateToTopLevel(item.route)
                            },
                            icon = {
                                Icon(
                                    imageVector = if (selected) item.selectedIcon else item.unselectedIcon,
                                    contentDescription = title,
                                    modifier = Modifier.size(24.dp),
                                )
                            },
                            label = {
                                Text(
                                    text = title,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    fontSize = 10.sp,
                                )
                            },
                            colors = NavigationBarItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier.fillMaxSize(),
        ) {
            AmbientBackground(modifier = Modifier.fillMaxSize())

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                NavHost(
                    navController = navController,
                    startDestination = BottomNavItem.Home.route,
                    modifier = Modifier.fillMaxSize(),
                ) {
                    composable(BottomNavItem.Home.route) {
                        HomeScreen(
                            onStationClick = { station ->
                                homeViewModel.playStation(station)
                            },
                            onViewAllFavorites = {
                                navigateToTopLevel(BottomNavItem.Favorites.route)
                            },
                            onNavigateToBrowse = { category ->
                                if (category.isBlank()) {
                                    BrowseRequests.openKeyboard()
                                } else {
                                    BrowseRequests.openGenre(category)
                                }
                                navigateToTopLevel(BottomNavItem.Browse.route)
                            },
                            // Cast-aware player state and play/pause for the
                            // "continue listening" card.
                            playerState = effectivePlayerState,
                            onTogglePlayPause = handlePlayPause,
                            onOpenListeningStats = openListeningStats,
                            onOpenPodcasts = { navigateToTopLevel(BottomNavItem.Podcasts.route) },
                            onOpenPodcast = { podcastId ->
                                navigateToTopLevel(BottomNavItem.Podcasts.route)
                                navController.openPodcast(podcastId)
                            },
                            onOpenUpcoming = { kind ->
                                when (kind) {
                                    HomeUpcoming.Kind.ALARM -> SettingsPageRequests.openAlarm()
                                    HomeUpcoming.Kind.REMINDER -> SettingsPageRequests.openReminders()
                                }
                                navigateToTopLevel(BottomNavItem.Settings.route)
                            },
                            updateHint = updateHint,
                            onUpdate = { activity?.let { updateScope.launch { appUpdates.start(it) } } },
                            onDismissUpdate = { update -> updateScope.launch { appUpdates.dismiss(update) } },
                            viewModel = homeViewModel,
                        )
                    }
                    browseDestinations()
                    composable(BottomNavItem.Favorites.route) {
                        FavoritesScreen()
                    }
                    composable(BottomNavItem.Settings.route) {
                        SettingsScreen(
                            onRestartOnboarding = {
                                // Also flip the DataStore flag back to false so the
                                // dialog comes back if the user kills the app before
                                // finishing the restarted onboarding.
                                homeViewModel.setFirstRunOnboardingDone(done = false)
                                onboardingStep = 0
                                showOnboarding = true
                            },
                            // Entry into the in-app car mode.
                            onOpenCarMode = { navController.navigate(CAR_MODE_ROUTE) },
                            onOpenListeningStats = openListeningStats,
                            onReportProblem = { crashReportViewModel.openProblem() },
                        )
                    }
                    composable(LISTENING_STATS_ROUTE) {
                        ListeningStatsScreen(onBack = { navController.popBackStack() })
                    }
                    podcastsGraph(navController)
                    composable(CAR_MODE_ROUTE) {
                        AlwaysDarkTheme {
                            CarModeScreen(
                                homeViewModel = homeViewModel,
                                playerState = effectivePlayerState,
                                onPlayPauseClick = handlePlayPause,
                                onStationClick = { station -> homeViewModel.playStation(station) },
                                onClose = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }

            if (showPlayerBar && !isCarRoute) {
                // Landscape is where head units live: a taller bar with a much larger
                // play/pause target that is easy to hit while driving.
                val largeMiniPlayer = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
                FloatingPlayerBar(
                    playerState = effectivePlayerState,
                    isFavorite = isCurrentFavorite,
                    showMetadata = showMiniPlayerMetadata,
                    isCasting = isCasting,
                    large = largeMiniPlayer,
                    onFavoriteClick = {
                        currentStation.let { station ->
                            val willBeFavorite = !isCurrentFavorite
                            homeViewModel.toggleFavorite(station)
                            if (showQuickToasts) {
                                val message = if (willBeFavorite) favoriteAddedText else favoriteRemovedText
                                Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    onPlayPauseClick = handlePlayPause,
                    onBarClick = { showFullscreenPlayer = true },
                    onDismissed = {
                        showFullscreenPlayer = false
                        if (isCasting) {
                            castManager.stopCasting()
                        } else {
                            homeViewModel.stopPlayback()
                        }
                    },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(
                            start = 16.dp,
                            end = 16.dp,
                            bottom = innerPadding.calculateBottomPadding() + 12.dp,
                        )
                        .fillMaxWidth()
                        .height(if (largeMiniPlayer) 92.dp else 72.dp)
                        .clip(RoundedCornerShape(32.dp)),
                )
            }

            if (showPlayerBar && showFullscreenPlayer) {
                Dialog(
                    onDismissRequest = { showFullscreenPlayer = false },
                    properties = DialogProperties(
                        dismissOnBackPress = true,
                        dismissOnClickOutside = false,
                        usePlatformDefaultWidth = false,
                        decorFitsSystemWindows = false,
                    ),
                ) {
                    AlwaysDarkTheme {
                        PlayerScreen(
                            playerState = effectivePlayerState,
                            isFavorite = isCurrentFavorite,
                            isCasting = isCasting,
                            onFavoriteClick = {
                                currentStation.let { station ->
                                    val willBeFavorite = !isCurrentFavorite
                                    homeViewModel.toggleFavorite(station)
                                    if (showQuickToasts) {
                                        val message = if (willBeFavorite) favoriteAddedText else favoriteRemovedText
                                        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
                                    }
                                }
                            },
                            onPlayPauseClick = handlePlayPause,
                            onPreviousStationClick = { homeViewModel.playPreviousStation() },
                            onVolumeToggle = { homeViewModel.toggleMute() },
                            onRandomStationClick = { homeViewModel.playRandomStation() },
                            onSimilarStationClick = { station -> homeViewModel.playStation(station) },
                            favoriteStationIds = favoriteStationIds,
                            onSimilarFavoriteClick = { station -> homeViewModel.toggleFavorite(station) },
                            onPreviousFavoriteClick = if (isCurrentFavorite && favoriteStationIds.size > 1) {
                                { homeViewModel.playAdjacentFavorite(-1) }
                            } else {
                                null
                            },
                            // Hidden when the only favorite is already playing — nothing to skip to.
                            onNextFavoriteClick = if (favoriteStationIds.size > (if (isCurrentFavorite) 1 else 0)) {
                                { homeViewModel.playAdjacentFavorite(+1) }
                            } else {
                                null
                            },
                            onSleepTimerClick = { minutes ->
                                homeViewModel.setSleepTimer(minutes)
                            },
                            onSleepTimerExtend = { homeViewModel.extendSleepTimer(15) },
                            sleepTimerEndsAtElapsedMs = sleepTimerEndsAtElapsedMs,
                            sleepTimerMode = sleepTimerMode,
                            onSleepTimerUntilTrackEnd = {
                                if (!homeViewModel.setSleepTimerUntilTrackEnd()) {
                                    Toast.makeText(context, sleepTrackEndUnavailableText, Toast.LENGTH_LONG).show()
                                }
                            },
                            onDismiss = { showFullscreenPlayer = false },
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }

            if (showOnboarding) {
                var onboardingMirrorOptIn by remember { mutableStateOf(false) }
                AlwaysDarkTheme {
                    OnboardingDialog(
                        step = onboardingStep,
                        onStepChange = { onboardingStep = it },
                        onSkip = {
                            homeViewModel.setFirstRunOnboardingDone()
                            showOnboarding = false
                            onboardingStep = 0
                        },
                        onFinish = {
                            if (onboardingMirrorOptIn) {
                                homeViewModel.enableStationMirror()
                            }
                            homeViewModel.setFirstRunOnboardingDone()
                            showOnboarding = false
                            onboardingStep = 0
                        },
                        mirrorOptIn = onboardingMirrorOptIn,
                        onMirrorOptInChange = { onboardingMirrorOptIn = it },
                    )
                }
            }
        }
    }

    CrashReportPrompt(canShow = !showOnboarding && !isCarRoute && crashReportViewModel.problem == null, crashReportViewModel)
    ProblemReportPrompt(crashReportViewModel)
    WhatsNewHost(
        whatsNew = whatsNew,
        allowed = !showOnboarding && !showFullscreenPlayer && shortcutTarget == null && lastViewRestoreDone &&
            (restorableTopLevelRoute == BottomNavItem.Home.route || restorableTopLevelRoute == BottomNavItem.Favorites.route),
    )

    // Request notification permission only after onboarding is done — otherwise the
    // system dialog overlaps the welcome flow, which is jarring.
    if (!showOnboarding) {
        EnsureNotificationPermission()
    }
}

@Composable
private fun EnsureNotificationPermission() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return

    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}



private object ShortcutTarget {
    const val BROWSE = "browse"
    const val FAVORITES = "favorites"
    const val PLAYER = "player"
    const val SETTINGS = "settings"
    const val RELIABILITY = "reliability"
}

/** Android repeats the intent the task began with, however long ago that was. */
internal val Intent?.isFromRecents: Boolean
    get() = this != null && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

private val Intent?.shortcutTarget: String?
    get() = this
        ?.let { intent ->
            when (intent.action) {
                ACTION_OPEN_SEARCH -> ShortcutTarget.BROWSE
                ACTION_OPEN_FAVORITES -> ShortcutTarget.FAVORITES
                ACTION_OPEN_PLAYER -> ShortcutTarget.PLAYER
                ACTION_OPEN_SETTINGS -> ShortcutTarget.SETTINGS
                MissedAlarms.ACTION_OPEN_RELIABILITY -> ShortcutTarget.RELIABILITY
                else -> null
            }
        }

const val ACTION_OPEN_SEARCH = "de.darksoon.radiowave.action.OPEN_SEARCH"
const val ACTION_OPEN_FAVORITES = "de.darksoon.radiowave.action.OPEN_FAVORITES"
const val ACTION_OPEN_PLAYER = "de.darksoon.radiowave.action.OPEN_PLAYER"
const val ACTION_OPEN_SETTINGS = "de.darksoon.radiowave.action.OPEN_SETTINGS"

