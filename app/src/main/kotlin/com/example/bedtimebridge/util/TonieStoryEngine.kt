package com.example.bedtimebridge.util

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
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
    private var progressJob: Job? = null
    private var fadeJob: Job? = null

    private val _playbackState = MutableStateFlow(ToniePlaybackState())
    val playbackState: StateFlow<ToniePlaybackState> = _playbackState.asStateFlow()

    private var playlist: List<TonieTrack> = emptyList()
    private var currentIndex = 0
    private var isLoopingAllNight = true
    private var volume = 1.0f

    private val storiesDir = File("/sdcard/Music/Tonie_Bedtime_Stories")

    fun loadPlaylist(): List<TonieTrack> {
        val tracks = mutableListOf<TonieTrack>()
        if (storiesDir.exists() && storiesDir.isDirectory) {
            val files = storiesDir.listFiles { f -> 
                f.extension.equals("mp3", ignoreCase = true) && !f.name.contains("Noise", ignoreCase = true)
            }
            files?.sortedBy { it.name }?.forEach { f ->
                val cleanName = f.nameWithoutExtension
                    .replace(Regex("^\\d+\\s*-\\s*"), "") // strip "01 - "
                    .replace("(Loop 2)", "🌙")
                    .replace("(Encore Closer)", "⭐")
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
     * Respects the device's current hardware STREAM_MUSIC volume without overriding or
     * resetting it between stories, on resume, or on dock launch.
     */
    fun enforceBedtimeVolume(@Suppress("UNUSED_PARAMETER") context: Context) {
        // Intentionally no-op: preserve user-selected hardware media volume across tracks.
    }

    fun playTrack(context: Context, index: Int) {
        if (playlist.isEmpty()) {
            loadPlaylist()
            if (playlist.isEmpty()) return
        }
        currentIndex = index.coerceIn(0, playlist.size - 1)
        val track = playlist[currentIndex]

        stop()

        try {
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
                setVolume(volume, volume)
                start()
            }

            mediaPlayer = mp
            _playbackState.value = _playbackState.value.copy(
                isPlaying = true,
                currentTrackTitle = track.title,
                currentTrackIndex = currentIndex + 1,
                totalTracks = playlist.size,
                durationSeconds = mp.duration / 1000,
                currentPositionSeconds = 0,
                isVolumeClamped = false
            )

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
        val mp = mediaPlayer
        if (mp != null && mp.isPlaying) {
            mp.pause()
            _playbackState.value = _playbackState.value.copy(isPlaying = false)
            progressJob?.cancel()
            SleepSensorManager.logAudioStateChanged(_playbackState.value.currentTrackTitle, false, _playbackState.value.currentPositionSeconds)
        } else if (mp != null) {
            mp.start()
            _playbackState.value = _playbackState.value.copy(isPlaying = true)
            startProgressTracker(context)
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

    fun stop() {
        val lastTitle = _playbackState.value.currentTrackTitle
        val lastPos = _playbackState.value.currentPositionSeconds
        progressJob?.cancel()
        fadeJob?.cancel()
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
        SleepSensorManager.logAudioStateChanged(lastTitle, false, lastPos)
    }
}
