package com.example.bedtimebridge.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Environment
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.io.FileWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

data class SleepSensorData(
    val currentDb: Float = 28.0f,
    val currentLux: Float = 0.0f,
    val isLightIntrusion: Boolean = false,
    val isAcousticSpike: Boolean = false,
    val isMotionDetected: Boolean = false,
    val lastEventDescription: String = "Sensing Active • All Quiet",
    val lastEventTime: String = "--:--"
)

object SleepSensorManager : SensorEventListener {

    private const val TAG = "SleepSensorManager"
    private val scope = CoroutineScope(Dispatchers.Default)

    private val _sensorData = MutableStateFlow(SleepSensorData())
    val sensorData: StateFlow<SleepSensorData> = _sensorData.asStateFlow()

    private var sensorManager: SensorManager? = null
    private var lightSensor: Sensor? = null
    private var accelSensor: Sensor? = null

    private var sensingJob: Job? = null
    private var isStarted = false

    private var latestLux: Float = 0.0f
    private var baselineLux: Float = 0.0f
    private var lastLightLogTime: Long = 0L

    private var latestAccelMagnitude: Float = 9.81f
    private var lastMotionLogTime: Long = 0L

    private var appContext: Context? = null

    fun start(context: Context) {
        if (isStarted) return
        appContext = context.applicationContext
        isStarted = true

        sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        sensorManager?.let { sm ->
            lightSensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
            lightSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }

            accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }

