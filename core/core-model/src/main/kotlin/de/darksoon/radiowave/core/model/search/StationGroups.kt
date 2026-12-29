// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.search

import de.darksoon.radiowave.core.model.Station
import de.darksoon.radiowave.core.model.isPreferredOver
import de.darksoon.radiowave.core.model.urlKey
import de.darksoon.radiowave.core.model.voice.StationNameNormalizer
import java.util.Locale

/** One station with all its streams; [variants] is never empty and starts with [preferred]. */
data class StationGroup(val preferred: Station, val variants: List<Station>) {
    /** Without the quality suffix when the group stands for several qualities. */
    val displayName: String get() = if (variants.size > 1) stationBaseName(preferred.name) else preferred.name
}

/**
 * Collects the entries of the same station — the directory lists one per stream — into one
 * group at the position of the first entry. The same name (without quality suffix) in the same
 * country is only the precondition: there are many "KISS FM". Entries also need a common proof
 * of identity, see [proofs]. When in doubt they stay apart: a line too many is harmless, a
 * foreign station behind a tap or the heart is not.
 */
fun groupStationVariants(stations: List<Station>, favoriteIds: Set<String> = emptySet()): List<StationGroup> {
    val ownedDomains = HashMap<String, MutableSet<String>>()
    val entries = stations.map { Entry(it, stationNameKey(it)) }
    for (entry in entries) {
        entry.broadcasterDomain()?.let { ownedDomains.getOrPut(entry.nameKey) { mutableSetOf() } += it }
    }

    val groups = mutableListOf<MutableGroup>()
    val byName = HashMap<String, MutableList<MutableGroup>>()
    for (entry in entries) {
        val proofs = entry.proofs(ownedDomains[entry.nameKey].orEmpty())
        val sameName = byName.getOrPut(entry.nameKey) { mutableListOf() }
        val related = sameName.filter { group -> group.proofs.any { it in proofs } }
        val target = related.firstOrNull() ?: MutableGroup().also {
            groups += it
            sameName += it
        }
        // This entry can be the link between groups that looked unrelated so far.
        for (other in related.drop(1)) {
            target.stations += other.stations
            target.proofs += other.proofs
            groups -= other
            sameName -= other
        }
        target.stations += entry.station
        target.proofs += proofs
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

/**
 * The [candidates] that are [station] itself or, by the rule of [groupStationVariants], another
 * stream of it, in their order. Decides what may be played in place of [station].
 */
fun streamsOfSameStation(station: Station, candidates: List<Station>): List<Station> {
    val sameIds = groupStationVariants(listOf(station) + candidates)
        .first { group -> group.variants.any { it.uuid == station.uuid } }
        .variants
        .mapTo(HashSet()) { it.uuid }
    return candidates.filter { it.uuid in sameIds }
}

/** Name without quality suffix, case, accents and spaces, plus the country. "Radio Eins" is not "Radio 1". */
fun stationNameKey(station: Station): String {
    val baseName = stationBaseName(station.name)
    val name = StationNameNormalizer.normalize(baseName).ifEmpty { foldAccents(baseName) }.replace(" ", "")
    return "$name|${station.countryCode.orEmpty().uppercase(Locale.ROOT)}"
}

private class MutableGroup {
    val stations = mutableListOf<Station>()
    val proofs = mutableSetOf<String>()
}

private class Entry(val station: Station, val nameKey: String) {
    private val homepage = Address.of(station.homepageUrl)
    private val stream = Address.of(station.streamUrl)
    private val name = StationNameNormalizer.analyze(stationBaseName(station.name))

    /**
     * The domain of a broadcaster that serves its website and its streams itself
     * ("www.antenne.de" and "stream.antenne.de"), unlike a hosting company with many customers.
     */
    fun broadcasterDomain(): String? {
        if (homepage == null || stream == null) return null
        val isOwn = homepage.domain == stream.domain && homepage.isMainSite && homepage.domain !in SHARED_HOSTS
        return if (isOwn) homepage.domain else null
    }

    /** What identifies this station beyond its name; one common proof is enough. */
    fun proofs(ownedDomains: Set<String>): Set<String> = buildSet {
        // One entry whose stream address has changed since it was stored.
        if (station.uuid.isNotBlank()) add("id:${station.uuid}")
        // The same page, except the front page of a portal, or the same stream.
        if (homepage != null && !(homepage.isMainSite && homepage.path.isEmpty() && homepage.domain in SHARED_HOSTS)) {
            add("page:${homepage.key}")
        }
        if (stream != null) add("stream:${stream.key}")
        for (address in listOfNotNull(homepage, stream)) {
            val label = StationNameNormalizer.analyze(address.domain.substringBefore('.')).compact
            // hardbase.fm for "HardBase.FM", wherever on it.
            val isNamedAfterStation = label.isNotEmpty() && (label == name.compact || label == name.core)
            if (isNamedAfterStation || address.domain in ownedDomains) add("domain:${address.domain}")
            // The number spelled out: einslive.de and 1live.de. But radioeins.de and radioeins.com are two stations.
            if (label.any { it.isDigit() } && label == name.compact) {
                add("number:${address.domain.substringAfter('.')}")
            }
        }
        // Streams of one server that differ in quality only: "hb.mp3" and "hb-hd.aac".
        if (stream != null) stream.programme(name.compact)?.let { add("programme:${stream.domain}/$it") }
    }
}

private class Address(val host: String, val domain: String, val path: String, val key: String) {
    /** No customer or station subdomain: "antenne.de", "www1.wdr.de". */
    val isMainSite: Boolean get() = host == domain || WWW.matches(host.removeSuffix(".$domain"))

    /** First word of the file name, unless it says nothing ("stream.mp3") or only repeats the name. */
    fun programme(stationName: String): String? =
        path.substringAfterLast('/')
            .lowercase(Locale.ROOT)
            .split(NON_WORD)
            .firstOrNull { it.isNotEmpty() }
            ?.takeIf { it.length >= 2 && it !in GENERIC_FILE_NAMES && !it.all(Char::isDigit) && it !in stationName }

    companion object {
        private val WWW = Regex("www\\d*")
        private val NON_WORD = Regex("[^\\p{L}\\p{N}]+")

        fun of(url: String?): Address? {
            val key = url?.trim()?.takeIf { it.isNotEmpty() }?.let(::urlKey) ?: return null
            val host = key.substringBefore('/').substringBefore('?').substringBefore(':')
            val path = if ('/' in key) key.substringAfter('/').substringBefore('?') else ""
            return Address(host, registrableDomain(host), path, key)
        }
    }
}

private fun registrableDomain(host: String): String {
    if (host.all { it.isDigit() || it == '.' }) return host
    val labels = host.split('.')
    val secondLevel = labels.getOrNull(labels.size - 2)
    val size = if (labels.last().length == 2 && secondLevel in SECOND_LEVEL_LABELS) 3 else 2
    return labels.takeLast(size).joinToString(".")
}

private val SECOND_LEVEL_LABELS = setOf("co", "com", "net", "org", "gov", "edu", "ac")

/** Hosting companies, portals and site builders: their domain says nothing about the station. */
private val SHARED_HOSTS = setOf(
    "asurahosting.com", "blogspot.com", "cloudfront.net", "facebook.com", "google.com", "iheart.com",
    "infomaniak.ch", "instagram.com", "laut.fm", "listen2myradio.com", "live365.com", "myradiostream.com",
    "radio.co", "radio.net", "radioca.st", "radiojar.com", "radioking.com", "radionomy.com",
    "securenetsystems.net", "shoutca.st", "streamguys1.com", "streamon.fm", "streamtheworld.com", "tunein.com",
    "wixsite.com", "wordpress.com", "youtube.com", "zeno.fm", "zenolive.com",
)

private val GENERIC_FILE_NAMES = setOf(
    "aac", "aacp", "audio", "flac", "high", "hls", "index", "listen", "live", "livestream", "low", "main",
    "master", "medium", "mp3", "ogg", "opus", "play", "player", "playlist", "radio", "stream", "streaming",
    "tunein", "web",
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
