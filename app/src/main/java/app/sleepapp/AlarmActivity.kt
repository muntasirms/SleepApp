package app.sleepapp

import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import app.sleepapp.data.Settings
import app.sleepapp.service.Phase
import app.sleepapp.service.SleepTrackerService
import app.sleepapp.ui.timeOf
import app.sleepapp.wake.Ramp
import kotlinx.coroutines.delay

/**
 * The wake-up screen. Shown over the lock screen from the start of the window.
 * The whole screen is the light: colour and the screen's own backlight ramp from
 * almost black to full white between the window start and the wake time.
 */
class AlarmActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        // The back button should not silently close the alarm.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) { override fun handleOnBackPressed() {} })

        val plan = Settings.loadPlan(this)

        setContent {
            val state by SleepTrackerService.state.collectAsState()
            var level by remember { mutableFloatStateOf(0.01f) }
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }

            LaunchedEffect(Unit) {
                while (true) {
                    now = System.currentTimeMillis()
                    level = when {
                        plan == null -> 1f                                  // backup alarm: just be bright
                        !plan.light -> 0.02f                                // light disabled: stay dark
                        else -> Ramp.light(Ramp.progress(now, plan.windowStartMs, plan.wakeMs))
                    }
                    window.attributes = window.attributes.apply { screenBrightness = level.coerceAtLeast(0.01f) }
                    delay(500)
                }
            }
            LaunchedEffect(state.phase) {
                // Dismissed from the notification: close this screen too.
                if (state.phase == Phase.IDLE) finish()
            }

            val bg = Color(level, level, level)
            val fg = if (level > 0.45f) Color(0xFF222222) else Color(0xFF9A9A9A)
            Column(
                Modifier.fillMaxSize().background(bg).padding(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Spacer(Modifier.height(48.dp))
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(timeOf(now), style = MaterialTheme.typography.displayLarge, color = fg)
                    Text(
                        if (state.phase == Phase.ALARM) "Good morning" else "Waking up gently…",
                        color = fg
                    )
                }
                Button(
                    onClick = ::dismiss,
                    Modifier.fillMaxWidth().height(72.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = fg.copy(alpha = 0.25f), contentColor = fg)
                ) { Text("I'm awake", style = MaterialTheme.typography.titleLarge) }
            }
        }
    }

    private fun dismiss() {
        val id = SleepTrackerService.state.value.lastNightId
        startService(Intent(this, SleepTrackerService::class.java).setAction(SleepTrackerService.ACTION_DISMISS))
        startActivity(
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .apply { if (id != null) putExtra(MainActivity.EXTRA_OPEN_NIGHT, id) }
        )
        finish()
    }
}
