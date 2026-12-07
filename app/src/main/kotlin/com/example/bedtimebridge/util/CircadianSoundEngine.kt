package com.example.bedtimebridge.util

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

enum class CircadianSoundscape(val title: String, val description: String, val icon: String) {
    DAWN_CHIMES("432Hz Dawn Chimes", "Harmonic pentatonic swells with slow breathing modulation", "🌅"),
    FOREST_CHORUS("Forest Dawn Chorus", "Gentle pine breeze resonance with airy morning chimes", "🌲"),
    OCEAN_BREATH("Ocean Surf Breath", "Infrasonic tidal swells synced to delta-to-alpha transition", "🌊"),
    TIBETAN_BOWL("Tibetan Singing Bowl", "Acoustic overtone swell with rich soothing vibrato", "🔔"),
    BROWN_NOISE("Theo Brown Noise", "Deep warm low-pass acoustic noise (womb resonance)", "📻")
}

object CircadianSoundEngine {
    private var audioTrack: AudioTrack? = null
    private var playbackJob: Job? = null
    private var timerJob: Job? = null
    private val scope = CoroutineScope(Dispatchers.Default)

    @Volatile
    private var isPlaying = false

    @Volatile
    private var currentVolume = 0.20f

    @Volatile
    var activeSoundscape: CircadianSoundscape = CircadianSoundscape.DAWN_CHIMES
        private set

    @Volatile
    var remainingSeconds: Int = 0
        private set

    fun getCurrentVolume(): Float = currentVolume
    fun isCurrentlyPlaying(): Boolean = isPlaying

    fun setVolume(volume: Float) {
        currentVolume = BedtimePolicies.clampWakeChimeVolume(volume)
    }

    /**
     * Plays a short gentle 432Hz Dawn Chimes preview at [volume] for [durationSeconds]
     * so parents can verify the morning wake volume in settings.
     */
    fun previewWakeChime(
        volume: Float,
        durationSeconds: Int = 5,
        onFinished: (() -> Unit)? = null
    ) {
        val clamped = BedtimePolicies.clampWakeChimeVolume(volume)
        startSoundscape(
            soundscape = CircadianSoundscape.DAWN_CHIMES,
            timerMinutes = null,
            initialVolume = clamped
        )
        val totalSec = durationSeconds.coerceAtLeast(1)
        timerJob = scope.launch {
            var remaining = totalSec
            val startingVolume = currentVolume
            while (isActive && isPlaying && remaining > 0) {
                delay(1000L)
                remaining--
                if (remaining in 1..2) {
                    currentVolume = (startingVolume * (remaining / 2.0f)).coerceAtLeast(0.001f)
                }
            }
            if (isPlaying) {
                stop()
                onFinished?.invoke()
            }
        }
    }

    /**
     * Starts the circadian audio with a designated sleep timer and automatic gentle fade-out.
     */
    fun startSoundscape(
        soundscape: CircadianSoundscape = CircadianSoundscape.DAWN_CHIMES,
        timerMinutes: Int? = 30, // null = infinite
        initialVolume: Float = BedtimePolicies.DEFAULT_WAKE_CHIME_VOLUME,
        onTick: ((Int) -> Unit)? = null,
        onFinished: (() -> Unit)? = null
    ) {
        stop()
        activeSoundscape = soundscape
        isPlaying = true
        currentVolume = BedtimePolicies.clampWakeChimeVolume(initialVolume)

        val sampleRate = 44100
        val bufferSize = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        ) * 2

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        audioTrack = track
        track.play()

        playbackJob = scope.launch {
            val buffer = ShortArray(bufferSize / 2)
            var phase1 = 0.0
            var phase2 = 0.0
            var phase3 = 0.0
            var breathPhase = 0.0
            var oceanPhase = 0.0
            var lastBrown = 0.0

            while (isActive && isPlaying) {
                for (i in buffer.indices) {
                    val sample: Double = when (activeSoundscape) {
                        CircadianSoundscape.DAWN_CHIMES -> {
                            val f1 = 432.0
                            val f2 = 540.0 // Major 3rd
                            val f3 = 648.0 // 5th
                            val breath = (sin(breathPhase) * 0.25 + 0.75)
                            val s = (sin(phase1) * 0.5 + sin(phase2) * 0.3 + sin(phase3) * 0.2) * breath
                            phase1 += 2 * PI * f1 / sampleRate
                            phase2 += 2 * PI * f2 / sampleRate
                            phase3 += 2 * PI * f3 / sampleRate
                            s
                        }
                        CircadianSoundscape.FOREST_CHORUS -> {
                            val white = (Random.nextDouble() * 2.0 - 1.0)
                            lastBrown = (lastBrown + 0.03 * white) / 1.03
                            val breeze = (sin(breathPhase * 0.7) * 0.3 + 0.7)
                            val chime = sin(phase1) * 0.2 * (sin(breathPhase * 2.5).coerceAtLeast(0.0))
                            phase1 += 2 * PI * 864.0 / sampleRate
                            lastBrown * 2.0 * breeze + chime
                        }
                        CircadianSoundscape.OCEAN_BREATH -> {
                            val white = (Random.nextDouble() * 2.0 - 1.0)
                            lastBrown = (lastBrown + 0.02 * white) / 1.02
                            val swell = (sin(oceanPhase) * 0.45 + 0.55)
                            oceanPhase += 2 * PI * 0.08 / sampleRate
                            lastBrown * 3.5 * swell
                        }
                        CircadianSoundscape.TIBETAN_BOWL -> {
                            val bowlFreq = 216.0
                            val overtone = 432.0
                            val vibrato = 1.0 + 0.015 * sin(2 * PI * 4.5 * (phase1 / (2 * PI * bowlFreq)))
                            val s = (sin(phase1 * vibrato) * 0.65 + sin(phase2) * 0.35)
                            phase1 += 2 * PI * bowlFreq / sampleRate
                            phase2 += 2 * PI * overtone / sampleRate
                            s
                        }
                        CircadianSoundscape.BROWN_NOISE -> {
                            val white = (Random.nextDouble() * 2.0 - 1.0)
                            lastBrown = (lastBrown + 0.04 * white) / 1.04
                            lastBrown * 3.2
                        }
                    }

                    breathPhase += 2 * PI * 0.12 / sampleRate
                    val finalSample = sample * currentVolume
                    buffer[i] = (finalSample * Short.MAX_VALUE)
                        .toInt()
                        .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt())
                        .toShort()
                }
                track.write(buffer, 0, buffer.size)
            }
        }

        // Timer with gentle 30-second exponential fade-out
        if (timerMinutes != null && timerMinutes > 0) {
            remainingSeconds = timerMinutes * 60
            timerJob = scope.launch {
                val startingVolume = currentVolume
                while (isActive && isPlaying && remainingSeconds > 0) {
                    delay(1000L)
                    remainingSeconds--
                    onTick?.invoke(remainingSeconds)

                    // Graceful fade-out over final 30 seconds
                    currentVolume = BedtimePolicies.computeFadeOutVolume(startingVolume, remainingSeconds)
                }
                if (isPlaying) {
                    stop()
                    onFinished?.invoke()
                }
            }
        } else {
            remainingSeconds = -1 // Infinite
        }
    }

    fun stop() {
        isPlaying = false
        remainingSeconds = 0
        playbackJob?.cancel()
        playbackJob = null
        timerJob?.cancel()
        timerJob = null
        try {
            audioTrack?.let {
                if (it.state == AudioTrack.STATE_INITIALIZED) {
                    it.stop()
                    it.release()
                }
            }
        } catch (_: Exception) {}
        audioTrack = null
    }
}
