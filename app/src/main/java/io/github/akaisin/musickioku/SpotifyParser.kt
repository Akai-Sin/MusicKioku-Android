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
    internal data class AlbumRef(val id: String, val title: String,val artist:String=""){
        val url:String get()="https://open.spotify.com/album/$id"
    }
    internal data class PlaylistRef(val id:String,val title:String,val owner:String){
        val url:String get()="https://open.spotify.com/playlist/$id"
    }
    internal data class Page<T>(val rows:List<T>,val nextOffset:Int?)
    // Count raw slots, not parsed tracks: null, local or unavailable entries
    // still occupy a position. Never follow an arbitrary response URL.
    private fun <T> page(root:JSONObject,offset:Int,parse:(JSONObject)->T?):Page<T>{
        require(offset in 0..499)
        check(root.optInt("offset",-1)==offset){"Unexpected Spotify page offset."}
        val items=root.getJSONArray("items")
        check(items.length()<=50){"Unexpected Spotify page size."}
        val end=offset+items.length()
        val next=end.takeIf{items.length()>0&&it<500&&!root.isNull("next")&&root.optString("next").isNotBlank()}
        val rows=(0 until minOf(items.length(),500-offset)).mapNotNull{items.optJSONObject(it)?.let(parse)}
        return Page(rows,next)
    }
    internal fun playlistPage(root:JSONObject,offset:Int):Page<PlaylistRef> =
        page(root,offset){item->
            val id=item.optString("id")
            val title=item.optString("name").trim().take(500)
            if(validId(id)&&title.isNotBlank())PlaylistRef(id,title,
                item.optJSONObject("owner")?.optString("display_name").orEmpty().take(500))else null
        }
    internal fun playlistItemsPage(root:JSONObject,offset:Int):Page<SpotifyTrack> =
        page(root,offset){entry->
            val item=entry.optJSONObject("item")?:entry.optJSONObject("track")
            if(entry.optBoolean("is_local")||item==null||item.optString("type")!="track"||
                (item.has("is_playable")&&!item.optBoolean("is_playable",true)))null
            else track(item)
        }
    internal fun savedTracksPage(root:JSONObject,offset:Int):Page<SpotifyTrack> =
        page(root,offset){entry->
            val item=entry.optJSONObject("track")?:entry.optJSONObject("item")
            if(item==null||entry.optBoolean("is_local")||
                (item.has("type")&&item.optString("type")!="track")||
                (item.has("is_playable")&&!item.optBoolean("is_playable",true)))null
            else track(item)
        }

    internal fun savedAlbumsPage(root:JSONObject,offset:Int):Page<AlbumRef> =
        page(root,offset){entry->
            val album=entry.optJSONObject("album")?:return@page null
            val id=album.optString("id")
            val title=album.optString("name").trim().take(500)
            if(!validId(id)||title.isBlank())null else AlbumRef(id,title,
                objects(album.optJSONArray("artists")).map{it.optString("name").trim()}
                    .filter{it.isNotBlank()}.joinToString(", ").take(500))
        }

    internal fun albumTracksPage(root:JSONObject,album:AlbumRef,offset:Int):Page<SpotifyTrack> =
        page(root,offset){item->
            if((item.has("type")&&item.optString("type")!="track")||
                (item.has("is_playable")&&!item.optBoolean("is_playable",true)))null
            else track(item,album)
        }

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
