package app.sleepapp.data

import android.content.Context
import app.sleepapp.engine.TrackingSensorMode

/** User choices on the home screen, remembered between nights. */
data class UserSettings(
    val wakeHour: Int = 7,
    val wakeMinute: Int = 0,
    val mode: TrackingSensorMode = TrackingSensorMode.SONAR,
    val light: Boolean = true,
    val vibration: Boolean = true,
    val sound: Boolean = true,
)

/**
 * The plan for tonight, fixed when Start is pressed.
 *
 *   windowStartMs ............ light ramp begins; smart decision window opens
 *   wakeMs - rampMs .......... latest moment vibration + sound can start (deadline)
 *   wakeMs ................... everything is at full strength
 */
data class WakePlan(
    val sessionStartMs: Long,
    val wakeMs: Long,
    val windowMs: Long,
    val rampMs: Long,
    val mode: TrackingSensorMode,
    val light: Boolean,
    val vibration: Boolean,
    val sound: Boolean,
    val isTest: Boolean = false,
) {
    val windowStartMs: Long get() = wakeMs - windowMs
    val latestAlarmStartMs: Long get() = wakeMs - rampMs
}

object Settings {
    private const val PREFS = "sleepapp"

    const val WINDOW_MS = 30 * 60_000L          // light ramp + smart window
    const val ALARM_RAMP_MS = 10 * 60_000L       // vibration/sound ramp length

    fun load(ctx: Context): UserSettings {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        return UserSettings(
            wakeHour = p.getInt("wake_hour", 7),
            wakeMinute = p.getInt("wake_minute", 0),
            mode = TrackingSensorMode.fromKey(p.getString("mode", TrackingSensorMode.SONAR.key)),
            light = p.getBoolean("light", true),
            vibration = p.getBoolean("vibration", true),
            sound = p.getBoolean("sound", true),
        )
    }

    fun save(ctx: Context, s: UserSettings) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("wake_hour", s.wakeHour)
            .putInt("wake_minute", s.wakeMinute)
            .putString("mode", s.mode.key)
            .putBoolean("light", s.light)
            .putBoolean("vibration", s.vibration)
            .putBoolean("sound", s.sound)
            .apply()
    }

    fun savePlan(ctx: Context, plan: WakePlan) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putLong("plan_start", plan.sessionStartMs)
            .putLong("plan_wake", plan.wakeMs)
            .putLong("plan_window", plan.windowMs)
            .putLong("plan_ramp", plan.rampMs)
            .putString("plan_mode", plan.mode.key)
            .putBoolean("plan_light", plan.light)
            .putBoolean("plan_vibration", plan.vibration)
            .putBoolean("plan_sound", plan.sound)
            .putBoolean("plan_test", plan.isTest)
            .apply()
    }

    fun loadPlan(ctx: Context): WakePlan? {
        val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val wake = p.getLong("plan_wake", 0L)
        if (wake == 0L) return null
        return WakePlan(
            sessionStartMs = p.getLong("plan_start", 0L),
            wakeMs = wake,
            windowMs = p.getLong("plan_window", WINDOW_MS),
            rampMs = p.getLong("plan_ramp", ALARM_RAMP_MS),
            mode = TrackingSensorMode.fromKey(p.getString("plan_mode", null)),
            light = p.getBoolean("plan_light", true),
            vibration = p.getBoolean("plan_vibration", true),
            sound = p.getBoolean("plan_sound", true),
            isTest = p.getBoolean("plan_test", false),
        )
    }

    fun clearPlan(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("plan_wake").apply()
    }
}
