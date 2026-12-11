package io.github.akaisin.musickioku
import org.json.JSONArray
import org.json.JSONObject

data class SpotifyTrack(val id: String, val title: String, val artists: String, val album: String, val artistNames:List<String> = emptyList()) {
    val url: String get() = "https://open.spotify.com/track/$id"
}
object SpotifyParser {
    private val idPattern = Regex("[A-Za-z0-9]{22}")
    private fun objects(a: JSONArray?): List<JSONObject> =
        if(a==null) emptyList() else (0 until minOf(a.length(),100)).mapNotNull { a.optJSONObject(it) }
    fun search(root: JSONObject): List<SpotifyTrack> =
        objects(root.getJSONObject("tracks").getJSONArray("items")).mapNotNull(::track).distinctBy { it.id }
    fun saved(root: JSONObject): List<SpotifyTrack> =
        objects(root.getJSONArray("items")).mapNotNull { item ->
            (item.optJSONObject("track") ?: item.optJSONObject("item"))?.let(::track)
        }.distinctBy { it.id }
    private fun track(obj: JSONObject): SpotifyTrack? {
        val id = obj.optString("id")
        val title = obj.optString("name").trim()
        if (!idPattern.matches(id) || title.isEmpty() || obj.optBoolean("is_local")) return null
        val names=objects(obj.optJSONArray("artists")).map{it.optString("name").trim().take(500)}
            .filter{it.isNotBlank()}.distinct()
        return SpotifyTrack(id,title.take(500),names.joinToString(", ").take(500),
            obj.optJSONObject("album")?.optString("name").orEmpty().take(500),names)
    }
}
