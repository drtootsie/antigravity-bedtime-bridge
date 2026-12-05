package com.example.bedtimebridge.util

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.DynamicsProcessing
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File
import java.util.Calendar

data class TonieTrack(
    val title: String,
    val file: File,
    val durationFormatted: String = ""
)

data class ToniePlaybackState(
    val isPlaying: Boolean = false,
    val currentTrackTitle: String = "No Story Loaded",
    val currentTrackIndex: Int = 0,
    val totalTracks: Int = 0,
    val currentPositionSeconds: Int = 0,
    val durationSeconds: Int = 0,
    val isInfiniteLoop: Boolean = true,
    val isVolumeClamped: Boolean = false
)

object TonieStoryEngine {
    private val scope = CoroutineScope(Dispatchers.Main)
    private var mediaPlayer: MediaPlayer? = null
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var progressJob: Job? = null
    private var fadeJob: Job? = null

    private val _playbackState = MutableStateFlow(ToniePlaybackState())
    val playbackState: StateFlow<ToniePlaybackState> = _playbackState.asStateFlow()

    private var playlist: List<TonieTrack> = emptyList()
    private var currentIndex = 0
    private var isLoopingAllNight = true
    private var volume = 1.0f
    private var appContext: Context? = null
    private var userPaused = false

    private val storiesDir = File("/sdcard/Music/Tonie_Bedtime_Stories")

    fun loadPlaylist(): List<TonieTrack> {
        val tracks = mutableListOf<TonieTrack>()
        if (storiesDir.exists() && storiesDir.isDirectory) {
            val files = storiesDir.listFiles { f ->
                BedtimePolicies.isStoryAudioFileName(f.name)
            }
            files?.sortedBy { it.name }?.forEach { f ->
                val cleanName = BedtimePolicies.sanitizeTonieTrackTitle(f.nameWithoutExtension)
                tracks.add(TonieTrack(title = cleanName, file = f))
            }
        }
        playlist = tracks
        _playbackState.value = _playbackState.value.copy(
            totalTracks = playlist.size,
            currentTrackTitle = playlist.firstOrNull()?.title ?: "Tonie Stories Ready",
            currentTrackIndex = if (playlist.isNotEmpty()) 1 else 0
        )
        return tracks
    }

    /**
     * Nighttime hardware STREAM_MUSIC volume cap (8:15 PM - 7:14 AM).
     * Never boosts volume upward; only caps accidental volume-up spikes above 45%.
     */
    fun enforceBedtimeVolume(context: Context): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val cal = Calendar.getInstance()
        val cap = BedtimePolicies.computeMaxNightStreamVolume(
            maxVolume = maxVol,
            hour24 = cal.get(Calendar.HOUR_OF_DAY),
            minute = cal.get(Calendar.MINUTE)
        ) ?: return false

