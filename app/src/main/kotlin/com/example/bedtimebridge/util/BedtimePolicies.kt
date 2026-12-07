package com.example.bedtimebridge.util

enum class BleProximityZone(val wireValue: String, val debounceMs: Long) {
    BEDSIDE("BEDSIDE", 25000L),
    IN_ROOM("IN_ROOM", 25000L)
}

enum class ParentIdentity {
    HALEY,
    PAUL
}

data class WearableMatch(
    val parent: ParentIdentity,
    val wearableName: String
)

data class BleVisitState(
    val parent: ParentIdentity,
    val wearableName: String,
    val zone: BleProximityZone,
    val enteredAtMs: Long,
    val lastSeenMs: Long
)

enum class SleepClockPhase {
    NIGHT_SLEEP,
    DAWN_BRIDGE,
    OK_TO_WAKE
}

data class TelemetryDeliveryStatus(
    val consecutiveFailures: Int = 0,
    val totalFailures: Int = 0,
    val lastError: String? = null,
    val isAlertActive: Boolean = false,
    val pendingQueueCount: Int = 0,
    val lastSuccessfulSyncEpochMs: Long? = null
)

/**
 * Pure, JVM-testable bedtime domain policies shared across MainActivity,
 * BedtimeDockReceiver, SleepSensorManager, TonieStoryEngine, and CircadianSoundEngine.
 */
object BedtimePolicies {
    const val DAWN_BRIDGE_START_MINUTE = 5 * 60     // 5:00 AM
    const val OK_TO_WAKE_START_MINUTE = 7 * 60 + 15 // 7:15 AM
    const val OK_TO_WAKE_END_MINUTE = 19 * 60       // 7:00 PM
    const val DOCK_WINDOW_START_MINUTE = 18 * 60    // 6:00 PM
    const val DOCK_WINDOW_END_MINUTE = 7 * 60 + 15  // 7:15 AM
    const val ULTRA_DIM_BRIGHTNESS = 0.035f
    const val WAKE_BRIGHTNESS = 0.18f
    const val RINGCONN_STATIC_MAC = "F8:79:99:C0:48:28"
    const val BLE_EXIT_TIMEOUT_MS = 60_000L
    const val TELEMETRY_PATH = "/api/bedtime/telemetry"
    const val DEFAULT_PRIMARY_TELEMETRY_URL = "https://telemetry.pepperpancoast.com/api/bedtime/telemetry"
    const val DEFAULT_FALLBACK_TELEMETRY_URL = "https://agy.pepperpancoast.com/api/bedtime/telemetry"
    const val TELEMETRY_FAILURE_ALERT_THRESHOLD = 3
    const val MAX_PENDING_TELEMETRY_QUEUE = 200
    const val DEFAULT_WAKE_CHIME_VOLUME = 0.22f
    const val MIN_WAKE_CHIME_VOLUME = 0.05f
    const val MAX_WAKE_CHIME_VOLUME = 0.60f

    fun clampWakeChimeVolume(volume: Float): Float {
        return volume.coerceIn(MIN_WAKE_CHIME_VOLUME, MAX_WAKE_CHIME_VOLUME)
    }

    /**
     * Returns remaining minutes until [wakeStartMinute] (default 7:15 AM),
     * or 0 when already inside the OK_TO_WAKE window.
     */
    fun computeMinutesUntilWake(
        hour24: Int,
        minute: Int,
        wakeStartMinute: Int = OK_TO_WAKE_START_MINUTE
    ): Int {
        if (resolveSleepClockPhase(hour24, minute) == SleepClockPhase.OK_TO_WAKE) {
            return 0
        }
        val minuteOfDay = hour24 * 60 + minute
        return if (minuteOfDay < wakeStartMinute) {
            wakeStartMinute - minuteOfDay
        } else {
            (24 * 60 - minuteOfDay) + wakeStartMinute
        }
    }

