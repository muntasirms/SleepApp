package app.sleepapp.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** One recorded night. */
data class NightRecord(
    val id: Long,                  // = sessionStartMs
    val startMs: Long,
    val endMs: Long,               // when tracking stopped (alarm decision or dismiss)
    val wakeTargetMs: Long,
    val windowStartMs: Long,
    val alarmStartMs: Long?,       // when vibration/sound began (null if dismissed before)
    val alarmReason: String?,      // see WakeReason
    val stageAtAlarm: SleepStageType?,
    val mode: String,
    val stages: List<SleepStage>,
    val epochs: List<Float>,       // raw 10 s activity values, for offline replay
) {
    fun minutesIn(type: SleepStageType): Long =
        stages.filter { it.type == type }.sumOf { it.endMs - it.startMs } / 60_000L
}

/** Nights are stored as one JSON file each in app storage. */
class SessionStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "nights").apply { mkdirs() }

    fun save(r: NightRecord) {
        val o = JSONObject()
            .put("id", r.id)
            .put("startMs", r.startMs)
            .put("endMs", r.endMs)
            .put("wakeTargetMs", r.wakeTargetMs)
            .put("windowStartMs", r.windowStartMs)
            .put("alarmStartMs", r.alarmStartMs ?: JSONObject.NULL)
            .put("alarmReason", r.alarmReason ?: JSONObject.NULL)
            .put("stageAtAlarm", r.stageAtAlarm?.name ?: JSONObject.NULL)
            .put("mode", r.mode)
            .put("stages", JSONArray().apply {
                r.stages.forEach { put(JSONObject().put("t", it.type.name).put("s", it.startMs).put("e", it.endMs)) }
            })
            .put("epochs", JSONArray().apply { r.epochs.forEach { put(it.toDouble()) } })
        File(dir, "${r.id}.json").writeText(o.toString())
    }

    fun list(): List<NightRecord> =
        dir.listFiles { f -> f.name.endsWith(".json") }.orEmpty()
            .mapNotNull { runCatching { parse(JSONObject(it.readText())) }.getOrNull() }
            .sortedByDescending { it.startMs }

    fun get(id: Long): NightRecord? =
        File(dir, "$id.json").takeIf { it.exists() }?.let { runCatching { parse(JSONObject(it.readText())) }.getOrNull() }

    fun delete(id: Long) { File(dir, "$id.json").delete() }

    private fun parse(o: JSONObject): NightRecord {
        val st = o.getJSONArray("stages")
        val ep = o.getJSONArray("epochs")
        return NightRecord(
            id = o.getLong("id"),
            startMs = o.getLong("startMs"),
            endMs = o.getLong("endMs"),
            wakeTargetMs = o.getLong("wakeTargetMs"),
            windowStartMs = o.getLong("windowStartMs"),
            alarmStartMs = if (o.isNull("alarmStartMs")) null else o.getLong("alarmStartMs"),
            alarmReason = if (o.isNull("alarmReason")) null else o.getString("alarmReason"),
            stageAtAlarm = if (o.isNull("stageAtAlarm")) null else SleepStageType.valueOf(o.getString("stageAtAlarm")),
            mode = o.optString("mode"),
            stages = (0 until st.length()).map {
                val s = st.getJSONObject(it)
                SleepStage(SleepStageType.valueOf(s.getString("t")), s.getLong("s"), s.getLong("e"))
            },
            epochs = (0 until ep.length()).map { ep.getDouble(it).toFloat() },
        )
    }
}
