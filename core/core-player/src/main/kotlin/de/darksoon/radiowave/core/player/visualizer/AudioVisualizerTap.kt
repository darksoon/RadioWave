// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player.visualizer

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * One analysed spectrum frame: [BAND_COUNT] values in 0..1, low frequencies first.
 * Empty while the visualizer is idle (paused, disabled, nobody watching).
 */
data class SpectrumFrame(val bands: List<Float> = emptyList())

/**
 * Bridge between the audio thread ([VisualizerAudioProcessor]) and the player UI.
 *
 * Purely local: the processor copies already-decoded PCM of the running stream, there is no
 * microphone access and nothing leaves the device. Analysis only runs while
 *  - playback is running ([setPlaybackActive], driven by `onIsPlayingChanged`) **and**
 *  - at least one UI subscriber holds a handle from [acquire] (the player screen while it is
 *    visible, see `AudioVisualizerSection`).
 *
 * Every state change bumps [generation]; windows captured under an older generation are
 * dropped, so a stale spectrum never flashes up after pause/station change.
 */
@Singleton
class AudioVisualizerTap @Inject constructor() {

    /**
     * Sample window handed from the audio thread to the analyser. Never compared; the
     * array is a private copy per window.
     */
    @Suppress("ArrayInDataClass")
    internal data class Window(
        val samples: FloatArray,
        val rate: Int,
        val generation: Long,
    )

    private val subscriberCount = AtomicInteger()

    @Volatile
    private var playbackActive: Boolean = false

    @Volatile
    internal var generation: Long = 0L
        private set

    private val _spectrum = MutableStateFlow(SpectrumFrame())
    val spectrum: StateFlow<SpectrumFrame> = _spectrum.asStateFlow()

    private val windows = Channel<Window>(Channel.CONFLATED)

    /** Started on the first submitted window, lives for the process (singleton). */
    private val analyzerJob: Job by lazy {
        CoroutineScope(SupervisorJob() + Dispatchers.Default).launch {
            for (window in windows) {
                val bands = analyze(window.samples, window.rate)
                synchronized(this@AudioVisualizerTap) {
                    if (isCapturing && generation == window.generation) {
                        _spectrum.value = SpectrumFrame(bands)
                    }
                }
            }
        }
    }

    /** True while the audio processor should copy samples at all. */
    internal val isCapturing: Boolean
        get() = playbackActive && subscriberCount.get() > 0

    /**
     * Registers a visible consumer. Close the returned handle when the consumer goes away
     * (the player screen does this when it leaves STARTED). Closing twice is harmless.
     */
    fun acquire(): AutoCloseable = synchronized(this) {
        subscriberCount.incrementAndGet()
        val handle = Handle()
        AutoCloseable {
            synchronized(this) {
                if (!handle.closed) {
                    handle.closed = true
                    subscriberCount.decrementAndGet()
                    generation++
                    _spectrum.value = SpectrumFrame()
                }
            }
        }
    }

    /** Called by the player whenever `isPlaying` flips. Pausing clears the spectrum. */
    fun setPlaybackActive(active: Boolean) {
        synchronized(this) {
            playbackActive = active
            if (!active) {
                generation++
                _spectrum.value = SpectrumFrame()
            }
        }
    }

    /** Called when a new station starts: stop capturing until it is actually playing. */
    fun reset() {
        synchronized(this) {
            playbackActive = false
            generation++
            _spectrum.value = SpectrumFrame()
        }
    }

    /** Called from the audio thread with a mono window; never blocks (conflated channel). */
    internal fun submit(samples: FloatArray, sampleRate: Int) {
        if (!isCapturing) return
        analyzerJob // starts the analyser lazily
        windows.trySend(Window(samples.copyOf(), sampleRate, generation))
    }

    private class Handle {
        var closed: Boolean = false
    }

