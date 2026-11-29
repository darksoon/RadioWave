// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player.visualizer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

@UnstableApi
class VisualizerAudioProcessorTest {

    /** Feeds a stereo float sine and returns the analysed bands of the first window. */
    private fun analyseTone(frequencyHz: Double, sampleRate: Int = 44_100): List<Float> {
        val tap = AudioVisualizerTap().apply {
            setPlaybackActive(true)
            acquire()
        }
        val windows = mutableListOf<Pair<FloatArray, Int>>()
        val processor = VisualizerAudioProcessor(tap) { samples, rate -> windows += samples.copyOf() to rate }
        processor.configure(AudioProcessor.AudioFormat(sampleRate, 2, C.ENCODING_PCM_FLOAT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val frames = VisualizerAudioProcessor.WINDOW_SIZE * VisualizerAudioProcessor.DECIMATION
        val buffer = ByteBuffer.allocateDirect(frames * 2 * 4).order(ByteOrder.nativeOrder())
        repeat(frames) { i ->
            val value = (0.5 * sin(2 * PI * frequencyHz * i / sampleRate)).toFloat()
            buffer.putFloat(value).putFloat(value)
        }
        buffer.flip()
        processor.queueInput(buffer)

        assertEquals(1, windows.size)
        val (samples, rate) = windows.single()
        assertEquals(sampleRate / VisualizerAudioProcessor.DECIMATION, rate)
        return AudioVisualizerTap.analyze(samples, rate)
    }

    @Test fun `audible tone lands in its band`() {
        val bands = analyseTone(1_000.0)
        // 60 Hz..~5 kHz in 16 logarithmic steps: 1 kHz sits between band 9 and 10.
        assertTrue("bands: $bands", bands.indices.maxBy { bands[it] } in 9..10)
    }

    @Test fun `treble above the analysed range does not alias into the bands`() {
        // Picking every 4th frame folded 8 kHz down to ~3 kHz and lit a mid band at full height.
        val bands = analyseTone(8_000.0)
        assertTrue("bands: $bands", bands.all { it < 0.35f })
    }

    @Test fun `hi-hat region stays out of the bands`() {
        val bands = analyseTone(12_000.0)
        assertTrue("bands: $bands", bands.all { it < 0.35f })
    }
    @Test fun `every tone between 70 Hz and 4_5 kHz shows up in some band`() {
        val rate = 22_050
        var frequency = 70.0
        while (frequency < 4_500.0) {
            val samples = FloatArray(VisualizerAudioProcessor.WINDOW_SIZE) { i ->
                (0.5 * sin(2 * PI * frequency * i / rate)).toFloat()
            }
            val loudest = AudioVisualizerTap.analyze(samples, rate).max()
            assertTrue("$frequency Hz peaked at $loudest", loudest > 0.8f)
            frequency *= 1.07
        }
    }
}
