// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.feature.home

import de.darksoon.radiowave.core.data.repository.AppSettingsState
import de.darksoon.radiowave.core.model.AlarmSchedule
import de.darksoon.radiowave.core.model.ProgramReminder
import de.darksoon.radiowave.core.model.ProgramReminderPlanner
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Duration
import java.time.ZoneId
import java.time.ZonedDateTime

class HomeOverviewTest {

    // Thursday
    private val now = ZonedDateTime.of(2026, 12, 24, 18, 0, 0, 0, ZoneId.of("Europe/Berlin"))
    private val noAlarm = AppSettingsState()
    private val alarmAtSeven = AppSettingsState(
        alarmEnabled = true,
        alarmHour = 7,
        alarmMinute = 0,
        alarmDays = AlarmSchedule.DAYS_ALL,
    )

    private fun reminder(id: String, hour: Int, title: String = "", days: Int = AlarmSchedule.DAYS_NONE) =
        ProgramReminderPlanner.arm(
            ProgramReminder(
                id = id,
                title = title,
                hour = hour,
                minute = 0,
                days = days,
                stationUuid = "s",
                stationName = "Radio One",
                streamUrl = "https://example.test/s",
            ),
            now,
        )

    private fun station(id: String) = Station(uuid = id, name = id, streamUrl = "https://example.test/$id")
    private fun stations(vararg ids: String) = ids.map(::station)
    private fun List<Station>.ids() = map { it.uuid }

    @Test fun `nothing is set, nothing comes next`() {
        assertNull(nextUpcoming(noAlarm, emptyList(), now))
        assertNull(nextUpcoming(noAlarm, listOf(ProgramReminderPlanner.disarm(reminder("a", 20))), now))
    }

    @Test fun `the earlier of alarm and reminder wins`() {
        val evening = nextUpcoming(alarmAtSeven, listOf(reminder("late", 22), reminder("early", 20, "Club night")), now)!!
        assertEquals(HomeUpcoming.Kind.REMINDER, evening.kind)
        assertEquals(HomeUpcoming.Day.TODAY, evening.day)
        assertEquals("Club night", evening.title)
        assertEquals("Radio One", evening.stationName)

        val morning = nextUpcoming(alarmAtSeven, listOf(reminder("noon", 12)), now)!!
        assertEquals(HomeUpcoming.Kind.ALARM, morning.kind)
        assertEquals(HomeUpcoming.Day.TOMORROW, morning.day)
        assertNull(morning.title)
    }

    @Test fun `a reminder without a name shows its station once`() {
        val next = nextUpcoming(noAlarm, listOf(reminder("a", 20)), now)!!
        assertEquals("Radio One", next.title)
        assertNull(next.stationName)
    }

    @Test fun `a moment that has passed is not announced`() {
        assertNull(nextUpcoming(noAlarm, listOf(reminder("a", 20)), now.plusHours(3)))
    }

    @Test fun `later than tomorrow has its own form`() {
        val monday = AlarmSchedule.dayBit(java.time.DayOfWeek.MONDAY)
        assertEquals(HomeUpcoming.Day.LATER, nextUpcoming(noAlarm, listOf(reminder("a", 20, days = monday)), now)!!.day)
    }

    @Test fun `tomorrow becomes today at midnight and goes when it is over`() = runTest {
        val once = listOf(reminder("noon", 12))
        val seen = upcomingFlow(
            settings = flowOf(noAlarm),
            reminders = flowOf(once),
            now = { now.plus(Duration.ofMillis(currentTime)) },
            isBlocked = { false },
        ).toList()
        assertEquals(listOf(HomeUpcoming.Day.TOMORROW, HomeUpcoming.Day.TODAY, null), seen.map { it?.day })
    }

    @Test fun `a blocked alarm says so`() = runTest {
        val job = launch {
            upcomingFlow(flowOf(alarmAtSeven), flowOf(emptyList()), { now }, { it == HomeUpcoming.Kind.ALARM })
                .collect {
                    assertEquals(true, it?.isBlocked)
                    throw kotlinx.coroutines.CancellationException("seen")
                }
        }
        job.join()
    }

    @Test fun `tiles keep their place when the ranking changes`() {
        assertEquals(listOf("a", "b", "c"), keepPlaces(stations("a", "b", "c"), stations("c", "a", "b")).ids())
        assertEquals("a new station takes the free place", listOf("a", "d", "c"), keepPlaces(stations("a", "b", "c"), stations("d", "c", "a")).ids())
        assertEquals(listOf("a", "c", "d"), keepPlaces(stations("a", "b"), stations("c", "d", "a")).ids().sorted())
        assertEquals("history cleared", emptyList<String>(), keepPlaces(stations("a", "b"), emptyList()).ids())
    }

    @Test fun `the first ranking is used as it is`() = runTest {
        val seen = flowOf(stations("b", "a"), stations("a", "b"), stations("a", "b", "c")).withStablePlaces().toList()
        assertEquals(listOf(listOf("b", "a"), listOf("b", "a"), listOf("b", "a", "c")), seen.map { it.ids() })
    }

    @Test fun `streams of one station are one entry`() {
        val variants = listOf(64, 128).map {
            Station(uuid = "x$it", name = "X", streamUrl = "https://x.test/$it", homepageUrl = "https://x.test")
        }
        assertEquals(listOf("x64", "a"), (variants + station("a")).withoutVariants(5).ids())
    }
}
