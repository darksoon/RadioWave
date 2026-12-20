package de.darksoon.radiowave.auto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionPlayerSwitchTest {

    /** Mimics PodcastPlayer: detaching a player that still plays moves it to its own service. */
    private class FakePodcast(private val log: MutableList<String>) : HostablePodcastPlayer<String> {
        var playWhenReady = true
        var attached = false
        var ownServiceStarted = false
        var released = false

        override fun player() = "podcast"
        override fun attach() { attached = true; log += "attach" }
        override fun detach() {
            attached = false
            log += "detach"
            if (playWhenReady) ownServiceStarted = true else released = true
        }
        override fun pause() { playWhenReady = false; log += "pause" }
        override fun saveProgress() { log += "save" }
    }

    private val log = mutableListOf<String>()
    private val podcast = FakePodcast(log)
    private var sessionPlayer = "radio"
    private val switch = SessionPlayerSwitch(
        podcast = podcast,
        radioPlayer = { "radio" },
        setSessionPlayer = { sessionPlayer = it; log += "session=$it" },
        onSwitched = { log += "buttons" },
    )

    @Test fun `podcast in - attach before the session gets the player`() {
        assertTrue(switch.presentPodcast())
        assertEquals("podcast", sessionPlayer)
        assertTrue(podcast.attached)
        assertEquals(listOf("attach", "session=podcast", "buttons"), log)
        assertFalse("already shown", switch.presentPodcast())
    }

    @Test fun `radio back while the episode plays - paused first, no second notification`() {
        switch.presentPodcast()
        log.clear()

        assertTrue(switch.presentRadio())

        assertEquals("radio", sessionPlayer)
        assertFalse(switch.podcastPresented)
        assertEquals(listOf("pause", "save", "session=radio", "detach", "buttons"), log)
        assertFalse("the podcast service must not take the playing player back", podcast.ownServiceStarted)
        assertTrue("the idle player is freed", podcast.released)
        assertFalse("radio shown already", switch.presentRadio())
    }

    @Test fun `release on service end pauses before detaching and leaves the session alone`() {
        switch.presentPodcast()
        log.clear()

        switch.release()

        assertEquals(listOf("pause", "save", "detach"), log)
        assertFalse(podcast.ownServiceStarted)
        assertEquals("podcast", sessionPlayer)
        assertFalse(switch.podcastPresented)
    }

    @Test fun `nothing happens while the radio is shown`() {
        switch.release()
        switch.presentRadio()
        assertTrue(log.isEmpty())
    }

    @Test fun `start gate lets one of two cold-start paths through`() {
        var now = 1_000L
        val gate = StartGate(clock = { now }, windowMs = 10_000)
        assertTrue(gate.tryEnter())
        now += 50
        assertFalse(gate.tryEnter())
        now += 10_000
        assertTrue("a later key press starts again", gate.tryEnter())
    }
}
