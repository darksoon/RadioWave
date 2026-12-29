// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model.update

/**
 * A version name such as "1.0.25", compared number by number (1.0.9 < 1.0.10). A name with a
 * suffix ("1.0.25-rc1") comes before the finished version of the same number.
 */
class AppVersion private constructor(
    private val numbers: List<Int>,
    private val suffix: String?,
) : Comparable<AppVersion> {

    /** The same version without its suffix. */
    val release: AppVersion get() = if (suffix == null) this else AppVersion(numbers, null)

    val isPreRelease: Boolean get() = suffix != null

    override fun compareTo(other: AppVersion): Int {
        for (index in 0 until maxOf(numbers.size, other.numbers.size)) {
            val order = (numbers.getOrElse(index) { 0 }).compareTo(other.numbers.getOrElse(index) { 0 })
            if (order != 0) return order
        }
        return when {
            suffix == other.suffix -> 0
            suffix == null -> 1
            other.suffix == null -> -1
            else -> suffix.compareTo(other.suffix)
        }
    }

    override fun equals(other: Any?): Boolean = other is AppVersion && compareTo(other) == 0

    override fun hashCode(): Int = 31 * numbers.dropLastWhile { it == 0 }.hashCode() + suffix.hashCode()

    override fun toString(): String = numbers.joinToString(".") + suffix?.let { "-$it" }.orEmpty()

    companion object {
        private val PATTERN = Regex("[vV]?(\\d{1,9}(?:\\.\\d{1,9}){1,3})(?:-([0-9A-Za-z.-]{1,40}))?")

        /** Null when [raw] is no version name (a leading "v" as in release tags is fine). */
        fun parse(raw: String?): AppVersion? {
            val match = PATTERN.matchEntire(raw.orEmpty().trim()) ?: return null
            return AppVersion(
                numbers = match.groupValues[1].split('.').map { it.toInt() },
                suffix = match.groupValues[2].lowercase().ifEmpty { null },
            )
        }
    }
}
