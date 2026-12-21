// SPDX-License-Identifier: GPL-3.0-or-later
package de.darksoon.radiowave.core.player.visualizer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

@UnstableApi
class SilenceMeterTest {
    private val rate = 8_000

    private fun pcm16(frames: Int, channels: Int = 2, value: (Int) -> Short = { 0 }): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * channels * 2).order(ByteOrder.nativeOrder())
        repeat(frames) { i -> repeat(channels) { buffer.putShort(value(i)) } }
        buffer.flip()
        return buffer
    }

    private fun float(frames: Int, value: Float): ByteBuffer {
        val buffer = ByteBuffer.allocateDirect(frames * 4).order(ByteOrder.nativeOrder())
        repeat(frames) { buffer.putFloat(value) }
        buffer.flip()
        return buffer
    }

    private class Counter(meter: SilenceMeter) {
        var silent = 0
        var resumed = 0
        init {
            meter.onSilence = { silent++ }
            meter.onSoundResumed = { resumed++ }
        }
    }

    @Test fun `reports once after the configured seconds of digital silence`() {
        val meter = SilenceMeter(silenceSeconds = 2.0)
        val counter = Counter(meter)
        repeat(3) { meter.process(pcm16(rate / 2), C.ENCODING_PCM_16BIT, 2, rate) } // 1.5 s
        assertEquals(0, counter.silent)
        repeat(4) { meter.process(pcm16(rate / 2), C.ENCODING_PCM_16BIT, 2, rate) } // 3.5 s
        assertEquals(1, counter.silent)
    }

    @Test fun `audible audio resets the count and reports the end of a silent phase`() {
        val meter = SilenceMeter(silenceSeconds = 1.0)
        val counter = Counter(meter)
        meter.process(pcm16(rate * 2), C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(1, counter.silent)
        meter.process(pcm16(rate / 10) { 3_000 }, C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(1, counter.resumed)
        meter.process(pcm16(rate / 2), C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals("half a second is not enough", 1, counter.silent)
    }

    @Test fun `dither noise near zero still counts as silence, quiet music does not`() {
        val meter = SilenceMeter(silenceSeconds = 1.0)
        val counter = Counter(meter)
        meter.process(pcm16(rate * 2) { if (it % 2 == 0) 2 else -3 }, C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(1, counter.silent)

        val quiet = SilenceMeter(silenceSeconds = 1.0)
        val quietCounter = Counter(quiet)
        // ≈ −50 dBFS music is quiet but clearly not digital silence.
        quiet.process(pcm16(rate * 2) { if (it % 2 == 0) 100 else -100 }, C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(0, quietCounter.silent)
    }

    @Test fun `float pcm is supported`() {
        val meter = SilenceMeter(silenceSeconds = 1.0)
        val counter = Counter(meter)
        meter.process(float(rate * 2, 0f), C.ENCODING_PCM_FLOAT, 1, rate)
        assertEquals(1, counter.silent)
    }

    @Test fun `reset starts counting from zero`() {
        val meter = SilenceMeter(silenceSeconds = 1.0)
        val counter = Counter(meter)
        meter.process(pcm16(rate * 3 / 4), C.ENCODING_PCM_16BIT, 2, rate)
        meter.reset()
        meter.process(pcm16(rate * 3 / 4), C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(0, counter.silent)
    }

    @Test fun `processor feeds the meter even while nobody watches the spectrum`() {
        val tap = AudioVisualizerTap() // not capturing: no subscriber, not playing
        val meter = SilenceMeter(silenceSeconds = 1.0)
        val counter = Counter(meter)
        val processor = VisualizerAudioProcessor(tap, silenceMeter = meter)
        processor.configure(AudioProcessor.AudioFormat(rate, 2, C.ENCODING_PCM_16BIT))
        processor.flush(AudioProcessor.StreamMetadata.DEFAULT)

        val input = pcm16(rate * 2)
        val size = input.remaining()
        processor.queueInput(input)
        assertEquals(1, counter.silent)
        // The audio itself passes through untouched.
        assertEquals(size, processor.output.remaining())
    }

    @Test fun `reset moves the generation on, rearm reports a continuing silence again`() {
        val meter = SilenceMeter(silenceSeconds = 1.0)
        var reportedGeneration = -1L
        meter.onSilence = { reportedGeneration = it }
        meter.process(pcm16(rate * 2), C.ENCODING_PCM_16BIT, 2, rate)
        val first = reportedGeneration
        assertEquals(meter.generation, first)

        meter.reset()
        assertEquals(first + 1, meter.generation)

        // Silence goes on: without rearm no second report, with rearm one more.
        reportedGeneration = -1L
        meter.process(pcm16(rate * 2), C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(meter.generation, reportedGeneration)
        reportedGeneration = -1L
        meter.process(pcm16(rate * 2), C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals("already reported", -1L, reportedGeneration)
        meter.rearm()
        meter.process(pcm16(rate * 2), C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(meter.generation, reportedGeneration)
    }

    @Test fun `meter does not move the buffer position`() {
        val meter = SilenceMeter(silenceSeconds = 1.0)
        val buffer = pcm16(rate / 4)
        val before = buffer.position() to buffer.limit()
        meter.process(buffer, C.ENCODING_PCM_16BIT, 2, rate)
        assertEquals(before, buffer.position() to buffer.limit())
    }
}