        sensingJob = scope.launch {
            var cycleCount = 0
            while (isActive) {
                cycleCount++
                val isStoryPlaying = TonieStoryEngine.playbackState.value.isPlaying

                // Sample acoustic dB
                val db = sampleAcousticDb(context)

                // Update UI state
                val isSpike = !isStoryPlaying && db >= 54.0f
                val isLightSpike = latestLux >= 2.5f

                val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                var eventDesc = _sensorData.value.lastEventDescription
                var eventTime = _sensorData.value.lastEventTime

                if (isSpike) {
                    eventDesc = if (db >= 62.0f) "Crying / Call-Out (${db.toInt()} dB)" else "Bed Restlessness (${db.toInt()} dB)"
                    eventTime = timeStr
                    logSensorEvent("AcousticAlert", mapOf(
                        "db" to db,
                        "lux" to latestLux,
                        "story_playing" to isStoryPlaying,
                        "level" to if (db >= 62.0f) "CRY_VOCAL" else "BED_RUSTLE"
                    ))
                }

                _sensorData.value = _sensorData.value.copy(
                    currentDb = db,
                    currentLux = latestLux,
                    isLightIntrusion = isLightSpike,
                    isAcousticSpike = isSpike,
                    lastEventDescription = eventDesc,
                    lastEventTime = eventTime
                )

                // Periodic 5-minute telemetry heartbeat (every 30 cycles of 10s)
                if (cycleCount % 30 == 0) {
                    logSensorEvent("PeriodicTelemetry", mapOf(
                        "avg_db" to db,
                        "lux" to latestLux,
                        "story_playing" to isStoryPlaying
                    ))
                }

                delay(10000L) // 10-second sampling cycle
            }
        }
    }

    fun stop() {
        isStarted = false
        sensingJob?.cancel()
        sensingJob = null
        sensorManager?.unregisterListener(this)
        sensorManager = null
    }

    @SuppressLint("MissingPermission")
    private fun sampleAcousticDb(context: Context): Float {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            return 28.0f
        }

        val sampleRate = 16000
        val channelConfig = AudioFormat.CHANNEL_IN_MONO
        val audioFormat = AudioFormat.ENCODING_PCM_16BIT
        val bufferSize = AudioRecord.getMinBufferSize(sampleRate, channelConfig, audioFormat).coerceAtLeast(2048)

        var record: AudioRecord? = null
        return try {
            record = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                channelConfig,
                audioFormat,
                bufferSize
            )

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                return 28.0f
            }

            record.startRecording()
            val audioBuffer = ShortArray(bufferSize)
            val readSamples = record.read(audioBuffer, 0, bufferSize)

            if (readSamples <= 0) return 28.0f

            var sumSquares = 0.0
            for (i in 0 until readSamples) {
                sumSquares += audioBuffer[i] * audioBuffer[i]
            }
            val rms = sqrt(sumSquares / readSamples)

            // Approximate calibration:
            // Silence/floor ~25-28 dB. Hatch Rest ambient brown noise ~35-42 dB.
            // Human stirring/rustling ~48-58 dB. Loud cry ~65-80 dB.
            if (rms > 1.0) {
                val db = (20.0 * log10(rms) - 12.0).coerceIn(25.0, 92.0).toFloat()
                db
            } else {
                26.0f
            }
        } catch (e: Exception) {
            Log.w(TAG, "Audio sample error: ${e.message}")
            28.0f
        } finally {
            try {
                record?.stop()
                record?.release()
            } catch (_: Exception) {}
        }
    }

    override fun onSensorChanged(event: SensorEvent?) {
        if (event == null) return
        val now = System.currentTimeMillis()

        when (event.sensor.type) {
            Sensor.TYPE_LIGHT -> {
                val lux = event.values[0]
                latestLux = lux

                // Detect light intrusion (e.g. door opened, hallway light spill)
                if (lux >= 2.5f && (now - lastLightLogTime) > 30000L) {
                    lastLightLogTime = now
                    val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                    _sensorData.value = _sensorData.value.copy(
                        currentLux = lux,
                        isLightIntrusion = true,
                        lastEventDescription = "Light Spill (${lux.toInt()} lx)",
                        lastEventTime = timeStr
                    )
                    logSensorEvent("LightIntrusion", mapOf(
                        "lux" to lux,
                        "story_playing" to TonieStoryEngine.playbackState.value.isPlaying
                    ))
                }
            }

            Sensor.TYPE_ACCELEROMETER -> {
                val x = event.values[0]
                val y = event.values[1]
                val z = event.values[2]
                val mag = sqrt((x * x + y * y + z * z).toDouble()).toFloat()
                latestAccelMagnitude = mag

                val delta = abs(mag - 9.81f)
                // If phone is jostled on Qi dock or lifted
                if (delta >= 1.8f && (now - lastMotionLogTime) > 20000L) {
                    lastMotionLogTime = now
                    val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                    _sensorData.value = _sensorData.value.copy(
                        isMotionDetected = true,
                        lastEventDescription = "Dock Jostle / Motion",
                        lastEventTime = timeStr
                    )
                    logSensorEvent("DeviceMotion", mapOf(
                        "delta_g" to delta,
                        "lux" to latestLux,
                        "story_playing" to TonieStoryEngine.playbackState.value.isPlaying
                    ))
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    private fun logSensorEvent(eventType: String, details: Map<String, Any>) {
        try {
            val now = Date()
            val utcFormat = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
            }
            val localFormat = SimpleDateFormat("yyyy-MM-dd hh:mm:ss a z", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("America/Chicago")
            }
            val dateFormat = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("America/Chicago")
            }
            val timeShortFormat = SimpleDateFormat("hh:mm:ss a", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("America/Chicago")
            }

            val json = JSONObject().apply {
                put("utc", utcFormat.format(now))
                put("local_time", localFormat.format(now))
                put("date", dateFormat.format(now))
                put("time", timeShortFormat.format(now))
                put("event", eventType)
                put("device", "Theo's Pixel 7a Bedside")
                for ((k, v) in details) {
                    put(k, v)
                }
            }

            val line = json.toString() + "\n"

            // 1. Try public sdcard log file
            val sdCardDir = Environment.getExternalStorageDirectory()
            if (sdCardDir != null && sdCardDir.canWrite()) {
                val sdFile = File(sdCardDir, "theo_sleep_sensor_events.jsonl")
                FileWriter(sdFile, true).use { it.write(line) }
            }

            // 2. App-specific storage fallback
            appContext?.let { ctx ->
                val internalFile = File(ctx.filesDir, "theo_sleep_sensor_events.jsonl")
                FileWriter(internalFile, true).use { it.write(line) }
            }

            Log.d(TAG, "Logged sleep sensor event: $line")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write sleep sensor event: ${e.message}")
        }
    }
}
