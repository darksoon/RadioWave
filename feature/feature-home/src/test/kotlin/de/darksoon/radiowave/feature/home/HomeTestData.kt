// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import de.darksoon.radiowave.core.data.update.AvailableUpdate
import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.podcast.model.EpisodeTeaser
import java.time.DayOfWeek
import java.time.ZoneId
import java.time.ZonedDateTime

/** Made-up content for the tests and pictures of Home. No addresses that could be loaded. */
internal object HomeTestData {
    private const val MINUTE = 60_000L

    fun station(id: String, name: String, country: String = "DE") = Station(
        uuid = id,
        name = name,
        streamUrl = "https://$id.example/stream",
        countryCode = country,
        codec = "MP3",
        bitrate = 192,
    )

    val groove = station("groove", "Groove Garten")
    val stations = listOf(
        groove,
        station("techno", "Techno Turm"),
        station("nacht", "Nachtstrom Radio", "AT"),
        station("jazz", "Jazzkeller am Fluss", "CH"),
        station("welle", "Welle Nord"),
        station("klassik", "Klassikzimmer"),
        station("rock", "Rockfabrik"),
        station("chill", "Chillout Terrasse", "US"),
    )

    val episodes = listOf(
        EpisodeTeaser(1, 1, "Wie Musik ins Radio kommt", "Hinter dem Regler", null, 0L, 48 * MINUTE, 25 * MINUTE),
        EpisodeTeaser(2, 2, "Folge 42: Die lange Nacht der Synthesizer", "Klangforscher", null, 0L, 72 * MINUTE, 0L),
        EpisodeTeaser(3, 3, "Winterpause", "Stadtgespräch", null, 0L, 31 * MINUTE, 0L),
    )

    val eveningReminder = HomeUpcoming(
        kind = HomeUpcoming.Kind.REMINDER,
        atMs = ZonedDateTime.of(2026, 12, 24, 20, 0, 0, 0, ZoneId.systemDefault()).toInstant().toEpochMilli(),
        day = HomeUpcoming.Day.TODAY,
        title = "Clubnacht",
        stationName = "Techno Turm",
    )

    val week = HomeWeek(
        totalMs = 380 * MINUTE,
        weekdayMs = DayOfWeek.entries.zip(listOf(30L, 60L, 75L, 40L, 90L, 85L, 0L)).associate { (day, min) -> day to min * MINUTE },
    )

    val firstUse = HomeContentState(
        ui = HomeUiState(topStations = stations, isLocalReady = true),
        overview = HomeOverview(isReady = true),
        genre = HomeGenreState(stations = stations.takeLast(5), isLoading = false),
    )

    val regular = firstUse.copy(
        ui = HomeUiState(
            recentStations = stations.take(6),
            favoriteStations = stations.drop(1),
            topStations = stations,
            isLocalReady = true,
        ),
        overview = HomeOverview(
            isReady = true,
            frequentStations = stations,
            upcoming = eveningReminder,
            episodes = episodes,
            week = week,
        ),
    )

    val update = AvailableUpdate(id = "1.1.0")
}
