package com.example.bedtimebridge

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.bedtimebridge.data.AntigravityBridgeClient
import com.example.bedtimebridge.util.CircadianSoundEngine
import com.example.bedtimebridge.util.CircadianSoundscape
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// OLED Deep Night Colors (Zero Blue Light)
val AmberGlow = Color(0xFFFF9500)
val CrimsonWarm = Color(0xFFFF453A)
val MintCalm = Color(0xFF30D158)
val OledPitchBlack = Color(0xFF000000)
val OledDarkSurface = Color(0xFF0C0C0E)
val OledBorder = Color(0xFF1E1E22)
val TextDim = Color(0xFF636366)
val TextMutedWarm = Color(0xFFA1A1A6)
val TextWarmWhite = Color(0xFFF2F2F7)

enum class BedtimeTab {
    NIGHTSTAND,
    ROUTINE_CHECKLIST,
    ASK_AGY
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            val scope = rememberCoroutineScope()
            var currentTab by remember { mutableStateOf(BedtimeTab.NIGHTSTAND) }
            var isAudioPlaying by remember { mutableStateOf(false) }
            var selectedSoundscape by remember { mutableStateOf(CircadianSoundscape.DAWN_CHIMES) }
            var selectedTimerMinutes by remember { mutableStateOf<Int?>(30) }
            var remainingSeconds by remember { mutableIntStateOf(0) }

            // Live Time updates
            var currentTime by remember {
                mutableStateOf(SimpleDateFormat("h:mm", Locale.getDefault()).format(Date()))
            }
            var currentAmPm by remember {
                mutableStateOf(SimpleDateFormat("a", Locale.getDefault()).format(Date()))
            }

            LaunchedEffect(Unit) {
                while (true) {
                    val now = Date()
                    currentTime = SimpleDateFormat("h:mm", Locale.getDefault()).format(now)
                    currentAmPm = SimpleDateFormat("a", Locale.getDefault()).format(now)
                    delay(5000L)
                }
            }

