package com.example.bedtimebridge.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.bedtimebridge.MainActivity
import com.example.bedtimebridge.util.TonieStoryEngine
import java.util.Calendar

class BedtimeDockReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        Log.i(TAG, "Received broadcast action: $action")

        if (action == Intent.ACTION_POWER_CONNECTED || action == Intent.ACTION_DOCK_EVENT) {
            val cal = Calendar.getInstance()
            val hour = cal.get(Calendar.HOUR_OF_DAY)
            val minute = cal.get(Calendar.MINUTE)
            val timeInMinutes = hour * 60 + minute

            // Bedtime docking window:
            // 6:30 PM (18:30 = 1110 min) to 6:00 AM (06:00 = 360 min)
            val isBedtimeWindow = (timeInMinutes >= 18 * 60 + 30) || (timeInMinutes <= 6 * 60)

            Log.i(TAG, "Dock/Power event detected at %02d:%02d. In bedtime window: %b".format(hour, minute, isBedtimeWindow))

            if (isBedtimeWindow) {
                // Clamp volume before audio begins
                TonieStoryEngine.enforceBedtimeVolume(context)

                val launchIntent = Intent(context, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                    putExtra(MainActivity.EXTRA_AUTO_LAUNCH_SLEEP, true)
                }
                try {
                    context.startActivity(launchIntent)
                    Log.i(TAG, "Successfully triggered BedtimeBridgeApp launch on Qi dock/power connection")
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to launch BedtimeBridgeApp from dock receiver", e)
                }
            }
        }
    }

    companion object {
        private const val TAG = "BedtimeDockReceiver"
    }
}
