// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.duplicateKey
import de.darksoon.radiowave.core.model.isPreferredOver
import de.darksoon.radiowave.core.model.voice.StationNameNormalizer
import java.net.URI
import java.util.Locale

/** One station with all its streams; [variants] is never empty and starts with [preferred]. */
data class StationGroup(val preferred: Station, val variants: List<Station>) {
    /** Without the quality suffix when the group stands for several qualities. */
    val displayName: String get() = if (variants.size > 1) stationBaseName(preferred.name) else preferred.name
}

/**
 * Collects the entries of the same station — the directory lists one per stream — into one
 * group at the position of the first entry. Entries belong together when they have the same
 * [duplicateKey], or the same name (without quality suffix), the same country and a website or
 * stream server in common. The name alone is not enough: many towns have a "Radio Star".
 */
fun groupStationVariants(stations: List<Station>, favoriteIds: Set<String> = emptySet()): List<StationGroup> {
    val groups = mutableListOf<MutableGroup>()
    val byName = HashMap<String, MutableList<MutableGroup>>()
    val byDuplicateKey = HashMap<String, MutableGroup>()
    for (station in stations) {
        val nameKey = nameKey(station)
        val sites = sites(station)
        val duplicateKey = station.duplicateKey()
        val sameName = byName.getOrPut(nameKey) { mutableListOf() }
        val related = (sameName.filter { group -> group.sites.any { it in sites } } + listOfNotNull(duplicateKey?.let { byDuplicateKey[it] }))
            .distinct()
            .sortedBy { groups.indexOf(it) }
        val target = related.firstOrNull() ?: MutableGroup().also {
            groups += it
            sameName += it
        }
        // This entry can be the link between groups that looked unrelated so far.
        for (other in related.drop(1)) {
            target.stations += other.stations
            target.sites += other.sites
            groups -= other
            byName.values.forEach { it -= other }
            byDuplicateKey.entries.forEach { if (it.value === other) it.setValue(target) }
        }
        target.stations += station
        target.sites += sites
        if (duplicateKey != null) byDuplicateKey[duplicateKey] = target
    }
    return groups.map { group ->
        val sorted = group.stations.distinctBy { it.uuid }.sortedWith { a, b ->
            when {
                a.isPreferredOver(b, favoriteIds) -> -1
                b.isPreferredOver(a, favoriteIds) -> 1
                else -> 0
            }
        }
        StationGroup(sorted.first(), sorted)
    }
}

private class MutableGroup {
    val stations = mutableListOf<Station>()
    val sites = mutableSetOf<String>()
}

private fun nameKey(station: Station): String {
    val baseName = stationBaseName(station.name)
    val name = StationNameNormalizer.analyze(baseName).compact.ifEmpty { foldAccents(baseName) }
    return "$name|${station.countryCode.orEmpty().uppercase(Locale.ROOT)}"
}

/** Domains that say whose station this is; the station's own domains count as one ("1live.de", "einslive.de"). */
private fun sites(station: Station): Set<String> {
    val name = StationNameNormalizer.analyze(stationBaseName(station.name))
    return listOfNotNull(station.homepageUrl, station.streamUrl)
        .mapNotNull(::registrableDomain)
        .filterNot { it in SHARED_HOSTS }
        .mapTo(mutableSetOf()) { domain ->
            val label = StationNameNormalizer.analyze(domain.substringBefore('.')).compact
            if (label.isNotEmpty() && (label == name.compact || label == name.core)) OWN_DOMAIN else domain
        }
}

private fun registrableDomain(url: String): String? {
    val trimmed = url.trim().ifEmpty { return null }
    val host = runCatching { URI(if ("://" in trimmed) trimmed else "https://$trimmed").host }.getOrNull()
        ?.lowercase(Locale.ROOT)
        ?: return null
    if (host.all { it.isDigit() || it == '.' } || ':' in host) return host
    val labels = host.split('.')
    val secondLevel = labels.getOrNull(labels.size - 2)
    val size = if (labels.last().length == 2 && secondLevel in SECOND_LEVEL_LABELS) 3 else 2
    return labels.takeLast(size).joinToString(".")
}

private const val OWN_DOMAIN = "own"
private val SECOND_LEVEL_LABELS = setOf("co", "com", "net", "org", "gov", "edu", "ac")

/** Hosting and social sites with thousands of unrelated stations. */
private val SHARED_HOSTS = setOf(
    "streamtheworld.com", "laut.fm", "zeno.fm", "radiojar.com", "radionomy.com", "streamon.fm", "live365.com",
    "cloudfront.net", "akamaized.net", "amazonaws.com", "facebook.com", "google.com", "youtube.com",
    "instagram.com", "tunein.com", "shoutca.st", "rndfnk.com", "listen2myradio.com", "myradiostream.com",
)

private val QUALITY_WORDS = Regex(
    "(?i)(?<![\\p{L}\\p{N}])(?:" +
        "high[ -]definition|(?:high|low)[ -]quality|hq|lq|hd|https?|ssl|" +
        "(?:mp3|he-?aac(?:[ -]?v2)?|aac(?:[ -]?plus|\\+|p)?|ogg(?:[ -]vorbis)?|vorbis|opus|flac|hls)(?:[ -]\\d{2,3})?|" +
        "\\d{2,4} ?k(?:bps|bit/s|bits?|b/s|b)?" +
        ")(?![\\p{L}\\p{N}])",
)
private val EMPTY_BRACKETS = Regex("[(\\[][\\s,/|-]*[)\\]]")
private val REPEATED_SEPARATORS = Regex("\\s*[-–—|](?:\\s*[-–—|])+\\s*")
private val SPACES = Regex("\\s+")
private val EDGE_CHARS = charArrayOf(' ', '-', '–', '—', '|', ',', '/', ':', '_')

/** "HardBase.FM - AAC HD 256k - High Definition" → "HardBase.FM". Never empty for a non-blank name. */
fun stationBaseName(name: String): String {
    if (!QUALITY_WORDS.containsMatchIn(name)) return name.trim()
    val cleaned = name
        .replace(QUALITY_WORDS, " ")
        .replace(EMPTY_BRACKETS, " ")
        .replace(REPEATED_SEPARATORS, " - ")
        .replace(SPACES, " ")
        .trim(*EDGE_CHARS)
    return if (cleaned.any { it.isLetterOrDigit() }) cleaned else name.trim()
}
