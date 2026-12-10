package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import android.media.MediaMetadataRetriever
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import org.json.JSONArray
import org.json.JSONObject

data class Song(val uri: String, val title: String, val artist: String = "", val liked: Boolean = false, val album: String = "") {
    fun item(): MediaItem = MediaItem.Builder().setMediaId(uri).setUri(uri)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).build()).build()
}
class Library(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    fun load(): List<Song> = runCatching {
        val data = JSONArray(prefs.getString("songs", "[]"))
        (0 until data.length()).map { i -> data.getJSONObject(i).let {
            Song(it.getString("uri"), it.getString("title"), it.optString("artist"), it.optBoolean("liked"), it.optString("album"))
        } }
    }.getOrDefault(emptyList())
    fun save(songs: List<Song>) {
        val data = JSONArray(); songs.forEach { s -> data.put(JSONObject().put("uri",s.uri).put("title",s.title).put("artist",s.artist).put("liked",s.liked).put("album",s.album)) }
        prefs.edit().putString("songs", data.toString()).apply()
    }
    fun loadPlaylists(): List<LocalPlaylist> = runCatching {
        val data = JSONArray(prefs.getString("playlists", "[]"))
        (0 until minOf(data.length(), 200)).mapNotNull { index ->
            val item = data.optJSONObject(index) ?: return@mapNotNull null
            val id = item.optString("id")
            val name = item.optString("name").trim()
            if (id.isBlank() || name.isBlank() || name.length > 80) return@mapNotNull null
            val tracks = item.optJSONArray("tracks") ?: JSONArray()
            LocalPlaylist(id, name, (0 until minOf(tracks.length(), 10000))
                .map { tracks.optString(it) }.filter { it.isNotBlank() }.distinct())
        }.distinctBy { it.id }
    }.getOrDefault(emptyList())

    fun savePlaylists(playlists: List<LocalPlaylist>) {
        val array = JSONArray()
        playlists.forEach { playlist ->
            val tracks = JSONArray()
            playlist.tracks.forEach { tracks.put(it) }
            array.put(JSONObject().put("id", playlist.id).put("name", playlist.name).put("tracks", tracks))
        }
        prefs.edit().putString("playlists", array.toString()).apply()
    }

    fun themeId(): String = prefs.getString("theme", "classic") ?: "classic"
    fun saveTheme(id: String) { prefs.edit().putString("theme", id).apply() }
    fun lyrics(id: String): String = prefs.getString("lrc:$id", "") ?: ""
    fun saveLyrics(id: String, value: String) { prefs.edit().putString("lrc:$id",value).apply() }
    companion object {
        fun readSong(context: Context, uri: Uri): Song {
            val name = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null,null,null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            } ?: uri.lastPathSegment ?: "Audio"
            val r = MediaMetadataRetriever()
            return try {
                r.setDataSource(context, uri)
                Song(uri.toString(), r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE) ?: name,
                    r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST) ?: "", album = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ALBUM) ?: "")
            } catch (_: Exception) { Song(uri.toString(),name) } finally { runCatching { r.release() } }
        }
    }
}
