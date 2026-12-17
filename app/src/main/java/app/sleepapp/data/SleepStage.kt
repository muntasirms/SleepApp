package app.sleepapp.data

enum class SleepStageType {
    AWAKE, LIGHT, DEEP, REM
}

data class SleepStage(
    val type: SleepStageType,
    val startMs: Long,
    val endMs: Long
)
