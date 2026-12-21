// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.visualizer

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Pass-through [BaseAudioProcessor] that taps the decoded PCM for [AudioVisualizerTap].
 *
 * The audio itself is never modified: every buffer is copied unchanged to the output.
 * While capturing, the processor down-mixes to mono, averages every [DECIMATION] frames into
 * one sample (so the analysis rate is sampleRate / [DECIMATION]) and collects [WINDOW_SIZE]
 * samples (≈ 46 ms at 44.1 kHz). Averaging instead of just keeping every n-th frame is the
 * anti-alias filter: plain picking folded hi-hats and other content above the reduced
 * Nyquist frequency back into the displayed bands. With a factor of 2 the analysis Nyquist
 * is ≈ 11 kHz, so only content above ≈ 17 kHz could fold into the top band (≤ 5 kHz), and
 * the pair average damps that further. A full window is
 * published at most every [MIN_PUBLISH_INTERVAL_NS] (≈ 15 fps); windows in between are
 * dropped. Only 16-bit PCM and float PCM are tapped — other encodings make the processor
 * inactive (Media3 then bypasses it).
 */
@UnstableApi
internal class VisualizerAudioProcessor(
    private val tap: AudioVisualizerTap,
    // Digital-silence detection for the player (see SilenceMeter); runs independently of
    // the spectrum, which only captures while somebody watches it.
    private val silenceMeter: SilenceMeter? = null,
    private val publish: (FloatArray, Int) -> Unit = tap::submit,
) : BaseAudioProcessor() {

    private val window = FloatArray(WINDOW_SIZE)
    private var windowFill = 0
    private var frameCounter = 0
    private var decimationSum = 0f
    private var lastPublishAtNs = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val encoding = inputAudioFormat.encoding
        return if (encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT) {
            inputAudioFormat
        } else {
            AudioProcessor.AudioFormat.NOT_SET
        }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        if (!tap.isCapturing) {
            windowFill = 0
            frameCounter = 0
            decimationSum = 0f
        } else {
            captureSamples(inputBuffer.duplicate().order(ByteOrder.nativeOrder()))
        }
        silenceMeter?.let { meter ->
            val format = inputAudioFormat
            meter.process(
                inputBuffer.duplicate().order(ByteOrder.nativeOrder()),
                format.encoding,
                format.channelCount,
                format.sampleRate,
            )
        }
        // Pass-through: the stream is played exactly as decoded.
        val output = replaceOutputBuffer(inputBuffer.remaining())
        output.put(inputBuffer)
        output.flip()
    }

    private fun captureSamples(buffer: ByteBuffer) {
        val format = inputAudioFormat
        val isFloat = format.encoding == C.ENCODING_PCM_FLOAT
        val bytesPerSample = if (isFloat) 4 else 2
        val channelCount = format.channelCount
        val frameSize = channelCount * bytesPerSample
        if (frameSize <= 0) return
        while (buffer.remaining() >= frameSize) {
            val framePosition = buffer.position()
            for (channel in 0 until channelCount) {
                val offset = framePosition + channel * bytesPerSample
                decimationSum += if (isFloat) {
                    buffer.getFloat(offset)
                } else {
                    buffer.getShort(offset) / 32_768f
                }
            }
            if (++frameCounter == DECIMATION) {
                window[windowFill++] = decimationSum / (channelCount * DECIMATION)
                frameCounter = 0
                decimationSum = 0f
                if (windowFill == window.size) {
                    val now = System.nanoTime()
                    if (now - lastPublishAtNs >= MIN_PUBLISH_INTERVAL_NS) {
                        publish(window, format.sampleRate / DECIMATION)
                        lastPublishAtNs = now
                    }
                    windowFill = 0
                }
            }
            buffer.position(framePosition + frameSize)
        }
    }

    // BaseAudioProcessor.onFlush(StreamMetadata) calls this parameterless variant by default.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onFlush() {
        windowFill = 0
        frameCounter = 0
        decimationSum = 0f
        lastPublishAtNs = 0L
        silenceMeter?.reset()
    }

    override fun onReset() {
        silenceMeter?.reset()
    }

    internal companion object {
        const val WINDOW_SIZE = 1_024
        const val DECIMATION = 2
        const val MIN_PUBLISH_INTERVAL_NS = 66_000_000L
    }
}
