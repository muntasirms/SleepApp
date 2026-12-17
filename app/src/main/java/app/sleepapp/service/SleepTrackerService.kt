package app.sleepapp.service

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import app.sleepapp.AlarmActivity
import app.sleepapp.MainActivity
import app.sleepapp.data.NightRecord
import app.sleepapp.data.SessionStore
import app.sleepapp.data.Settings
import app.sleepapp.data.SleepStageType
import app.sleepapp.data.WakePlan
import app.sleepapp.engine.SleepStageAnalyzer
import app.sleepapp.engine.TrackingSensorMode
import app.sleepapp.engine.sonar.ChirpProducer
import app.sleepapp.engine.sonar.FftSonarConsumer
import app.sleepapp.engine.sonar.LowLevelActivityAggregator
import app.sleepapp.wake.AlarmOutputs
import app.sleepapp.wake.AlarmScheduler
import app.sleepapp.wake.SmartWakeDecider
import app.sleepapp.wake.WakeReason
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class Phase { IDLE, TRACKING, LIGHT, ALARM }

data class TrackerState(
    val phase: Phase = Phase.IDLE,
    val plan: WakePlan? = null,
    val liveStage: SleepStageType? = null,
    val lastNightId: Long? = null,
)

/**
 * Foreground service that runs all night:
 *   TRACKING  sensors feed OpenSleep's SleepStageAnalyzer
 *   LIGHT     window open: alarm screen shows the light ramp, decision checked every minute
 *   ALARM     decision made: sensors off, night saved, vibration + sound ramp
 * Sensor/sonar setup is adapted from OpenSleep's SleepTrackerService.
 */
class SleepTrackerService : Service(), SensorEventListener {

    companion object {
        private const val TAG = "SleepTrackerService"
        const val ACTION_START = "app.sleepapp.START"
        const val ACTION_DISMISS = "app.sleepapp.DISMISS"
        const val ACTION_CANCEL = "app.sleepapp.CANCEL"
        const val ACTION_BACKUP_ALARM = "app.sleepapp.BACKUP_ALARM"

        private const val NOTIF_TRACKING = 1001
        private const val NOTIF_ALARM = 1002
        private const val CH_TRACKING = "tracking"
        private const val CH_ALARM = "alarm"
        private const val SENSOR_DELAY_US = 50_000      // ~20 Hz, as in OpenSleep

        private val _state = MutableStateFlow(TrackerState())
        val state: StateFlow<TrackerState> = _state
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default +
        CoroutineExceptionHandler { _, t -> Log.e(TAG, "Coroutine failed: ${t.message}", t) })

    private lateinit var sensorManager: SensorManager
    private lateinit var wakeLock: PowerManager.WakeLock
    private lateinit var outputs: AlarmOutputs
    private val analyzer = SleepStageAnalyzer()

    @Volatile private var plan: WakePlan? = null
    @Volatile private var sensorsOn = false
    @Volatile private var nightSaved = false
    private var wakeJob: Job? = null

    private var chirpProducer: ChirpProducer? = null
    private var audioRecord: AudioRecord? = null
    private var sonarJob: Job? = null
    private var sonarPollJob: Job? = null

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate() {
        super.onCreate()
        sensorManager = getSystemService(SensorManager::class.java)
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sleepapp::tracking")
        outputs = AlarmOutputs(this, scope)
        createChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_DISMISS -> finish()
            ACTION_CANCEL -> finish()
            ACTION_BACKUP_ALARM -> backupAlarm()
        }
        // Not sticky: a restart would lose the night's data anyway; the backup alarm covers it.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        stopSensors()
        outputs.stop()
        scope.cancel()
        if (wakeLock.isHeld) wakeLock.release()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    // ---------------------------------------------------------------- night flow

    private fun start() {
        val p = Settings.loadPlan(this) ?: run { stopSelf(); return }
        plan = p
        nightSaved = false
        analyzer.clear()
        if (!wakeLock.isHeld) wakeLock.acquire(14 * 60 * 60 * 1000L)

        val sonar = p.mode == TrackingSensorMode.SONAR && hasMic()
        goForeground(trackingNotification(p), mic = sonar)
        if (!p.isTest) startSensors(sonar)
        AlarmScheduler.scheduleBackup(this, p.wakeMs)
        _state.value = TrackerState(Phase.TRACKING, p)

        wakeJob?.cancel()
        wakeJob = scope.launch { wakeLoop(p) }
    }

