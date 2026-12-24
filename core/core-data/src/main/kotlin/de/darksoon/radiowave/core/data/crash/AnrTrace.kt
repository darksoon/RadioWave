// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

/**
 * The useful part of Android's "not responding" dump: the main thread, and the threads it waits
 * for. The dump holds much more, among it threads named after the servers they talk to
 * ("OkHttp stream.example.com"). So nothing is filtered out here, only known lines get in.
 */
internal object AnrTrace {
    private const val MAX_LINES_PER_THREAD = 80
    private const val MAX_HOLDERS = 3

    private val HEADER = Regex("\"(.*)\" .*\\btid=(\\d+) ([A-Za-z ]+)")
    private val FRAME = Regex("at ([\\w.\$<>/-]+\\([\\w.\$ <>:-]*\\))")
    private val NATIVE = Regex("(?:native: )?#(\\d+) +pc +(?:0x)?([0-9a-fA-F]+) +(?:.*/)?([\\w.+@=!-]+)(.*)")
    private val NATIVE_FUNCTION = Regex("\\(([\\w:~<>*&, .\$()\\[\\]-]+\\+\\d+)\\)")
    private val LOCK = Regex(
        "- (waiting to lock|waiting on|locked|sleeping on) (?:<0x[0-9a-fA-F]+>|an unknown object)" +
            "(?: \\(a ([\\w.\$\\[\\]]+)\\))?(?: held by thread (\\d+))?",
    )

    private class Block(val tid: Int, val isMain: Boolean, val state: String) {
        val lines = ArrayList<String>()
        val waitsFor = ArrayList<Int>()
    }

    fun shorten(lines: Sequence<String>): List<String> {
        val blocks = LinkedHashMap<Int, Block>()
        var current: Block? = null
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) {
                current = null
                continue
            }
            if (line.startsWith('"')) {
                current = HEADER.matchEntire(line)?.let { match ->
                    val (name, tid, state) = match.destructured
                    Block(tid.toInt(), isMain = name == "main", state = state.trim())
                }
                // The first dump is the one of the hang; a later one repeats the numbers.
                current?.let { if (it.tid in blocks) current = null else blocks[it.tid] = it }
                continue
            }
            val block = current ?: continue
            if (block.lines.size < MAX_LINES_PER_THREAD) useful(line, block)?.let(block.lines::add)
        }
        val main = blocks.values.firstOrNull { it.isMain } ?: return emptyList()
        val shown = LinkedHashSet<Block>().apply { add(main) }
        var next = main.waitsFor.toList()
        while (next.isNotEmpty() && shown.size <= MAX_HOLDERS) {
            val holders = next.mapNotNull(blocks::get).filter(shown::add)
            next = holders.flatMap { it.waitsFor }
        }
        return shown.flatMap { block ->
            listOf("\"${if (block.isMain) "main" else "other"}\" tid=${block.tid} ${block.state}") + block.lines
        }
    }

    private fun useful(line: String, block: Block): String? {
        FRAME.matchEntire(line)?.let { return "    at ${it.groupValues[1]}" }
        LOCK.matchEntire(line)?.let { match ->
            val (what, type, holder) = match.destructured
            holder.toIntOrNull()?.let(block.waitsFor::add)
            return buildString {
                append("    - ").append(what)
                if (type.isNotEmpty()) append(" (a ").append(type).append(')')
                if (holder.isNotEmpty()) append(" held by thread ").append(holder)
            }
        }
        NATIVE.matchEntire(line)?.let { match ->
            // Only the library's name: the path contains a code that belongs to this device.
            val (number, pc, library, rest) = match.destructured
            val function = NATIVE_FUNCTION.find(rest)?.groupValues?.get(1)
            return "    #$number pc $pc $library" + if (function != null) " ($function)" else ""
        }
        return null
    }
}
