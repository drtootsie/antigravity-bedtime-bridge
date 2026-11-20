package com.example.bedtimebridge.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import com.example.bedtimebridge.MainActivity
import com.example.bedtimebridge.util.TonieStoryEngine
import java.util.Calendar

class BedtimeDockReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        Log.i(TAG, "Received broadcast action: $action")

        val isBoot = action == Intent.ACTION_BOOT_COMPLETED || action == Intent.ACTION_LOCKED_BOOT_COMPLETED
        val isDockOrPower = action == Intent.ACTION_POWER_CONNECTED || action == Intent.ACTION_DOCK_EVENT

        if (isDockOrPower || isBoot) {
            val cal = Calendar.getInstance()
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val minute = cal.get(Calendar.MINUTE)
            val timeInMinutes = hour * 60 + minute

            // Widened bedtime window: 6:00 PM (18:00 = 1080 min) to 7:00 AM (07:00 = 420 min)
            val isBedtimeWindow = (timeInMinutes >= 18 * 60) || (timeInMinutes < 7 * 60)

            Log.i(TAG, "Event $action at %02d:%02d. In bedtime window: %b".format(hour, minute, isBedtimeWindow))

            // On boot, verify device is docked/plugged in before launching sleep clock
            var shouldLaunch = isBedtimeWindow
            if (isBoot) {
                val batteryStatus: Intent? = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val plugged = batteryStatus?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
                val isPlugged = plugged == BatteryManager.BATTERY_PLUGGED_AC ||
                        plugged == BatteryManager.BATTERY_PLUGGED_USB ||
                        plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS
                shouldLaunch = shouldLaunch && isPlugged
                Log.i(TAG, "Boot event: isPlugged=$isPlugged, shouldLaunch=$shouldLaunch")
            }

            if (shouldLaunch) {
                // Clamp volume before audio begins
                TonieStoryEngine.enforceBedtimeVolume(context)

                val launchIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    putExtra(MainActivity.EXTRA_AUTO_LAUNCH_SLEEP, true)
                }
                try {
                    context.startActivity(launchIntent)
                    Log.i(TAG, "Successfully triggered BedtimeBridgeApp launch from receiver (action=$action)")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to launch BedtimeBridgeApp from receiver", e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "BedtimeDockReceiver"
    }
}
