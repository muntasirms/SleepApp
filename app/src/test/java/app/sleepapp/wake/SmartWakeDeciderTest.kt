package app.sleepapp.wake

import app.sleepapp.data.SleepStageType.AWAKE
import app.sleepapp.data.SleepStageType.DEEP
import app.sleepapp.data.SleepStageType.LIGHT
import app.sleepapp.data.SleepStageType.REM
import app.sleepapp.data.WakePlan
import app.sleepapp.engine.TrackingSensorMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartWakeDeciderTest {
    private val min = 60_000L
    private val wake = 1_000 * min
    private val plan = WakePlan(
        sessionStartMs = 0, wakeMs = wake, windowMs = 30 * min, rampMs = 10 * min,
        mode = TrackingSensorMode.ACCELEROMETER, light = true, vibration = true, sound = true,
    )

    @Test fun nothingBeforeWindow() =
        assertNull(SmartWakeDecider.decide(wake - 31 * min, plan, LIGHT, LIGHT))

    @Test fun waitsWhileDeep() {
        assertNull(SmartWakeDecider.decide(wake - 25 * min, plan, DEEP, LIGHT))
        assertNull(SmartWakeDecider.decide(wake - 25 * min, plan, LIGHT, DEEP))
    }

    @Test fun startsInLightOrRem() {
        assertEquals(WakeReason.LIGHT, SmartWakeDecider.decide(wake - 25 * min, plan, LIGHT, LIGHT))
        assertEquals(WakeReason.REM, SmartWakeDecider.decide(wake - 25 * min, plan, LIGHT, REM))
    }

    @Test fun startsIfAlreadyAwake() =
        assertEquals(WakeReason.AWAKE, SmartWakeDecider.decide(wake - 25 * min, plan, AWAKE, DEEP))

    @Test fun deadlineEvenIfDeep() =
        assertEquals(WakeReason.DEADLINE, SmartWakeDecider.decide(wake - 10 * min, plan, DEEP, DEEP))

    @Test fun rampsAreMonotonicAndBounded() {
        var prev = -1f
        for (i in 0..100) {
            val v = Ramp.light(i / 100f)
            assertTrue(v >= prev && v in 0f..1f)
            prev = v
        }
        assertEquals(1f, Ramp.light(1f), 1e-6f)
        assertEquals(1f, Ramp.soundVolume(1f), 1e-6f)
        assertEquals(255, Ramp.vibrationAmplitude(1f))
    }
}
