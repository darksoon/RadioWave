// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * A user-defined group of favorites ("Car", "Work", "Sleep" ...). A favorite belongs to at
 * most one folder; favorites without a folder stay visible under "All" as before.
 */
data class FavoriteFolder(
    val id: Long,
    val name: String,
    val sortOrder: Int = 0,
) {
    companion object {
        /** Long enough for "Morning commute", short enough for a chip and an Android Auto row. */
        const val MAX_NAME_LENGTH = 40

        private val WHITESPACE = Regex("\\s+")

        /**
         * Trims, collapses inner whitespace (incl. line breaks) and caps the length.
         * Returns null when nothing is left — such a name is never stored.
         */
        fun normalizeName(raw: String): String? =
            truncate(raw.replace(WHITESPACE, " ").trim()).trim().takeIf { it.isNotEmpty() }

        /** Caps at [MAX_NAME_LENGTH] without cutting an emoji (surrogate pair) in half. */
        fun truncate(name: String): String {
            if (name.length <= MAX_NAME_LENGTH) return name
            val end = if (Character.isHighSurrogate(name[MAX_NAME_LENGTH - 1])) MAX_NAME_LENGTH - 1 else MAX_NAME_LENGTH
            return name.substring(0, end)
        }

        /** The one comparison key for "same folder name" (create, rename, import). */
        fun nameKey(name: String): String = name.lowercase(java.util.Locale.ROOT)
    }
}

/** One folder together with its favorites, in favorites display order. */
data class FavoriteFolderGroup(
    val folder: FavoriteFolder,
    val stations: List<Station>,
)

/**
 * Favorites split by folder: [folders] in folder order (empty folders included), [unfiled]
 * holds every favorite without a folder (or pointing to a folder that no longer exists).
 */
data class GroupedFavorites(
    val folders: List<FavoriteFolderGroup> = emptyList(),
    val unfiled: List<Station> = emptyList(),
) {
    val hasFolders: Boolean get() = folders.isNotEmpty()

    companion object {
        /**
         * Groups [favorites] (already in display order) by [assignments] (station uuid →
         * folder id). Assignments to unknown folders count as unfiled, so a stale id can
         * never hide a favorite.
         */
        fun from(
            favorites: List<Station>,
            folders: List<FavoriteFolder>,
            assignments: Map<String, Long>,
        ): GroupedFavorites {
            val knownIds = folders.mapTo(HashSet()) { it.id }
            val byFolder = favorites.groupBy { station ->
                assignments[station.uuid]?.takeIf { it in knownIds }
            }
            return GroupedFavorites(
                folders = folders
                    .sortedWith(compareBy<FavoriteFolder> { it.sortOrder }.thenBy { it.id })
                    .map { folder -> FavoriteFolderGroup(folder, byFolder[folder.id].orEmpty()) },
                unfiled = byFolder[null].orEmpty(),
            )
        }
    }
}
