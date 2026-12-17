# SleepApp

Personal Android smart alarm. Set a wake time, press Start, put the phone down.

<p align="center">
  <img src="docs/demo.gif" alt="SleepApp walkthrough: set a wake time, sleep, sunrise light, smart alarm, summary" width="320" />
</p>
<p align="center"><sub>Simulated walkthrough (mockup, sample data)</sub></p>

- **Light**: from 30 min before the wake time the screen ramps from black to full white.
- **Vibration + sound**: start once OpenSleep's sleep staging says you're out of deep sleep
  (light, REM or awake), and at the latest 10 min before the wake time, so they're at full
  strength by then. Sensors stop at that point (the alarm would corrupt them).
- **Summary**: hypnogram of the night and when/why the alarm started.

Sleep staging (`app/src/main/java/app/sleepapp/engine/`) is copied from
[OpenSleep](https://github.com/timmyy123/opensleep), which has no license file. Personal use only,
don't publish this app.

## Build
Open this folder in Android Studio, let Gradle sync, run on a phone (Android 9+).

## Changes to OpenSleep's code
- `SleepStageAnalyzer.previewStages()` builds the hypnogram mid-night without the side effect
  `computeStages()` has (it inserts an extra epoch each call).
- Sonar mode no longer also feeds the accelerometer into the same history (doubled the epochs).
- Room, Health Connect, AI coach, billing and UI removed.

## Tuning
Window and ramp lengths: `data/Settings.kt`. Decision rule: `wake/SmartWakeDecider.kt`.
Ramp curves: `Ramp` in the same file. Each night's raw 10 s activity values are saved in the
app's `files/nights/*.json`, so a night can be replayed through the engine.
