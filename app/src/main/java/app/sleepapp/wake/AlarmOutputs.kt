package app.sleepapp.wake

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays the ramping alarm sound and vibration. Owned by the foreground service so it keeps
 * going if the alarm screen is closed.
 */
class AlarmOutputs(private val ctx: Context, private val scope: CoroutineScope) {

    companion object {
        private const val TAG = "AlarmOutputs"
        /** Give up after this long at full strength, so a forgotten alarm doesn't run all day. */
        private const val MAX_FULL_MS = 20 * 60_000L
    }

    private var player: MediaPlayer? = null
    private var job: Job? = null
    private val vibrator: Vibrator =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
            (ctx.getSystemService(VibratorManager::class.java)).defaultVibrator
        else
            @Suppress("DEPRECATION") ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator

    val isRunning: Boolean get() = job?.isActive == true

    fun start(rampMs: Long, sound: Boolean, vibration: Boolean, onTimeout: () -> Unit) {
        if (isRunning) return
        val startMs = System.currentTimeMillis()
        if (sound) startSound()

        job = scope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val p = Ramp.progress(now, startMs, startMs + rampMs)
                if (sound) player?.let { runCatching { val v = Ramp.soundVolume(p); it.setVolume(v, v) } }
                if (vibration) pulse(p)
                if (now - startMs > rampMs + MAX_FULL_MS) { onTimeout(); break }
                delay(if (vibration) 2_000L else 1_000L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        runCatching { vibrator.cancel() }
    }

    private fun startSound() {
        val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        try {
            player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
                setDataSource(ctx, uri)
                isLooping = true
                setVolume(0f, 0f)
                prepare()
                start()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not start alarm sound: ${e.message}", e)
        }
    }

    private fun pulse(p: Float) {
        if (!vibrator.hasVibrator()) return
        val ms = Ramp.vibrationPulseMs(p)
        val effect = if (vibrator.hasAmplitudeControl())
            VibrationEffect.createOneShot(ms, Ramp.vibrationAmplitude(p))
        else
            VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
        }
    }
}
