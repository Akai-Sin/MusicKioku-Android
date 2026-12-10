package io.github.akaisin.musickioku

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** App-private storage; only library IDs and playback state are retained. */
class PlaybackStateStore(context: Context) {
    private val prefs = context.getSharedPreferences("playback_state", Context.MODE_PRIVATE)

    fun load(): ResumeState? = runCatching {
        val raw = prefs.getString("snapshot", null) ?: return null
        val obj = JSONObject(raw)
        val array = obj.getJSONArray("ids")
        if (array.length() > ResumeQueue.LIMIT) return null
        ResumeState((0 until array.length()).map { array.getString(it) },
            obj.getInt("index"), obj.optLong("position", 0),
            obj.optDouble("speed", 1.0).toFloat(), obj.optDouble("pitch", 1.0).toFloat(),
            obj.optBoolean("shuffle"), obj.optInt("repeat", 0))
    }.getOrNull()

    fun save(state: ResumeState?) {
        if (state == null) {
            if (prefs.contains("snapshot")) prefs.edit().remove("snapshot").apply()
            return
        }
        val array = JSONArray()
        state.ids.forEach { array.put(it) }
        val obj = JSONObject().put("ids", array).put("index", state.index)
            .put("position", state.positionMs).put("speed", state.speed.toDouble())
            .put("pitch", state.pitch.toDouble()).put("shuffle", state.shuffle).put("repeat", state.repeat)
        val raw = obj.toString()
        if (raw != prefs.getString("snapshot", null)) prefs.edit().putString("snapshot", raw).apply()
    }
}
