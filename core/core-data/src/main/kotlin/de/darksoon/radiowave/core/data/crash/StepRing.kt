// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.data.crash

import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicLongArray

/**
 * The last [size] steps with their time. No locks: a dying process must be able to read it
 * whatever the other threads are doing. Two threads adding at the same moment may at worst cost
 * one entry.
 */
internal class StepRing(private val size: Int = CrashDump.MAX_STEPS) {
    private val slots = AtomicLongArray(size)
    private val count = AtomicLong()

    fun add(step: CrashStep, atMs: Long) {
        val code = step.ordinal + 1L
        val value = (atMs shl CODE_BITS) or code
        val next = count.get()
        // A step that keeps repeating (a flapping network) must not push everything else out:
        // of such a run only the first and the latest stay.
        if (next >= 2 && codeAt(next - 1) == code && codeAt(next - 2) == code) {
            slots.set(((next - 1) % size).toInt(), value)
            return
        }
        slots.set((count.getAndIncrement() % size).toInt(), value)
    }

    /** Oldest first. */
    fun snapshot(): List<CrashDump.Step> {
        val end = count.get()
        val steps = ArrayList<CrashDump.Step>(size)
        for (index in maxOf(0L, end - size) until end) {
            val value = slots.get((index % size).toInt())
            val step = CrashStep.entries.getOrNull((value and CODE_MASK).toInt() - 1) ?: continue
            steps += CrashDump.Step(step.id, value shr CODE_BITS)
        }
        return steps
    }

    private fun codeAt(index: Long): Long = slots.get((index % size).toInt()) and CODE_MASK

    private companion object {
        const val CODE_BITS = 8
        const val CODE_MASK = 0xFFL
    }
}
