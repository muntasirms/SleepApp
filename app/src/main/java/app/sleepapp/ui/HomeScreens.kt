package app.sleepapp.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import app.sleepapp.data.Settings
import app.sleepapp.data.UserSettings
import app.sleepapp.engine.TrackingSensorMode
import app.sleepapp.service.Phase
import app.sleepapp.service.TrackerState
import java.util.Calendar

/** Next occurrence of hh:mm, at least a minute from now. */
fun nextWakeMs(hour: Int, minute: Int, now: Long = System.currentTimeMillis()): Long {
    val c = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    if (c.timeInMillis <= now + 60_000L) c.add(Calendar.DAY_OF_YEAR, 1)
    return c.timeInMillis
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    settings: UserSettings,
    onChange: (UserSettings) -> Unit,
    onStart: () -> Unit,
    onTest: () -> Unit,
    onHistory: () -> Unit,
) {
    val picker = rememberTimePickerState(settings.wakeHour, settings.wakeMinute, is24Hour = false)
    val latest by rememberUpdatedState(settings)
    LaunchedEffect(picker) {
        snapshotFlow { picker.hour to picker.minute }.collect { (h, m) ->
            if (h != latest.wakeHour || m != latest.wakeMinute) onChange(latest.copy(wakeHour = h, wakeMinute = m))
        }
    }
    val wake = nextWakeMs(picker.hour, picker.minute)
    val hoursAway = (wake - System.currentTimeMillis()) / 60_000L
    val windowStart = wake - Settings.WINDOW_MS
    val latestAlarm = wake - Settings.ALARM_RAMP_MS

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("Wake me by", style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(12.dp))
        TimePicker(state = picker)
        Text(
            "Light from ${timeOf(windowStart)}  ·  alarm starts between ${timeOf(windowStart)} and ${timeOf(latestAlarm)}\n" +
                "in ${hm(hoursAway)}",
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(24.dp))
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val modes = listOf(TrackingSensorMode.SONAR to "Nightstand", TrackingSensorMode.ACCELEROMETER to "Mattress")
            modes.forEachIndexed { i, (mode, label) ->
                SegmentedButton(
                    selected = settings.mode == mode,
                    onClick = { onChange(settings.copy(mode = mode)) },
                    shape = SegmentedButtonDefaults.itemShape(i, modes.size)
                ) { Text(label) }
            }
        }
        Text(
            if (settings.mode == TrackingSensorMode.SONAR)
                "Phone on the nightstand, screen facing you, within ~1 m. Uses inaudible sonar."
            else
                "Phone face down on the mattress near your pillow. The light won't reach you here.",
            Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(16.dp))
        ToggleRow("White light (30 min sunrise)", settings.light) { onChange(settings.copy(light = it)) }
        ToggleRow("Vibration", settings.vibration) { onChange(settings.copy(vibration = it)) }
        ToggleRow("Sound", settings.sound) { onChange(settings.copy(sound = it)) }

        Spacer(Modifier.height(24.dp))
        Button(onClick = onStart, Modifier.fillMaxWidth().height(64.dp)) {
            Text("Start sleeping", style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            TextButton(onClick = onHistory) { Text("Past nights") }
            TextButton(onClick = onTest) { Text("Test wake-up (2 min)") }
        }
        Text(
            "Keep the phone plugged in overnight.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onChecked: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChecked)
    }
}

/** Shown while tracking. Deliberately dark and quiet. */
@Composable
fun TrackingScreen(state: TrackerState, onStop: () -> Unit, onOpenAlarm: () -> Unit) {
    var confirm by remember { mutableStateOf(false) }
    val plan = state.plan
    val dim = Color(0xFF8A8FA3)

    Column(
        Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Text("Sleep well", style = MaterialTheme.typography.displaySmall, color = dim)
        Spacer(Modifier.height(12.dp))
        if (plan != null) {
            Text("Wake by ${timeOf(plan.wakeMs)}", style = MaterialTheme.typography.titleLarge, color = dim)
            Text("Light from ${timeOf(plan.windowStartMs)}", color = dim)
        }
        Spacer(Modifier.height(24.dp))
        val status = when (state.phase) {
            Phase.TRACKING -> state.liveStage?.let { "Now: ${it.name.lowercase()}" } ?: "Listening…"
            Phase.LIGHT -> "Wake window open"
            Phase.ALARM -> "Alarm ringing"
            Phase.IDLE -> ""
        }
        Text(status, style = MaterialTheme.typography.bodySmall, color = dim.copy(alpha = 0.6f))

        Spacer(Modifier.height(48.dp))
        if (state.phase == Phase.LIGHT || state.phase == Phase.ALARM) {
            Button(onClick = onOpenAlarm) { Text("Open wake-up screen") }
            Spacer(Modifier.height(12.dp))
        }
        OutlinedButton(onClick = { confirm = true }) { Text("Stop", color = dim) }
    }

    if (confirm) {
        AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Stop tracking?") },
            text = { Text("The alarm will be cancelled and the night saved as it is.") },
            confirmButton = { TextButton(onClick = { confirm = false; onStop() }) { Text("Stop") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Keep going") } },
        )
    }
}