    fun formatWakeCountdown(minutesUntilWake: Int): String {
        if (minutesUntilWake <= 0) return "Wake window active"
        val hours = minutesUntilWake / 60
        val mins = minutesUntilWake % 60
        return when {
            hours == 0 -> "${mins}m until wake"
            mins == 0 -> "${hours}h until wake"
            else -> "${hours}h ${mins}m until wake"
        }
    }

    /**
     * Filters blank lines and bounds the pending telemetry queue to the most recent
     * [maxEntries] payloads so offline periods cannot grow the queue file unboundedly.
     */
    fun capPendingTelemetryQueue(
        lines: List<String>,
        maxEntries: Int = MAX_PENDING_TELEMETRY_QUEUE
    ): List<String> {
        if (maxEntries <= 0) return emptyList()
        val nonBlank = lines.filter { it.isNotBlank() }
        return if (nonBlank.size <= maxEntries) nonBlank else nonBlank.takeLast(maxEntries)
    }

    fun recordTelemetrySuccess(
        current: TelemetryDeliveryStatus,
        syncedAtEpochMs: Long = System.currentTimeMillis()
    ): TelemetryDeliveryStatus {
        return current.copy(
            consecutiveFailures = 0,
            lastError = null,
            isAlertActive = false,
            lastSuccessfulSyncEpochMs = syncedAtEpochMs
        )
    }

    fun recordTelemetryFailure(
        current: TelemetryDeliveryStatus,
        error: String,
        alertThreshold: Int = TELEMETRY_FAILURE_ALERT_THRESHOLD
    ): TelemetryDeliveryStatus {
        val nextConsecutive = current.consecutiveFailures + 1
        val normalizedError = error.trim().ifEmpty { "Unknown telemetry delivery error" }
        return current.copy(
            consecutiveFailures = nextConsecutive,
            totalFailures = current.totalFailures + 1,
            lastError = normalizedError,
            isAlertActive = nextConsecutive >= alertThreshold.coerceAtLeast(1)
        )
    }

    fun updatePendingTelemetryCount(
        current: TelemetryDeliveryStatus,
        pendingCount: Int
    ): TelemetryDeliveryStatus {
        return current.copy(pendingQueueCount = pendingCount.coerceAtLeast(0))
    }

    fun formatLastSyncTimestamp(
        epochMs: Long?,
        timeZoneId: String = "America/Chicago"
    ): String {
        if (epochMs == null || epochMs <= 0L) return "Never"
        val formatter = java.text.SimpleDateFormat("MMM d, h:mm:ss a", java.util.Locale.US).apply {
            timeZone = java.util.TimeZone.getTimeZone(timeZoneId)
        }
        return formatter.format(java.util.Date(epochMs))
    }

    fun formatTelemetryRetryStatus(
        pendingCount: Int,
        lastSuccessfulSyncEpochMs: Long?,
        timeZoneId: String = "America/Chicago"
    ): String {
        val safeCount = pendingCount.coerceAtLeast(0)
        val syncLabel = formatLastSyncTimestamp(lastSuccessfulSyncEpochMs, timeZoneId)
        return "Queued: $safeCount • Last Pepper-GCP sync: $syncLabel"
    }