    private suspend fun wakeLoop(p: WakePlan) {
        // Sleep until the window opens, publishing the live stage for the debug readout.
        while (System.currentTimeMillis() < p.windowStartMs) {
            _state.value = _state.value.copy(liveStage = if (sensorsOn) analyzer.currentStage else null)
            delay(minOf(30_000L, p.windowStartMs - System.currentTimeMillis()).coerceAtLeast(1L))
        }

        if (p.light) showAlarmScreen("Sunrise light on", "Wake by ${fmt(p.wakeMs)}")
        _state.value = _state.value.copy(phase = Phase.LIGHT)

        val checkEvery = if (p.isTest) 5_000L else 60_000L
        while (true) {
            val now = System.currentTimeMillis()
            val reason: WakeReason?
            var stage: SleepStageType? = null
            if (p.isTest || !sensorsOn) {
                // Test run (or no sensor data): just honour the deadline.
                reason = if (now >= p.latestAlarmStartMs) WakeReason.DEADLINE else null
            } else {
                val live = analyzer.currentStage
                val hypno = runCatching { analyzer.previewStages(p.sessionStartMs).lastOrNull()?.type }.getOrNull()
                Log.d(TAG, "window check: live=$live hypnogram=$hypno")
                _state.value = _state.value.copy(liveStage = live)
                reason = SmartWakeDecider.decide(now, p, live, hypno)
                stage = if (live == SleepStageType.AWAKE) live else hypno ?: live
            }
            if (reason != null) {
                triggerAlarm(reason, stage)
                return
            }
            delay(checkEvery)
        }
    }

    @Synchronized
    private fun triggerAlarm(reason: WakeReason, stage: SleepStageType?) {
        val p = plan ?: return
        if (_state.value.phase == Phase.ALARM) return
        val now = System.currentTimeMillis()
        Log.i(TAG, "Alarm triggered: $reason (stage=$stage)")

        // From here on the alarm itself would corrupt the sensors, so stop listening.
        stopSensors()
        val id = if (p.isTest) null else saveNight(now, alarmStartMs = now, reason = reason, stage = stage)

        _state.value = _state.value.copy(phase = Phase.ALARM, lastNightId = id)
        val ramp = if (reason == WakeReason.BACKUP) 60_000L else p.rampMs
        outputs.start(ramp, sound = p.sound, vibration = p.vibration, onTimeout = { finish() })
        showAlarmScreen("Time to wake up", "Woke in ${reason.label}")
    }

    /** Backup system alarm fired at the wake time. */
    private fun backupAlarm() {
        if (_state.value.phase == Phase.ALARM) return
        if (plan != null && sensorsOn) {
            triggerAlarm(WakeReason.BACKUP, analyzer.currentStage)
            return
        }
        // Tracking service had died: ring anyway, with full settings if we still have them.
        val p = Settings.loadPlan(this) ?: WakePlan(
            sessionStartMs = System.currentTimeMillis(), wakeMs = System.currentTimeMillis(),
            windowMs = 0, rampMs = 60_000L, mode = TrackingSensorMode.ACCELEROMETER,
            light = true, vibration = true, sound = true,
        )
        plan = p.copy(isTest = true)       // nothing to save
        if (!wakeLock.isHeld) wakeLock.acquire(60 * 60 * 1000L)
        goForeground(trackingNotification(p), mic = false)
        triggerAlarm(WakeReason.BACKUP, null)
    }

    /** Dismiss (from the alarm screen or notification) or cancel (from the tracking screen). */
    private fun finish() {
        val p = plan
        outputs.stop()
        wakeJob?.cancel()
        var id = _state.value.lastNightId
        if (p != null && !p.isTest && !nightSaved) {
            stopSensors()
            id = saveNight(System.currentTimeMillis(), alarmStartMs = null, reason = null, stage = null)
        }
        stopSensors()
        AlarmScheduler.cancelBackup(this)
        Settings.clearPlan(this)
        getSystemService(NotificationManager::class.java).cancel(NOTIF_ALARM)
        _state.value = TrackerState(Phase.IDLE, lastNightId = id)
        if (wakeLock.isHeld) wakeLock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun saveNight(endMs: Long, alarmStartMs: Long?, reason: WakeReason?, stage: SleepStageType?): Long? {
        val p = plan ?: return null
        nightSaved = true
        return try {
            val epochs = analyzer.snapshotHistory()
            if (epochs.size < 6) return null   // under a minute: nothing worth keeping
            val stages = analyzer.computeStages(p.sessionStartMs)
            SessionStore(this).save(
                NightRecord(
                    id = p.sessionStartMs, startMs = p.sessionStartMs, endMs = endMs,
                    wakeTargetMs = p.wakeMs, windowStartMs = p.windowStartMs,
                    alarmStartMs = alarmStartMs, alarmReason = reason?.name, stageAtAlarm = stage,
                    mode = p.mode.key, stages = stages, epochs = epochs,
                )
            )
            p.sessionStartMs
        } catch (e: Exception) {
            Log.e(TAG, "Saving night failed: ${e.message}", e)
            null
        }
    }

    // ---------------------------------------------------------------- sensors

    private fun hasMic() = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
        PackageManager.PERMISSION_GRANTED

    private fun startSensors(sonar: Boolean) {
        sensorsOn = true
        if (sonar && startSonar()) return
        startAccelerometer()
    }

    private fun stopSensors() {
        if (!sensorsOn) return
        sensorsOn = false
        sensorManager.unregisterListener(this)
        sonarJob?.cancel(); sonarJob = null
        sonarPollJob?.cancel(); sonarPollJob = null
        runCatching { audioRecord?.stop(); audioRecord?.release() }
        audioRecord = null
        chirpProducer?.stop()
        chirpProducer = null
    }

    private fun startAccelerometer() {
        val accel = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER, true)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
        accel?.let { sensorManager.registerListener(this, it, SENSOR_DELAY_US, 10_000_000) }
    }

