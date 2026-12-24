// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.duplicateKeyOrUuid
import de.darksoon.radiowave.core.podcast.model.EpisodeTeaser
import de.darksoon.radiowave.core.podcast.playback.PodcastPlaybackError
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.transformLatest
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZonedDateTime

/** The personal part of Home. Everything in it is stored on the device; nothing is downloaded. */
data class HomeOverview(
    /** False until everything was read once, so sections don't pop in one after the other. */
    val isReady: Boolean = false,
    val frequentStations: List<Station> = emptyList(),
    val upcoming: HomeUpcoming? = null,
    /** Started episodes first, then the new ones. */
    val episodes: List<EpisodeTeaser> = emptyList(),
    val podcast: HomePodcastPlayback = HomePodcastPlayback(),
    val week: HomeWeek? = null,
)

/** What the podcast player does, without the position that changes every second. */
data class HomePodcastPlayback(
    val episodeId: Long? = null,
    /** Playing or loading: a tap pauses. */
    val isActive: Boolean = false,
    val error: PodcastPlaybackError? = null,
)

/** Listening time of the current calendar week. */
data class HomeWeek(val totalMs: Long, val weekdayMs: Map<DayOfWeek, Long>)

/** The next radio alarm or programme reminder. */
data class HomeUpcoming(
    val kind: Kind,
    val atMs: Long,
    val day: Day,
    /** Programme and station of a reminder; null for the alarm. */
    val title: String? = null,
    val stationName: String? = null,
    /** Something in the system settings is in the way. */
    val isBlocked: Boolean = false,
) {
    enum class Kind { ALARM, REMINDER }
    enum class Day { TODAY, TOMORROW, LATER }
}

/** The earlier of the radio alarm and the next reminder, or null when neither is set. */
internal fun nextUpcoming(
    settings: AppSettingsState,
    reminders: List<ProgramReminder>,
    now: ZonedDateTime,
): HomeUpcoming? {
    val nowMs = now.toInstant().toEpochMilli()
    val alarm = if (settings.alarmEnabled) {
        val at = AlarmSchedule.nextTrigger(now, settings.alarmHour, settings.alarmMinute, settings.alarmDays)
        HomeUpcoming(HomeUpcoming.Kind.ALARM, at.toInstant().toEpochMilli(), dayOf(at, now))
    } else {
        null
    }
    val reminder = reminders
        .filter { it.enabled && (it.plannedAtMs ?: 0L) > nowMs }
        .minByOrNull { it.plannedAtMs ?: Long.MAX_VALUE }
        ?.let {
            val atMs = it.plannedAtMs ?: return@let null
            HomeUpcoming(
                kind = HomeUpcoming.Kind.REMINDER,
                atMs = atMs,
                day = dayOf(Instant.ofEpochMilli(atMs).atZone(now.zone), now),
                title = it.title.ifBlank { it.stationName },
                stationName = it.stationName.takeIf { _ -> it.title.isNotBlank() },
            )
        }
    return listOfNotNull(alarm, reminder).minByOrNull { it.atMs }
}

private fun dayOf(at: ZonedDateTime, now: ZonedDateTime): HomeUpcoming.Day = when (at.toLocalDate()) {
    now.toLocalDate() -> HomeUpcoming.Day.TODAY
    now.toLocalDate().plusDays(1) -> HomeUpcoming.Day.TOMORROW
    else -> HomeUpcoming.Day.LATER
}

/** [nextUpcoming], looked at again when its moment has passed and at midnight ("tomorrow" → "today"). */
internal fun upcomingFlow(
    settings: Flow<AppSettingsState>,
    reminders: Flow<List<ProgramReminder>>,
    now: () -> ZonedDateTime,
    isBlocked: (HomeUpcoming.Kind) -> Boolean,
): Flow<HomeUpcoming?> =
    combine(settings, reminders) { state, list -> state to list }.transformLatest { (state, list) ->
        while (true) {
            val time = now()
            val next = nextUpcoming(state, list, time)
            emit(next?.let { it.copy(isBlocked = isBlocked(it.kind)) })
            if (next == null) break
            val midnight = time.toLocalDate().plusDays(1).atStartOfDay(time.zone).toInstant().toEpochMilli()
            delay((minOf(next.atMs, midnight) - time.toInstant().toEpochMilli()).coerceAtLeast(0L) + 1_000L)
        }
    }.distinctUntilChanged()

/**
 * Keeps the tiles where they are while Home is open: starting a station counts as a play, and
 * the tile must not move away under the finger. Stations that drop out make room for new ones.
 */
internal fun Flow<List<Station>>.withStablePlaces(): Flow<List<Station>> = flow {
    var shown = emptyList<Station>()
    collect { ranked ->
        shown = keepPlaces(shown, ranked)
        emit(shown)
    }
}

internal fun keepPlaces(shown: List<Station>, ranked: List<Station>): List<Station> {
    val byId = ranked.associateBy { it.uuid }
    val newcomers = ranked.filterNot { station -> shown.any { it.uuid == station.uuid } }.iterator()
    val kept = shown.mapNotNull { byId[it.uuid] ?: if (newcomers.hasNext()) newcomers.next() else null }
    return kept + newcomers.asSequence()
}

/** One entry per station; other streams of the same station are left out. */
internal fun List<Station>.withoutVariants(limit: Int): List<Station> =
    distinctBy { it.duplicateKeyOrUuid() }.take(limit)
