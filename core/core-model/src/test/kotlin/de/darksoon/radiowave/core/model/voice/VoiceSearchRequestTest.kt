// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.voice

import de.darksoon.radiowave.core.model.voice.VoiceSearchRequest.Focus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceSearchRequestTest {

    private fun parse(query: String?, vararg extras: Pair<String, String>): VoiceSearchRequest {
        val map = extras.toMap()
        return VoiceSearchRequest.parse(query) { map[it] }
    }

    @Test
    fun `command words and the app name are stripped`() {
        assertEquals("SWR3", parse("Spiele SWR3 auf RadioWave").query)
        assertEquals("1LIVE", parse("play 1LIVE on RadioWave").query)
        assertEquals("Bayern 3", parse("Höre Bayern 3").query)
        assertEquals("Antenne Bayern", parse("den Sender Antenne Bayern").query)
        assertEquals("SWR3", parse("\u201ESWR3\u201C").query)
        assertEquals("Radio Hamburg", parse("Spiele Radio Hamburg mit Radio Wave").query)
        assertEquals("Deutschlandfunk", parse("  Deutschlandfunk  ").query)
    }

    @Test
    fun `an empty or generic request means the last station`() {
        assertTrue(parse("").wantsLastStation)
        assertTrue(parse(null).wantsLastStation)
        assertTrue(parse("Radio").wantsLastStation)
        assertTrue(parse("Spiele Radio auf RadioWave").wantsLastStation)
        assertTrue(parse("RadioWave").wantsLastStation)
        assertTrue(parse("Musik").wantsLastStation)
        assertFalse(parse("Radio Bob").wantsLastStation)
    }

    @Test
    fun `focus any plays the last station even with a query`() {
        val request = parse("music", VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_ANY)
        assertEquals(Focus.ANY, request.focus)
        assertTrue(request.wantsLastStation)
    }

    @Test
    fun `genre focus uses the genre extra, else the query`() {
        val withExtra = parse(
            "Jazz",
            VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_GENRE,
            VoiceSearchRequest.EXTRA_GENRE to "Smooth Jazz",
        )
        assertEquals(Focus.GENRE, withExtra.focus)
        assertEquals("Smooth Jazz", withExtra.genreText)
        assertFalse(withExtra.wantsLastStation)

        val queryOnly = parse("Rock", VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_GENRE)
        assertEquals("Rock", queryOnly.genreText)

        val nothing = parse("", VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_GENRE)
        assertTrue(nothing.wantsLastStation)
    }

    @Test
    fun `artist focus searches the artist when the query is empty`() {
        val request = parse(
            "",
            VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_ARTIST,
            VoiceSearchRequest.EXTRA_ARTIST to "Queen",
        )
        assertEquals(Focus.ARTIST, request.focus)
        assertEquals("Queen", request.searchText)
        assertFalse(request.wantsLastStation)
    }

    @Test
    fun `focus values are mapped`() {
        assertEquals(Focus.UNSTRUCTURED, parse("x").focus)
        assertEquals(Focus.STATION, parse("x", VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_RADIO).focus)
        assertEquals(Focus.OTHER_MEDIA, parse("x", VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_AUDIO).focus)
        assertEquals(Focus.OTHER_MEDIA, parse("x", VoiceSearchRequest.EXTRA_FOCUS to VoiceSearchRequest.FOCUS_PLAYLIST).focus)
        assertEquals(Focus.UNSTRUCTURED, parse("x", VoiceSearchRequest.EXTRA_FOCUS to "vnd.android.cursor.item/unknown").focus)
    }

    @Test
    fun `query extra is used when no query argument is given`() {
        assertEquals("SWR3", parse(null, VoiceSearchRequest.EXTRA_QUERY to "SWR3").query)
    }
}
