// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.update

/** Rules of "What's new": once after an update, never after a new installation. */
object WhatsNewPolicy {
    const val MAX_ITEMS = 6
    private const val MAX_EARLIER_ITEMS = 3

    private val FIRST_RECORDED_BEFORE = requireNotNull(AppVersion.parse("1.0.24"))
    private val OLDER = requireNotNull(AppVersion.parse("0.0"))

    /**
     * The version this app start was updated from, or null when it was not updated.
     *
     * @param last version of the previous app start; null before 1.0.25, which was the first to
     * record it.
     * @param updatedSinceInstall Android has updated the app at least once.
     * @param introductionDone the user has used the app before (not a new installation, app
     * data not deleted).
     * @param ran1024 1.0.24 has run on this device; without a recorded version that tells
     * 1.0.24 from anything older.
     */
    fun updatedFrom(
        last: String?,
        current: String,
        updatedSinceInstall: Boolean,
        introductionDone: Boolean,
        ran1024: Boolean,
    ): AppVersion? {
        if (!introductionDone) return null
        if (last == null) {
            return if (updatedSinceInstall) (if (ran1024) FIRST_RECORDED_BEFORE else OLDER) else null
        }
        val from = AppVersion.parse(last)?.release ?: return null
        val to = AppVersion.parse(current)?.release ?: return null
        return from.takeIf { it < to }
    }

    /**
     * What to show to someone coming from [from]: the newest version first, then up to three
     * things from versions they skipped. Null (nothing known) shows the newest version only.
     */
    fun <T> select(items: List<T>, from: AppVersion?, versionOf: (T) -> AppVersion): List<T> {
        val newest = items.maxOfOrNull(versionOf) ?: return emptyList()
        if (from != null && from >= newest) return emptyList()
        val (current, before) = items.partition { versionOf(it) == newest }
        val skipped = if (from == null) emptyList() else before.filter { versionOf(it) > from }.take(MAX_EARLIER_ITEMS)
        return current.take(MAX_ITEMS - skipped.size) + skipped
    }
}