    /**
     * Same pipeline as OpenSleep: 18-22 kHz chirp out, mic in, FFT activity, 10 s epochs.
     * Difference: OpenSleep also feeds a "supplementary" accelerometer into the same history
     * in sonar mode, which doubles the epoch count and skews the timeline. Left out here.
     */
    private fun startSonar(): Boolean {
        val sampleRate = 44100
        val bufferSamples = 8192
        val producer = ChirpProducer(sampleRate)
        val fft = FftSonarConsumer(sampleRate)
        val aggregator = LowLevelActivityAggregator(sampleRate)

        val minBuf = AudioRecord.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val record = try {
            @Suppress("MissingPermission")
            AudioRecord(MediaRecorder.AudioSource.MIC, sampleRate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuf, bufferSamples * 2 * 4))
        } catch (e: Exception) {
            Log.e(TAG, "AudioRecord failed: ${e.message}"); return false
        }
        if (record.state != AudioRecord.STATE_INITIALIZED) {
            record.release()
            Log.e(TAG, "AudioRecord not initialized; using accelerometer")
            return false
        }

        producer.play()
        chirpProducer = producer
        audioRecord = record
        record.startRecording()

        sonarJob = scope.launch(Dispatchers.IO) {
            val shorts = ShortArray(bufferSamples)
            val floats = FloatArray(bufferSamples)
            while (isActive && sensorsOn && record.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                var total = 0
                while (total < bufferSamples && isActive && sensorsOn) {
                    val n = record.read(shorts, total, bufferSamples - total)
                    if (n > 0) total += n else if (n < 0) break
                }
                if (total == bufferSamples) {
                    for (i in 0 until bufferSamples) floats[i] = shorts[i] / 32768.0f
                    aggregator.update(fft.processAndGetResult(floats).activity)
                }
            }
        }
        sonarPollJob = scope.launch {
            while (isActive && sensorsOn) {
                delay(10_000L)
                analyzer.addSonarSample(System.currentTimeMillis(), aggregator.getAggregatedActivity())
            }
        }
        return true
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ACCELEROMETER || !sensorsOn) return
        val ageMs = (SystemClock.elapsedRealtimeNanos() - event.timestamp) / 1_000_000L
        val t = System.currentTimeMillis() - ageMs.coerceAtLeast(0L)
        analyzer.addSample(t, event.values[0], event.values[1], event.values[2])
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}

    // ---------------------------------------------------------------- notifications

    private fun goForeground(n: Notification, mic: Boolean) {
        when {
            Build.VERSION.SDK_INT >= 34 -> {
                var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH
                if (mic) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                startForeground(NOTIF_TRACKING, n, types)
            }
            Build.VERSION.SDK_INT >= 30 && mic ->
                startForeground(NOTIF_TRACKING, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            else -> startForeground(NOTIF_TRACKING, n)
        }
    }

    private fun createChannels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_TRACKING, "Sleep tracking", NotificationManager.IMPORTANCE_LOW)
                .apply { setShowBadge(false) }
        )
        // The service plays sound/vibration itself, so the alarm channel is silent.
        nm.createNotificationChannel(
            NotificationChannel(CH_ALARM, "Wake-up", NotificationManager.IMPORTANCE_HIGH).apply {
                setSound(null, null)
                enableVibration(false)
                setBypassDnd(true)
            }
        )
    }

    private fun trackingNotification(p: WakePlan): Notification =
        Notification.Builder(this, CH_TRACKING)
            .setContentTitle("Tracking sleep")
            .setContentText("Wake window ${fmt(p.windowStartMs)} to ${fmt(p.wakeMs)}")
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentIntent(PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Stop", servicePi(ACTION_CANCEL, 1)).build())
            .build()

    /** Full-screen intent: Android launches AlarmActivity over the lock screen. */
    private fun showAlarmScreen(title: String, text: String) {
        val full = PendingIntent.getActivity(
            this, 2, Intent(this, AlarmActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val n = Notification.Builder(this, CH_ALARM)
            .setContentTitle(title)
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(full, true)
            .setContentIntent(full)
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, "Dismiss", servicePi(ACTION_DISMISS, 3)).build())
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ALARM, n)
    }

    private fun servicePi(action: String, req: Int) = PendingIntent.getService(
        this, req, Intent(this, SleepTrackerService::class.java).setAction(action), PendingIntent.FLAG_IMMUTABLE
    )

    private fun fmt(ms: Long): String =
        java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(ms))
}
