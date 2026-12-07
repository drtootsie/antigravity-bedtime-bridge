package com.example.bedtimebridge

import com.example.bedtimebridge.util.BedtimePolicies
import com.example.bedtimebridge.util.BleProximityZone
import com.example.bedtimebridge.util.ParentIdentity
import com.example.bedtimebridge.util.TelemetryDeliveryStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class BedtimePoliciesTest {

    @Test
    fun okToWakeUnifiesAt715AmAndEndsAt700Pm() {
        assertFalse(BedtimePolicies.isOkToWake(5, 0))
        assertFalse(BedtimePolicies.isOkToWake(7, 14))
        assertTrue(BedtimePolicies.isOkToWake(7, 15))
        assertTrue(BedtimePolicies.isOkToWake(12, 0))
        assertTrue(BedtimePolicies.isOkToWake(18, 59))
        assertFalse(BedtimePolicies.isOkToWake(19, 0))
        assertFalse(BedtimePolicies.isOkToWake(23, 59))
        assertFalse(BedtimePolicies.isOkToWake(0, 0))
    }

    @Test
    fun dockBedtimeWindowCovers600PmThrough714Am() {
        assertFalse(BedtimePolicies.isDockBedtimeWindow(7, 15))
        assertFalse(BedtimePolicies.isDockBedtimeWindow(17, 59))
        assertTrue(BedtimePolicies.isDockBedtimeWindow(18, 0))
        assertTrue(BedtimePolicies.isDockBedtimeWindow(22, 30))
        assertTrue(BedtimePolicies.isDockBedtimeWindow(0, 0))
        assertTrue(BedtimePolicies.isDockBedtimeWindow(5, 0))
        assertTrue(BedtimePolicies.isDockBedtimeWindow(7, 14))
    }

    @Test
    fun screenKeepAwakeAndBrightnessProtectOledAndSleep() {
        assertTrue(BedtimePolicies.shouldKeepScreenOn(isSleepScreenActive = true, isCharging = false, isOkToWake = true))
        assertTrue(BedtimePolicies.shouldKeepScreenOn(isSleepScreenActive = false, isCharging = true, isOkToWake = false))
        assertFalse(BedtimePolicies.shouldKeepScreenOn(isSleepScreenActive = false, isCharging = true, isOkToWake = true))
        assertFalse(BedtimePolicies.shouldKeepScreenOn(isSleepScreenActive = false, isCharging = false, isOkToWake = false))

        assertEquals(0.18f, BedtimePolicies.computeScreenBrightness(enableDim = true, isWake = true), 0.0001f)
        assertEquals(0.035f, BedtimePolicies.computeScreenBrightness(enableDim = true, isWake = false), 0.0001f)
        assertEquals(-1.0f, BedtimePolicies.computeScreenBrightness(enableDim = false, isWake = false), 0.0001f)
    }

    @Test
    fun acousticSpikeDetectsCriesAndAdaptiveJumpsOverStories() {
        // Quiet ambient brown noise (~38 dB) -> no spike
        assertFalse(BedtimePolicies.evaluateAcousticSpike(db = 39.0f, rollingBaselineDb = 38.0f))
        // Story playing at 45 dB -> steady 48 dB is not a spike
        assertFalse(BedtimePolicies.evaluateAcousticSpike(db = 48.0f, rollingBaselineDb = 45.0f))
        // Adaptive spike (+9 dB over 42 dB story = 51 dB) -> spike!
        assertTrue(BedtimePolicies.evaluateAcousticSpike(db = 51.0f, rollingBaselineDb = 42.0f))
        // Quiet room stirring (>= 54 dB with baseline < 42 dB) -> spike!
        assertTrue(BedtimePolicies.evaluateAcousticSpike(db = 54.0f, rollingBaselineDb = 38.0f))
        // Clear cry (>= 62 dB) even against louder baseline -> spike!
        assertTrue(BedtimePolicies.evaluateAcousticSpike(db = 62.0f, rollingBaselineDb = 58.0f))

        assertEquals("CRY_LOUD", BedtimePolicies.classifyAcousticLevel(66.0f, 12.0f))
        assertEquals("CRY_VOCAL", BedtimePolicies.classifyAcousticLevel(59.0f, 10.0f))
        assertEquals("SPIKE_ABOVE_AUDIO", BedtimePolicies.classifyAcousticLevel(50.0f, 9.0f))
        assertEquals("BED_RUSTLE", BedtimePolicies.classifyAcousticLevel(55.0f, 6.0f))
    }

    @Test
    fun bleProximityAndParentWearableClassificationWorksForHaleyAndPaul() {
        assertNull(BedtimePolicies.classifyBleProximity(-89))
        assertNull(BedtimePolicies.classifyBleProximity(-88))
        assertNull(BedtimePolicies.classifyBleProximity(-79))
        assertEquals(BleProximityZone.IN_ROOM, BedtimePolicies.classifyBleProximity(-78))
        assertEquals(BleProximityZone.IN_ROOM, BedtimePolicies.classifyBleProximity(-69))
        assertEquals(BleProximityZone.BEDSIDE, BedtimePolicies.classifyBleProximity(-68))
        assertEquals(25000L, BleProximityZone.BEDSIDE.debounceMs)
        assertEquals(25000L, BleProximityZone.IN_ROOM.debounceMs)

        assertEquals(1.0f, BedtimePolicies.computeStoryPlayerGain(19, 30), 0.0001f)
        assertEquals(1.0f, BedtimePolicies.computeStoryPlayerGain(20, 15), 0.0001f)
        assertEquals(1.0f, BedtimePolicies.computeStoryPlayerGain(2, 0), 0.0001f)
        assertEquals(1.0f, BedtimePolicies.computeStoryPlayerGain(7, 14), 0.0001f)
        assertEquals(1.0f, BedtimePolicies.computeStoryPlayerGain(7, 15), 0.0001f)

        val haleyMfg = BedtimePolicies.identifyParentWearable("AA:BB:CC:DD:EE:FF", "", hasOuraMfg = true, hasOuraUuid = false)
        assertNotNull(haleyMfg)
        assertEquals(ParentIdentity.HALEY, haleyMfg!!.parent)
        assertEquals("Oura Ring", haleyMfg.wearableName)

        val paulMac = BedtimePolicies.identifyParentWearable("f8:79:99:c0:48:28", "", hasOuraMfg = false, hasOuraUuid = false)
        assertNotNull(paulMac)
        assertEquals(ParentIdentity.PAUL, paulMac!!.parent)
        assertEquals("RingConn", paulMac.wearableName)

        val paulWatch = BedtimePolicies.identifyParentWearable("11:22:33:44:55:66", "Forerunner 945", hasOuraMfg = false, hasOuraUuid = false)
        assertNotNull(paulWatch)
        assertEquals(ParentIdentity.PAUL, paulWatch!!.parent)
        assertEquals("Paul Wearable", paulWatch.wearableName)

        assertNull(BedtimePolicies.identifyParentWearable("11:22:33:44:55:66", "Random Speaker", hasOuraMfg = false, hasOuraUuid = false))
    }

    @Test
    fun toniePlaylistFilterAndTitleSanitizationFollowStoryRules() {
        assertTrue(BedtimePolicies.isStoryAudioFileName("01 - The Kitty Maid.mp3"))
        assertTrue(BedtimePolicies.isStoryAudioFileName("02 - Story.MP3"))
        assertFalse(BedtimePolicies.isStoryAudioFileName("00 - Theo Brown Noise.mp3"))
        assertFalse(BedtimePolicies.isStoryAudioFileName("notes.txt"))

        assertEquals("The Kitty Maid", BedtimePolicies.sanitizeTonieTrackTitle("01 - The Kitty Maid"))
        assertEquals("Dream Train 🌙", BedtimePolicies.sanitizeTonieTrackTitle("05 - Dream Train (Loop 2)"))
        assertEquals("Goodnight ⭐", BedtimePolicies.sanitizeTonieTrackTitle("09 - Goodnight (Encore Closer)"))
    }

    @Test
    fun circadianFadeOutStepsSmoothlyDownOverFinal30Seconds() {
        assertEquals(0.22f, BedtimePolicies.computeFadeOutVolume(0.22f, 45), 0.0001f)
        assertEquals(0.22f, BedtimePolicies.computeFadeOutVolume(0.22f, 30), 0.0001f)
        assertEquals(0.11f, BedtimePolicies.computeFadeOutVolume(0.22f, 15), 0.0001f)
        assertTrue(BedtimePolicies.computeFadeOutVolume(0.22f, 1) >= 0.001f)
        assertEquals(0.001f, BedtimePolicies.computeFadeOutVolume(0.001f, 1), 0.0001f)
    }

    @Test
    fun telemetryEndpointResolutionPrefersOverrideThenPermanentDomainThenDirectIp() {
        val defaults = BedtimePolicies.resolveTelemetryEndpoints(null)
        assertEquals(
            listOf(
                "https://telemetry.pepperpancoast.com/api/bedtime/telemetry",
                "https://agy.pepperpancoast.com/api/bedtime/telemetry"
            ),
            defaults
        )

        val withRootHost = BedtimePolicies.resolveTelemetryEndpoints("https://custom.example.com/")
        assertEquals(
            listOf(
                "https://custom.example.com/api/bedtime/telemetry",
                "https://telemetry.pepperpancoast.com/api/bedtime/telemetry",
                "https://agy.pepperpancoast.com/api/bedtime/telemetry"
            ),
            withRootHost
        )

        val withFullPath = BedtimePolicies.resolveTelemetryEndpoints("https://telemetry.pepperpancoast.com/api/bedtime/telemetry")
        assertEquals(2, withFullPath.size)
        assertEquals("https://telemetry.pepperpancoast.com/api/bedtime/telemetry", withFullPath[0])

        val withInvalid = BedtimePolicies.resolveTelemetryEndpoints("ftp://invalid.local")
        assertEquals(defaults, withInvalid)
    }

    @Test
    fun sleepClockPhaseCoversNightDawnBridgeAndOkToWake() {
        assertEquals(
            com.example.bedtimebridge.util.SleepClockPhase.NIGHT_SLEEP,
            BedtimePolicies.resolveSleepClockPhase(4, 59)
        )
        assertEquals(
            com.example.bedtimebridge.util.SleepClockPhase.DAWN_BRIDGE,
            BedtimePolicies.resolveSleepClockPhase(5, 0)
        )
        assertEquals(
            com.example.bedtimebridge.util.SleepClockPhase.DAWN_BRIDGE,
            BedtimePolicies.resolveSleepClockPhase(7, 14)
        )
        assertEquals(
            com.example.bedtimebridge.util.SleepClockPhase.OK_TO_WAKE,
            BedtimePolicies.resolveSleepClockPhase(7, 15)
        )
        assertEquals(
            com.example.bedtimebridge.util.SleepClockPhase.NIGHT_SLEEP,
            BedtimePolicies.resolveSleepClockPhase(19, 0)
        )
    }

    @Test
    fun maxNightStreamVolumePreservesUserVolumeAtAllHours() {
        assertEquals(null, BedtimePolicies.computeMaxNightStreamVolume(25, 20, 15))
        assertEquals(null, BedtimePolicies.computeMaxNightStreamVolume(25, 5, 30))
        assertEquals(null, BedtimePolicies.computeMaxNightStreamVolume(25, 7, 14))
        assertEquals(null, BedtimePolicies.computeMaxNightStreamVolume(25, 7, 15))
        assertEquals(null, BedtimePolicies.computeMaxNightStreamVolume(25, 19, 30))
    }

    @Test
    fun bleVisitExitComputesDwellDurationAfterTimeout() {
        val visit = com.example.bedtimebridge.util.BleVisitState(
            parent = ParentIdentity.PAUL,
            wearableName = "RingConn",
            zone = BleProximityZone.BEDSIDE,
            enteredAtMs = 1_000L,
            lastSeenMs = 91_000L
        )
        assertEquals(null, BedtimePolicies.evaluateBleVisitExit(visit, 150_999L))
        assertEquals(90L, BedtimePolicies.evaluateBleVisitExit(visit, 151_000L))
    }

    @Test
    fun hmacSha256SigningProducesExpectedHeadersAndDigest() {
        val secret = "test-secret"
        val headers = BedtimePolicies.buildSignedTelemetryHeaders(
            secret = secret,
            timestampSec = 1700000000L,
            nonce = "nonce-12345678",
            body = "{\"event\":\"BedMotion\"}"
        )
        assertEquals("theo-pixel7a", headers["X-AGY-Device"])
        assertEquals("1700000000", headers["X-AGY-Timestamp"])
        assertEquals("nonce-12345678", headers["X-AGY-Nonce"])
        val sig = headers["X-AGY-Signature"] ?: ""
        assertEquals(64, sig.length)
        assertEquals(
            "6a30f556c8df5bc63f9ba4aa677414a3654ad1cd77d435e7508b58013b196639",
            sig
        )
        assertTrue(BedtimePolicies.buildSignedTelemetryHeaders("", 1700000000L, "nonce-12345678", "{}").isEmpty())
    }

    @Test
    fun hmacSha256SigningMatchesDeterministicCrossRepoVectorAndGeneratesUuidNonce() {
        val headers = BedtimePolicies.buildSignedTelemetryHeaders(
            secret = "  bedtime-bridge-parity-key-2026  ",
            timestampSec = 1765000000L,
            nonce = "11111111-2222-4333-8444-555555555555",
            body = "{\"event\":\"CrySpike\",\"db\":61.5}"
        )
        assertEquals(
            "b025fadb9190b7b38fa5172789dc9f3d7a4f06e1f4b8e381add2e2b7277a4612",
            headers["X-AGY-Signature"]
        )

        val autoHeaders = BedtimePolicies.buildSignedTelemetryHeaders(
            secret = "bedtime-bridge-parity-key-2026",
            body = "{}"
        )
        val generatedNonce = autoHeaders["X-AGY-Nonce"]
        assertNotNull(generatedNonce)
        assertEquals(generatedNonce, java.util.UUID.fromString(generatedNonce).toString())
        assertTrue(BedtimePolicies.buildSignedTelemetryHeaders("   ", body = "{}").isEmpty())
    }

    @Test
    fun telemetryDeliveryTrackingTriggersAlertAtThresholdAndResetsOnSuccess() {
        var status = TelemetryDeliveryStatus()
        assertFalse(status.isAlertActive)
        assertEquals(0, status.consecutiveFailures)
        assertEquals(0, status.totalFailures)
        assertNull(status.lastError)

        status = BedtimePolicies.recordTelemetryFailure(status, "  HTTP 502 from primary  ")
        assertEquals(1, status.consecutiveFailures)
        assertEquals(1, status.totalFailures)
        assertEquals("HTTP 502 from primary", status.lastError)
        assertFalse(status.isAlertActive)

        status = BedtimePolicies.recordTelemetryFailure(status, "SocketTimeoutException: timeout")
        assertEquals(2, status.consecutiveFailures)
        assertEquals(2, status.totalFailures)
        assertFalse(status.isAlertActive)

        status = BedtimePolicies.recordTelemetryFailure(status, "   ")
        assertEquals(3, status.consecutiveFailures)
        assertEquals(3, status.totalFailures)
        assertEquals("Unknown telemetry delivery error", status.lastError)
        assertTrue(status.isAlertActive)

        status = BedtimePolicies.recordTelemetrySuccess(status)
        assertEquals(0, status.consecutiveFailures)
        assertEquals(3, status.totalFailures)
        assertNull(status.lastError)
        assertFalse(status.isAlertActive)
    }

    @Test
    fun pendingTelemetryQueueCapsOldestEntriesAndFiltersBlanks() {
        assertTrue(BedtimePolicies.capPendingTelemetryQueue(listOf("", "  ")).isEmpty())
        assertTrue(BedtimePolicies.capPendingTelemetryQueue(listOf("{\"a\":1}"), maxEntries = 0).isEmpty())

        val input = listOf(" ", "{\"id\":1}", "{\"id\":2}", "", "{\"id\":3}", "{\"id\":4}")
        val capped = BedtimePolicies.capPendingTelemetryQueue(input, maxEntries = 3)
        assertEquals(listOf("{\"id\":2}", "{\"id\":3}", "{\"id\":4}"), capped)

        val underCap = BedtimePolicies.capPendingTelemetryQueue(listOf("{\"id\":1}", "{\"id\":2}"), maxEntries = 5)
        assertEquals(listOf("{\"id\":1}", "{\"id\":2}"), underCap)
    }

    @Test
    fun wakeCountdownComputesRemainingMinutesAndFormatsReadableLabel() {
        assertEquals(735, BedtimePolicies.computeMinutesUntilWake(19, 0))
        assertEquals(465, BedtimePolicies.computeMinutesUntilWake(23, 30))
        assertEquals(435, BedtimePolicies.computeMinutesUntilWake(0, 0))
        assertEquals(135, BedtimePolicies.computeMinutesUntilWake(5, 0))
        assertEquals(1, BedtimePolicies.computeMinutesUntilWake(7, 14))
        assertEquals(0, BedtimePolicies.computeMinutesUntilWake(7, 15))
        assertEquals(0, BedtimePolicies.computeMinutesUntilWake(15, 0))

        assertEquals("Wake window active", BedtimePolicies.formatWakeCountdown(0))
        assertEquals("1m until wake", BedtimePolicies.formatWakeCountdown(1))
        assertEquals("45m until wake", BedtimePolicies.formatWakeCountdown(45))
        assertEquals("1h until wake", BedtimePolicies.formatWakeCountdown(60))
        assertEquals("2h 15m until wake", BedtimePolicies.formatWakeCountdown(135))
        assertEquals("12h 15m until wake", BedtimePolicies.formatWakeCountdown(735))
    }

    @Test
    fun wakeChimeVolumeClampsToGentleBounds() {
        assertEquals(BedtimePolicies.MIN_WAKE_CHIME_VOLUME, BedtimePolicies.clampWakeChimeVolume(0.0f), 0.0001f)
        assertEquals(0.22f, BedtimePolicies.clampWakeChimeVolume(0.22f), 0.0001f)
        assertEquals(BedtimePolicies.MAX_WAKE_CHIME_VOLUME, BedtimePolicies.clampWakeChimeVolume(0.95f), 0.0001f)
    }

    @Test
    fun telemetryRetryStatusTracksPendingCountAndLastSyncTimestamp() {
        var status = TelemetryDeliveryStatus()
        assertEquals(0, status.pendingQueueCount)
        assertNull(status.lastSuccessfulSyncEpochMs)
        assertEquals("Never", BedtimePolicies.formatLastSyncTimestamp(null))
        assertEquals("Never", BedtimePolicies.formatLastSyncTimestamp(0L))
        assertEquals(
            "Queued: 0 • Last Pepper-GCP sync: Never",
            BedtimePolicies.formatTelemetryRetryStatus(status.pendingQueueCount, status.lastSuccessfulSyncEpochMs)
        )

        status = BedtimePolicies.updatePendingTelemetryCount(status, -4)
        assertEquals(0, status.pendingQueueCount)

        status = BedtimePolicies.updatePendingTelemetryCount(status, 3)
        status = BedtimePolicies.recordTelemetryFailure(status, "timeout")
        assertEquals(3, status.pendingQueueCount)
        assertEquals(1, status.consecutiveFailures)

        val syncMs = 1_765_000_000_000L
        status = BedtimePolicies.recordTelemetrySuccess(status, syncedAtEpochMs = syncMs)
        assertEquals(0, status.consecutiveFailures)
        assertEquals(3, status.pendingQueueCount)
        assertEquals(syncMs, status.lastSuccessfulSyncEpochMs)

        status = BedtimePolicies.updatePendingTelemetryCount(status, 0)
        val expectedTs = BedtimePolicies.formatLastSyncTimestamp(syncMs, "UTC")
        assertEquals(
            "Queued: 0 • Last Pepper-GCP sync: $expectedTs",
            BedtimePolicies.formatTelemetryRetryStatus(status.pendingQueueCount, status.lastSuccessfulSyncEpochMs, "UTC")
        )
    }
}
