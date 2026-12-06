package com.example.bedtimebridge.util

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeviceUsageTrackerTest {
    @Test
    fun mergeEventIntoJson_aggregatesSessionsAndEvents() {
        val first = DeviceUsageTracker.mergeEventIntoJson(
            existingJson = null,
            appName = "antigravity-bedtime-bridge",
            incrementSession = true,
            type = "screen_view",
            screen = "MainActivity"
        )
        val second = DeviceUsageTracker.mergeEventIntoJson(
            existingJson = first,
            appName = "antigravity-bedtime-bridge",
            incrementSession = true,
            type = "screen_view",
            screen = "MainActivity"
        )
        assertTrue(second.contains("\"sessions\": 2"))
        assertTrue(second.contains("\"count\":2"))
    }
}