            MaterialTheme(
                colorScheme = darkColorScheme(
                    background = OledPitchBlack,
                    surface = OledDarkSurface,
                    primary = AmberGlow
                )
            ) {
                Scaffold(
                    bottomBar = {
                        NavigationBar(containerColor = OledPitchBlack) {
                            NavigationBarItem(
                                selected = currentTab == BedtimeTab.NIGHTSTAND,
                                onClick = { currentTab = BedtimeTab.NIGHTSTAND },
                                label = { Text("NIGHTSTAND", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                                icon = { Text("🌙", fontSize = 18.sp) },
                                colors = NavigationBarItemDefaults.colors(selectedTextColor = AmberGlow, selectedIconColor = AmberGlow)
                            )
                            NavigationBarItem(
                                selected = currentTab == BedtimeTab.ROUTINE_CHECKLIST,
                                onClick = { currentTab = BedtimeTab.ROUTINE_CHECKLIST },
                                label = { Text("ROUTINE", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                                icon = { Text("📋", fontSize = 18.sp) },
                                colors = NavigationBarItemDefaults.colors(selectedTextColor = AmberGlow, selectedIconColor = AmberGlow)
                            )
                            NavigationBarItem(
                                selected = currentTab == BedtimeTab.ASK_AGY,
                                onClick = { currentTab = BedtimeTab.ASK_AGY },
                                label = { Text("ASK AGY", fontFamily = FontFamily.Monospace, fontSize = 10.sp) },
                                icon = { Text("🧠", fontSize = 18.sp) },
                                colors = NavigationBarItemDefaults.colors(selectedTextColor = AmberGlow, selectedIconColor = AmberGlow)
                            )
                        }
                    }
                ) { padding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(padding)
                            .background(OledPitchBlack)
                    ) {
                        when (currentTab) {
                            BedtimeTab.NIGHTSTAND -> {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(20.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally
                                ) {
                                    // Top Nest Telemetry Pill
                                    Row(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(20.dp))
                                            .background(OledDarkSurface)
                                            .border(1.dp, OledBorder, RoundedCornerShape(20.dp))
                                            .padding(horizontal = 14.dp, vertical = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(8.dp)
                                                .clip(CircleShape)
                                                .background(MintCalm)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = "NEST CAM: THEO SLEEPING • 0 STIRS",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = TextMutedWarm,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }

                                    Spacer(modifier = Modifier.weight(0.6f))

                                    // Giant Dim OLED Clock
                                    Row(
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        Text(
                                            text = currentTime,
                                            fontSize = 80.sp,
                                            fontWeight = FontWeight.ExtraLight,
                                            fontFamily = FontFamily.Monospace,
                                            color = AmberGlow,
                                            letterSpacing = (-2).sp
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = currentAmPm,
                                            fontSize = 20.sp,
                                            color = TextDim,
                                            modifier = Modifier.padding(bottom = 16.dp)
                                        )
                                    }

                                    Text(
                                        text = "Target Wake: 6:30 AM CST (5:00 AM Bridge Ready)",
                                        fontSize = 12.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = TextDim
                                    )

                                    Spacer(modifier = Modifier.weight(0.4f))

                                    // Soundscape Selector Chips
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceAround
                                    ) {
                                        CircadianSoundscape.values().forEach { soundscape ->
                                            val isSelected = selectedSoundscape == soundscape
                                            Box(
                                                modifier = Modifier
                                                    .clip(RoundedCornerShape(8.dp))
                                                    .background(if (isSelected) AmberGlow.copy(alpha = 0.2f) else OledDarkSurface)
                                                    .border(1.dp, if (isSelected) AmberGlow else OledBorder, RoundedCornerShape(8.dp))
                                                    .clickable {
                                                        selectedSoundscape = soundscape
                                                        if (isAudioPlaying) {
                                                            CircadianSoundEngine.startSoundscape(
                                                                soundscape = soundscape,
                                                                timerMinutes = selectedTimerMinutes,
                                                                onTick = { remainingSeconds = it },
                                                                onFinished = { isAudioPlaying = false }
                                                            )
                                                        }
                                                    }
                                                    .padding(horizontal = 8.dp, vertical = 6.dp)
                                            ) {
                                                Text(
                                                    text = "${soundscape.icon} ${soundscape.name.take(5)}",
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 10.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (isSelected) AmberGlow else TextDim
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(12.dp))

                                    // Sleep Timer Duration Chips
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.Center,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "AUTO-OFF:",
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 9.sp,
                                            color = TextDim,
                                            modifier = Modifier.padding(end = 8.dp)
                                        )
                                        listOf(15 to "15m", 30 to "30m", 45 to "45m", 60 to "60m", null to "∞").forEach { (minutes, label) ->
                                            val isSelected = selectedTimerMinutes == minutes
                                            Box(
                                                modifier = Modifier
                                                    .padding(horizontal = 4.dp)
                                                    .clip(RoundedCornerShape(6.dp))
                                                    .background(if (isSelected) CrimsonWarm.copy(alpha = 0.25f) else OledDarkSurface)
                                                    .border(1.dp, if (isSelected) CrimsonWarm else OledBorder, RoundedCornerShape(6.dp))
                                                    .clickable {
                                                        selectedTimerMinutes = minutes
                                                        if (isAudioPlaying) {
                                                            CircadianSoundEngine.startSoundscape(
                                                                soundscape = selectedSoundscape,
                                                                timerMinutes = minutes,
                                                                onTick = { remainingSeconds = it },
                                                                onFinished = { isAudioPlaying = false }
                                                            )
                                                        }
                                                    }
                                                    .padding(horizontal = 10.dp, vertical = 5.dp)
                                            ) {
                                                Text(
                                                    text = label,
                                                    fontFamily = FontFamily.Monospace,
                                                    fontSize = 11.sp,
                                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                                    color = if (isSelected) CrimsonWarm else TextMutedWarm
                                                )
                                            }
                                        }
                                    }

                                    Spacer(modifier = Modifier.weight(0.4f))

                                    // Live Timer Status Pill if Playing
                                    if (isAudioPlaying) {
                                        val timerText = if (remainingSeconds > 0) {
                                            val mins = remainingSeconds / 60
                                            val secs = remainingSeconds % 60
                                            val fadeNotice = if (remainingSeconds <= 30) " • 🔉 Fading out..." else ""
                                            "⏳ Auto-off in %02d:%02d%s".format(mins, secs, fadeNotice)
                                        } else {
                                            "⏳ Continuous Playback (Infinite)"
                                        }
                                        Text(
                                            text = timerText,
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = if (remainingSeconds in 1..30) CrimsonWarm else AmberGlow,
                                            modifier = Modifier.padding(bottom = 10.dp)
                                        )
                                    }

                                    // Massive 5:00 AM Bridge Trigger Button
                                    Button(
                                        onClick = {
                                            if (isAudioPlaying) {
                                                CircadianSoundEngine.stop()
                                                isAudioPlaying = false
                                                remainingSeconds = 0
                                            } else {
                                                CircadianSoundEngine.startSoundscape(
                                                    soundscape = selectedSoundscape,
                                                    timerMinutes = selectedTimerMinutes,
                                                    onTick = { remainingSeconds = it },
                                                    onFinished = { isAudioPlaying = false }
                                                )
                                                isAudioPlaying = true
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(84.dp),
                                        shape = RoundedCornerShape(16.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = if (isAudioPlaying) CrimsonWarm else OledDarkSurface,
                                            contentColor = if (isAudioPlaying) OledPitchBlack else AmberGlow
                                        ),
                                        border = androidx.compose.foundation.BorderStroke(2.dp, if (isAudioPlaying) CrimsonWarm else AmberGlow)
                                    ) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            Text(
                                                text = if (isAudioPlaying) "⏹️ STOP SLEEP AUDIO" else "📻 5:00 AM BRIDGE AUDIO",
                                                fontSize = 17.sp,
                                                fontWeight = FontWeight.ExtraBold,
                                                fontFamily = FontFamily.Monospace
                                            )
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = if (isAudioPlaying) "Playing ${selectedSoundscape.title} (Auto-stop active)" else "Tap if awake before 6:30 AM (Gentle sleep resonance)",
                                                fontSize = 11.sp,
                                                fontFamily = FontFamily.Monospace,
                                                color = if (isAudioPlaying) OledPitchBlack else TextMutedWarm
                                            )
                                        }
                                    }

                                    Spacer(modifier = Modifier.height(16.dp))
                                }
                            }

                            BedtimeTab.ROUTINE_CHECKLIST -> {
                                var step1 by remember { mutableStateOf(true) }
                                var step2 by remember { mutableStateOf(true) }
                                var step3 by remember { mutableStateOf(false) }
                                var step4 by remember { mutableStateOf(false) }

                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(16.dp)
                                ) {
                                    Text(
                                        text = "🌙 THEO'S 6:45 PM WIND-DOWN PROTOCOL",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = AmberGlow
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = "Target sleep onset: 7:15 PM – 7:30 PM. Calms cortisol.",
                                        fontSize = 12.sp,
                                        color = TextMutedWarm
                                    )

                                    Spacer(modifier = Modifier.height(16.dp))

                                    RoutineCheckboxItem("1. Pajamas & Teeth Brushed (6:45 PM)", step1) { step1 = !step1 }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    RoutineCheckboxItem("2. Dim Bedroom Lights to Amber / Red (6:55 PM)", step2) { step2 = !step2 }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    RoutineCheckboxItem("3. Two Calm Bedtime Stories (7:05 PM)", step3) { step3 = !step3 }
                                    Spacer(modifier = Modifier.height(8.dp))
                                    RoutineCheckboxItem("4. Toniebox White Noise On & Lights Out (7:15 PM)", step4) { step4 = !step4 }

                                    Spacer(modifier = Modifier.height(24.dp))

                                    Card(
                                        modifier = Modifier.fillMaxWidth().border(1.dp, OledBorder, RoundedCornerShape(8.dp)),
                                        colors = CardDefaults.cardColors(containerColor = OledDarkSurface)
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp)) {
                                            Text("🧠 SLEEP NEUROLOGY RULE:", fontSize = 10.sp, color = AmberGlow, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                                            Spacer(modifier = Modifier.height(4.dp))
                                            Text(
                                                "Theo's cortisol spikes when awake too long past 7:30 PM, causing early 4:30 AM awakenings. Consistency within a 15-minute window protects deep REM cycles.",
                                                fontSize = 12.sp,
                                                color = TextWarmWhite,
                                                lineHeight = 17.sp
                                            )
                                        }
                                    }
                                }
                            }

                            BedtimeTab.ASK_AGY -> {
                                var bedtimePrompt by remember { mutableStateOf("") }
                                var agyResponse by remember { mutableStateOf<String?>(null) }
                                var isSubmitting by remember { mutableStateOf(false) }

                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(16.dp)
                                ) {
                                    Text(
                                        text = "🧠 ASK ANTIGRAVITY // BEDTIME INTEL",
                                        fontFamily = FontFamily.Monospace,
                                        fontSize = 12.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = AmberGlow
                                    )
                                    Spacer(modifier = Modifier.height(14.dp))

                                    OutlinedTextField(
                                        value = bedtimePrompt,
                                        onValueChange = { bedtimePrompt = it },
                                        modifier = Modifier.fillMaxWidth(),
                                        placeholder = { Text("Generate a gentle bedtime story, check wake trends...", color = TextDim, fontSize = 12.sp) },
                                        colors = OutlinedTextFieldDefaults.colors(
                                            focusedBorderColor = AmberGlow,
                                            unfocusedBorderColor = OledBorder,
                                            focusedTextColor = TextWarmWhite,
                                            unfocusedTextColor = TextWarmWhite
                                        ),
                                        shape = RoundedCornerShape(8.dp)
                                    )

                                    Spacer(modifier = Modifier.height(10.dp))

                                    Button(
                                        onClick = {
                                            if (bedtimePrompt.isNotBlank()) {
                                                isSubmitting = true
                                                scope.launch {
                                                    agyResponse = AntigravityBridgeClient.querySleepAssistant(bedtimePrompt)
                                                    isSubmitting = false
                                                }
                                            }
                                        },
                                        modifier = Modifier.fillMaxWidth().height(48.dp),
                                        colors = ButtonDefaults.buttonColors(containerColor = AmberGlow, contentColor = OledPitchBlack),
                                        shape = RoundedCornerShape(8.dp),
                                        enabled = !isSubmitting
                                    ) {
                                        if (isSubmitting) {
                                            CircularProgressIndicator(modifier = Modifier.size(16.dp), color = OledPitchBlack)
                                        } else {
                                            Text("ASK AGY", fontWeight = FontWeight.Bold, fontFamily = FontFamily.Monospace)
                                        }
                                    }

                                    if (agyResponse != null) {
                                        Spacer(modifier = Modifier.height(16.dp))
                                        Card(
                                            modifier = Modifier.fillMaxWidth().border(1.dp, AmberGlow, RoundedCornerShape(8.dp)),
                                            colors = CardDefaults.cardColors(containerColor = OledDarkSurface)
                                        ) {
                                            Column(modifier = Modifier.padding(14.dp)) {
                                                Text("ANTIGRAVITY SLEEP RESPONSE:", fontSize = 10.sp, color = AmberGlow, fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold)
                                                Spacer(modifier = Modifier.height(6.dp))
                                                Text(agyResponse!!, fontSize = 13.sp, color = TextWarmWhite, lineHeight = 18.sp)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun RoutineCheckboxItem(title: String, isChecked: Boolean, onToggle: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(OledDarkSurface)
            .border(1.dp, if (isChecked) AmberGlow else OledBorder, RoundedCornerShape(8.dp))
            .clickable { onToggle() }
            .padding(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = if (isChecked) TextWarmWhite else TextDim
            )
            Checkbox(
                checked = isChecked,
                onCheckedChange = { onToggle() },
                colors = CheckboxDefaults.colors(checkedColor = AmberGlow, checkmarkColor = OledPitchBlack)
            )
        }
    }
}
