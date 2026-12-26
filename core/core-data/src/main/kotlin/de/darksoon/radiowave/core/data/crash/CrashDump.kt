// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.CRC32

/**
 * What a process leaves behind for the next one: its last steps, and after an exception the
 * exception itself. Stays inside the app's private storage; the report is made from it later,
 * when there is time to clean it up ([CrashReport]).
 */
internal data class CrashDump(
    val pid: Int,
    /** Wall clock and uptime of the same moment (the crash, or the last step). */
    val wallMs: Long,
    val elapsedMs: Long,
    /** 0 and empty if the process ended before it knew them. */
    val versionCode: Long,
    val versionName: String,
    val playing: Boolean,
    val foreground: Boolean,
    val steps: List<Step>,
    /** The exception and its causes, outermost first; empty in the step file. */
    val errors: List<Error> = emptyList(),
) {
    data class Step(val id: String, val elapsedMs: Long)

    /** [frames] as in a stack trace, without the leading "at". */
    data class Error(val className: String, val message: String?, val frames: List<String>, val omittedFrames: Int)

    fun encode(): ByteArray {
        val bytes = ByteArrayOutputStream(INITIAL_BYTES)
        DataOutputStream(bytes).run {
            writeInt(pid)
            writeLong(wallMs)
            writeLong(elapsedMs)
            writeLong(versionCode)
            writeUTF(versionName)
            writeBoolean(playing)
            writeBoolean(foreground)
            writeInt(steps.size)
            steps.forEach { writeUTF(it.id); writeLong(it.elapsedMs) }
            writeInt(errors.size)
            errors.forEach { error ->
                writeUTF(error.className)
                writeBoolean(error.message != null)
                error.message?.let(::writeUTF)
                writeInt(error.frames.size)
                error.frames.forEach(::writeUTF)
                writeInt(error.omittedFrames)
            }
        }
        val payload = bytes.toByteArray()
        val out = ByteArrayOutputStream(payload.size + HEADER_BYTES)
        DataOutputStream(out).run {
            writeInt(MAGIC)
            writeInt(payload.size)
            writeLong(CRC32().apply { update(payload) }.value)
            write(payload)
        }
        return out.toByteArray()
    }

    companion object {
        const val MAX_STEPS = 150
        private const val MAGIC = 0x52574331 // "RWC1"
        private const val HEADER_BYTES = 16
        private const val INITIAL_BYTES = 2_048
        private const val MAX_BYTES = 512 * 1024
        private const val MAX_ERRORS = 5
        private const val MAX_FRAMES = 80
        private const val LAST_FRAMES = 20
        private const val MAX_MESSAGE = 1_000
        private const val MAX_NAME = 300

        /** Null for anything half-written or damaged: the process may have ended meanwhile. */
        fun decode(bytes: ByteArray): CrashDump? = try {
            DataInputStream(ByteArrayInputStream(bytes)).run {
                require(readInt() == MAGIC)
                val size = readInt()
                require(size in 0..MAX_BYTES)
                val crc = readLong()
                // A shorter dump over a longer one leaves its old end behind; not part of it.
                val payload = ByteArray(size).also(::readFully)
                require(CRC32().apply { update(payload) }.value == crc)
                DataInputStream(ByteArrayInputStream(payload)).readDump()
            }
        } catch (_: Exception) {
            null
        }

        private fun DataInputStream.readDump() = CrashDump(
            pid = readInt(),
            wallMs = readLong(),
            elapsedMs = readLong(),
            versionCode = readLong(),
            versionName = readUTF(),
            playing = readBoolean(),
            foreground = readBoolean(),
            steps = List(readInt().coerceIn(0, MAX_STEPS)) { Step(readUTF(), readLong()) },
            errors = List(readInt().coerceIn(0, MAX_ERRORS)) {
                Error(
                    className = readUTF(),
                    message = if (readBoolean()) readUTF() else null,
                    frames = List(readInt().coerceIn(0, MAX_FRAMES)) { readUTF() },
                    omittedFrames = readInt(),
                )
            },
        )

        /** [throwable] and its causes, cut to a size that is quick to write. */
        fun errorsOf(throwable: Throwable): List<Error> {
            val errors = ArrayList<Error>(MAX_ERRORS)
            var current: Throwable? = throwable
            while (current != null && errors.size < MAX_ERRORS) {
                val trace = current.stackTrace
                // A stack overflow has its reason at both ends.
                val shown = if (trace.size <= MAX_FRAMES) {
                    trace.toList()
                } else {
                    trace.take(MAX_FRAMES - LAST_FRAMES) + trace.takeLast(LAST_FRAMES)
                }
                errors += Error(
                    className = current.javaClass.name.take(MAX_NAME),
                    message = messageOf(current),
                    frames = shown.map { it.toString().take(MAX_NAME) },
                    omittedFrames = trace.size - shown.size,
                )
                // Causes can form a circle; MAX_ERRORS ends it.
                current = current.cause
            }
            return errors
        }

        /** An exception may compute its message, and that may fail as well. */
        private fun messageOf(throwable: Throwable): String? = try {
            throwable.message?.take(MAX_MESSAGE)
        } catch (_: Throwable) {
            null
        }
    }
}
