package app.sleepapp

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import app.sleepapp.data.SessionStore
import app.sleepapp.data.Settings
import app.sleepapp.data.WakePlan
import app.sleepapp.engine.TrackingSensorMode
import app.sleepapp.service.Phase
import app.sleepapp.service.SleepTrackerService
import app.sleepapp.ui.HomeScreen
import app.sleepapp.ui.NightDetailScreen
import app.sleepapp.ui.NightListScreen
import app.sleepapp.ui.TrackingScreen
import app.sleepapp.ui.nextWakeMs

private sealed interface Screen {
    data object Home : Screen
    data object History : Screen
    data class Night(val id: Long) : Screen
}

class MainActivity : ComponentActivity() {

    companion object { const val EXTRA_OPEN_NIGHT = "open_night" }

    private var pendingTest = false
    private val permissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { continueStart(pendingTest) }

    private var screen by mutableStateOf<Screen>(Screen.Home)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleIntent(intent)
        val store = SessionStore(this)

        setContent {
            MaterialTheme(colorScheme = darkColorScheme(background = Color(0xFF0B0D14), surface = Color(0xFF0B0D14))) {
                Surface(Modifier.fillMaxSize().safeDrawingPadding(), color = MaterialTheme.colorScheme.background) {
                    val state by SleepTrackerService.state.collectAsState()
                    var settings by remember { mutableStateOf(Settings.load(this)) }

                    // After dismissing the alarm, jump to that night's summary once.
                    LaunchedEffect(state.phase, state.lastNightId) {
                        if (state.phase == Phase.IDLE) state.lastNightId?.let { screen = Screen.Night(it) }
                    }

                    when {
                        state.phase != Phase.IDLE -> TrackingScreen(
                            state,
                            onStop = { sendToService(SleepTrackerService.ACTION_CANCEL) },
                            onOpenAlarm = { startActivity(Intent(this, AlarmActivity::class.java)) },
                        )
                        else -> when (val s = screen) {
                            Screen.Home -> HomeScreen(
                                settings,
                                onChange = { settings = it; Settings.save(this, it) },
                                onStart = { requestAndStart(test = false) },
                                onTest = { requestAndStart(test = true) },
                                onHistory = { screen = Screen.History },
                            )
                            Screen.History -> NightListScreen(store.list(), onOpen = { screen = Screen.Night(it) }, onBack = { screen = Screen.Home })
                            is Screen.Night -> store.get(s.id)?.let { n ->
                                NightDetailScreen(n, onBack = { screen = Screen.History }, onDelete = { store.delete(n.id); screen = Screen.History })
                            } ?: LaunchedEffect(s) { screen = Screen.Home }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: Intent?) {
        val id = i?.getLongExtra(EXTRA_OPEN_NIGHT, 0L) ?: 0L
        if (id != 0L) screen = Screen.Night(id)
    }

    // ------------------------------------------------------------ permissions + start

    private fun requestAndStart(test: Boolean) {
        pendingTest = test
        val s = Settings.load(this)
        val needed = buildList {
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            if (s.mode == TrackingSensorMode.SONAR && !test) add(Manifest.permission.RECORD_AUDIO)
        }.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) continueStart(test) else permissionLauncher.launch(needed.toTypedArray())
    }

    @SuppressLint("BatteryLife")
    private fun continueStart(test: Boolean) {
        // Special permissions live in system settings, not in a dialog. Send the user there once each.
        if (Build.VERSION.SDK_INT >= 34 &&
            !getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        ) {
            toast("Allow full-screen alarms so the wake-up screen can appear, then press Start again")
            startActivity(Intent(AndroidSettings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName")))
            return
        }
        if (Build.VERSION.SDK_INT >= 31 && !getSystemService(AlarmManager::class.java).canScheduleExactAlarms()) {
            toast("Allow alarms, then press Start again")
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            return
        }
        if (!test && !getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName)) {
            // Asked every time until granted: without it many phones kill tracking overnight.
            startActivity(Intent(AndroidSettings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            toast("Notifications are needed for the alarm")
            return
        }

        val s = Settings.load(this)
        val now = System.currentTimeMillis()
        val plan = if (test) WakePlan(
            sessionStartMs = now, wakeMs = now + 120_000L, windowMs = 120_000L, rampMs = 60_000L,
            mode = s.mode, light = s.light, vibration = s.vibration, sound = s.sound, isTest = true,
        ) else WakePlan(
            sessionStartMs = now, wakeMs = nextWakeMs(s.wakeHour, s.wakeMinute, now),
            windowMs = Settings.WINDOW_MS, rampMs = Settings.ALARM_RAMP_MS,
            mode = s.mode, light = s.light, vibration = s.vibration, sound = s.sound,
        )
        Settings.savePlan(this, plan)
        screen = Screen.Home
        ContextCompat.startForegroundService(
            this, Intent(this, SleepTrackerService::class.java).setAction(SleepTrackerService.ACTION_START)
        )
    }

    private fun sendToService(action: String) {
        startService(Intent(this, SleepTrackerService::class.java).setAction(action))
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
