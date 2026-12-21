// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import de.darksoon.radiowave.core.data.repository.SettingsRepository
import de.darksoon.radiowave.core.data.repository.StationRepository
import de.darksoon.radiowave.core.model.AppSettings
import de.darksoon.radiowave.core.model.Station
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.abs

/**
 * Picks the stream variant of a station that matches the quality setting.
 *
 *  - Quality "Auto" resolves by network type: metered/mobile → `mobileAudioQuality`,
 *    otherwise `wifiAudioQuality`. If the network type can't be determined, "metered"
 *    applies.
 *  - A variant is only used if its URL has a host and is https — http only if the station
 *    itself is http AND "show insecure HTTP streams" is on, so an https station is never
 *    downgraded to an http mirror.
 *  - The result is the ORIGINAL station with the variant's streamUrl/codec/bitrate — name,
 *    UUID and logo stay those of the chosen station.
 *  - Reliability on this device ([StreamHealthStore]) refines the choice: a variant that
 *    failed far more often than it started is skipped while another one is left, and among
 *    equally good variants the one with the better start record wins. "Unreliable" expires
 *    a day after the last failure, so such a variant is tried again later.
 *
 * The internal constructor takes the metered check as a lambda for tests.
 */
@Singleton
class StreamQualityResolver internal constructor(
    private val stationRepository: StationRepository,
    private val settingsRepository: SettingsRepository,
    private val streamHealth: StreamHealthStore? = null,
    private val isMeteredNetwork: () -> Boolean = { false },
) {
    @Inject
    constructor(
        stationRepository: StationRepository,
        settingsRepository: SettingsRepository,
        networkInfo: StreamNetworkInfo,
        streamHealth: StreamHealthStore,
    ) : this(stationRepository, settingsRepository, streamHealth, networkInfo::isMetered)

    // Stations already looked up in the directory this process — a station with only one
    // stream must not pay the lookup on every start.
    private val directoryCheckedUuids = ConcurrentHashMap.newKeySet<String>()

    suspend fun resolve(
        station: Station,
        automotiveMode: Boolean,
    ): Station {
        if (station.isCustom || station.uuid.startsWith("custom-")) return station
        val state = settingsRepository.data.first()
        val cached = try {
            stationRepository.getCachedStationVariants(station)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            listOf(station)
        }
        val variants = (if (cached.size > 1) cached else directoryVariantsQuickly(station) ?: cached)
            .filter { isAllowedVariantUrl(it.streamUrl, station.streamUrl, state.showInsecureStreams) }
            .ifEmpty { listOf(station) }
            .let { allowed ->
                // Never ends up empty: if every variant looks unreliable, all stay in.
                allowed.filterNot { isUnreliable(it.streamUrl) }.ifEmpty { allowed }
            }
        val quality = if (state.defaultAudioQuality == AppSettings.QUALITY_AUTO) {
            // Decided once at station start; a later network change doesn't switch streams
            // (settings_auto_quality_help: "laufende Wiedergabe wird nicht unterbrochen").
            val metered = runCatching { isMeteredNetwork() }.getOrDefault(true)
            if (metered) state.mobileAudioQuality else state.wifiAudioQuality
        } else {
            state.defaultAudioQuality
        }
        return selectVariant(
            originalStation = station,
            candidates = variants,
            quality = quality,
            automotiveMode = automotiveMode,
            limitAndroidAutoQuality = state.limitAndroidAutoQuality,
        )
    }

    /**
     * A variant must have a parseable host and use https. Plain http is only accepted when
     * the station itself is http and the user allows insecure streams.
     */
    private fun isAllowedVariantUrl(url: String, originalUrl: String, allowInsecure: Boolean): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.host == null) return false
        if (uri.scheme.equals("https", ignoreCase = true)) return true
        return originalUrl.startsWith("http://", ignoreCase = true) &&
            allowInsecure &&
            uri.scheme.equals("http", ignoreCase = true)
    }

    /**
     * Without a local mirror the cache rarely knows other streams of a station, so the
     * quality setting would never apply. One bounded directory lookup per station keeps
     * that working; a slow or unreachable directory only costs [DIRECTORY_LOOKUP_TIMEOUT_MS].
     */
    private suspend fun directoryVariantsQuickly(station: Station): List<Station>? {
        if (!directoryCheckedUuids.add(station.uuid)) return null
        return try {
            withTimeoutOrNull(DIRECTORY_LOOKUP_TIMEOUT_MS) {
                stationRepository.getStationVariants(station)
            }?.takeIf { it.size > 1 }
        } catch (cancelled: CancellationException) {
            directoryCheckedUuids.remove(station.uuid)
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    private fun selectVariant(
        originalStation: Station,
        candidates: List<Station>,
        quality: String,
        automotiveMode: Boolean,
        limitAndroidAutoQuality: Boolean,
    ): Station {
        if (candidates.size == 1) return originalStation.withStreamOf(candidates.first())
        val withKnownBitrate = candidates.filter { (it.bitrate ?: 0) > 0 }
        if (withKnownBitrate.isEmpty()) {
            // No bitrate to choose by: the first (directory order) unless another one has
            // the clearly better start record on this device.
            val best = candidates.maxBy { score(it.streamUrl) }
            val first = candidates.first()
            return originalStation.withStreamOf(if (score(best.streamUrl) > score(first.streamUrl)) best else first)
        }

        val baseTargetKbps = when (quality) {
            AppSettings.QUALITY_LOW -> LOW_KBPS
            // Medium is the same in the car: the former 96 kbps car target left many stations
            // on their 64 kbps variant over mobile data.
            AppSettings.QUALITY_MEDIUM -> MEDIUM_KBPS
            AppSettings.QUALITY_HIGH -> HIGH_KBPS
            else -> MEDIUM_KBPS
        }
        val targetKbps = if (automotiveMode && limitAndroidAutoQuality) {
            minOf(baseTargetKbps, ANDROID_AUTO_LIMIT_KBPS)
        } else {
            baseTargetKbps
        }

        val belowOrEqual = withKnownBitrate.filter { (it.bitrate ?: 0) <= targetKbps }
        val selected = if (belowOrEqual.isNotEmpty()) {
            belowOrEqual.maxWith(compareBy<Station> { it.bitrate ?: 0 }.thenBy { score(it.streamUrl) })
        } else {
            withKnownBitrate.minWith(
                compareBy<Station> { abs((it.bitrate ?: targetKbps) - targetKbps) }
                    .thenByDescending { score(it.streamUrl) },
            )
        }

        return originalStation.withStreamOf(selected)
    }

    private fun isUnreliable(url: String): Boolean =
        runCatching { streamHealth?.isUnreliable(url) == true }.getOrDefault(false)

    private fun score(url: String): Double =
        runCatching { streamHealth?.score(url) }.getOrNull() ?: 0.5

    /** Takes only streamUrl, codec and bitrate from the variant. */
    private fun Station.withStreamOf(variant: Station): Station = copy(
        streamUrl = variant.streamUrl,
        codec = variant.codec,
        bitrate = variant.bitrate,
    )

    private companion object {
        const val DIRECTORY_LOOKUP_TIMEOUT_MS = 1_500L
        const val LOW_KBPS = 64
        const val MEDIUM_KBPS = 128
        const val HIGH_KBPS = 192
        const val ANDROID_AUTO_LIMIT_KBPS = 128
    }
}