        val currentVol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
        if (currentVol > cap) {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, cap, 0)
            _playbackState.value = _playbackState.value.copy(isVolumeClamped = true)
            return true
        }
        return false
    }

    /**
     * Called by BedtimePlaybackService watchdog to cap volume spikes and recover
     * if Android unexpectedly killed or stalled MediaPlayer mid-night.
     */
    fun verifyPlaybackHealth(context: Context) {
        appContext = context.applicationContext
        enforceBedtimeVolume(context)
        if (!userPaused && _playbackState.value.isPlaying && mediaPlayer?.isPlaying != true) {
            playTrack(context, currentIndex)
        }
    }

    fun playTrack(context: Context, index: Int) {
        appContext = context.applicationContext
        userPaused = false
        if (playlist.isEmpty()) {
            loadPlaylist()
            if (playlist.isEmpty()) return
        }
        currentIndex = index.coerceIn(0, playlist.size - 1)
        val track = playlist[currentIndex]

        stopInternal(stopService = false)
        val wasClamped = enforceBedtimeVolume(context)

        try {
            val cal = Calendar.getInstance()
            val targetGain = BedtimePolicies.computeStoryPlayerGain(
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE)
            )
            val mp = MediaPlayer().apply {
                setWakeMode(context, PowerManager.PARTIAL_WAKE_LOCK)
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(context, Uri.fromFile(track.file))
                prepare()
                setVolume(0.05f, 0.05f)
                attachSoftLimiter(audioSessionId)
                start()
            }

            mediaPlayer = mp
            startFadeIn(mp, targetGain)
            _playbackState.value = _playbackState.value.copy(
                isPlaying = true,
                currentTrackTitle = track.title,
                currentTrackIndex = currentIndex + 1,
                totalTracks = playlist.size,
                durationSeconds = mp.duration / 1000,
                currentPositionSeconds = 0,
                isVolumeClamped = wasClamped
            )

            com.example.bedtimebridge.service.BedtimePlaybackService.start(context, track.title)
            SleepSensorManager.logAudioStateChanged(track.title, true, 0)

            mp.setOnCompletionListener {
                onTrackCompleted(context)
            }

            startProgressTracker(context)

        } catch (e: Exception) {
            e.printStackTrace()
            _playbackState.value = _playbackState.value.copy(isPlaying = false)
        }
    }

    private fun onTrackCompleted(context: Context) {
        val nextIndex = currentIndex + 1
        if (nextIndex < playlist.size) {
            playTrack(context, nextIndex)
        } else if (isLoopingAllNight) {
            // Loop back to beginning for unbroken sleep audio
            playTrack(context, 0)
        } else {
            stop()
        }
    }

    fun togglePlayPause(context: Context) {
        appContext = context.applicationContext
        val mp = mediaPlayer
        if (mp != null && mp.isPlaying) {
            userPaused = true
            mp.pause()
            _playbackState.value = _playbackState.value.copy(isPlaying = false)
            progressJob?.cancel()
            com.example.bedtimebridge.service.BedtimePlaybackService.stop(context)
            SleepSensorManager.logAudioStateChanged(_playbackState.value.currentTrackTitle, false, _playbackState.value.currentPositionSeconds)
        } else if (mp != null) {
            userPaused = false
            enforceBedtimeVolume(context)
            mp.start()
            _playbackState.value = _playbackState.value.copy(isPlaying = true)
            startProgressTracker(context)
            com.example.bedtimebridge.service.BedtimePlaybackService.start(context, _playbackState.value.currentTrackTitle)
            SleepSensorManager.logAudioStateChanged(_playbackState.value.currentTrackTitle, true, _playbackState.value.currentPositionSeconds)
        } else {
            playTrack(context, currentIndex)
        }
    }

    fun next(context: Context) {
        if (playlist.isNotEmpty()) {
            val nextIdx = (currentIndex + 1) % playlist.size
            playTrack(context, nextIdx)
        }
    }

    fun previous(context: Context) {
        if (playlist.isNotEmpty()) {
            val prevIdx = if (currentIndex - 1 < 0) playlist.size - 1 else currentIndex - 1
            playTrack(context, prevIdx)
        }
    }

    private fun startProgressTracker(context: Context) {
        progressJob?.cancel()
        progressJob = scope.launch {
            while (isActive && mediaPlayer?.isPlaying == true) {
                val pos = mediaPlayer?.currentPosition ?: 0
                val dur = mediaPlayer?.duration ?: 0
                _playbackState.value = _playbackState.value.copy(
                    currentPositionSeconds = pos / 1000,
                    durationSeconds = dur / 1000
                )
                delay(1000L)
            }
        }
    }

    private fun attachSoftLimiter(audioSessionId: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        try {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                1,
                false, 0,
                false, 0,
                false, 0,
                true
            ).build()
            val dp = DynamicsProcessing(0, audioSessionId, config).apply {
                val limiter = DynamicsProcessing.Limiter(
                    true,   // inUse
                    true,   // enabled
                    0,      // linkGroup
                    3.0f,   // attackTime ms
                    50.0f,  // releaseTime ms
                    8.0f,   // ratio
                    -3.0f,  // threshold dB (matches PWA soft limiter)
                    0.0f    // postGain dB
                )
                setLimiterAllChannelsTo(limiter)
                enabled = true
            }
            dynamicsProcessing = dp
        } catch (_: Exception) {
            dynamicsProcessing = null
        }
    }

    private fun startFadeIn(mp: MediaPlayer, targetGain: Float) {
        fadeJob?.cancel()
        fadeJob = scope.launch {
            val steps = 15
            for (step in 1..steps) {
                if (!isActive || mediaPlayer !== mp) break
                val g = (targetGain * (step.toFloat() / steps)).coerceIn(0.05f, 1.0f)
                try {
                    mp.setVolume(g, g)
                } catch (_: Exception) {
                    break
                }
                delay(100L)
            }
        }
    }

    fun stop() {
        userPaused = true
        stopInternal(stopService = true)
    }

    private fun stopInternal(stopService: Boolean) {
        val lastTitle = _playbackState.value.currentTrackTitle
        val lastPos = _playbackState.value.currentPositionSeconds
        progressJob?.cancel()
        fadeJob?.cancel()
        try {
            dynamicsProcessing?.release()
        } catch (_: Exception) {}
        dynamicsProcessing = null
        try {
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.release()
            }
        } catch (_: Exception) {}
        mediaPlayer = null
        _playbackState.value = _playbackState.value.copy(isPlaying = false, currentPositionSeconds = 0)
        if (stopService) {
            appContext?.let { com.example.bedtimebridge.service.BedtimePlaybackService.stop(it) }
        }
        SleepSensorManager.logAudioStateChanged(lastTitle, false, lastPos)
    }
}
