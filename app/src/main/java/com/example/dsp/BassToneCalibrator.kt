package com.example.dsp

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

private const val TAG = "BassToneCalibrator"

data class ToneCalibrationState(
    val selectedFrequencyHz: Int = 55,
    val activeFrequencyHz: Int? = null,
    val isPlaying: Boolean = false,
    val progress: Float = 0f,
    val remainingSeconds: Float = 0f
)

/**
 * Clean studio sine-wave bass generator (35 Hz, 55 Hz, 80 Hz, 120 Hz) for 3-second acoustic
 * calibration of headphones and Bluetooth speakers. Uses raised-cosine fade-in/out envelopes
 * to eliminate clicks and pops, running off the main thread.
 */
class BassToneCalibrator {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val trackLock = Any()

    private var playbackJob: Job? = null
    private var activeTrack: AudioTrack? = null

    private val _state = MutableStateFlow(ToneCalibrationState())
    val state: StateFlow<ToneCalibrationState> = _state.asStateFlow()

    fun selectFrequency(frequencyHz: Int) {
        if (frequencyHz !in SUPPORTED_FREQUENCIES_HZ) return
        _state.value = _state.value.copy(selectedFrequencyHz = frequencyHz)
    }

    fun playTone(frequencyHz: Int = _state.value.selectedFrequencyHz, durationMs: Long = DEFAULT_DURATION_MS) {
        val safeFreq = frequencyHz.coerceIn(20, 200)
        stop()

        _state.value = _state.value.copy(
            selectedFrequencyHz = safeFreq,
            activeFrequencyHz = safeFreq,
            isPlaying = true,
            progress = 0f,
            remainingSeconds = durationMs / 1000f
        )

        playbackJob = scope.launch {
            var track: AudioTrack? = null
            try {
                val sampleRate = 48_000
                val totalFrames = ((sampleRate * durationMs) / 1000L).toInt().coerceAtLeast(sampleRate)
                val fadeInFrames = (sampleRate * 0.035f).toInt()
                val fadeOutFrames = (sampleRate * 0.055f).toInt()
                val amplitude = 0.56f * Short.MAX_VALUE // ~ -5 dBFS clean reference headroom
                val pcmBuffer = ShortArray(totalFrames * 2) // Stereo interleaved L+R in-phase

                val twoPiFreqOverSr = (2.0 * PI * safeFreq.toDouble()) / sampleRate.toDouble()
                for (frame in 0 until totalFrames) {
                    val env = when {
                        frame < fadeInFrames -> {
                            0.5f * (1f - cos(PI * frame / fadeInFrames).toFloat())
                        }
                        frame >= totalFrames - fadeOutFrames -> {
                            val tail = totalFrames - 1 - frame
                            0.5f * (1f - cos(PI * tail / fadeOutFrames).toFloat())
                        }
                        else -> 1f
                    }
                    val sample = (sin(twoPiFreqOverSr * frame) * amplitude * env)
                        .roundToInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                    val idx = frame * 2
                    pcmBuffer[idx] = sample
                    pcmBuffer[idx + 1] = sample
                }

                val bufferSizeBytes = pcmBuffer.size * 2
                track = AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setSampleRate(sampleRate)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                            .build()
                    )
                    .setTransferMode(AudioTrack.MODE_STATIC)
                    .setBufferSizeInBytes(bufferSizeBytes)
                    .build()

                synchronized(trackLock) {
                    activeTrack = track
                }

                track.write(pcmBuffer, 0, pcmBuffer.size)
                track.play()

                val startMs = System.currentTimeMillis()
                while (isActive) {
                    val elapsed = System.currentTimeMillis() - startMs
                    if (elapsed >= durationMs) break
                    val progress = (elapsed.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f)
                    val remaining = ((durationMs - elapsed).coerceAtLeast(0L)) / 1000f
                    _state.value = _state.value.copy(
                        isPlaying = true,
                        activeFrequencyHz = safeFreq,
                        progress = progress,
                        remainingSeconds = remaining
                    )
                    delay(50L)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Error generating calibration sine wave (${safeFreq} Hz): ${t.message}")
            } finally {
                releaseTrackSafe(track)
                _state.value = _state.value.copy(
                    isPlaying = false,
                    activeFrequencyHz = null,
                    progress = 0f,
                    remainingSeconds = 0f
                )
            }
        }
    }

    fun stop() {
        playbackJob?.cancel()
        playbackJob = null
        val toRelease = synchronized(trackLock) {
            val t = activeTrack
            activeTrack = null
            t
        }
        releaseTrackSafe(toRelease)
        if (_state.value.isPlaying || _state.value.activeFrequencyHz != null) {
            _state.value = _state.value.copy(
                isPlaying = false,
                activeFrequencyHz = null,
                progress = 0f,
                remainingSeconds = 0f
            )
        }
    }

    private fun releaseTrackSafe(track: AudioTrack?) {
        if (track == null) return
        synchronized(trackLock) {
            if (activeTrack === track) {
                activeTrack = null
            }
        }
        try {
            if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                track.pause()
                track.flush()
            }
        } catch (_: Throwable) {
            // Safe ignore during teardown
        }
        try {
            track.stop()
        } catch (_: Throwable) {
            // Safe ignore during teardown
        }
        try {
            track.release()
        } catch (_: Throwable) {
            // Safe ignore during teardown
        }
    }

    companion object {
        const val DEFAULT_DURATION_MS: Long = 3_000L
        val SUPPORTED_FREQUENCIES_HZ: List<Int> = listOf(35, 55, 80, 120)
    }
}
