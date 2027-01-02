// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.backup.sync

import de.darksoon.radiowave.core.model.SavedTrack
import de.darksoon.radiowave.core.model.Station
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class SyncMergeTest {

    private fun fav(id: String, folder: String? = null, name: String = id) =
        SyncFavorite(Station(uuid = id, name = name, streamUrl = "https://example.org/$id", addedAt = 1), folder)

    private fun favorites(vararg ids: String) = SyncDocument(favorites = ids.map { fav(it) })
    private fun episode(guid: String, position: Long, at: Long, played: Boolean = false) =
        SyncEpisode("https://example.org/f", guid, guid, "https://example.org/$guid.mp3", positionMs = position, played = played, updatedAtMs = at)
    private fun podcast(vararg episodes: SyncEpisode, queue: List<SyncEpisode> = emptyList()) = SyncDocument(
        podcasts = listOf(SyncPodcast("https://example.org/f", "F")), episodes = episodes.toList(), upNext = queue.map { it.ref },
    )

    private fun SyncDocument.ids() = favorites.map { it.station.uuid }
    private fun base(document: SyncDocument) = SyncBase(document, document)

    @Test
    fun `joining keeps everything of both`() {
        val merged = SyncMerge.merge(null, favorites("a", "b"), favorites("c", "b"))
        assertEquals(setOf("a", "b", "c"), merged.ids().toSet())
    }

    @Test
    fun `deletions of both sides count and nothing comes back`() {
        val old = base(favorites("a", "b", "c", "d"))
        assertEquals(listOf("b", "d"), SyncMerge.merge(old, favorites("b", "c", "d"), favorites("a", "b", "d")).ids())
    }

    @Test
    fun `a change beats a deletion`() {
        val old = base(favorites("a"))
        val renamed = SyncDocument(favorites = listOf(fav("a", name = "New")))
        assertEquals(renamed, SyncMerge.merge(old, SyncDocument(), renamed))
        assertEquals(renamed, SyncMerge.merge(old, renamed, SyncDocument()))
    }

    @Test
    fun `an entry this device could not store is not deleted for the others`() {
        val old = SyncBase(local = favorites("a"), remote = favorites("a", "blocked"))
        assertEquals(listOf("a", "blocked", "new"), SyncMerge.merge(old, favorites("a", "new"), favorites("a", "blocked")).ids())
    }

    @Test
    fun `moving here and adding there both survive`() {
        val old = base(favorites("a", "b", "c"))
        assertEquals(listOf("c", "a", "b", "x"), SyncMerge.merge(old, favorites("c", "a", "b"), favorites("a", "b", "x", "c")).ids())
        assertEquals(listOf("c", "a", "x", "b"), SyncMerge.merge(old, favorites("a", "x", "b", "c"), favorites("c", "a", "b")).ids())
    }

    @Test
    fun `a folder deleted there stays while it is used here`() {
        val old = base(SyncDocument(folders = listOf("Car"), favorites = listOf(fav("a"))))
        val merged = SyncMerge.merge(old, old.local.copy(favorites = listOf(fav("a", "Car"))), SyncDocument(favorites = listOf(fav("a"))))
        assertEquals(listOf("Car"), merged.folders)
        assertEquals("Car", merged.favorites.single().folder)
    }

    @Test
    fun `later progress wins, unchanged progress never does`() {
        val old = base(podcast(episode("e", 10, at = 100)))
        fun merged(local: SyncEpisode, remote: SyncEpisode) = SyncMerge.merge(old, podcast(local), podcast(remote)).episodes.single()
        assertEquals(50L, merged(episode("e", 50, 300), episode("e", 20, 200)).positionMs)
        assertEquals(20L, merged(episode("e", 50, 150), episode("e", 20, 200)).positionMs)
        // The clock of the other device is behind: its change counts all the same.
        assertEquals(20L, merged(episode("e", 10, 100), episode("e", 20, 5)).positionMs)
    }

    @Test
    fun `unfollowing takes progress and queue along`() {
        val e = episode("e", 10, 100)
        val old = base(podcast(e, queue = listOf(e)))
        assertEquals(SyncDocument(), SyncMerge.merge(old, old.local, SyncDocument()))
    }

    @Test
    fun `settings follow the device that changed them`() {
        fun settings(a: Int, b: Int) = SyncDocument(settings = mapOf("a" to JsonPrimitive(a), "b" to JsonPrimitive(b)))
        assertEquals(settings(2, 3), SyncMerge.merge(base(settings(1, 1)), settings(2, 1), settings(1, 3)))
        assertEquals(settings(1, 3), SyncMerge.merge(null, settings(2, 1), settings(1, 3)))
    }

    /** Three devices change things at random and sync in random order; afterwards all are equal. */
    @Test
    fun `random changes on three devices end in the same state`() = repeat(3_000) { seed ->
        val random = Random(seed)
        var box: SyncDocument? = null
        val locals = MutableList(3) { change(SyncDocument(), random) }
        val bases = MutableList<SyncBase?>(3) { null }
        fun sync(device: Int) {
            val before = locals[device]
            val merged = box?.let { SyncMerge.merge(bases[device], before, it) } ?: before
            val base = bases[device]
            if (base != null) {
                (before.ids() - base.local.ids().toSet()).forEach { assertTrue("seed $seed: $it lost", it in merged.ids()) }
                (base.local.ids() - before.ids().toSet()).filter { id -> box!!.favorites.find { it.station.uuid == id } == base.remote.favorites.find { it.station.uuid == id } }
                    .forEach { assertTrue("seed $seed: $it came back", it !in merged.ids()) }
            }
            assertEquals("seed $seed", merged.ids().distinct(), merged.ids())
            assertTrue("seed $seed", merged.favorites.mapNotNull { it.folder?.lowercase() }.all { it in merged.folders.map(String::lowercase) })
            box = merged
            locals[device] = merged
            bases[device] = base(merged)
            assertEquals("seed $seed: not stable", merged, SyncMerge.merge(bases[device], merged, merged))
        }
        repeat(12) {
            val device = random.nextInt(3)
            if (random.nextInt(3) > 0) locals[device] = change(locals[device], random)
            if (random.nextBoolean()) sync(device)
        }
        repeat(2) { (0..2).forEach(::sync) }
        assertEquals("seed $seed", locals[0], locals[1])
        assertEquals("seed $seed", locals[1], locals[2])
    }

    private fun change(from: SyncDocument, random: Random): SyncDocument {
        var d = from
        repeat(random.nextInt(1, 4)) {
            val id = "s${random.nextInt(8)}"
            val folder = listOf("Car", "car", "Work", "Home").random(random)
            d = when (random.nextInt(8)) {
                0, 1 -> if (id in d.ids()) d else d.copy(favorites = d.favorites + fav(id))
                2 -> d.copy(favorites = d.favorites.filter { it.station.uuid != id })
                3 -> d.copy(favorites = d.favorites.shuffled(random))
                4 -> {
                    val known = d.folders.find { it.equals(folder, ignoreCase = true) }
                    d.copy(
                        folders = if (known == null) d.folders + folder else d.folders,
                        favorites = d.favorites.map { if (it.station.uuid == id) it.copy(folder = known ?: folder) else it },
                    )
                }
                5 -> d.copy(
                    folders = d.folders.filterNot { it.equals(folder, ignoreCase = true) },
                    favorites = d.favorites.map { if (it.folder.equals(folder, ignoreCase = true)) it.copy(folder = null) else it },
                )
                6 -> d.copy(
                    songs = (d.songs.filter { it.id != id } + SavedTrack(id, id, null, "S", random.nextLong(100)))
                        .sortedWith(compareByDescending<SavedTrack> { it.savedAt }.thenBy { it.id }),
                )
                else -> d.copy(settings = (d.settings + ("k${random.nextInt(3)}" to JsonPrimitive(random.nextInt(5)))).toSortedMap())
            }
        }
        return d
    }
}
