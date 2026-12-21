// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.podcast.discover

import java.util.Locale

/** A top-level category of Apple's podcast directory (the ids its charts accept). */
enum class PodcastGenre(val appleId: Int, internal val names: List<String>) {
    NEWS(1489, listOf("News", "Business News", "Daily News", "Entertainment News", "News Commentary", "Politics", "Sports News", "Tech News", "News & Politics")),
    COMEDY(1303, listOf("Comedy", "Comedy Interviews", "Improv", "Stand-Up")),
    SOCIETY_CULTURE(1324, listOf("Society & Culture", "Documentary", "Personal Journals", "Philosophy", "Places & Travel", "Relationships")),
    SCIENCE(1533, listOf("Science", "Astronomy", "Chemistry", "Earth Sciences", "Life Sciences", "Mathematics", "Natural Sciences", "Nature", "Physics", "Social Sciences", "Science & Medicine")),
    SPORTS(1545, listOf("Sports", "Sports & Recreation", "Baseball", "Basketball", "Cricket", "Fantasy Sports", "Football", "Golf", "Hockey", "Rugby", "Running", "Soccer", "Swimming", "Tennis", "Volleyball", "Wilderness", "Wrestling")),
    TRUE_CRIME(1488, listOf("True Crime")),
    HISTORY(1487, listOf("History")),
    EDUCATION(1304, listOf("Education", "Courses", "How To", "Language Learning", "Self-Improvement")),
    KIDS_FAMILY(1305, listOf("Kids & Family", "Education for Kids", "Parenting", "Pets & Animals", "Stories for Kids")),
    BUSINESS(1321, listOf("Business", "Careers", "Entrepreneurship", "Investing", "Management", "Marketing", "Non-Profit")),
    TECHNOLOGY(1318, listOf("Technology")),
    MUSIC(1310, listOf("Music", "Music Commentary", "Music History", "Music Interviews")),
    HEALTH_FITNESS(1512, listOf("Health & Fitness", "Health", "Alternative Health", "Fitness", "Medicine", "Mental Health", "Nutrition", "Sexuality")),
    ARTS(1301, listOf("Arts", "Books", "Design", "Fashion & Beauty", "Food", "Performing Arts", "Visual Arts")),
    FICTION(1483, listOf("Fiction", "Comedy Fiction", "Drama", "Science Fiction")),
    TV_FILM(1309, listOf("TV & Film", "After Shows", "Film History", "Film Interviews", "Film Reviews", "TV Reviews")),
    LEISURE(1502, listOf("Leisure", "Games & Hobbies", "Animation & Manga", "Automotive", "Aviation", "Crafts", "Games", "Hobbies", "Home & Garden", "Video Games")),
    RELIGION_SPIRITUALITY(1314, listOf("Religion & Spirituality", "Buddhism", "Christianity", "Hinduism", "Islam", "Judaism", "Religion", "Spirituality")),
    GOVERNMENT(1511, listOf("Government", "Government & Organizations")),
    ;

    companion object {
        private val byName: Map<String, PodcastGenre> = buildMap {
            PodcastGenre.entries.forEach { genre -> genre.names.forEach { putIfAbsent(normalize(it), genre) } }
        }

        fun fromAppleId(id: Int?): PodcastGenre? = PodcastGenre.entries.firstOrNull { it.appleId == id }

        /**
         * Maps an `itunes:category` name (top level or subcategory, also the pre-2019 names)
         * to its genre. Feeds use Apple's English names regardless of their language.
         */
        fun fromCategoryName(name: String?): PodcastGenre? = name?.let { byName[normalize(it)] }

        private fun normalize(value: String) =
            value.trim().lowercase(Locale.ROOT).replace("&amp;", "&").replace(" and ", " & ")
    }
}
