// SPDX-License-Identifier: GPL-3.0-or-later

package de.darksoon.radiowave.core.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.util.Log
import de.darksoon.radiowave.core.model.AlarmVolume

/**
 * Applies the alarm's volume and puts the user's volume back on "Off" (rules in
 * [AlarmVolume]): the media volume, or the alarm volume where the station plays as an alarm
 * sound ([AlarmSound]). The record lives in SharedPreferences, so it survives a snooze in
 * which the process may be killed.
 *
 * Android keeps a media volume per output (speaker, each kind of headphones) and only lets the
 * one in use be changed. When the output changes while the alarm rings, the volume of the one
 * left behind is parked and given back as soon as that output is in use again.
 */
object AlarmVolumeStore {
    private const val LOG_TAG = "RadioWaveAlarm"
    private const val PREFS = "alarm_volume"
    private const val KEY_PREVIOUS = "previous"
    private const val KEY_APPLIED = "applied"
    private const val KEY_STREAM = "stream"
    private const val KEY_OUTPUT = "output"
    private const val KEY_PARKED = "parked"
    private const val KEY_LEVEL = "level"

    /** [output]: the kind of device ([AudioDeviceInfo.getType]) the media volume belongs to. */
    private class Record(val stream: Int, val saved: AlarmVolume.Saved, val output: Int)

