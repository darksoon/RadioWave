// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.download

/** What tidies up podcast downloads on its own. Everything is off until the user turns it on. */
data class CleanupRules(
    /** Delete a download once its episode has been played. */
    val deletePlayed: Boolean = false,
    /** Keep only this many downloads of each podcast, the latest episodes; 0 = all. */
    val keepPerPodcast: Int = 0,
    /** Space all downloads may use together; 0 = no limit. */
    val maxBytes: Long = 0L,
    /** The rules also cover episodes the user downloaded by hand. */
    val includeManual: Boolean = false,
) {
    val isActive: Boolean get() = deletePlayed || keepPerPodcast > 0 || maxBytes > 0L

    /** Only values the settings offer; anything else (e.g. from a backup file) is "off". */
    fun sanitized(): CleanupRules = copy(
        keepPerPodcast = keepPerPodcast.takeIf { it in KEEP_CHOICES } ?: 0,
        maxBytes = maxBytes.takeIf { it in SIZE_CHOICES } ?: 0L,
    )

    companion object {
        private const val MB = 1024L * 1024L
        val KEEP_CHOICES = listOf(0, 1, 3, 5, 10, 20)
        val SIZE_CHOICES = listOf(0L, 500 * MB, 1_024 * MB, 2_048 * MB, 5_120 * MB, 10_240 * MB)
    }
}

enum class CleanupReason { PLAYED, OLDER_EPISODE, STORAGE_LIMIT }

/** A finished download with everything the rules look at. */
data class CleanupCandidate(
    val episodeId: Long,
    val podcastId: Long,
    val title: String,
    val podcastTitle: String,
    val publishedAtMs: Long?,
    val positionMs: Long,
    val played: Boolean,
    val bytes: Long,
    /** Downloaded by "download new episodes automatically", not by hand. */
    val automatic: Boolean,
    val completedAtMs: Long,
    val fileName: String?,
    val generation: Long,
    /** In "Up next". */
    val queued: Boolean = false,
) {
    val isStarted: Boolean get() = !played && positionMs > 0L
}

/** Which downloads the rules remove. Pure, so every rule can be tested directly. */
object CleanupPlanner {

    data class Removal(val download: CleanupCandidate, val reason: CleanupReason)

    /**
     * Never removed: the episode loaded in the player ([inUse]), a started one, one in "Up next",
     * and one downloaded by hand unless the rules say so. Doing what the plan says and planning again removes nothing.
     */
    fun plan(downloads: List<CleanupCandidate>, rules: CleanupRules, inUse: Long?): List<Removal> {
        if (!rules.isActive) return emptyList()
        fun mayGo(it: CleanupCandidate) =
            it.episodeId != inUse && !it.isStarted && !it.queued && (it.automatic || rules.includeManual)

        val removals = mutableListOf<Removal>()
        var left = downloads
        fun remove(gone: List<CleanupCandidate>, reason: CleanupReason) {
            gone.mapTo(removals) { Removal(it, reason) }
            left = left - gone.toSet()
        }

        if (rules.deletePlayed) remove(left.filter { it.played && mayGo(it) }, CleanupReason.PLAYED)
        if (rules.keepPerPodcast > 0) {
            val older = left.groupBy { it.podcastId }.values.flatMap { ofPodcast ->
                ofPodcast
                    .sortedWith(compareByDescending<CleanupCandidate> { it.publishedAtMs ?: Long.MIN_VALUE }.thenByDescending { it.episodeId })
                    .drop(rules.keepPerPodcast)
            }
            remove(older.filter(::mayGo), CleanupReason.OLDER_EPISODE)
        }
        if (rules.maxBytes > 0L) {
            var used = left.sumOf { it.bytes }
            // The latest download stays, even if it is over the limit on its own: it would be
            // loaded for nothing otherwise.
            val latest = left.maxByOrNull { it.completedAtMs }
            val gone = left
                .filter { it != latest && mayGo(it) }
                .sortedWith(compareByDescending<CleanupCandidate> { it.played }.thenBy { it.completedAtMs })
                .takeWhile { download ->
                    (used > rules.maxBytes).also { over -> if (over) used -= download.bytes }
                }
            remove(gone, CleanupReason.STORAGE_LIMIT)
        }
        return removals
    }
}
