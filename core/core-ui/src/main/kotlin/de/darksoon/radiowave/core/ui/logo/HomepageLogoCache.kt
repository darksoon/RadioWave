// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.ui.logo

import java.io.File

/**
 * Remembers which image a station homepage resolved to — and that a homepage had nothing
 * usable — so the homepage is contacted at most once per TTL, not on every list scroll.
 *
 * A plain tab-separated file in the cache directory (no Room table, no migration): one line
 * per homepage, `checkedAtMillis \t homepageKey \t imageUrl-or-"-"`. Android may delete it
 * under storage pressure; the worst case is one more homepage request.
 *
 * Changes stay in memory until [flush] (the loader batches writes), so a list full of new
 * stations doesn't rewrite the file for every entry.
 */
class HomepageLogoCache(
    private val file: File?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val successTtlMs: Long = SUCCESS_TTL_MS,
    private val failureTtlMs: Long = FAILURE_TTL_MS,
    private val maxEntries: Int = MAX_ENTRIES,
) {
    sealed interface Lookup {
        data class Found(val imageUrl: String) : Lookup
        data object NothingUsable : Lookup
        data object Unknown : Lookup
    }

    private data class Entry(val checkedAt: Long, val imageUrl: String?)

    private val lock = Any()
    private var entries: LinkedHashMap<String, Entry>? = null
    private var dirty = false

    fun lookup(homepageKey: String): Lookup = synchronized(lock) {
        val entry = loaded()[homepageKey] ?: return Lookup.Unknown
        val age = clock() - entry.checkedAt
        val ttl = if (entry.imageUrl != null) successTtlMs else failureTtlMs
        // A clock set backwards (negative age) also counts as expired.
        if (age < 0 || age > ttl) return Lookup.Unknown
        entry.imageUrl?.let { Lookup.Found(it) } ?: Lookup.NothingUsable
    }

    fun putFound(homepageKey: String, imageUrl: String) = put(homepageKey, imageUrl)

    fun putNothingUsable(homepageKey: String) = put(homepageKey, null)

    fun remove(homepageKey: String) = synchronized(lock) {
        if (loaded().remove(homepageKey) != null) dirty = true
    }

    /** Image URLs currently remembered (to drop their cached bytes on [clear]). */
    fun foundImageUrls(): List<String> = synchronized(lock) { loaded().values.mapNotNull { it.imageUrl } }

    /** Forgets everything and deletes the file (feature switched off). */
    fun clear() = synchronized(lock) {
        entries = LinkedHashMap()
        dirty = false
        file?.let { runCatching { it.delete() } }
        Unit
    }

    /** Writes pending changes; no-op when nothing changed. */
    fun flush() = synchronized(lock) {
        if (dirty) {
            persist()
            dirty = false
        }
    }

    private fun put(homepageKey: String, imageUrl: String?) = synchronized(lock) {
        if (!isStorable(homepageKey) || (imageUrl != null && !isStorable(imageUrl))) return@synchronized
        val map = loaded()
        map.remove(homepageKey)
        map[homepageKey] = Entry(clock(), imageUrl)
        while (map.size > maxEntries) {
            val oldest = map.entries.minByOrNull { it.value.checkedAt }?.key ?: break
            map.remove(oldest)
        }
        dirty = true
    }

    private fun loaded(): LinkedHashMap<String, Entry> {
        entries?.let { return it }
        val map = LinkedHashMap<String, Entry>()
        runCatching {
            if (file != null && file.isFile) {
                file.forEachLine { line -> parseLine(line)?.let { (key, entry) -> map[key] = entry } }
            }
        }
        entries = map
        return map
    }

    private fun persist() {
        val target = file ?: return
        val map = entries ?: return
        runCatching {
            target.parentFile?.mkdirs()
            val tmp = File(target.path + ".tmp")
            tmp.bufferedWriter().use { out ->
                for ((key, entry) in map) {
                    out.append(entry.checkedAt.toString()).append('\t')
                        .append(key).append('\t')
                        .append(entry.imageUrl ?: NONE).append('\n')
                }
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                tmp.renameTo(target)
            }
        }
    }

    private fun parseLine(line: String): Pair<String, Entry>? {
        val parts = line.split('\t')
        if (parts.size != 3) return null
        val checkedAt = parts[0].toLongOrNull() ?: return null
        val key = parts[1].takeIf { it.isNotEmpty() } ?: return null
        val image = parts[2].takeUnless { it == NONE || it.isEmpty() }
        return key to Entry(checkedAt, image)
    }

    private fun isStorable(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_VALUE_LENGTH && value.none { it == '\t' || it == '\n' || it == '\r' }

    companion object {
        const val SUCCESS_TTL_MS = 30L * 24 * 60 * 60 * 1000
        const val FAILURE_TTL_MS = 3L * 24 * 60 * 60 * 1000
        const val MAX_ENTRIES = 2_000
        private const val MAX_VALUE_LENGTH = 2_048
        private const val NONE = "-"
    }
}
