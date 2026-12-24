// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import de.darksoon.radiowave.core.data.repository.ListeningStatsRepository
import de.darksoon.radiowave.core.data.repository.RecentRepository
import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.model.ListeningPeriod
import de.darksoon.radiowave.core.player.AlarmScheduler
import de.darksoon.radiowave.core.player.reminder.ProgramReminders
import de.darksoon.radiowave.core.player.reminder.ReminderNotices
import de.darksoon.radiowave.core.podcast.data.PodcastRepository
import de.darksoon.radiowave.core.podcast.model.EpisodeTeaser
import de.darksoon.radiowave.core.podcast.playback.PodcastPlayer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import java.time.ZonedDateTime
import javax.inject.Inject

/** The personal sections of Home, see [HomeOverview]. Reads only what is stored on the device. */
@HiltViewModel
class HomeOverviewViewModel @Inject constructor(
    @param:ApplicationContext private val context: Context,
    recentRepository: RecentRepository,
    settingsRepository: SettingsRepository,
    programReminders: ProgramReminders,
    podcastRepository: PodcastRepository,
    listeningStatsRepository: ListeningStatsRepository,
    private val podcastPlayer: PodcastPlayer,
) : ViewModel() {

    private val frequent = flow {
        emitAll(recentRepository.getFrequentStations(sinceMs = daysAgo(FREQUENT_DAYS), limit = FREQUENT_LIMIT * 2))
    }.map { it.withoutVariants(FREQUENT_LIMIT) }.withStablePlaces()

    private val upcoming = upcomingFlow(
        settings = settingsRepository.data,
        reminders = programReminders.reminders,
        now = ZonedDateTime::now,
        isBlocked = { kind ->
            when (kind) {
                HomeUpcoming.Kind.ALARM -> !AlarmScheduler.canScheduleExact(context)
                HomeUpcoming.Kind.REMINDER -> !ReminderNotices.canShow(context)
            }
        },
    )

    private val episodes = flow {
        emitAll(
            combine(
                podcastRepository.observeStartedEpisodes(sinceMs = daysAgo(STARTED_DAYS), limit = MAX_STARTED),
                podcastRepository.observeNewEpisodes(sinceMs = daysAgo(NEW_DAYS), limit = MAX_EPISODES),
            ) { started, new -> (started + new).distinctBy(EpisodeTeaser::id).take(MAX_EPISODES) },
        )
    }

    private val podcast = podcastPlayer.state
        .map { HomePodcastPlayback(it.episode?.id, it.isPlaying || it.isBuffering, it.error) }
        .distinctUntilChanged()

    // Off by default: then the statistics are not even read.
    private val week = listeningStatsRepository.enabled.flatMapLatest { enabled ->
        if (!enabled) return@flatMapLatest flowOf<HomeWeek?>(null)
        listeningStatsRepository.observe(ListeningPeriod.WEEK)
            .map { stats -> HomeWeek(stats.totalMs, stats.weekdayMs).takeIf { it.totalMs > 0L } }
    }

    val overview: StateFlow<HomeOverview> = combine(
        frequent.orWhenBroken(emptyList()),
        upcoming.orWhenBroken(null),
        episodes.orWhenBroken(emptyList()),
        podcast,
        week.orWhenBroken(null),
    ) { frequent, upcoming, episodes, podcast, week ->
        HomeOverview(isReady = true, frequent, upcoming, episodes, podcast, week)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), HomeOverview())

    /** Plays [episodeId] from where it was left, or pauses it when it is the one playing. */
    fun toggleEpisode(episodeId: Long) {
        if (podcastPlayer.state.value.episode?.id == episodeId) {
            podcastPlayer.togglePlayPause()
        } else {
            podcastPlayer.play(episodeId)
        }
    }

    private fun daysAgo(days: Long): Long = System.currentTimeMillis() - days * DAY_MS

    /** One unreadable source costs its own section, not the whole page. */
    private fun <T> Flow<T>.orWhenBroken(fallback: T): Flow<T> = catch { error ->
        Log.w("RadioWave", "A section of Home could not be read (${error.javaClass.simpleName})")
        emit(fallback)
    }

    private companion object {
        const val DAY_MS = 24 * 60 * 60_000L

        /** A station not heard for this long is no favourite habit any more. */
        const val FREQUENT_DAYS = 60L
        const val FREQUENT_LIMIT = 8
        const val STARTED_DAYS = 30L
        const val NEW_DAYS = 14L
        const val MAX_STARTED = 2
        const val MAX_EPISODES = 4
    }
}
