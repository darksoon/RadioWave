// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.timeshift

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.DiscardingTrackOutput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mp3.Mp3Extractor
import androidx.media3.extractor.ts.AdtsExtractor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

/**
 * Media3's real extractors on the buffer: the position the player reports has to be the media
 * time since the place where it was put, otherwise timeline and titles would be wrong.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RewindExtractorTest {
    @get:Rule val folder = TemporaryFolder()

    private fun sampleTimes(frame: () -> ByteArray, extractor: Extractor, startUs: Long): Pair<List<Long>, Long> {
        val buffer = TimeshiftBuffer(
            directory = File(folder.root, "session"),
            windowMs = 600_000L,
            clock = { 1_000_000L },
            freeBytes = { Long.MAX_VALUE },
            segmentBytes = 10_000,
        )
        val scanner = FrameScanner(object : FrameScanner.Sink {
            override fun onFrame(data: ByteArray, offset: Int, length: Int, durationUs: Long, signature: Int) =
                buffer.appendFrame(data, offset, length, durationUs, signature)

            override fun onId3(tag: ByteArray) = Unit
        })
        repeat(FRAMES) {
            val data = frame()
            scanner.feed(data, 0, data.size)
            buffer.commit()
        }
        val ended = IOException("end of test data")
        buffer.fail(ended)
        val session = TimeshiftSession(
            streamUrl = "https://example.com/s",
            buffer = buffer,
            titles = TitleTimeline(),
            dataSourceFactory = DataSource.Factory { throw AssertionError("no network") },
            clock = { 1_000_000L },
        )
        val start = buffer.positionAt(startUs)
        session.heardUs = startUs
        val source = TimeshiftStream(session, session.generation).createDataSource()
        source.open(DataSpec(Uri.parse(session.streamUrl)))
        // All of it heard: the error at the end counts.
        session.heardUs = buffer.end().us

        val times = mutableListOf<Long>()
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput by DiscardingTrackOutput() {
                override fun sampleMetadata(
                    timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?,
                ) {
                    if (type == C.TRACK_TYPE_AUDIO) times += timeUs
                }
            }

            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) {
                assertEquals(C.TIME_UNSET, seekMap.durationUs)
            }
        })
        val input = DefaultExtractorInput(source, 0L, C.LENGTH_UNSET.toLong())
        try {
            while (extractor.read(input, PositionHolder()) == Extractor.RESULT_CONTINUE) Unit
        } catch (error: IOException) {
            assertEquals(ended, error)
        }
        source.close()
        assertEquals(start.us, session.playing?.baseUs)
        return times to (buffer.end().us - start.us)
    }

    private fun check(result: Pair<List<Long>, Long>, frameUs: Long) {
        val (times, availableUs) = result
        assertEquals(0L, times.first())
        assertTrue(times.zipWithNext().all { (a, b) -> b - a in frameUs - 1..frameUs + 1 })
        // Up to the last frames, which wait for a following one.
        assertTrue("${times.last()} of $availableUs", availableUs - times.last() in 0..4 * frameUs)
    }

    @Test
    fun `mp3 from the beginning and from the middle`() {
        check(sampleTimes({ TestFrames.mp3() }, Mp3Extractor(), startUs = 0L), TestFrames.MP3_US)
        folder.root.deleteRecursively()
        check(sampleTimes({ TestFrames.mp3() }, Mp3Extractor(), startUs = 5_000_000L), TestFrames.MP3_US)
    }

    @Test
    fun `aac from the beginning and from the middle`() {
        val frameUs = 1_024L * 1_000_000 / 24_000
        check(sampleTimes({ TestFrames.adts() }, AdtsExtractor(), startUs = 0L), frameUs)
        folder.root.deleteRecursively()
        check(sampleTimes({ TestFrames.adts() }, AdtsExtractor(), startUs = 5_000_000L), frameUs)
    }

    private companion object {
        const val FRAMES = 400
    }
}