    /** Sets [stream] to [percent] of its maximum and remembers the volume it replaced. */
    fun apply(context: Context, percent: Int, stream: Int = AudioManager.STREAM_MUSIC) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        AlarmSound.restoreVolumeAfterwards = false
        // Snoozed with the other volume (e.g. an update in between): give that one back first.
        if (load(context)?.let { it.stream != stream } == true) restoreNow(context)
        runCatching {
            val output = currentOutput(context)
            val isMedia = stream == AudioManager.STREAM_MUSIC
            var pending = load(context)
            if (isMedia && pending != null && pending.output != output) {
                park(context, pending)
                pending = null
            }
            val pendingSaved = pending?.saved ?: if (isMedia) takeParked(context, output) else null
            val current = audio.getStreamVolume(stream)
            val saved = AlarmVolume.apply(current, audio.getStreamMaxVolume(stream), percent, pendingSaved)
            if (saved.applied != current) audio.setStreamVolume(stream, saved.applied, 0)
            save(context, Record(stream, saved, output))
            prefs(context).edit().putInt(KEY_LEVEL, saved.applied).apply()
        }.onFailure { Log.w(LOG_TAG, "Could not set the alarm volume", it) }
    }

    /**
     * The sound may have moved to another output. While the alarm rings ([ringing]): after a
     * device is gone ([disconnected]) whatever plays now is raised to the alarm's level;
     * headphones just connected keep their own volume, nobody wants the alarm's in the ears.
     * Otherwise only gives back what was parked.
     */
    fun onOutputChanged(context: Context, ringing: Boolean = true, disconnected: Boolean = true) {
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            val record = load(context)
            if (record == null) {
                giveBackParked(context, audio)
                return
            }
            // The alarm volume does not depend on the headphones.
            if (!ringing || record.stream != AudioManager.STREAM_MUSIC) return
            val output = currentOutput(context)
            val current = audio.getStreamVolume(record.stream)
            val level = prefs(context).getInt(KEY_LEVEL, record.saved.applied)
            if (output == record.output) {
                // Before Android 13 the output is a guess: better too loud than an alarm unheard.
                val isGuess = Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                if (!isGuess || !disconnected || current >= level) return
            } else {
                park(context, record)
            }
            val parked = takeParked(context, output)
            val saved = when {
                // Back on an output the alarm had already set.
                parked != null && current == parked.applied && (!disconnected || current >= level) -> parked
                disconnected && current < level -> {
                    audio.setStreamVolume(record.stream, level, 0)
                    AlarmVolume.Saved(previous = current, applied = level)
                }
                else -> AlarmVolume.Saved(previous = current, applied = current)
            }
            save(context, Record(record.stream, saved, output))
        }.onFailure { Log.w(LOG_TAG, "Could not follow the new output", it) }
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
            save(context, Record(record.stream, record.saved.copy(applied = min), record.output))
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
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        val record = load(context)
        runCatching {
            if (record != null) {
                forget(context)
                if (record.stream == AudioManager.STREAM_MUSIC && record.output != currentOutput(context)) {
                    park(context, record)
                } else {
                    giveBack(audio, record.stream, record.saved)
                }
            }
            giveBackParked(context, audio)
        }.onFailure { Log.w(LOG_TAG, "Could not restore the volume", it) }
    }

    private fun giveBack(audio: AudioManager, stream: Int, saved: AlarmVolume.Saved) {
        AlarmVolume.restoreTo(audio.getStreamVolume(stream), saved)?.let { audio.setStreamVolume(stream, it, 0) }
    }

    private fun giveBackParked(context: Context, audio: AudioManager) {
        takeParked(context, currentOutput(context))?.let { giveBack(audio, AudioManager.STREAM_MUSIC, it) }
    }

    private fun park(context: Context, record: Record) {
        if (record.saved.previous == record.saved.applied) return
        val others = parked(context).filterNot { it.startsWith("${record.output}:") }
        val entry = "${record.output}:${record.saved.previous}:${record.saved.applied}"
        prefs(context).edit().putStringSet(KEY_PARKED, (others + entry).toSet()).apply()
    }

    private fun takeParked(context: Context, output: Int): AlarmVolume.Saved? {
        val all = parked(context)
        val entry = all.firstOrNull { it.startsWith("$output:") } ?: return null
        prefs(context).edit().putStringSet(KEY_PARKED, all - entry).apply()
        val (previous, applied) = entry.split(':').drop(1).map { it.toIntOrNull() ?: return null }
        return AlarmVolume.Saved(previous, applied)
    }

    private fun parked(context: Context): Set<String> =
        prefs(context).getStringSet(KEY_PARKED, null).orEmpty()

    /** Media plays on headphones, a Bluetooth device or the like now, not on the phone itself. */
    fun isOnExternalOutput(context: Context): Boolean =
        currentOutput(context) != AudioDeviceInfo.TYPE_BUILTIN_SPEAKER

    /** Kind of the device media plays on now; the speaker when Android does not say. */
    private fun currentOutput(context: Context): Int {
        val audio = context.getSystemService(AudioManager::class.java) ?: return AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
        val routed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val media = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
            runCatching { audio.getAudioDevicesForAttributes(media) }.getOrNull().orEmpty()
        } else {
            emptyList()
        }
        val outputs = routed.ifEmpty { audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList() }
        return outputs.firstOrNull { it.type !in PHONE_OUTPUTS }?.type ?: AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
    }

    private val PHONE_OUTPUTS = setOf(
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
        AudioDeviceInfo.TYPE_TELEPHONY,
        // For calls only; often left over when headphones or a watch have gone.
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_REMOTE_SUBMIX,
    )

    private fun forget(context: Context) {
        prefs(context).edit().remove(KEY_PREVIOUS).remove(KEY_APPLIED).remove(KEY_STREAM).remove(KEY_OUTPUT)
            .remove(KEY_LEVEL).apply()
    }

    private fun load(context: Context): Record? {
        val prefs = prefs(context)
        if (!prefs.contains(KEY_PREVIOUS) || !prefs.contains(KEY_APPLIED)) return null
        return Record(
            // Records of older app versions are always about the media volume.
            stream = prefs.getInt(KEY_STREAM, AudioManager.STREAM_MUSIC),
            saved = AlarmVolume.Saved(prefs.getInt(KEY_PREVIOUS, 0), prefs.getInt(KEY_APPLIED, 0)),
            output = if (prefs.contains(KEY_OUTPUT)) prefs.getInt(KEY_OUTPUT, 0) else currentOutput(context),
        )
    }

    private fun save(context: Context, record: Record) {
        prefs(context).edit()
            .putInt(KEY_PREVIOUS, record.saved.previous)
            .putInt(KEY_APPLIED, record.saved.applied)
            .putInt(KEY_STREAM, record.stream)
            .putInt(KEY_OUTPUT, record.output)
            .apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
