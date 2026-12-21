// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player

import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.icy.IcyInfo
import androidx.media3.extractor.metadata.id3.PrivFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import androidx.media3.extractor.metadata.vorbis.VorbisComment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Synthetic metadata as Media3 hands it over for ICY, HLS ID3 and Ogg/Opus streams. */
@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamTitleExtractorTest {

    private fun text(id: String, value: String, description: String? = null) =
        TextInformationFrame(id, description, listOf(value))

    @Test fun `icy title is passed through unchanged`() {
        val metadata = Metadata(IcyInfo(ByteArray(0), "Band - Song", null))
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `explicitly empty icy title becomes an empty candidate`() {
        assertEquals("", StreamTitleExtractor.fromMetadata(Metadata(IcyInfo(ByteArray(0), "", null))))
    }

    @Test fun `id3 TIT2 and TPE1 from HLS become artist - title`() {
        val metadata = Metadata(
            PrivFrame("com.apple.streaming.transportStreamTimestamp", ByteArray(8)),
            text("TIT2", "Song"),
            text("TPE1", "Band"),
        )
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `id3v2_2 ids are understood`() {
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(Metadata(text("TT2", "Song"), text("TP1", "Band"))))
    }

    @Test fun `title without artist is used as it is`() {
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(Metadata(text("TIT2", "Band - Song"))))
    }

    @Test fun `artist already in the title is not repeated`() {
        val metadata = Metadata(text("TIT2", "Band - Song"), text("TPE1", "Band"))
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `artist alone is no song`() {
        assertNull(StreamTitleExtractor.fromMetadata(Metadata(text("TPE1", "Band"))))
    }

    @Test fun `key value packed title is unpacked`() {
        val metadata = Metadata(text("TIT2", "title=\"Song\",artist=\"Band\",url=\"https://x\""))
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `TXXX StreamTitle is used`() {
        val metadata = Metadata(text("TXXX", "Band - Song", description = "StreamTitle"))
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `apple timestamp PRIV alone gives no title`() {
        val metadata = Metadata(PrivFrame("com.apple.streaming.transportStreamTimestamp", ByteArray(8)))
        assertNull(StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `PRIV frame with raw StreamTitle text is read`() {
        val metadata = Metadata(PrivFrame("radio", "StreamTitle='Band - Song';".toByteArray()))
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `vorbis comments of ogg and opus streams`() {
        val metadata = Metadata(
            VorbisComment("ENCODER", "libopus"),
            VorbisComment("title", "Song"),
            VorbisComment("ARTIST", "Band"),
        )
        assertEquals("Band - Song", StreamTitleExtractor.fromMetadata(metadata))
    }

    @Test fun `metadata without any title gives null`() {
        assertNull(StreamTitleExtractor.fromMetadata(Metadata(VorbisComment("ENCODER", "libvorbis"))))
        assertNull(StreamTitleExtractor.fromMetadata(Metadata()))
    }

    @Test fun `hls extinf titles`() {
        assertEquals("Band - Song", StreamTitleExtractor.fromHlsSegmentTitle("Band - Song"))
        assertEquals("Band - Song", StreamTitleExtractor.fromHlsSegmentTitle("title=\"Song\",artist=\"Band\""))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle(""))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle(null))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("no desc"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("1734567890"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("segment_00042.aac"))
    }

    @Test fun `extinf needs a key value title or an artist - title separator`() {
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("Morning Show"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("Live"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("Radio - Live Stream"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("Werbung - Spot 3"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("Advertisement - Commercial break"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("Station - audio segment 12"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("offset=0,duration=10"))
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("a=b - c=d"))
        assertEquals("Madness - Our House", StreamTitleExtractor.fromHlsSegmentTitle("Madness - Our House"))
    }

    @Test fun `iHeart song_spot other than M is no song`() {
        assertNull(StreamTitleExtractor.fromHlsSegmentTitle("title=\"Big Sale\",artist=\"Store\",song_spot=\"T\""))
        assertEquals(
            "Band - Song",
            StreamTitleExtractor.fromHlsSegmentTitle("title=\"Song\",artist=\"Band\",song_spot=\"M\""),
        )
        val ad = Metadata(text("TIT2", "Big Sale"), text("TPE1", "Store"), text("TXXX", "F", description = "song_spot"))
        assertNull(StreamTitleExtractor.fromMetadata(ad))
        val packedAd = Metadata(text("TIT2", "title=\"Big Sale\",song_spot=\"T\""))
        assertNull(StreamTitleExtractor.fromMetadata(packedAd))
    }

    @Test fun `apostrophes inside StreamTitle are kept`() {
        assertEquals("Journey - Don't Stop Believin'", StreamTitleExtractor.streamTitleFromRaw("StreamTitle='Journey - Don't Stop Believin'';StreamUrl='';"))
        assertEquals("Queen - Don't Stop Me Now", StreamTitleExtractor.streamTitleFromRaw("StreamTitle='Queen - Don't Stop Me Now'"))
        val metadata = Metadata(PrivFrame("radio", "StreamTitle='Queen - Don't Stop Me Now';".toByteArray()))
        assertEquals("Queen - Don't Stop Me Now", StreamTitleExtractor.fromMetadata(metadata))
    }
}
