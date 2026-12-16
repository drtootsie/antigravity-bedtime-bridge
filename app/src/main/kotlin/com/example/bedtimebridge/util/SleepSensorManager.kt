package com.example.bedtimebridge.util

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.os.ParcelUuid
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
    val lastParentDetected: String = "None in range",
    val lastEventDescription: String = "Sensing Active • All Quiet",
    val lastEventTime: String = "--:--",
    val telemetryConsecutiveFailures: Int = 0,
    val telemetryTotalFailures: Int = 0,
    val telemetryLastError: String? = null,
    val isTelemetryAlertActive: Boolean = false,
    val pendingTelemetryCount: Int = 0,
    val lastTelemetrySyncEpochMs: Long? = null
)

object SleepSensorManager : SensorEventListener {

    private const val TAG = "SleepSensorManager"
    private val scope = CoroutineScope(Dispatchers.Default)

    private val _sensorData = MutableStateFlow(SleepSensorData())
    val sensorData: StateFlow<SleepSensorData> = _sensorData.asStateFlow()

    private var sensorManager: SensorManager? = null
    private var lightSensor: Sensor? = null
    private var accelSensor: Sensor? = null

    // Adaptive rolling acoustic dB buffer (30 samples = 5 minutes at 10-second intervals)
    private val rollingDbSamples = java.util.concurrent.ConcurrentLinkedQueue<Float>()
    private const val MAX_ROLLING_SAMPLES = 30

    // Bluetooth Low Energy Parent Proximity Scanning (Oura Ring / RingConn)
    private var bluetoothAdapter: BluetoothAdapter? = null
    private var bleScanner: BluetoothLeScanner? = null
    private var scanCallback: ScanCallback? = null
    private var isBleScanning = false
    private val lastBleLogTime = java.util.concurrent.ConcurrentHashMap<ParentIdentity, Long>()
    private val activeBleVisits = java.util.concurrent.ConcurrentHashMap<ParentIdentity, BleVisitState>()
    private val OURA_SERVICE_UUID = ParcelUuid.fromString("0000fee7-0000-1000-8000-00805f9b34fb")
    private val OURA_CUSTOM_UUID = ParcelUuid.fromString("98ed0001-a541-11e4-b6a0-0002a5d5c51b")

    private var sensingJob: Job? = null
    private var isStarted = false

    private var latestLux: Float = 0.0f
    private var baselineLux: Float = 0.0f
    private var lastLightLogTime: Long = 0L

    private var latestAccelMagnitude: Float = 9.81f
    private var lastMotionLogTime: Long = 0L

    @Volatile private var consecutiveQuietCycles: Int = 0
    @Volatile private var windowMaxDb: Float = 0.0f
    @Volatile private var windowMotionCount: Int = 0

    private var appContext: Context? = null

    fun start(context: Context) {
        if (isStarted) return
        appContext = context.applicationContext
        isStarted = true
        restoreTelemetryDiagnostics(appContext!!)

        sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        sensorManager?.let { sm ->
            lightSensor = sm.getDefaultSensor(Sensor.TYPE_LIGHT)
            lightSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }

            accelSensor = sm.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
            accelSensor?.let { sm.registerListener(this, it, SensorManager.SENSOR_DELAY_NORMAL) }
        }

        // Initialize BLE Proximity Scanner
        startBleScanner(context)

