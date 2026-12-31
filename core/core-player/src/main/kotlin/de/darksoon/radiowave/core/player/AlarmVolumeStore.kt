// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioManager
import android.util.Log
import de.darksoon.radiowave.core.model.AlarmVolume

/**
 * Applies the alarm's volume and puts the user's volume back on "Off" (rules in
 * [AlarmVolume]): the media volume, or the alarm volume where the station plays as an alarm
 * sound ([AlarmSound]). The record lives in SharedPreferences, so it survives a snooze in
 * which the process may be killed.
 */
object AlarmVolumeStore {
    private const val LOG_TAG = "RadioWaveAlarm"
    private const val PREFS = "alarm_volume"
    private const val KEY_PREVIOUS = "previous"
    private const val KEY_APPLIED = "applied"
    private const val KEY_STREAM = "stream"

    private class Record(val stream: Int, val saved: AlarmVolume.Saved)

    /** Sets [stream] to [percent] of its maximum and remembers the volume it replaced. */
    fun apply(context: Context, percent: Int, stream: Int = AudioManager.STREAM_MUSIC) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        AlarmSound.restoreVolumeAfterwards = false
        // Snoozed with the other volume (e.g. an update in between): give that one back first.
        if (load(context)?.let { it.stream != stream } == true) restoreNow(context)
        runCatching {
            val current = audio.getStreamVolume(stream)
            val saved = AlarmVolume.apply(current, audio.getStreamMaxVolume(stream), percent, load(context)?.saved)
            if (saved.applied != current) audio.setStreamVolume(stream, saved.applied, 0)
            save(context, Record(stream, saved))
        }.onFailure { Log.w(LOG_TAG, "Could not set the alarm volume", it) }
    }

    /**
     * The alarm's station moved to another output while it rings (headphones gone). Android keeps
     * a volume per output: raise this one to the alarm's level too, and give this one back later.
     */
    fun onOutputChanged(context: Context) {
        val record = load(context) ?: return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val current = audio.getStreamVolume(record.stream)
            if (current > record.saved.applied) return
            // The alarm volume does not depend on the headphones: nothing has changed then.
            if (current == record.saved.applied && record.stream != AudioManager.STREAM_MUSIC) return
            if (current < record.saved.applied) audio.setStreamVolume(record.stream, record.saved.applied, 0)
            save(context, Record(record.stream, record.saved.copy(previous = current)))
        }.onFailure { Log.w(LOG_TAG, "Could not raise the volume of the new output", it) }
    }

    /**
     * The fallback tone rings at the alarm volume: at least [minFraction] of the maximum, so it
     * wakes even with a low setting. A volume the user changed meanwhile stays.
     */
    fun raiseForTone(context: Context, minFraction: Float) {
        val record = load(context)?.takeIf { it.stream == AudioManager.STREAM_ALARM } ?: return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val current = audio.getStreamVolume(record.stream)
            val min = (audio.getStreamMaxVolume(record.stream) * minFraction).toInt().coerceAtLeast(1)
            if (current != record.saved.applied || current >= min) return
            audio.setStreamVolume(record.stream, min, 0)
            save(context, Record(record.stream, record.saved.copy(applied = min)))
        }.onFailure { Log.w(LOG_TAG, "Could not raise the alarm volume", it) }
    }

    /**
     * The alarm is over ("Off", dismissed, timed out, snooze cancelled): back to the user's
     * volume unless they changed it meanwhile ([AlarmVolume.restoreTo]); forgets the record.
     * If the station keeps playing as an alarm sound, only once that ends: otherwise it would
     * suddenly play at the phone's alarm volume.
     */
    fun restore(context: Context) {
        if (AlarmSound.inUse && load(context)?.stream == AudioManager.STREAM_ALARM) {
            AlarmSound.restoreVolumeAfterwards = true
            return
        }
        restoreNow(context)
    }

    /**
     * At process start, before anything can ring: the process ended while an alarm was on, so
     * nobody gave the volume back. A pending snooze still needs the record.
     */
    fun restoreLeftover(context: Context) {
        if (AlarmScheduler.snoozedUntil(context) == null) restoreNow(context)
    }

    private fun restoreNow(context: Context) {
        val record = load(context) ?: return
        prefs(context).edit().clear().apply()
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            AlarmVolume.restoreTo(audio.getStreamVolume(record.stream), record.saved)
                ?.let { audio.setStreamVolume(record.stream, it, 0) }
        }.onFailure { Log.w(LOG_TAG, "Could not restore the volume", it) }
    }

    private fun load(context: Context): Record? {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_PREVIOUS) || !prefs.contains(KEY_APPLIED)) return null
        return Record(
            // Records of older app versions are always about the media volume.
            stream = prefs.getInt(KEY_STREAM, AudioManager.STREAM_MUSIC),
            saved = AlarmVolume.Saved(prefs.getInt(KEY_PREVIOUS, 0), prefs.getInt(KEY_APPLIED, 0)),
        )
    }

    private fun save(context: Context, record: Record) {
        prefs(context).edit()
            .putInt(KEY_PREVIOUS, record.saved.previous)
            .putInt(KEY_APPLIED, record.saved.applied)
            .putInt(KEY_STREAM, record.stream)
            .apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