    internal companion object {
        const val BAND_COUNT = 16
        private const val MIN_FREQUENCY_HZ = 60.0
        private const val MAX_FREQUENCY_HZ = 5_000.0
        private const val NYQUIST_FRACTION = 0.45
        private const val DB_FLOOR = 60.0

        /**
         * Spectrum of one window: Hann window, radix-2 FFT, then per band the strongest bin
         * between the geometric midpoints to its neighbours. [BAND_COUNT] logarithmically
         * spaced centre frequencies run from 60 Hz up to min(5 kHz, 0.45 × rate); magnitude →
         * dBFS → mapped from −60..0 dB onto 0..1.
         *
         * Earlier this was a Goertzel filter per centre frequency. Each of those only sees
         * about ±2 bins (±40 Hz) around its centre, while the upper bands are hundreds of Hz
         * apart — a 1 kHz tone fell between two bands and showed nothing. The FFT covers every
         * bin at about the same cost as 16 Goertzel passes.
         *
         * Bands narrower than one bin (the lowest ones) use the bin nearest their centre.
         * Windows whose length isn't a power of two are cut to the newest power-of-two part.
         */
        internal fun analyze(samples: FloatArray, rate: Int): List<Float> {
            if (samples.size < 2 || rate <= 0) return List(BAND_COUNT) { 0f }
            val size = Integer.highestOneBit(samples.size)
            val offset = samples.size - size
            val sampleRate = rate.toDouble()
            val maxFrequency = min(MAX_FREQUENCY_HZ, sampleRate * NYQUIST_FRACTION)
            val hannWindow = hannWindow(size)
            val real = DoubleArray(size) { index ->
                val raw = samples[offset + index]
                if (raw.isFinite()) raw.toDouble() * hannWindow[index] else 0.0
            }
            val imaginary = DoubleArray(size)
            fft(real, imaginary)

            val binWidth = sampleRate / size
            val lastBin = size / 2 - 1
            val step = (maxFrequency / MIN_FREQUENCY_HZ).pow(1.0 / (BAND_COUNT - 1))
            val halfStep = sqrt(step)
            return List(BAND_COUNT) { band ->
                val centre = MIN_FREQUENCY_HZ * step.pow(band.toDouble())
                var firstBin = ceil(centre / halfStep / binWidth).toInt()
                var endBin = floor(centre * halfStep / binWidth).toInt()
                if (endBin < firstBin) {
                    firstBin = (centre / binWidth).roundToInt()
                    endBin = firstBin
                }
                firstBin = firstBin.coerceIn(1, lastBin)
                endBin = endBin.coerceIn(firstBin, lastBin)
                var peakPower = 0.0
                for (bin in firstBin..endBin) {
                    val power = real[bin] * real[bin] + imaginary[bin] * imaginary[bin]
                    if (power > peakPower) peakPower = power
                }
                // Hann's coherent gain is 0.5 and a real tone splits over ± frequency.
                val magnitude = sqrt(peakPower) * 4.0 / size
                val db = 20.0 * log10(max(1.0e-6, magnitude))
                ((db + DB_FLOOR) / DB_FLOOR).toFloat().coerceIn(0f, 1f)
            }
        }

        /** In-place iterative radix-2 FFT; [real].size must be a power of two. */
        private fun fft(real: DoubleArray, imaginary: DoubleArray) {
            val size = real.size
            var j = 0
            for (i in 1 until size) {
                var bit = size shr 1
                while (j and bit != 0) {
                    j = j xor bit
                    bit = bit shr 1
                }
                j = j xor bit
                if (i < j) {
                    val tr = real[i]; real[i] = real[j]; real[j] = tr
                    val ti = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = ti
                }
            }
            var length = 2
            while (length <= size) {
                val angle = -2.0 * PI / length
                val stepCos = cos(angle)
                val stepSin = sin(angle)
                val half = length / 2
                var start = 0
                while (start < size) {
                    var wr = 1.0
                    var wi = 0.0
                    for (k in 0 until half) {
                        val a = start + k
                        val b = a + half
                        val xr = real[b] * wr - imaginary[b] * wi
                        val xi = real[b] * wi + imaginary[b] * wr
                        real[b] = real[a] - xr
                        imaginary[b] = imaginary[a] - xi
                        real[a] += xr
                        imaginary[a] += xi
                        val nextWr = wr * stepCos - wi * stepSin
                        wi = wr * stepSin + wi * stepCos
                        wr = nextWr
                    }
                    start += length
                }
                length = length shl 1
            }
        }

        @Volatile
        private var cachedHann: DoubleArray = DoubleArray(0)

        /** Hann coefficients, computed once per window size instead of for every window. */
        private fun hannWindow(size: Int): DoubleArray {
            cachedHann.takeIf { it.size == size }?.let { return it }
            return DoubleArray(size) { index -> 0.5 - 0.5 * cos(2.0 * PI * index / size) }
                .also { cachedHann = it }
        }
    }
}