    fun normalizeTelemetryEndpoint(rawUrl: String?): String? {
        val trimmed = rawUrl?.trim()?.trimEnd('/') ?: return null
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("https://", ignoreCase = true) &&
            !trimmed.startsWith("http://", ignoreCase = true)
        ) {
            return null
        }
        return if (trimmed.endsWith(TELEMETRY_PATH, ignoreCase = true)) {
            trimmed
        } else {
            "$trimmed$TELEMETRY_PATH"
        }
    }

    fun resolveTelemetryEndpoints(customOverrideUrl: String? = null): List<String> {
        val ordered = linkedSetOf<String>()
        normalizeTelemetryEndpoint(customOverrideUrl)?.let { ordered.add(it) }
        ordered.add(DEFAULT_PRIMARY_TELEMETRY_URL)
        ordered.add(DEFAULT_FALLBACK_TELEMETRY_URL)
        return ordered.toList()
    }

    fun resolveSleepClockPhase(hour24: Int, minute: Int): SleepClockPhase {
        val minuteOfDay = hour24 * 60 + minute
        return when {
            minuteOfDay in OK_TO_WAKE_START_MINUTE until OK_TO_WAKE_END_MINUTE -> SleepClockPhase.OK_TO_WAKE
            minuteOfDay in DAWN_BRIDGE_START_MINUTE until OK_TO_WAKE_START_MINUTE -> SleepClockPhase.DAWN_BRIDGE
            else -> SleepClockPhase.NIGHT_SLEEP
        }
    }

    fun isOkToWake(hour24: Int, minute: Int): Boolean {
        return resolveSleepClockPhase(hour24, minute) == SleepClockPhase.OK_TO_WAKE
    }

    fun isDockBedtimeWindow(hour24: Int, minute: Int): Boolean {
        val minuteOfDay = hour24 * 60 + minute
        return (minuteOfDay >= DOCK_WINDOW_START_MINUTE) || (minuteOfDay < DOCK_WINDOW_END_MINUTE)
    }

    fun shouldKeepScreenOn(
        isSleepScreenActive: Boolean,
        isCharging: Boolean,
        isOkToWake: Boolean
    ): Boolean {
        return isSleepScreenActive || (isCharging && !isOkToWake)
    }

    fun computeScreenBrightness(
        enableDim: Boolean,
        isWake: Boolean,
        brightnessOverrideNone: Float = -1.0f
    ): Float {
        return when {
            isWake -> WAKE_BRIGHTNESS
            enableDim -> ULTRA_DIM_BRIGHTNESS
            else -> brightnessOverrideNone
        }
    }

    fun evaluateAcousticSpike(db: Float, rollingBaselineDb: Float): Boolean {
        val deltaDb = db - rollingBaselineDb
        return (deltaDb >= 8.5f && db >= 46.0f) ||
            (rollingBaselineDb < 42.0f && db >= 54.0f) ||
            (db >= 62.0f)
    }

    fun classifyAcousticLevel(db: Float, deltaDb: Float): String {
        return when {
            db >= 65.0f -> "CRY_LOUD"
            db >= 58.0f -> "CRY_VOCAL"
            deltaDb >= 8.5f -> "SPIKE_ABOVE_AUDIO"
            else -> "BED_RUSTLE"
        }
    }

    fun classifyBleProximity(rssi: Int): BleProximityZone? {
        if (rssi < -78) return null
        return when {
            rssi >= -68 -> BleProximityZone.BEDSIDE
            else -> BleProximityZone.IN_ROOM
        }
    }

    /**
     * Returns visit duration in seconds once a parent's wearable has been absent
     * for at least [timeoutMs], or null if they are still present.
     */
    fun evaluateBleVisitExit(
        visit: BleVisitState?,
        nowMs: Long,
        timeoutMs: Long = BLE_EXIT_TIMEOUT_MS
    ): Long? {
        if (visit == null) return null
        if (nowMs - visit.lastSeenMs < timeoutMs) return null
        return ((visit.lastSeenMs - visit.enteredAtMs).coerceAtLeast(0L) / 1000L)
    }

    /**
     * Story player software gain: always 1.0f so the app never attenuates
     * user-selected bedtime story volume overnight.
     */
    fun computeStoryPlayerGain(@Suppress("UNUSED_PARAMETER") hour24: Int, @Suppress("UNUSED_PARAMETER") minute: Int): Float {
        return 1.0f
    }

    /**
     * Nighttime hardware STREAM_MUSIC volume ceiling: disabled (null) so the app
     * preserves the user's chosen hardware media volume across tracks and overnight.
     */
    fun computeMaxNightStreamVolume(
        @Suppress("UNUSED_PARAMETER") maxVolume: Int,
        @Suppress("UNUSED_PARAMETER") hour24: Int,
        @Suppress("UNUSED_PARAMETER") minute: Int
    ): Int? {
        return null
    }

    fun identifyParentWearable(
        address: String,
        rawName: String,
        hasOuraMfg: Boolean,
        hasOuraUuid: Boolean
    ): WearableMatch? {
        val isOura = hasOuraMfg || hasOuraUuid || rawName.contains("Oura", ignoreCase = true)
        val isHaley = isOura || rawName.contains("Haley", ignoreCase = true)
        if (isHaley) {
            return WearableMatch(ParentIdentity.HALEY, "Oura Ring")
        }

        val isRingConnMac = address.equals(RINGCONN_STATIC_MAC, ignoreCase = true)
        val isRingConnName = rawName.contains("RingConn", ignoreCase = true) ||
            rawName.contains("Air-4828", ignoreCase = true)
        val isRingConn = isRingConnMac || isRingConnName
        val isPaul = isRingConn ||
            rawName.contains("Pixel Watch", ignoreCase = true) ||
            rawName.contains("Paul", ignoreCase = true) ||
            rawName.contains("Forerunner", ignoreCase = true) ||
            rawName.contains("Pixel 10", ignoreCase = true)
        if (isPaul) {
            val wearable = if (isRingConn) "RingConn" else "Paul Wearable"
            return WearableMatch(ParentIdentity.PAUL, wearable)
        }
        return null
    }

    fun isStoryAudioFileName(fileName: String): Boolean {
        return fileName.endsWith(".mp3", ignoreCase = true) &&
            !fileName.contains("Noise", ignoreCase = true)
    }

    fun sanitizeTonieTrackTitle(nameWithoutExtension: String): String {
        return nameWithoutExtension
            .replace(Regex("^\\d+\\s*-\\s*"), "")
            .replace("(Loop 2)", "🌙")
            .replace("(Encore Closer)", "⭐")
    }

    fun computeFadeOutVolume(startingVolume: Float, remainingSeconds: Int): Float {
        return if (remainingSeconds in 1..30) {
            (startingVolume * (remainingSeconds / 30.0f)).coerceAtLeast(0.001f)
        } else {
            startingVolume
        }
    }

    /**
     * Computes lowercase hex HMAC-SHA256 digest of [message] using UTF-8 [secret].
     */
    fun computeHmacSha256Hex(secret: String, message: String): String {
        val mac = javax.crypto.Mac.getInstance("HmacSHA256")
        val keySpec = javax.crypto.spec.SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256")
        mac.init(keySpec)
        return mac.doFinal(message.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(java.util.Locale.US, it) }
    }

    /**
     * Builds replay-protected telemetry headers (`X-AGY-Timestamp`, UUID `X-AGY-Nonce`,
     * lowercase hex `X-AGY-Signature` over `"{timestamp}.{nonce}.{body}"`, and `X-AGY-Device`).
     */
    fun buildSignedTelemetryHeaders(
        secret: String,
        timestampSec: Long = System.currentTimeMillis() / 1000L,
        nonce: String = java.util.UUID.randomUUID().toString(),
        body: String,
        deviceId: String = "theo-pixel7a"
    ): Map<String, String> {
        val normalizedSecret = secret.trim()
        if (normalizedSecret.isEmpty()) return emptyMap()
        val tsStr = timestampSec.toString()
        val sig = computeHmacSha256Hex(normalizedSecret, "$tsStr.$nonce.$body")
        return mapOf(
            "X-AGY-Device" to deviceId,
            "X-AGY-Timestamp" to tsStr,
            "X-AGY-Nonce" to nonce,
            "X-AGY-Signature" to sig
        )
    }
}
