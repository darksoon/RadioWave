// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.model

/**
 * Saved songs as a file for playlist transfer services and as text for sharing.
 *
 * The CSV uses the column names of Soundiiz's example file (`title,artist`); TuneMyMusic
 * recognizes the same names. UTF-8 with byte order mark like that example, so umlauts also
 * survive in Excel.
 */
object SavedTracksExport {

    private const val BYTE_ORDER_MARK = "\uFEFF"
    private const val LINE_END = "\r\n"
    private val LINE_BREAKS = Regex("[\\r\\n\\t]+")

    // Spreadsheets run cells starting with these as formulas (also the full-width forms).
    private const val FORMULA_START = "=+\\-@＝＋－＠"
    private val STARTS_LIKE_FORMULA = Regex("^[$FORMULA_START]")

    // A spreadsheet set to ";" (e.g. German Excel) splits a cell there, even inside quotes.
    private val FORMULA_AFTER_SEMICOLON = Regex("(;[\\s\"]*)(?=[$FORMULA_START])")

    fun toCsv(tracks: List<SavedTrack>): String = buildString {
        append(BYTE_ORDER_MARK)
        append("title,artist").append(LINE_END)
        tracks.forEach { track ->
            append(cell(track.title)).append(',').append(cell(track.artist.orEmpty())).append(LINE_END)
        }
    }

    /** One "Artist - Title" per line, the form transfer services also accept as pasted text. */
    fun toText(tracks: List<SavedTrack>): String =
        tracks.joinToString("\n") { track ->
            listOfNotNull(track.artist, track.title).joinToString(" - ") { it.replace(LINE_BREAKS, " ").trim() }
        }

    /**
     * Always quoted, quotes doubled (RFC 4180). The titles come from foreign stations: text a
     * spreadsheet would run as a formula gets a leading apostrophe.
     */
    private fun cell(value: String): String {
        val text = value.trim()
            .replace(STARTS_LIKE_FORMULA) { "'" + it.value }
            .replace(FORMULA_AFTER_SEMICOLON) { it.value + "'" }
        return "\"" + text.replace("\"", "\"\"") + "\""
    }
}
