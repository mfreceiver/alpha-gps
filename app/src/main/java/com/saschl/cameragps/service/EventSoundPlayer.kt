package com.saschl.cameragps.service

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.SystemClock
import com.saschl.cameragps.utils.PreferencesManager
import timber.log.Timber

enum class TransmissionSoundEvent {
    LOCATION_ACQUIRED,
    LOCATION_INVALID,
    CAMERA_CONNECTED,
    CAMERA_DISCONNECTED,
}

/**
 * Plays one built-in tone per event. An event is either on (the default tone) or off (silent);
 * there is no custom sound any more (v0.15.0).
 */
internal class EventSoundPlayer(
    private val context: Context,
) {
    private val toneGenerator = runCatching {
        ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80)
    }.onFailure { error ->
        Timber.e(error, "Failed to initialize tone generator")
    }.getOrNull()

    private val lastPlayedAtMs = mutableMapOf<TransmissionSoundEvent, Long>()

    fun play(event: TransmissionSoundEvent) {
        if (!PreferencesManager.isTransmissionEventSoundsEnabled(context)) return
        if (!PreferencesManager.isTransmissionEventEnabled(context, event)) return

        val now = SystemClock.elapsedRealtime()
        val lastPlayed = lastPlayedAtMs[event] ?: 0L
        if (now - lastPlayed < cooldownMs(event)) return

        if (playTone(event)) {
            lastPlayedAtMs[event] = now
        }
    }

    fun release() {
        toneGenerator?.release()
    }

    private fun playTone(event: TransmissionSoundEvent): Boolean {
        return toneGenerator?.startTone(toneFor(event), durationMs(event)) ?: false
    }

    private fun toneFor(event: TransmissionSoundEvent): Int = when (event) {
        TransmissionSoundEvent.LOCATION_ACQUIRED -> ToneGenerator.TONE_PROP_ACK
        TransmissionSoundEvent.LOCATION_INVALID -> ToneGenerator.TONE_PROP_NACK
        TransmissionSoundEvent.CAMERA_CONNECTED -> ToneGenerator.TONE_PROP_BEEP
        TransmissionSoundEvent.CAMERA_DISCONNECTED -> ToneGenerator.TONE_PROP_BEEP2
    }

    private fun durationMs(event: TransmissionSoundEvent): Int = when (event) {
        TransmissionSoundEvent.LOCATION_ACQUIRED -> 120
        TransmissionSoundEvent.LOCATION_INVALID -> 160
        TransmissionSoundEvent.CAMERA_CONNECTED -> 100
        TransmissionSoundEvent.CAMERA_DISCONNECTED -> 180
    }

    private fun cooldownMs(event: TransmissionSoundEvent): Long = when (event) {
        TransmissionSoundEvent.LOCATION_ACQUIRED -> 1_500L
        TransmissionSoundEvent.LOCATION_INVALID -> 30_000L
        TransmissionSoundEvent.CAMERA_CONNECTED -> 1_500L
        TransmissionSoundEvent.CAMERA_DISCONNECTED -> 3_000L
    }
}
