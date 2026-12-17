package app.sleepapp.wake

import app.sleepapp.data.SleepStageType
import app.sleepapp.data.WakePlan

enum class WakeReason(val label: String) {
    AWAKE("you were already stirring"),
    LIGHT("light sleep"),
    REM("REM sleep"),
    DEADLINE("deadline (you stayed in deep sleep)"),
    BACKUP("backup alarm (tracking had stopped)"),
}

/**
 * Decides when vibration + sound start. Pure logic, no Android, so it can be unit-tested.
 *
 * Called about once a minute inside the window with two opinions of "what stage am I in now":
 *  - liveStage: OpenSleep's real-time detector (AWAKE / LIGHT / DEEP, updated every 10 s)
 *  - hypnogramStage: the last segment of OpenSleep's full hypnogram rebuilt from the whole
 *    night so far (AWAKE / LIGHT / DEEP / REM, coarser: 5-minute resolution)
 *
 * Rule: start once both agree you are out of deep sleep, or at the deadline at the latest.
 */
object SmartWakeDecider {

    fun decide(
        nowMs: Long,
        plan: WakePlan,
        liveStage: SleepStageType,
        hypnogramStage: SleepStageType?,
    ): WakeReason? {
        if (nowMs < plan.windowStartMs) return null
        if (nowMs >= plan.latestAlarmStartMs) return WakeReason.DEADLINE

        if (liveStage == SleepStageType.AWAKE) return WakeReason.AWAKE
        if (liveStage == SleepStageType.DEEP) return null

        return when (hypnogramStage) {
            SleepStageType.REM -> WakeReason.REM
            SleepStageType.LIGHT -> WakeReason.LIGHT
            SleepStageType.AWAKE -> WakeReason.AWAKE
            SleepStageType.DEEP, null -> null
        }
    }
}

/** Shapes of the ramps, 0..1 in, 0..1 out. */
object Ramp {
    fun progress(nowMs: Long, startMs: Long, endMs: Long): Float =
        if (endMs <= startMs) 1f else ((nowMs - startMs).toFloat() / (endMs - startMs)).coerceIn(0f, 1f)

    /** Light: slow start (eyes are very sensitive in the dark), cubic. Never fully black. */
    fun light(p: Float): Float = (0.01f + 0.99f * p * p * p).coerceIn(0f, 1f)

    /** Sound: perceived loudness is roughly logarithmic, so square the linear gain. */
    fun soundVolume(p: Float): Float = (0.03f + 0.97f * p * p).coerceIn(0f, 1f)

    /** Vibration: amplitude 1..255 and pulse length grow linearly. */
    fun vibrationAmplitude(p: Float): Int = (40 + 215 * p).toInt().coerceIn(1, 255)
    fun vibrationPulseMs(p: Float): Long = (150 + 850 * p).toLong()
}