        sensingJob = scope.launch {
            var cycleCount = 0
            while (isActive) {
                cycleCount++
                val isStoryPlaying = TonieStoryEngine.playbackState.value.isPlaying

                // Retry BLE start or cycle every 10 minutes (60 cycles of 10s) to evade Android 30-min scan downgrade
                if (cycleCount % 60 == 0) {
                    restartBleScanner(context)
                } else if (!isBleScanning) {
                    startBleScanner(context)
                }

                // Sample acoustic dB
                val db = sampleAcousticDb(context)

                // Maintain 5-minute rolling average buffer (30 samples @ 10s)
                rollingDbSamples.add(db)
                while (rollingDbSamples.size > MAX_ROLLING_SAMPLES) {
                    rollingDbSamples.poll()
                }
                val rollingBaselineDb = if (rollingDbSamples.isNotEmpty()) {
                    rollingDbSamples.average().toFloat()
                } else {
                    40.0f
                }

                // Adaptive Spike Detection:
                // Triggers when dB jumps >= 8.5 dB above 5-minute rolling average,
                // or if room is quiet (baseline < 42 dB) and db >= 54 dB,
                // or on any clear vocal/cry >= 62 dB.
                // Works accurately even while Tonie stories or soundscapes are playing!
                val deltaDb = db - rollingBaselineDb
                val isSpike = BedtimePolicies.evaluateAcousticSpike(db, rollingBaselineDb)
                val isLightSpike = latestLux >= 2.5f
                if (db > windowMaxDb) windowMaxDb = db

                val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                var eventDesc = _sensorData.value.lastEventDescription
                var eventTime = _sensorData.value.lastEventTime

                if (isSpike) {
                    consecutiveQuietCycles = 0
                    val level = BedtimePolicies.classifyAcousticLevel(db, deltaDb)
                    val tonieState = TonieStoryEngine.playbackState.value
                    eventDesc = when {
                        db >= 62.0f -> "Crying / Call-Out (${db.toInt()} dB)"
                        isStoryPlaying -> "Audio Spike / Call-Out (+${deltaDb.toInt()} dB)"
                        else -> "Bed Restlessness (${db.toInt()} dB)"
                    }
                    eventTime = timeStr
                    logSensorEvent("AcousticAlert", mapOf(
                        "db" to db,
                        "baseline_db" to rollingBaselineDb,
                        "delta_db" to deltaDb,
                        "lux" to latestLux,
                        "story_playing" to isStoryPlaying,
                        "track" to tonieState.currentTrackTitle,
                        "position_sec" to tonieState.currentPositionSeconds,
                        "level" to level
                    ))
                } else {
                    consecutiveQuietCycles++
                }

                checkBleVisitExits(System.currentTimeMillis())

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
                        "avg_db" to rollingBaselineDb,
                        "current_db" to db,
                        "window_max_db" to windowMaxDb,
                        "quiet_minutes" to (consecutiveQuietCycles * 10) / 60,
                        "motion_events" to windowMotionCount,
                        "lux" to latestLux,
                        "story_playing" to isStoryPlaying,
                        "ble_scanning" to isBleScanning
                    ))
                    windowMaxDb = 0.0f
                    windowMotionCount = 0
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
        stopBleScanner()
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
                // If phone is jostled on Qi dock or lifted: raised to >= 3.0g with 60-second cooldown
                // to eliminate false positives from ambient nightstand vibrations or pickup chatter
                if (delta >= 3.0f && (now - lastMotionLogTime) > 60000L) {
                    lastMotionLogTime = now
                    consecutiveQuietCycles = 0
                    windowMotionCount++
                    val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
                    _sensorData.value = _sensorData.value.copy(
                        isMotionDetected = true,
                        lastEventDescription = "Dock Jostle / Motion (${String.format(Locale.US, "%.1f", delta)}g)",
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

    @SuppressLint("MissingPermission")
    private fun startBleScanner(context: Context) {
        if (isBleScanning) return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                    Log.d(TAG, "BLUETOOTH_SCAN permission not yet granted")
                    return
                }
            }
            val bm = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            bluetoothAdapter = bm?.adapter
            if (bluetoothAdapter == null || !bluetoothAdapter!!.isEnabled) {
                Log.d(TAG, "Bluetooth adapter unavailable or disabled")
                return
            }

            bleScanner = bluetoothAdapter?.bluetoothLeScanner
            if (bleScanner == null) {
                Log.d(TAG, "BluetoothLeScanner is null")
                return
            }

            val settings = ScanSettings.Builder()
                .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
                .setMatchMode(ScanSettings.MATCH_MODE_AGGRESSIVE)
                .setNumOfMatches(ScanSettings.MATCH_NUM_ONE_ADVERTISEMENT)
                .setCallbackType(ScanSettings.CALLBACK_TYPE_ALL_MATCHES)
                .setReportDelay(0)
                .build()

            val filters = listOf(
                // Haley's Oura Ring Gen 3 / 5 (Oura Health Oy Company ID 0x02b2 + custom service UUID)
                ScanFilter.Builder().setManufacturerData(0x02b2, byteArrayOf()).build(),
                ScanFilter.Builder().setServiceUuid(OURA_CUSTOM_UUID).build(),
                // Paul's RingConn Gen 2 Air (Static MAC F8:79:99:C0:48:28)
                ScanFilter.Builder().setDeviceAddress("F8:79:99:C0:48:28").build(),
                // Fallbacks by exact advertised device name
                ScanFilter.Builder().setDeviceName("RingConn Gen2 Air-4828").build(),
                ScanFilter.Builder().setDeviceName("Oura Ring 5").build()
            )

            scanCallback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult?) {
                    result?.let { handleScanResult(it) }
                }

