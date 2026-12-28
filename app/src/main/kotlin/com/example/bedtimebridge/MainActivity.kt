package com.example.bedtimebridge

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.animation.core.*
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bedtimebridge.util.BedtimePolicies
import com.example.bedtimebridge.util.CircadianSoundEngine
import com.example.bedtimebridge.util.DeviceUsageTracker
import com.example.bedtimebridge.util.SleepClockPhase
import com.example.bedtimebridge.util.SleepSensorManager
import com.example.bedtimebridge.util.TonieStoryEngine
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

// OLED Deep Night Colors (Zero Blue Light Emission)
val AmberGlow = Color(0xFFFF9500)
val MintCalm = Color(0xFF30D158)
val OledPitchBlack = Color(0xFF000000)
val OledDarkSurface = Color(0xFF0C0C0E)
val OledBorder = Color(0xFF1E1E22)
val TextDim = Color(0xFF636366)
val TextMutedWarm = Color(0xFFA1A1A6)
val TextWarmWhite = Color(0xFFF2F2F7)

class MainActivity : ComponentActivity() {

    private val autoLaunchSleepTrigger = mutableStateOf(false)
    private val isDeviceCharging = mutableStateOf(false)

    private val powerConnectionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            checkChargingState()
        }
    }

    private fun checkChargingState() {
        val batteryStatus: Intent? = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val status = batteryStatus?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val plugged = batteryStatus?.getIntExtra(BatteryManager.EXTRA_PLUGGED, -1) ?: -1
        val isPlugged = plugged == BatteryManager.BATTERY_PLUGGED_AC ||
                plugged == BatteryManager.BATTERY_PLUGGED_USB ||
                plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL ||
                isPlugged
        isDeviceCharging.value = charging
        Log.i(TAG, "checkChargingState: status=$status, plugged=$plugged, isPlugged=$isPlugged, charging=$charging")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DeviceUsageTracker.initSession(this)

        // Allow app to show over lockscreen and turn screen on
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }

        // Register power receiver to monitor charging status
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
            addAction(Intent.ACTION_BATTERY_CHANGED)
        }
        registerReceiver(powerConnectionReceiver, filter)
        checkChargingState()

        checkAutoLaunchIntent(intent)
        requestRequiredPermissions()

        setContent {
            val context = LocalContext.current
            val tonieState by TonieStoryEngine.playbackState.collectAsState()
            val sensorData by SleepSensorManager.sensorData.collectAsState()
            var isSleepScreenActive by remember { mutableStateOf(autoLaunchSleepTrigger.value) }

            // Live Time updates & OK-To-Wake state
            var currentTime by remember {
                mutableStateOf(SimpleDateFormat("h:mm", Locale.getDefault()).format(Date()))
            }
            var currentAmPm by remember {
                mutableStateOf(SimpleDateFormat("a", Locale.getDefault()).format(Date()))
            }
            var currentHour24 by remember {
                mutableIntStateOf(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
            }
            var currentMinute by remember {
                mutableIntStateOf(Calendar.getInstance().get(Calendar.MINUTE))
            }
            // 5:00 AM - 7:14 AM = Dawn Bridge, 7:15 AM - 6:59 PM = OK-To-Wake, 7:00 PM - 4:59 AM = Night Sleep
            val sleepPhase = BedtimePolicies.resolveSleepClockPhase(currentHour24, currentMinute)
            val isOkToWake = sleepPhase == SleepClockPhase.OK_TO_WAKE
            val isDawnBridge = sleepPhase == SleepClockPhase.DAWN_BRIDGE
            val minutesUntilWake = BedtimePolicies.computeMinutesUntilWake(currentHour24, currentMinute)
            val wakeCountdownLabel = BedtimePolicies.formatWakeCountdown(minutesUntilWake)
            val dawnAmber = Color(0xFFFFB74D)

            // Charging and Bedtime Screen Policy:
            // Screen stays awake unconditionally when in sleep mode, or when docked during night sleep hours
            val isCharging by isDeviceCharging
            val shouldKeepScreenOn = BedtimePolicies.shouldKeepScreenOn(isSleepScreenActive, isCharging, isOkToWake)

            // Bedside override feedback state
            var bedsideFeedbackText by remember { mutableStateOf<String?>(null) }
            LaunchedEffect(bedsideFeedbackText) {
                if (bedsideFeedbackText != null) {
                    delay(2500L)
                    bedsideFeedbackText = null
                }
            }

            fun triggerBedsideOverride(parent: String, action: String) {
                try {
                    val vib = context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        vib?.vibrate(android.os.VibrationEffect.createOneShot(35L, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION")
                        vib?.vibrate(35L)
                    }
                } catch (_: Exception) {}
                SleepSensorManager.logParentManualOverride(parent, action)
                bedsideFeedbackText = "✓ $parent: $action Logged"
            }

            // Parent telemetry endpoint & HMAC secret dialog state
            var showEndpointDialog by remember { mutableStateOf(false) }
            var endpointDraft by remember {
                mutableStateOf(SleepSensorManager.getTelemetryEndpointOverride(context))
            }
            var savedEndpointOverride by remember {
                mutableStateOf(SleepSensorManager.getTelemetryEndpointOverride(context))
            }
            var secretDraft by remember {
                mutableStateOf(SleepSensorManager.getCustomTelemetrySigningSecret(context))
            }
            var hasSavedSecret by remember {
                mutableStateOf(SleepSensorManager.getTelemetrySigningSecret(context).isNotEmpty())
            }
            var savedWakeChimeVolume by remember {
                mutableFloatStateOf(SleepSensorManager.getWakeChimeVolume(context))
            }
            var wakeChimeVolumeDraft by remember {
                mutableFloatStateOf(SleepSensorManager.getWakeChimeVolume(context))
            }
            var isPreviewingChime by remember { mutableStateOf(false) }

            // Toddler Touch-Lock State (Requires 3-second continuous hold to exit sleep screen)
            var isHoldTouching by remember { mutableStateOf(false) }
            var holdProgress by remember { mutableFloatStateOf(0f) }

            // Dynamic Power & Screen policy: keep awake only when docked + playing at night
            LaunchedEffect(shouldKeepScreenOn, isSleepScreenActive, isOkToWake) {
                applyPowerAndScreenPolicy(shouldKeepScreenOn, isSleepScreenActive, isOkToWake)
            }

            // Bedside Notification & Ringer Silencing Policy
            LaunchedEffect(isSleepScreenActive) {
                setBedsideSilence(isSleepScreenActive)
            }

            // Sync with auto-launch trigger if docked while running
            LaunchedEffect(autoLaunchSleepTrigger.value) {
                if (autoLaunchSleepTrigger.value) {
                    isSleepScreenActive = true
                    autoLaunchSleepTrigger.value = false
                    SleepSensorManager.logSessionStarted("DOCK_AUTO_LAUNCH")
                }
            }

            // 5:00 AM Dawn Bridge + 7:15 AM OK-To-Wake Event Telemetry
            var hasLoggedDawnBridgeToday by remember { mutableStateOf(false) }
            LaunchedEffect(isDawnBridge) {
                if (isDawnBridge && !hasLoggedDawnBridgeToday) {
                    hasLoggedDawnBridgeToday = true
                    SleepSensorManager.logDawnBridgeStarted()
                } else if (!isDawnBridge) {
                    hasLoggedDawnBridgeToday = false
                }
            }

            var hasLoggedOkToWakeToday by remember { mutableStateOf(false) }
            LaunchedEffect(isOkToWake) {
                if (isOkToWake && !hasLoggedOkToWakeToday) {
                    hasLoggedOkToWakeToday = true
                    SleepSensorManager.logOkToWakeTriggered()
                } else if (!isOkToWake) {
                    hasLoggedOkToWakeToday = false
                }
            }

            // Continuous Touch-Lock Timer
            LaunchedEffect(isHoldTouching) {
                if (isHoldTouching) {
                    val startTime = System.currentTimeMillis()
                    val targetMs = 3000L
                    while (isHoldTouching) {
                        val elapsed = System.currentTimeMillis() - startTime
                        holdProgress = (elapsed.toFloat() / targetMs).coerceIn(0f, 1f)
                        if (holdProgress >= 1f) {
                            // Unlocked after full 3-second intentional hold
                            isSleepScreenActive = false
                            holdProgress = 0f
                            isHoldTouching = false
                            break
                        }
                        delay(25L)
                    }
                } else {
                    holdProgress = 0f
                }
            }

            // 9-Second Parasympathetic "Calm Breath" Animation for Sleep Moon
            val infiniteTransition = rememberInfiniteTransition(label = "SleepMoonBreathe")
            val moonBreatheScale by infiniteTransition.animateFloat(
                initialValue = 0.93f,
                targetValue = 1.07f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 4500, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "MoonScale"
            )
            val moonBreatheAlpha by infiniteTransition.animateFloat(
                initialValue = 0.70f,
                targetValue = 0.98f,
                animationSpec = infiniteRepeatable(
                    animation = tween(durationMillis = 4500, easing = FastOutSlowInEasing),
                    repeatMode = RepeatMode.Reverse
                ),
                label = "MoonAlpha"
            )

            LaunchedEffect(Unit) {
                TonieStoryEngine.loadPlaylist()
                SleepSensorManager.start(context)
                SleepSensorManager.logSessionStarted(if (isSleepScreenActive) "DOCK_AUTO_LAUNCH" else "APP_LAUNCH")

                // Auto-start Tonie stories loop if not already playing
                if (!tonieState.isPlaying) {
                    TonieStoryEngine.playTrack(context, 0)
                }

                while (true) {
                    val now = Date()
                    val cal = Calendar.getInstance()
                    currentTime = SimpleDateFormat("h:mm", Locale.getDefault()).format(now)
                    currentAmPm = SimpleDateFormat("a", Locale.getDefault()).format(now)
                    currentHour24 = cal.get(Calendar.HOUR_OF_DAY)
                    currentMinute = cal.get(Calendar.MINUTE)
                    delay(3000L)
                }
            }

            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = OledPitchBlack,
                    surface = OledDarkSurface,
                    primary = AmberGlow
                )
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(OledPitchBlack)
                ) {
                    if (isSleepScreenActive) {
                        // Fullscreen Zero-Distraction Ambient OLED Sleep Display (100% Black Pixels + 1% Ultra-Dim)
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(OledPitchBlack)
                                .pointerInput(Unit) {
                                    awaitEachGesture {
                                        awaitFirstDown(requireUnconsumed = false)
                                        isHoldTouching = true
                                        waitForUpOrCancellation()
                                        isHoldTouching = false
                                    }
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.Center,
                                modifier = Modifier.padding(24.dp)
                            ) {
                                Image(
                                    painter = painterResource(if (isOkToWake) R.drawable.ic_wake_sun else R.drawable.ic_sleep_moon),
                                    contentDescription = "Sleep Icon",
                                    modifier = Modifier
                                        .size(200.dp)
                                        .graphicsLayer {
                                            if (!isOkToWake) {
                                                scaleX = moonBreatheScale
                                                scaleY = moonBreatheScale
                                                alpha = moonBreatheAlpha
                                            }
                                        }
                                )
                                Spacer(modifier = Modifier.height(16.dp))
                                Row(verticalAlignment = Alignment.Bottom) {
                                    Text(
                                        text = currentTime,
                                        fontSize = 96.sp,
                                        fontWeight = FontWeight.Thin,
                                        fontFamily = FontFamily.Monospace,
                                        color = when {
                                            isOkToWake -> MintCalm
                                            isDawnBridge -> dawnAmber.copy(alpha = 0.9f)
                                            else -> AmberGlow.copy(alpha = 0.85f)
                                        },
                                        letterSpacing = (-4).sp
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = currentAmPm,
                                        fontSize = 24.sp,
                                        color = TextDim,
                                        modifier = Modifier.padding(bottom = 18.dp)
                                    )
                                }
                                Spacer(modifier = Modifier.height(12.dp))
                                Text(
                                    text = when {
                                        isOkToWake -> "☀️ 7:15 AM • OK TO WAKE UP!"
                                        isDawnBridge -> "🌅 Almost morning • Cozy until 7:15 AM"
                                        else -> "🌙 Night time • Stay cozy in bed"
                                    },
                                    fontSize = 17.sp,
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.SemiBold,
                                    color = when {
                                        isOkToWake -> MintCalm
                                        isDawnBridge -> dawnAmber.copy(alpha = 0.85f)
                                        else -> AmberGlow.copy(alpha = 0.7f)
                                    }
                                )

                                if (!isOkToWake) {
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "⏳ $wakeCountdownLabel",
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (isDawnBridge) dawnAmber.copy(alpha = 0.75f) else TextDim.copy(alpha = 0.85f)
                                    )
                                }

                                if (tonieState.isPlaying) {
                                    Spacer(modifier = Modifier.height(28.dp))
                                    Text(
                                        text = "📖 ${tonieState.currentTrackTitle}",
                                        fontSize = 13.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TextDim.copy(alpha = 0.8f),
                                        maxLines = 1
                                    )
                                }

                                Spacer(modifier = Modifier.height(36.dp))

                                // Dynamic Touch-Lock Feedback
                                if (holdProgress > 0f) {
                                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                        LinearProgressIndicator(
                                            progress = { holdProgress },
                                            modifier = Modifier
                                                .width(180.dp)
                                                .height(6.dp)
                                                .clip(RoundedCornerShape(3.dp)),
                                            color = AmberGlow,
                                            trackColor = OledBorder
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        val remainingSec = String.format(Locale.US, "%.1f", (1f - holdProgress) * 3f)
                                        Text(
                                            text = "Unlocking... Hold for ${remainingSec}s",
                                            fontSize = 12.sp,
                                            fontFamily = FontFamily.Monospace,
                                            fontWeight = FontWeight.Bold,
                                            color = AmberGlow
                                        )
                                    }
                                } else {
                                    Text(
                                        text = "🔒 Touch Lock Active • Hold 3s to view controls",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TextDim.copy(alpha = 0.45f)
                                    )
                                }

                                Spacer(modifier = Modifier.height(16.dp))

                                // Transient Bedside Confirmation Pill
                                if (bedsideFeedbackText != null) {
                                    Text(
                                        text = bedsideFeedbackText ?: "",
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        fontWeight = FontWeight.Bold,
                                        color = MintCalm
                                    )
                                    Spacer(modifier = Modifier.height(8.dp))
                                }

                                // Subtle 1-Tap Bedside Parent Override Drawer (Zero Blue Light)
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF19140C))
                                            .border(1.dp, Color(0xFF2E2211), RoundedCornerShape(8.dp))
                                            .clickable {
                                                triggerBedsideOverride("Paul", "Bedside Settle")
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Text("👨‍👦 Dad Settle", fontSize = 10.sp, color = AmberGlow.copy(alpha = 0.6f), fontFamily = FontFamily.Monospace)
                                    }

                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF19140C))
                                            .border(1.dp, Color(0xFF2E2211), RoundedCornerShape(8.dp))
                                            .clickable {
                                                triggerBedsideOverride("Haley", "Bedside Settle")
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Text("👩‍👦 Mom Settle", fontSize = 10.sp, color = AmberGlow.copy(alpha = 0.6f), fontFamily = FontFamily.Monospace)
                                    }

                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF0F1B1E))
                                            .border(1.dp, Color(0xFF162B30), RoundedCornerShape(8.dp))
                                            .clickable {
                                                triggerBedsideOverride("Parent", "Potty / Water")
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Text("💧 Potty/Sip", fontSize = 10.sp, color = MintCalm.copy(alpha = 0.6f), fontFamily = FontFamily.Monospace)
                                    }

                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(8.dp))
                                            .background(Color(0xFF1A170D))
                                            .border(1.dp, Color(0xFF332B14), RoundedCornerShape(8.dp))
                                            .clickable {
                                                triggerBedsideOverride("Theo", "Awake Confirmed")
                                            }
                                            .padding(horizontal = 8.dp, vertical = 6.dp)
                                    ) {
                                        Text("☀️ Awake", fontSize = 10.sp, color = dawnAmber.copy(alpha = 0.65f), fontFamily = FontFamily.Monospace)
                                    }
                                }
                            }
                        }
                    } else {
                        // Main Focused All-Night Player View
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 20.dp, vertical = 24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            // Top Nest Cam / Audio Status Pill
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(20.dp))
                                    .background(OledDarkSurface)
                                    .border(1.dp, OledBorder, RoundedCornerShape(20.dp))
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(if (tonieState.isPlaying) MintCalm else AmberGlow)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (tonieState.isPlaying) "TONIE STORIES LOOPING ALL NIGHT" else "TONIE AUDIO PAUSED",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = TextMutedWarm,
                                    fontWeight = FontWeight.Bold
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            // Volume Status Pill
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(OledDarkSurface.copy(alpha = 0.6f))
                                    .border(1.dp, OledBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "🔊 Bedtime Stories Playing",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 11.sp,
                                    color = AmberGlow.copy(alpha = 0.85f),
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Spacer(modifier = Modifier.height(6.dp))

                            // Ambient Sleep Sensing Pill (Acoustic + Ambient Light Telemetry)
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(OledDarkSurface.copy(alpha = 0.6f))
                                    .border(1.dp, OledBorder, RoundedCornerShape(14.dp))
                                    .padding(horizontal = 12.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = "🎙️ ${sensorData.currentDb.toInt()} dB • 💡 ${"%.1f".format(sensorData.currentLux)} lx • ${sensorData.lastEventDescription}",
                                    fontFamily = FontFamily.Monospace,
                                    fontSize = 10.sp,
                                    color = if (sensorData.isAcousticSpike || sensorData.isLightIntrusion) AmberGlow else TextMutedWarm,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Spacer(modifier = Modifier.weight(0.2f))

                            // Custom Sleeping Moon / Wake Sun Graphic
                            Image(
                                painter = painterResource(if (isOkToWake) R.drawable.ic_wake_sun else R.drawable.ic_sleep_moon),
                                contentDescription = "Sleep Icon",
                                modifier = Modifier.size(68.dp)
                            )

                            Spacer(modifier = Modifier.height(8.dp))

                            // Giant Dim OLED Clock
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = currentTime,
                                    fontSize = 76.sp,
                                    fontWeight = FontWeight.ExtraLight,
                                    fontFamily = FontFamily.Monospace,
                                    color = when {
                                        isOkToWake -> MintCalm
                                        isDawnBridge -> dawnAmber
                                        else -> AmberGlow
                                    },
                                    letterSpacing = (-2).sp
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = currentAmPm,
                                    fontSize = 20.sp,
                                    color = TextDim,
                                    modifier = Modifier.padding(bottom = 14.dp)
                                )
                            }

                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = when {
                                    isOkToWake -> "☀️ 7:15 AM • OK TO WAKE UP!"
                                    isDawnBridge -> "🌅 Dawn Bridge • Cozy until 7:15 AM"
                                    else -> "Target Wake: 7:15 AM CST (Stay Cozy in Bed 🌙)"
                                },
                                fontSize = 12.sp,
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.SemiBold,
                                color = when {
                                    isOkToWake -> MintCalm
                                    isDawnBridge -> dawnAmber
                                    else -> TextDim
                                }
                            )
                            if (!isOkToWake) {
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "⏳ $wakeCountdownLabel",
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (isDawnBridge) dawnAmber.copy(alpha = 0.85f) else TextMutedWarm
                                )
                            }

                            Spacer(modifier = Modifier.weight(0.5f))

                            // Dedicated Tonie Bedtime Stories Card
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(16.dp))
                                    .background(OledDarkSurface)
                                    .border(1.dp, OledBorder, RoundedCornerShape(16.dp))
                                    .padding(18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "STORY ${tonieState.currentTrackIndex} OF ${tonieState.totalTracks}",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        color = AmberGlow,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "🔄 ALL-NIGHT LOOP",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 11.sp,
                                        color = MintCalm,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))

                                Text(
                                    text = tonieState.currentTrackTitle,
                                    fontSize = 16.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = TextWarmWhite,
                                    maxLines = 2
                                )

                                Spacer(modifier = Modifier.height(14.dp))

                                // Playback Progress Bar
                                val posSec = tonieState.currentPositionSeconds
                                val durSec = if (tonieState.durationSeconds > 0) tonieState.durationSeconds else 1
                                val progress = (posSec.toFloat() / durSec.toFloat()).coerceIn(0f, 1f)
                                LinearProgressIndicator(
                                    progress = { progress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(6.dp)
                                        .clip(RoundedCornerShape(3.dp)),
                                    color = AmberGlow,
                                    trackColor = OledBorder
                                )

                                Spacer(modifier = Modifier.height(6.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = "%02d:%02d".format(posSec / 60, posSec % 60),
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TextDim
                                    )
                                    Text(
                                        text = "%02d:%02d".format(durSec / 60, durSec % 60),
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TextDim
                                    )
                                }

                                Spacer(modifier = Modifier.height(16.dp))

                                // Large Touch-Friendly Playback Controls
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Button(
                                        onClick = { TonieStoryEngine.previous(context) },
                                        colors = ButtonDefaults.buttonColors(containerColor = OledPitchBlack),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Text("⏮️ PREV", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = TextWarmWhite)
                                    }

                                    Button(
                                        onClick = { TonieStoryEngine.togglePlayPause(context) },
                                        colors = ButtonDefaults.buttonColors(containerColor = AmberGlow),
                                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                                        modifier = Modifier.height(50.dp)
                                    ) {
                                        Text(
                                            text = if (tonieState.isPlaying) "⏸️ PAUSE" else "▶️ PLAY STORIES",
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Bold,
                                            fontFamily = FontFamily.Monospace,
                                            color = OledPitchBlack
                                        )
                                    }

                                    Button(
                                        onClick = { TonieStoryEngine.next(context) },
                                        colors = ButtonDefaults.buttonColors(containerColor = OledPitchBlack),
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                        modifier = Modifier.height(48.dp)
                                    ) {
                                        Text("NEXT ⏭️", fontSize = 12.sp, fontFamily = FontFamily.Monospace, color = TextWarmWhite)
                                    }
                                }
                            }

                            Spacer(modifier = Modifier.weight(0.5f))

                            // Enter OLED Sleep Screen Button
                            Button(
                                onClick = { isSleepScreenActive = true },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(60.dp),
                                shape = RoundedCornerShape(16.dp),
                                colors = ButtonDefaults.buttonColors(containerColor = OledDarkSurface),
                                border = androidx.compose.foundation.BorderStroke(1.5.dp, AmberGlow.copy(alpha = 0.6f))
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Image(
                                        painter = painterResource(R.drawable.ic_sleep_moon),
                                        contentDescription = null,
                                        modifier = Modifier.size(26.dp)
                                    )
                                    Spacer(modifier = Modifier.width(10.dp))
                                    Text(
                                        text = "ENTER OLED SLEEP SCREEN (1% DIM • LOCK)",
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.Bold,
                                        fontFamily = FontFamily.Monospace,
                                        color = AmberGlow
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Parent Telemetry Endpoint Settings Pill
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(OledDarkSurface)
                                    .border(1.dp, OledBorder, RoundedCornerShape(12.dp))
                                    .clickable {
                                        endpointDraft = SleepSensorManager.getTelemetryEndpointOverride(context)
                                        secretDraft = SleepSensorManager.getCustomTelemetrySigningSecret(context)
                                        wakeChimeVolumeDraft = SleepSensorManager.getWakeChimeVolume(context)
                                        showEndpointDialog = true
                                    }
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = if (sensorData.isTelemetryAlertActive) {
                                        "⚠️ TELEMETRY ALERT (${sensorData.telemetryConsecutiveFailures}x FAIL • ${sensorData.pendingTelemetryCount} queued)"
                                    } else if (sensorData.pendingTelemetryCount > 0) {
                                        "⏳ mTLS RETRY QUEUE: ${sensorData.pendingTelemetryCount} pending"
                                    } else if (savedEndpointOverride.isNotEmpty()) {
                                        "⚙️ TELEMETRY OVERRIDE ACTIVE"
                                    } else if (hasSavedSecret) {
                                        "⚙️ TELEMETRY: telemetry.pepperpancoast.com (HMAC+mTLS)"
                                    } else {
                                        "⚙️ TELEMETRY: telemetry.pepperpancoast.com (mTLS)"
                                    },
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = when {
                                        sensorData.isTelemetryAlertActive -> AmberGlow
                                        sensorData.pendingTelemetryCount > 0 -> AmberGlow
                                        savedEndpointOverride.isNotEmpty() -> MintCalm
                                        else -> TextMutedWarm
                                    }
                                )
                                Text(
                                    text = "EDIT",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    fontFamily = FontFamily.Monospace,
                                    color = AmberGlow
                                )
                            }

                            if (showEndpointDialog) {
                                AlertDialog(
                                    onDismissRequest = {
                                        if (isPreviewingChime) {
                                            CircadianSoundEngine.stop()
                                            isPreviewingChime = false
                                        }
                                        showEndpointDialog = false
                                    },
                                    containerColor = OledDarkSurface,
                                    titleContentColor = TextWarmWhite,
                                    textContentColor = TextMutedWarm,
                                    title = {
                                        Text(
                                            text = "Parent & Telemetry Settings",
                                            fontSize = 16.sp,
                                            fontWeight = FontWeight.Bold
                                        )
                                    },
                                    text = {
                                        Column {
                                            Text(
                                                text = "Default chain: telemetry.pepperpancoast.com -> agy.pepperpancoast.com. Leave blank for default or paste a temporary tunnel URL.",
                                                fontSize = 12.sp,
                                                color = TextMutedWarm
                                            )
                                            Spacer(modifier = Modifier.height(10.dp))
                                            OutlinedTextField(
                                                value = endpointDraft,
                                                onValueChange = { endpointDraft = it },
                                                singleLine = true,
                                                placeholder = { Text("https://telemetry.pepperpancoast.com", fontSize = 12.sp) },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            Spacer(modifier = Modifier.height(12.dp))
                                            Text(
                                                text = "HMAC-SHA256 Signing Secret (stored in SharedPreferences)",
                                                fontSize = 12.sp,
                                                color = TextMutedWarm
                                            )
                                            Spacer(modifier = Modifier.height(6.dp))
                                            OutlinedTextField(
                                                value = secretDraft,
                                                onValueChange = { secretDraft = it },
                                                singleLine = true,
                                                visualTransformation = androidx.compose.ui.text.input.PasswordVisualTransformation(),
                                                placeholder = { Text("Leave blank for BuildConfig default", fontSize = 12.sp) },
                                                modifier = Modifier.fillMaxWidth()
                                            )
                                            Spacer(modifier = Modifier.height(14.dp))
                                            Text(
                                                text = "Morning Wake Chime Volume: ${(wakeChimeVolumeDraft * 100).toInt()}%",
                                                fontSize = 12.sp,
                                                color = TextWarmWhite,
                                                fontWeight = FontWeight.Medium
                                            )
                                            Slider(
                                                value = wakeChimeVolumeDraft,
                                                onValueChange = { nextVol ->
                                                    val clamped = BedtimePolicies.clampWakeChimeVolume(nextVol)
                                                    wakeChimeVolumeDraft = clamped
                                                    if (isPreviewingChime) {
                                                        CircadianSoundEngine.setVolume(clamped)
                                                    }
                                                },
                                                valueRange = BedtimePolicies.MIN_WAKE_CHIME_VOLUME..BedtimePolicies.MAX_WAKE_CHIME_VOLUME,
                                                colors = SliderDefaults.colors(
                                                    thumbColor = AmberGlow,
                                                    activeTrackColor = AmberGlow,
                                                    inactiveTrackColor = OledBorder
                                                )
                                            )
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(
                                                    text = "432Hz Dawn Chime Preview (5s)",
                                                    fontSize = 11.sp,
                                                    color = TextMutedWarm
                                                )
                                                OutlinedButton(
                                                    onClick = {
                                                        if (isPreviewingChime) {
                                                            CircadianSoundEngine.stop()
                                                            isPreviewingChime = false
                                                        } else {
                                                            isPreviewingChime = true
                                                            CircadianSoundEngine.previewWakeChime(wakeChimeVolumeDraft) {
                                                                isPreviewingChime = false
                                                            }
                                                        }
                                                    },
                                                    border = androidx.compose.foundation.BorderStroke(
                                                        1.dp,
                                                        if (isPreviewingChime) MintCalm else AmberGlow
                                                    ),
                                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                                                ) {
                                                    Text(
                                                        text = if (isPreviewingChime) "⏹️ STOP" else "🔔 TEST CHIME",
                                                        fontSize = 11.sp,
                                                        fontFamily = FontFamily.Monospace,
                                                        fontWeight = FontWeight.Bold,
                                                        color = if (isPreviewingChime) MintCalm else AmberGlow
                                                    )
                                                }
                                            }
                                            Spacer(modifier = Modifier.height(12.dp))
                                            Text(
                                                text = BedtimePolicies.formatTelemetryRetryStatus(
                                                    pendingCount = sensorData.pendingTelemetryCount,
                                                    lastSuccessfulSyncEpochMs = sensorData.lastTelemetrySyncEpochMs
                                                ),
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (sensorData.pendingTelemetryCount > 0) AmberGlow else MintCalm
                                            )
                                            if (sensorData.telemetryTotalFailures > 0) {
                                                Spacer(modifier = Modifier.height(10.dp))
                                                Text(
                                                    text = "Delivery failures: ${sensorData.telemetryConsecutiveFailures} consecutive / ${sensorData.telemetryTotalFailures} total" +
                                                        (sensorData.telemetryLastError?.let { "\nLast error: $it" } ?: ""),
                                                    fontSize = 11.sp,
                                                    fontFamily = FontFamily.Monospace,
                                                    color = if (sensorData.isTelemetryAlertActive) AmberGlow else TextMutedWarm
                                                )
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        TextButton(
                                            onClick = {
                                                val saved = SleepSensorManager.setTelemetryEndpointOverride(context, endpointDraft)
                                                SleepSensorManager.setTelemetrySigningSecret(context, secretDraft)
                                                savedWakeChimeVolume = SleepSensorManager.setWakeChimeVolume(context, wakeChimeVolumeDraft)
                                                if (isPreviewingChime) {
                                                    CircadianSoundEngine.stop()
                                                    isPreviewingChime = false
                                                }
                                                savedEndpointOverride = saved
                                                hasSavedSecret = SleepSensorManager.getTelemetrySigningSecret(context).isNotEmpty()
                                                showEndpointDialog = false
                                            }
                                        ) {
                                            Text("SAVE", color = MintCalm, fontWeight = FontWeight.Bold)
                                        }
                                    },
                                    dismissButton = {
                                        Row {
                                            TextButton(
                                                onClick = {
                                                    SleepSensorManager.setTelemetryEndpointOverride(context, "")
                                                    SleepSensorManager.setTelemetrySigningSecret(context, "")
                                                    savedWakeChimeVolume = SleepSensorManager.setWakeChimeVolume(
                                                        context,
                                                        BedtimePolicies.DEFAULT_WAKE_CHIME_VOLUME
                                                    )
                                                    if (isPreviewingChime) {
                                                        CircadianSoundEngine.stop()
                                                        isPreviewingChime = false
                                                    }
                                                    savedEndpointOverride = ""
                                                    endpointDraft = ""
                                                    secretDraft = ""
                                                    wakeChimeVolumeDraft = savedWakeChimeVolume
                                                    hasSavedSecret = SleepSensorManager.getTelemetrySigningSecret(context).isNotEmpty()
                                                    showEndpointDialog = false
                                                }
                                            ) {
                                                Text("RESET", color = AmberGlow)
                                            }
                                            TextButton(
                                                onClick = {
                                                    if (isPreviewingChime) {
                                                        CircadianSoundEngine.stop()
                                                        isPreviewingChime = false
                                                    }
                                                    showEndpointDialog = false
                                                }
                                            ) {
                                                Text("CANCEL", color = TextMutedWarm)
                                            }
                                        }
                                    }
                                )
                            }

                            Spacer(modifier = Modifier.height(12.dp))
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        checkAutoLaunchIntent(intent)
    }

    private var cpuWakeLock: PowerManager.WakeLock? = null
    private var lastKeepScreenOn: Boolean = false
    private var lastSleepScreenActive: Boolean = false
    private var lastIsWake: Boolean = false

    private fun checkAutoLaunchIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_AUTO_LAUNCH_SLEEP, false) == true) {
            autoLaunchSleepTrigger.value = true
        }
    }

    private fun setUltraDimBrightness(enableDim: Boolean, isWake: Boolean = false) {
        val lp = window.attributes
        lp.screenBrightness = BedtimePolicies.computeScreenBrightness(
            enableDim = enableDim,
            isWake = isWake,
            brightnessOverrideNone = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        )
        window.attributes = lp
    }

    private fun requestRequiredPermissions() {
        val permissions = mutableListOf<String>()
        if (checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            permissions.add(android.Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(android.Manifest.permission.POST_NOTIFICATIONS)
            }
            if (checkSelfPermission(android.Manifest.permission.READ_MEDIA_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(android.Manifest.permission.READ_MEDIA_AUDIO)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(android.Manifest.permission.BLUETOOTH_SCAN)
            }
            if (checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
                permissions.add(android.Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        if (permissions.isNotEmpty()) {
            requestPermissions(permissions.toTypedArray(), 101)
        }
    }

    private fun applyPowerAndScreenPolicy(shouldKeepScreenOn: Boolean, isSleepScreenActive: Boolean, isWake: Boolean) {
        lastKeepScreenOn = shouldKeepScreenOn
        lastSleepScreenActive = isSleepScreenActive
        lastIsWake = isWake
        Log.i(TAG, "applyPowerAndScreenPolicy: shouldKeepScreenOn=$shouldKeepScreenOn, isSleepScreenActive=$isSleepScreenActive, isWake=$isWake")
        setImmersiveMode(isSleepScreenActive)
        if (shouldKeepScreenOn) {
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            acquireCpuLock()
            setUltraDimBrightness(isSleepScreenActive, isWake)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            releaseCpuLock()
            setUltraDimBrightness(false, false)
        }
    }

    private fun setImmersiveMode(enable: Boolean) {
        try {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            if (enable) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to update immersive mode: ${e.message}")
        }
    }

    override fun onResume() {
        super.onResume()
        checkChargingState()
        if (lastKeepScreenOn || lastSleepScreenActive) {
            applyPowerAndScreenPolicy(lastKeepScreenOn, lastSleepScreenActive, lastIsWake)
        }
    }

    private fun acquireCpuLock() {
        try {
            if (cpuWakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                cpuWakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "BedtimeBridge:KeepCpuAlive")
            }
            if (cpuWakeLock?.isHeld == false) {
                cpuWakeLock?.acquire(14 * 60 * 60 * 1000L) // 14 hours overnight max
            }
        } catch (_: Exception) {}
    }

    private fun releaseCpuLock() {
        try {
            if (cpuWakeLock?.isHeld == true) {
                cpuWakeLock?.release()
            }
        } catch (_: Exception) {}
    }

    override fun onPause() {
        super.onPause()
        // Reset brightness to system default when navigating away
        setUltraDimBrightness(false, false)
    }

    private var originalNotificationVolume: Int? = null
    private var originalRingVolume: Int? = null
    private var previousInterruptionFilter: Int? = null

    private fun setBedsideSilence(enableSilence: Boolean) {
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            if (nm != null && nm.isNotificationPolicyAccessGranted) {
                if (enableSilence) {
                    if (previousInterruptionFilter == null) {
                        previousInterruptionFilter = nm.currentInterruptionFilter
                    }
                    nm.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_PRIORITY)
                    Log.i(TAG, "Bedside DND active: INTERRUPTION_FILTER_PRIORITY")
                } else {
                    previousInterruptionFilter?.let { prev ->
                        nm.setInterruptionFilter(prev)
                    }
                    previousInterruptionFilter = null
                    Log.i(TAG, "Bedside DND inactive: interruption filter restored")
                }
            } else if (enableSilence) {
                Log.w(TAG, "DND policy access not granted; using stream mute fallback")
            }

            val audioManager = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (enableSilence) {
                if (originalNotificationVolume == null) {
                    originalNotificationVolume = audioManager.getStreamVolume(AudioManager.STREAM_NOTIFICATION)
                }
                if (originalRingVolume == null) {
                    originalRingVolume = audioManager.getStreamVolume(AudioManager.STREAM_RING)
                }
                audioManager.setStreamVolume(AudioManager.STREAM_NOTIFICATION, 0, 0)
                audioManager.setStreamVolume(AudioManager.STREAM_RING, 0, 0)
                Log.i(TAG, "Bedside silence active: notification & ring streams muted")
            } else {
                originalNotificationVolume?.let {
                    audioManager.setStreamVolume(AudioManager.STREAM_NOTIFICATION, it, 0)
                }
                originalRingVolume?.let {
                    audioManager.setStreamVolume(AudioManager.STREAM_RING, it, 0)
                }
                originalNotificationVolume = null
                originalRingVolume = null
                Log.i(TAG, "Bedside silence inactive: notification & ring streams restored")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to adjust bedside silence volume: ${e.message}")
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        setBedsideSilence(false)
        SleepSensorManager.stop()
        try {
            unregisterReceiver(powerConnectionReceiver)
        } catch (_: Exception) {}
        releaseCpuLock()
    }

    companion object {
        private const val TAG = "BedtimeBridge"
        const val EXTRA_AUTO_LAUNCH_SLEEP = "com.example.bedtimebridge.EXTRA_AUTO_LAUNCH_SLEEP"
    }
}
