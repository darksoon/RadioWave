// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.auto

import android.content.Context
import android.media.AudioManager
import android.util.Log
import de.darksoon.radiowave.core.model.AlarmVolume

/**
 * Applies the alarm's media volume and puts the user's volume back on "Off"
 * (rules in [AlarmVolume]). The record lives in SharedPreferences, so it survives a snooze
 * in which the process may be killed.
 */
internal object AlarmVolumeStore {
    private const val LOG_TAG = "RadioWaveAlarm"
    private const val PREFS = "alarm_volume"
    private const val KEY_PREVIOUS = "previous"
    private const val KEY_APPLIED = "applied"

    /** Sets STREAM_MUSIC to [percent] of its maximum and remembers the volume it replaced. */
    fun apply(context: Context, percent: Int) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val stream = AudioManager.STREAM_MUSIC
            val current = audio.getStreamVolume(stream)
            val saved = AlarmVolume.apply(current, audio.getStreamMaxVolume(stream), percent, load(context))
            if (saved.applied != current) audio.setStreamVolume(stream, saved.applied, 0)
            save(context, saved)
        }.onFailure { Log.w(LOG_TAG, "Could not set the alarm volume", it) }
    }

    /** "Off": back to the user's volume unless they changed it meanwhile; forgets the record. */
    fun restore(context: Context) {
        val saved = load(context) ?: return
        clear(context)
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val stream = AudioManager.STREAM_MUSIC
            AlarmVolume.restoreTo(audio.getStreamVolume(stream), saved)
                ?.let { audio.setStreamVolume(stream, it, 0) }
        }.onFailure { Log.w(LOG_TAG, "Could not restore the media volume", it) }
    }

    /** The alarm ended without "Off" (dismissed, radio stopped elsewhere): keep the volume. */
    fun clear(context: Context) {
        prefs(context).edit().clear().apply()
    }

    private fun load(context: Context): AlarmVolume.Saved? {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_PREVIOUS) || !prefs.contains(KEY_APPLIED)) return null
        return AlarmVolume.Saved(prefs.getInt(KEY_PREVIOUS, 0), prefs.getInt(KEY_APPLIED, 0))
    }

    private fun save(context: Context, saved: AlarmVolume.Saved) {
        prefs(context).edit()
            .putInt(KEY_PREVIOUS, saved.previous)
            .putInt(KEY_APPLIED, saved.applied)
            .apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
