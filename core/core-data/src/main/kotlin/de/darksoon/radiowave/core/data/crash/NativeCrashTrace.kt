// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

/**
 * Reads the crashed thread out of the native crash data of Android 12 and newer (a protocol
 * buffer, AOSP `debuggerd/proto/tombstone.proto`). It also holds memory contents, open files and
 * log lines; those are skipped unread. Reads the few fields itself instead of adding a library.
 */
internal object NativeCrashTrace {
    private const val MAX_FRAMES = 64

    fun read(bytes: ByteArray): List<String> = try {
        parse(bytes)
    } catch (_: IllegalArgumentException) {
        emptyList()
    }

    private class Thread(val id: Long, val frames: List<String>)

    private fun parse(bytes: ByteArray): List<String> {
        var crashedTid = 0L
        var signal: String? = null
        var abort: String? = null
        val causes = ArrayList<String>()
        val threads = ArrayList<Thread>()
        Reader(bytes).forEachField { field, value ->
            when (field) {
                6 -> crashedTid = value.number()
                10 -> signal = readSignal(value.message())
                14 -> abort = value.text()
                15 -> value.message().forEachField { inner, text -> if (inner == 1) causes += text.text() }
                16 -> threads += readThread(value.message())
            }
        }
        val frames = threads.firstOrNull { it.id == crashedTid }?.frames.orEmpty()
        return listOfNotNull(signal) +
            listOfNotNull(abort?.takeIf { it.isNotBlank() }?.let { "Abort message: ${CrashTextFilter.clean(it)}" }) +
            causes.take(3).map { "Cause: ${CrashTextFilter.clean(it)}" } +
            frames
    }

    private fun readSignal(reader: Reader): String {
        var name = ""
        var code = ""
        reader.forEachField { field, value ->
            when (field) {
                2 -> name = value.text()
                4 -> code = value.text()
            }
        }
        return "Signal ${word(name)} ${word(code)}".trim()
    }

    /** A map entry: 1 = thread id, 2 = thread. */
    private fun readThread(entry: Reader): Thread {
        var id = 0L
        val frames = ArrayList<String>()
        entry.forEachField { field, value ->
            when (field) {
                1 -> id = value.number()
                2 -> value.message().forEachField { inner, frame ->
                    if (inner == 4 && frames.size < MAX_FRAMES) frames += readFrame(frames.size, frame.message())
                }
            }
        }
        return Thread(id, frames)
    }

    private fun readFrame(index: Int, reader: Reader): String {
        var pc = 0L
        var function = ""
        var offset = 0L
        var file = ""
        reader.forEachField { field, value ->
            when (field) {
                1 -> pc = value.number()
                4 -> function = value.text()
                5 -> offset = value.number()
                6 -> file = value.text()
            }
        }
        // Only the library's name: the path contains a code that belongs to this device.
        val library = word(file.substringAfterLast('/')).ifEmpty { "<unknown>" }
        val name = function.replace(NOT_IN_A_FUNCTION, "").take(MAX_FUNCTION)
        return "    #%02d pc %016x %s".format(java.util.Locale.ROOT, index, pc, library) +
            if (name.isEmpty()) "" else " ($name+$offset)"
    }

    private fun word(text: String): String = text.replace(NOT_IN_A_WORD, "").take(MAX_WORD)

    private const val MAX_FUNCTION = 200
    private const val MAX_WORD = 80
    private val NOT_IN_A_FUNCTION = Regex("[^\\w:~<>*&, .\$()\\[\\]-]")
    private val NOT_IN_A_WORD = Regex("[^\\w.+@=!-]")

    /** One field's value: a number, or a range of [bytes]. */
    private class Value(private val number: Long, private val bytes: ByteArray?, private val from: Int, private val to: Int) {
        fun number(): Long = number
        fun text(): String = bytes?.let { String(it, from, to - from, Charsets.UTF_8) }.orEmpty()
        fun message(): Reader = Reader(requireNotNull(bytes), from, to)
    }

    private class Reader(private val bytes: ByteArray, private var at: Int = 0, private val end: Int = bytes.size) {
        fun forEachField(action: (field: Int, value: Value) -> Unit) {
            while (at < end) {
                val tag = varint()
                val field = (tag ushr 3).toInt()
                when ((tag and 7).toInt()) {
                    0 -> action(field, Value(varint(), null, 0, 0))
                    1 -> skip(8)
                    2 -> {
                        val length = varint()
                        require(length in 0..(end - at).toLong())
                        val from = at
                        at += length.toInt()
                        action(field, Value(0, bytes, from, at))
                    }
                    5 -> skip(4)
                    else -> throw IllegalArgumentException("unknown field type")
                }
            }
        }

        private fun skip(count: Int) {
            require(count <= end - at)
            at += count
        }

        private fun varint(): Long {
            var result = 0L
            var shift = 0
            while (true) {
                require(at < end && shift < 64)
                val byte = bytes[at++].toInt()
                result = result or ((byte and 0x7F).toLong() shl shift)
                if (byte and 0x80 == 0) return result
                shift += 7
            }
        }
    }
}
