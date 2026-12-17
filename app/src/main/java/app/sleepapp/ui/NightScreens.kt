package app.sleepapp.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.unit.dp
import app.sleepapp.data.NightRecord
import app.sleepapp.data.SleepStageType
import app.sleepapp.wake.WakeReason
import java.text.DateFormat
import java.util.Date

val StageColors = mapOf(
    SleepStageType.AWAKE to Color(0xFFF2B33D),
    SleepStageType.REM to Color(0xFFD96BA6),
    SleepStageType.LIGHT to Color(0xFF6FA8F5),
    SleepStageType.DEEP to Color(0xFF3F51C4),
)
private val RowOrder = listOf(SleepStageType.AWAKE, SleepStageType.REM, SleepStageType.LIGHT, SleepStageType.DEEP)

fun timeOf(ms: Long): String = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(ms))
fun dateOf(ms: Long): String = DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(ms))
fun hm(minutes: Long): String = if (minutes >= 60) "${minutes / 60}h ${minutes % 60}m" else "${minutes}m"

@Composable
fun NightListScreen(nights: List<NightRecord>, onOpen: (Long) -> Unit, onBack: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        TextButton(onClick = onBack) { Text("‹ Back") }
        Text("Past nights", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        if (nights.isEmpty()) Text("No nights recorded yet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn {
            items(nights, key = { it.id }) { n ->
                Column(
                    Modifier.fillMaxWidth().clickable { onOpen(n.id) }.padding(vertical = 14.dp)
                ) {
                    Text(dateOf(n.startMs), style = MaterialTheme.typography.titleMedium)
                    val asleep = (n.endMs - n.startMs) / 60_000L - n.minutesIn(SleepStageType.AWAKE)
                    Text(
                        "${timeOf(n.startMs)} to ${timeOf(n.endMs)}  ·  ${hm(asleep)} asleep",
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    Hypnogram(n, Modifier.fillMaxWidth().height(40.dp), compact = true)
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
fun NightDetailScreen(n: NightRecord, onBack: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)) {
        TextButton(onClick = onBack) { Text("‹ Back") }
        Text(dateOf(n.startMs), style = MaterialTheme.typography.headlineMedium)
        Text(
            "${timeOf(n.startMs)} to ${timeOf(n.endMs)}  ·  ${if (n.mode == "sonar") "sonar" else "mattress"}",
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(20.dp))
        WakeSummary(n)

        Spacer(Modifier.height(24.dp))
        Hypnogram(n, Modifier.fillMaxWidth().height(180.dp))
        Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(timeOf(n.startMs), style = MaterialTheme.typography.labelSmall)
            Text(timeOf(n.endMs), style = MaterialTheme.typography.labelSmall)
        }

        Spacer(Modifier.height(24.dp))
        RowOrder.forEach { t ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(12.dp).background(StageColors.getValue(t), RoundedCornerShape(3.dp)))
                Spacer(Modifier.width(10.dp))
                Text(if (t == SleepStageType.REM) "REM" else t.name.lowercase().replaceFirstChar { it.uppercase() }, Modifier.weight(1f))
                Text(hm(n.minutesIn(t)))
            }
        }

        Spacer(Modifier.height(24.dp))
        Text(
            "Stages are estimated from movement only. REM is placed by OpenSleep's timing rule " +
                "(after 10+ min deep sleep followed by 15+ min light sleep), not measured directly.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Spacer(Modifier.height(12.dp))
        TextButton(onClick = onDelete) { Text("Delete this night", color = MaterialTheme.colorScheme.error) }
    }
}

@Composable
private fun WakeSummary(n: NightRecord) {
    val reason = n.alarmReason?.let { runCatching { WakeReason.valueOf(it) }.getOrNull() }
    val text = if (n.alarmStartMs != null && reason != null) {
        val early = (n.wakeTargetMs - n.alarmStartMs) / 60_000L
        val whenText = if (early > 0) "$early min before your ${timeOf(n.wakeTargetMs)} target" else "at your target"
        "Alarm started at ${timeOf(n.alarmStartMs)}, $whenText, during ${reason.label}."
    } else {
        "Tracking stopped at ${timeOf(n.endMs)} before the alarm started."
    }
    Text(text, style = MaterialTheme.typography.bodyLarge)
}

/** Classic hypnogram: one row per stage, time left to right. */
@Composable
fun Hypnogram(n: NightRecord, modifier: Modifier, compact: Boolean = false) {
    val start = n.startMs
    val end = maxOf(n.endMs, n.stages.maxOfOrNull { it.endMs } ?: n.endMs, start + 1)
    val windowColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
    val markerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)

    Canvas(modifier) {
        fun x(t: Long) = ((t - start).toFloat() / (end - start)) * size.width
        val rowH = size.height / RowOrder.size

        if (!compact && n.windowStartMs < end) {
            val x0 = x(n.windowStartMs.coerceAtLeast(start))
            drawRect(windowColor, Offset(x0, 0f), Size(size.width - x0, size.height))
        }
        for (s in n.stages) {
            val row = RowOrder.indexOf(s.type)
            val pad = if (compact) 0f else rowH * 0.15f
            drawRect(
                StageColors.getValue(s.type),
                Offset(x(s.startMs), row * rowH + pad),
                Size((x(s.endMs) - x(s.startMs)).coerceAtLeast(1f), rowH - 2 * pad)
            )
        }
        if (!compact) n.alarmStartMs?.let {
            val ax = x(it)
            drawLine(markerColor, Offset(ax, 0f), Offset(ax, size.height), strokeWidth = 2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        }
    }
}
