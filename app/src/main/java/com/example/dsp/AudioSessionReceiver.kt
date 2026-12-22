package com.example.dsp

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.util.Log
import com.example.service.BassAiEngineHub

private const val TAG = "AudioSessionReceiver"

/**
 * Listens for Spotify, YouTube, and user-selected media apps opening/closing
 * dedicated Android audio effect control sessions.
 */
class AudioSessionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        when (action) {
            AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR_BAD_VALUE)
                val packageName = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME).orEmpty()
                if (sessionId != AudioEffect.ERROR_BAD_VALUE && packageName.isNotBlank()) {
                    Log.d(TAG, "Audio session OPENED: pkg=$packageName session=$sessionId")
                    BassAiEngineHub.onAudioSessionOpened(context.applicationContext, packageName, sessionId)
                }
            }
            AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR_BAD_VALUE)
                val packageName = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME).orEmpty()
                if (sessionId != AudioEffect.ERROR_BAD_VALUE) {
                    Log.d(TAG, "Audio session CLOSED: pkg=$packageName session=$sessionId")
                    BassAiEngineHub.onAudioSessionClosed(context.applicationContext, packageName, sessionId)
                }
            }
            "com.spotify.music.metadatachanged",
            "com.android.music.metadatachanged" -> {
                val track = intent.getStringExtra("track") ?: intent.getStringExtra("title")
                val artist = intent.getStringExtra("artist").orEmpty()
                val sourceApp = if (action.startsWith("com.spotify")) "Spotify" else "Reproductor"
                if (!track.isNullOrBlank()) {
                    Log.d(TAG, "Track metadata broadcast: $artist - $track ($sourceApp)")
                    BassAiEngineHub.onTrackMetadataDetected(
                        context = context.applicationContext,
                        title = track,
                        artist = artist,
                        sourceAppName = sourceApp
                    )
                }
            }
        }
    }
}
