// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.visualizer

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

/**
 * Notices a stream that "plays" but only delivers digital silence.
 *
 * Fed by [VisualizerAudioProcessor] with the decoded PCM (before volume, so mute and ducking
 * do not look like silence). Event-driven, no timer: it counts silent audio frames and calls
 * [onSilence] once when [silenceSeconds] of uninterrupted silence went through, and
 * [onSoundResumed] once when audible samples follow such a report. Both callbacks run on the
 * audio thread and carry the [generation] they belong to — the receiver hands them to the
 * main thread and drops them when [generation] moved on meanwhile (new stream, flush).
 *
 * Cheap by design: no allocation per buffer, audible audio is recognised at the first sample
 * above the threshold, and silent buffers are only probed every [PROBE_STRIDE_FRAMES] frames.
 *
 * Gap: only 16-bit and float PCM are inspected. 24/32-bit integer PCM, passthrough and
 * offloaded playback never reach this meter, so silence on those paths goes unnoticed (the
 * processor is inactive there; Media3 bypasses it).
 */
@UnstableApi
internal class SilenceMeter(
    private val silenceSeconds: Double = DEFAULT_SILENCE_SECONDS,
) {
    @Volatile var onSilence: ((generation: Long) -> Unit)? = null
    @Volatile var onSoundResumed: ((generation: Long) -> Unit)? = null

    /** Bumped by [reset]; a callback of an older generation is stale. */
    @Volatile var generation: Long = 0L
        private set

    @Volatile private var silentFrames = 0L
    @Volatile private var reported = false

    /**
     * Inspects [buffer] from its position to its limit without moving either. Absolute reads
     * use the buffer's byte order; Media3 hands over native-order buffers.
     */
    fun process(buffer: ByteBuffer, encoding: Int, channelCount: Int, sampleRate: Int) {
        if (channelCount <= 0 || sampleRate <= 0) return
        val isFloat = encoding == C.ENCODING_PCM_FLOAT
        if (!isFloat && encoding != C.ENCODING_PCM_16BIT) return
        if (buffer.order() != ByteOrder.nativeOrder()) return
        val bytesPerSample = if (isFloat) 4 else 2
        val frameSize = channelCount * bytesPerSample
        val start = buffer.position()
        val frames = (buffer.limit() - start) / frameSize
        if (frames <= 0) return

        if (containsSound(buffer, start, frames, frameSize, bytesPerSample, channelCount, isFloat)) {
            silentFrames = 0
            if (reported) {
                reported = false
                onSoundResumed?.invoke(generation)
            }
            return
        }
        silentFrames += frames
        if (!reported && silentFrames >= (silenceSeconds * sampleRate).toLong()) {
            reported = true
            onSilence?.invoke(generation)
        }
    }

    private fun containsSound(
        buffer: ByteBuffer,
        start: Int,
        frames: Int,
        frameSize: Int,
        bytesPerSample: Int,
        channelCount: Int,
        isFloat: Boolean,
    ): Boolean {
        var frame = 0
        while (frame < frames) {
            val framePosition = start + frame * frameSize
            for (channel in 0 until channelCount) {
                val offset = framePosition + channel * bytesPerSample
                val loud = if (isFloat) {
                    abs(buffer.getFloat(offset)) > FLOAT_THRESHOLD
                } else {
                    abs(buffer.getShort(offset).toInt()) > PCM16_THRESHOLD
                }
                if (loud) return true
            }
            frame += PROBE_STRIDE_FRAMES
        }
        return false
    }

    /** New stream, seek or restart: start counting from zero; older callbacks become stale. */
    fun reset() {
        generation++
        silentFrames = 0
        reported = false
    }

    /**
     * A report could not be acted on (paused, muted, ducked, recovery busy) or the user
     * resumed: count afresh so a silence that goes on is reported again later.
     */
    fun rearm() {
        silentFrames = 0
        reported = false
    }

    internal companion object {
        const val DEFAULT_SILENCE_SECONDS = 18.0
        const val PROBE_STRIDE_FRAMES = 7

        // ≈ −72 dBFS: encoder dither and rounding noise still count as silence.
        const val PCM16_THRESHOLD = 8
        const val FLOAT_THRESHOLD = PCM16_THRESHOLD / 32_768f
    }
}