                override fun onBatchScanResults(results: MutableList<ScanResult>?) {
                    results?.forEach { handleScanResult(it) }
                }

                override fun onScanFailed(errorCode: Int) {
                    Log.w(TAG, "BLE scan failed with code: $errorCode")
                    isBleScanning = false
                }
            }

            scanCallback?.let { bleScanner?.startScan(filters, settings, it) }
            isBleScanning = true
            Log.i(TAG, "BLE parent proximity scanner started with hardware offload (Oura 0x02b2 / RingConn MAC F8:79:99:C0:48:28)")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to start BLE scan: ${e.message}")
            isBleScanning = false
        }
    }

    private fun handleScanResult(result: ScanResult) {
        val rssi = result.rssi
        val proximityZone = BedtimePolicies.classifyBleProximity(rssi) ?: return

        val scanRecord = result.scanRecord
        val device = result.device
        val address = device?.address ?: ""
        val rawName = scanRecord?.deviceName ?: runCatching { device?.name }.getOrNull() ?: ""
        val uuids = scanRecord?.serviceUuids ?: emptyList()

        val hasOuraMfg = scanRecord?.getManufacturerSpecificData(0x02b2) != null
        val hasOuraUuid = uuids.any { it.uuid == OURA_CUSTOM_UUID.uuid || it.toString().contains("98ed0001", ignoreCase = true) }

        val match = BedtimePolicies.identifyParentWearable(address, rawName, hasOuraMfg, hasOuraUuid) ?: return

        val now = System.currentTimeMillis()
        val existingVisit = activeBleVisits[match.parent]
        val mergedZone = if (existingVisit?.zone == BleProximityZone.BEDSIDE) BleProximityZone.BEDSIDE else proximityZone
        activeBleVisits[match.parent] = BleVisitState(
            parent = match.parent,
            wearableName = match.wearableName,
            zone = mergedZone,
            enteredAtMs = existingVisit?.enteredAtMs ?: now,
            lastSeenMs = now
        )

        val proximity = proximityZone.wireValue
        val debounceMs = proximityZone.debounceMs
        val lastLogged = lastBleLogTime[match.parent] ?: 0L
        if (now - lastLogged > debounceMs) {
            lastBleLogTime[match.parent] = now
            val parentLabel = if (match.parent == ParentIdentity.HALEY) "Haley" else "Paul"
            val icon = if (match.parent == ParentIdentity.HALEY) "👩" else "👨"
            val defaultName = if (match.parent == ParentIdentity.HALEY) "Oura Ring 5" else "RingConn Gen2 Air-4828"
            val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
            val desc = when (proximity) {
                "BEDSIDE" -> "$icon $parentLabel at Bedside ($rssi dBm)"
                else -> "$icon $parentLabel in Room ($rssi dBm)"
            }
            _sensorData.value = _sensorData.value.copy(
                lastParentDetected = "$parentLabel (${match.wearableName})",
                lastEventDescription = desc,
                lastEventTime = timeStr
            )
            logSensorEvent("ParentBleProximity", mapOf(
                "parent" to parentLabel,
                "wearable" to match.wearableName,
                "device_name" to if (rawName.isNotEmpty()) rawName else defaultName,
                "rssi" to rssi,
                "proximity" to proximity
            ))
        }
    }

    private fun checkBleVisitExits(now: Long) {
        for ((parent, visit) in activeBleVisits.entries) {
            val durationSec = BedtimePolicies.evaluateBleVisitExit(visit, now) ?: continue
            activeBleVisits.remove(parent, visit)
            val parentLabel = if (parent == ParentIdentity.HALEY) "Haley" else "Paul"
            logSensorEvent("ParentBleExit", mapOf(
                "parent" to parentLabel,
                "wearable" to visit.wearableName,
                "zone" to visit.zone.wireValue,
                "duration_sec" to durationSec
            ))
        }
    }

    @SuppressLint("MissingPermission")
    private fun restartBleScanner(context: Context) {
        try {
            Log.i(TAG, "Cycling BLE scanner to evade Android 30-minute scan timeout")
            stopBleScanner()
            startBleScanner(context)
        } catch (e: Exception) {
            Log.w(TAG, "Failed cycling BLE scanner: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBleScanner() {
        try {
            if (isBleScanning && bleScanner != null && scanCallback != null) {
                bleScanner?.stopScan(scanCallback)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Error stopping BLE scan: ${e.message}")
        } finally {
            isBleScanning = false
            scanCallback = null
            bleScanner = null
        }
    }

    fun logSessionStarted(source: String) {
        logSensorEvent("SessionStarted", mapOf(
            "source" to source,
            "story_playing" to TonieStoryEngine.playbackState.value.isPlaying,
            "lux" to latestLux
        ))
    }

    fun logAudioStateChanged(trackTitle: String, isPlaying: Boolean, positionSec: Int) {
        logSensorEvent("AudioStateChanged", mapOf(
            "track" to trackTitle,
            "is_playing" to isPlaying,
            "position_sec" to positionSec
        ))
    }

    fun logOkToWakeTriggered() {
        logSensorEvent("OkToWakeTriggered", mapOf(
            "target" to "7:15 AM OK-To-Wake Sun Activated",
            "story_playing" to TonieStoryEngine.playbackState.value.isPlaying,
            "lux" to latestLux
        ))
    }

    fun logDawnBridgeStarted() {
        logSensorEvent("DawnBridgeStarted", mapOf(
            "target" to "5:00 AM Dawn Bridge Activated",
            "story_playing" to TonieStoryEngine.playbackState.value.isPlaying,
            "lux" to latestLux
        ))
    }

    fun logParentManualOverride(parent: String, action: String) {
        val timeStr = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date())
        _sensorData.value = _sensorData.value.copy(
            lastParentDetected = "$parent (Manual Tap)",
            lastEventDescription = "$parent: $action",
            lastEventTime = timeStr
        )
        logSensorEvent("ParentManualCheckIn", mapOf(
            "parent" to parent,
            "action" to action,
            "attribution" to "MANUAL_TAP",
            "story_playing" to TonieStoryEngine.playbackState.value.isPlaying
        ))
    }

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

            // 3. Wi-Fi live HTTP push to GCP / Cloudflare Tunnel
            pushTelemetryHttp(json.toString())

            Log.d(TAG, "Logged sleep sensor event: $line")
        } catch (e: Exception) {
            Log.w(TAG, "Failed to write sleep sensor event: ${e.message}")
        }
    }

    private const val PREFS_NAME = "bedtime_bridge_prefs"
    private const val KEY_TELEMETRY_ENDPOINT_OVERRIDE = "telemetry_endpoint_override"
    private const val KEY_TELEMETRY_SIGNING_SECRET = "telemetry_signing_secret"
    private const val KEY_WAKE_CHIME_VOLUME = "wake_chime_volume"
    private const val KEY_LAST_TELEMETRY_SYNC_EPOCH_MS = "last_telemetry_sync_epoch_ms"
    private const val PENDING_QUEUE_FILE = "pending_telemetry_queue.jsonl"
    private val queueLock = Any()
    private val telemetryStatusLock = Any()
    private var telemetryDeliveryStatus = TelemetryDeliveryStatus()

    private fun restoreTelemetryDiagnostics(ctx: Context) {
        val savedSyncMs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_TELEMETRY_SYNC_EPOCH_MS, 0L)
            .takeIf { it > 0L }
        val queuedCount = synchronized(queueLock) {
            val queueFile = File(ctx.filesDir, PENDING_QUEUE_FILE)
            if (queueFile.exists()) {
                BedtimePolicies.capPendingTelemetryQueue(queueFile.readLines()).size
            } else {
                0
            }
        }
        val updated = synchronized(telemetryStatusLock) {
            telemetryDeliveryStatus = telemetryDeliveryStatus.copy(
                pendingQueueCount = queuedCount,
                lastSuccessfulSyncEpochMs = savedSyncMs
            )
            telemetryDeliveryStatus
        }
        _sensorData.value = _sensorData.value.copy(
            pendingTelemetryCount = updated.pendingQueueCount,
            lastTelemetrySyncEpochMs = updated.lastSuccessfulSyncEpochMs
        )
    }

    private fun updatePendingQueueCount(count: Int) {
        val updated = synchronized(telemetryStatusLock) {
            telemetryDeliveryStatus = BedtimePolicies.updatePendingTelemetryCount(telemetryDeliveryStatus, count)
            telemetryDeliveryStatus
        }
        _sensorData.value = _sensorData.value.copy(
            pendingTelemetryCount = updated.pendingQueueCount
        )
    }

    private fun updateTelemetryDeliveryStatus(success: Boolean, error: String? = null) {
        val nowMs = if (success) System.currentTimeMillis() else null
        if (nowMs != null) {
            appContext?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.edit()
                ?.putLong(KEY_LAST_TELEMETRY_SYNC_EPOCH_MS, nowMs)
                ?.apply()
        }
        val updated = synchronized(telemetryStatusLock) {
            telemetryDeliveryStatus = if (success) {
                BedtimePolicies.recordTelemetrySuccess(telemetryDeliveryStatus, nowMs ?: System.currentTimeMillis())
            } else {
                BedtimePolicies.recordTelemetryFailure(
                    telemetryDeliveryStatus,
                    error ?: "Unknown telemetry delivery error"
                )
            }
            telemetryDeliveryStatus
        }
        _sensorData.value = _sensorData.value.copy(
            telemetryConsecutiveFailures = updated.consecutiveFailures,
            telemetryTotalFailures = updated.totalFailures,
            telemetryLastError = updated.lastError,
            isTelemetryAlertActive = updated.isAlertActive,
            pendingTelemetryCount = updated.pendingQueueCount,
            lastTelemetrySyncEpochMs = updated.lastSuccessfulSyncEpochMs
        )
        if (updated.isAlertActive) {
            Log.e(
                TAG,
                "Telemetry delivery alert active (${updated.consecutiveFailures} consecutive failures): ${updated.lastError}"
            )
        }
    }

    fun getTelemetryEndpointOverride(context: Context?): String {
        val ctx = context ?: appContext ?: return ""
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TELEMETRY_ENDPOINT_OVERRIDE, "")
            ?.trim()
            ?: ""
    }

    fun setTelemetryEndpointOverride(context: Context, rawUrl: String?): String {
        val normalized = BedtimePolicies.normalizeTelemetryEndpoint(rawUrl) ?: ""
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TELEMETRY_ENDPOINT_OVERRIDE, normalized)
            .apply()
        return normalized
    }

    fun getCustomTelemetrySigningSecret(context: Context?): String {
        val ctx = context ?: appContext ?: return ""
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_TELEMETRY_SIGNING_SECRET, "")
            ?.trim()
            ?: ""
    }

    fun getTelemetrySigningSecret(context: Context?): String {
        val custom = getCustomTelemetrySigningSecret(context)
        if (custom.isNotEmpty()) return custom
        return com.example.bedtimebridge.BuildConfig.TELEMETRY_HMAC_SECRET.trim()
    }

    fun setTelemetrySigningSecret(context: Context, rawSecret: String?): String {
        val normalized = rawSecret?.trim() ?: ""
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_TELEMETRY_SIGNING_SECRET, normalized)
            .apply()
        return normalized
    }

    fun getWakeChimeVolume(context: Context?): Float {
        val ctx = context ?: appContext ?: return BedtimePolicies.DEFAULT_WAKE_CHIME_VOLUME
        val raw = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getFloat(KEY_WAKE_CHIME_VOLUME, BedtimePolicies.DEFAULT_WAKE_CHIME_VOLUME)
        return BedtimePolicies.clampWakeChimeVolume(raw)
    }

    fun setWakeChimeVolume(context: Context, volume: Float): Float {
        val clamped = BedtimePolicies.clampWakeChimeVolume(volume)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putFloat(KEY_WAKE_CHIME_VOLUME, clamped)
            .apply()
        return clamped
    }

    @Volatile
    private var cachedMtlsSocketFactory: javax.net.ssl.SSLSocketFactory? = null

    private fun getMtlsSocketFactory(): javax.net.ssl.SSLSocketFactory? {
        cachedMtlsSocketFactory?.let { return it }
        val ctx = appContext ?: return null
        val pass = com.example.bedtimebridge.BuildConfig.TELEMETRY_MTLS_PASSWORD
        if (pass.isBlank()) return null
        return try {
            val resId = ctx.resources.getIdentifier("bedtime_client", "raw", ctx.packageName)
            if (resId == 0) return null
            val keyStore = java.security.KeyStore.getInstance("PKCS12")
            ctx.resources.openRawResource(resId).use { input ->
                keyStore.load(input, pass.toCharArray())
            }
            val kmf = javax.net.ssl.KeyManagerFactory.getInstance(javax.net.ssl.KeyManagerFactory.getDefaultAlgorithm())
            kmf.init(keyStore, pass.toCharArray())
            val sslCtx = javax.net.ssl.SSLContext.getInstance("TLS")
            sslCtx.init(kmf.keyManagers, null, null)
            sslCtx.socketFactory.also { cachedMtlsSocketFactory = it }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to initialize mTLS client certificate: ${e.message}")
            null
        }
    }

    private fun postPayloadToEndpoints(jsonPayload: String, endpoints: List<String>): Boolean {
        var lastError: String? = null
        for (urlStr in endpoints) {
            try {
                val url = java.net.URL(urlStr)
                val timestampSec = System.currentTimeMillis() / 1000L
                val nonce = java.util.UUID.randomUUID().toString()
                val signedHeaders = BedtimePolicies.buildSignedTelemetryHeaders(
                    secret = getTelemetrySigningSecret(appContext),
                    timestampSec = timestampSec,
                    nonce = nonce,
                    body = jsonPayload
                )
                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                    if (this is javax.net.ssl.HttpsURLConnection) {
                        getMtlsSocketFactory()?.let { sslSocketFactory = it }
                    }
                    requestMethod = "POST"
                    connectTimeout = 3000
                    readTimeout = 3000
                    setRequestProperty("Content-Type", "application/json")
                    signedHeaders.forEach { (k, v) -> setRequestProperty(k, v) }
                    doOutput = true
                }
                conn.outputStream.use { os ->
                    os.write(jsonPayload.toByteArray(Charsets.UTF_8))
                }
                val code = conn.responseCode
                if (code in 200..299) {
                    Log.i(TAG, "Live Wi-Fi telemetry pushed to $urlStr (code $code)")
                    updateTelemetryDeliveryStatus(success = true)
                    return true
                } else {
                    lastError = "HTTP $code from $urlStr"
                    Log.w(TAG, "HTTP telemetry returned code $code from $urlStr")
                }
            } catch (e: Exception) {
                lastError = "${e.javaClass.simpleName}: ${e.message ?: "request failed"}"
                Log.w(TAG, "HTTP telemetry attempt failed for $urlStr: ${e.message}")
            }
        }
        updateTelemetryDeliveryStatus(
            success = false,
            error = lastError ?: "All telemetry endpoints failed"
        )
        return false
    }

    private fun enqueuePendingTelemetry(jsonPayload: String) {
        val ctx = appContext ?: return
        if (jsonPayload.isBlank()) return
        var newCount: Int? = null
        synchronized(queueLock) {
            try {
                val queueFile = File(ctx.filesDir, PENDING_QUEUE_FILE)
                val existing = if (queueFile.exists()) queueFile.readLines() else emptyList()
                val capped = BedtimePolicies.capPendingTelemetryQueue(existing + jsonPayload)
                FileWriter(queueFile, false).use { fw ->
                    for (line in capped) fw.write(line + "\n")
                }
                newCount = capped.size
            } catch (e: Exception) {
                Log.w(TAG, "Failed to queue pending telemetry: ${e.message}")
            }
        }
        newCount?.let { updatePendingQueueCount(it) }
    }

    private fun flushPendingTelemetry(endpoints: List<String>) {
        val ctx = appContext ?: return
        val lines: List<String>
        synchronized(queueLock) {
            val queueFile = File(ctx.filesDir, PENDING_QUEUE_FILE)
            if (!queueFile.exists()) return
            lines = BedtimePolicies.capPendingTelemetryQueue(queueFile.readLines())
            if (lines.isEmpty()) {
                queueFile.delete()
                updatePendingQueueCount(0)
                return
            }
            queueFile.delete()
        }
        val remaining = mutableListOf<String>()
        var keepQueueing = false
        for (line in lines) {
            if (keepQueueing || !postPayloadToEndpoints(line, endpoints)) {
                keepQueueing = true
                remaining.add(line)
            }
        }
        if (remaining.isNotEmpty()) {
            var finalCount = remaining.size
            synchronized(queueLock) {
                val queueFile = File(ctx.filesDir, PENDING_QUEUE_FILE)
                val existing = if (queueFile.exists()) queueFile.readLines() else emptyList()
                val capped = BedtimePolicies.capPendingTelemetryQueue(remaining + existing)
                FileWriter(queueFile, false).use { fw ->
                    for (r in capped) fw.write(r + "\n")
                }
                finalCount = capped.size
            }
            updatePendingQueueCount(finalCount)
        } else {
            val currentCount = synchronized(queueLock) {
                val queueFile = File(ctx.filesDir, PENDING_QUEUE_FILE)
                if (queueFile.exists()) BedtimePolicies.capPendingTelemetryQueue(queueFile.readLines()).size else 0
            }
            updatePendingQueueCount(currentCount)
        }
    }

    private fun pushTelemetryHttp(jsonPayload: String) {
        scope.launch(Dispatchers.IO) {
            val overrideUrl = getTelemetryEndpointOverride(appContext)
            val endpoints = BedtimePolicies.resolveTelemetryEndpoints(overrideUrl)
            flushPendingTelemetry(endpoints)
            if (!postPayloadToEndpoints(jsonPayload, endpoints)) {
                enqueuePendingTelemetry(jsonPayload)
            }
        }
    }
}
