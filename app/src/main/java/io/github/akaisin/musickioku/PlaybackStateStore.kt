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
        val shuffle = obj.optBoolean("shuffle")
        val order = if (obj.has("order")) {
            val values = obj.getJSONArray("order")
            if (!shuffle || values.length() != array.length()) return null
            val slots = (0 until values.length()).map { values.get(it) as? Int ?: return null }
            if (!ResumeQueue.validOrder(slots, array.length())) return null
            slots
        } else null // Legacy snapshots store only the shuffle flag.
        ResumeState((0 until array.length()).map { array.getString(it) },
            obj.getInt("index"), obj.optLong("position", 0),
            obj.optDouble("speed", 1.0).toFloat(), obj.optDouble("pitch", 1.0).toFloat(),
            shuffle, obj.optInt("repeat", 0), order)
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
        state.order?.let { order ->
            if (!state.shuffle || !ResumeQueue.validOrder(order, state.ids.size)) return
            val slots = JSONArray()
            order.forEach { slots.put(it) }
            obj.put("order", slots)
        }
        val raw = obj.toString()
        if (raw != prefs.getString("snapshot", null)) prefs.edit().putString("snapshot", raw).apply()
    }
}
