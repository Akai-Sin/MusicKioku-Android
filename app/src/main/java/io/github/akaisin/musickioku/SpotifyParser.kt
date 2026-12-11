package io.github.akaisin.musickioku
import org.json.JSONArray
import org.json.JSONObject

data class SpotifyTrack(val id: String, val title: String, val artists: String, val album: String,
    val artistNames: List<String> = emptyList(), val artistId: String? = null, val albumId: String? = null) {
    val url: String get() = "https://open.spotify.com/track/$id"
}
object SpotifyParser {
    internal fun validId(id: String): Boolean = idPattern.matches(id)
    private val idPattern = Regex("[A-Za-z0-9]{22}")
    internal data class AlbumRef(val id: String, val title: String)
    private fun objects(a: JSONArray?): List<JSONObject> =
        if(a==null) emptyList() else (0 until minOf(a.length(),100)).mapNotNull { a.optJSONObject(it) }
    fun search(root: JSONObject): List<SpotifyTrack> =
        objects(root.getJSONObject("tracks").getJSONArray("items")).mapNotNull(::track).distinctBy { it.id }
    fun saved(root: JSONObject): List<SpotifyTrack> =
        objects(root.getJSONArray("items")).mapNotNull { item ->
            (item.optJSONObject("track") ?: item.optJSONObject("item"))?.let(::track)
        }.distinctBy { it.id }

    internal fun artistAlbums(root: JSONObject): List<AlbumRef> = objects(root.getJSONArray("items"))
        .mapNotNull { item ->
            val id = item.optString("id")
            val title = item.optString("name").trim().take(500)
            if (validId(id) && title.isNotEmpty()) AlbumRef(id, title) else null
        }.distinctBy(AlbumRef::id)

    internal fun albumTracks(root: JSONObject, album: AlbumRef): List<SpotifyTrack> = objects(root.getJSONArray("items"))
        .filter { !it.has("is_playable") || it.optBoolean("is_playable", true) }
        .mapNotNull { track(it, album) }.distinctBy(SpotifyTrack::id)

    private fun track(obj: JSONObject): SpotifyTrack? = track(obj, null)

    private fun track(obj: JSONObject, album: AlbumRef?): SpotifyTrack? {
        val id = obj.optString("id")
        val title = obj.optString("name").trim()
        if (!idPattern.matches(id) || title.isEmpty() || obj.optBoolean("is_local")) return null
        val artistEntries = objects(obj.optJSONArray("artists")).filter { it.optString("name").isNotBlank() }
        val names=artistEntries.map{it.optString("name").trim().take(500)}
            .filter{it.isNotBlank()}.distinct()
        val primaryArtist = artistEntries.firstOrNull()?.optString("id")?.takeIf(::validId)
        val albumObject = obj.optJSONObject("album")
        val albumName = album?.title ?: albumObject?.optString("name").orEmpty().take(500)
        val albumId = album?.id ?: albumObject?.optString("id")?.takeIf(::validId)
        return SpotifyTrack(id,title.take(500),names.joinToString(", ").take(500),
            albumName,names,primaryArtist,albumId)
    }
}
