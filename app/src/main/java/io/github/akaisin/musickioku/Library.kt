package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import android.media.MediaMetadataRetriever
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

data class Song(val uri: String, val title: String, val artist: String = "", val liked: Boolean = false,
    val album: String = "", val mimeType: String? = null) {
    fun item(): MediaItem = MediaItem.Builder().setMediaId(uri).setUri(uri)
        .apply { DirectAudioSource.mime(uri,mimeType)?.let { setMimeType(it) } }
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setArtist(artist).setAlbumTitle(album).build()).build()
}

/** Source format is an explicit declaration, not an inference from a URL suffix.
 * Legacy entries keep automatic Media3 detection; the native worker still
 * verifies range support and actual FLAC metadata before output starts.
 */
internal object DirectAudioSource {
    const val FLAC = "audio/flac"

    enum class Format(val mime: String, val label: String, val nativeId: Int) {
        FLAC(DirectAudioSource.FLAC, "Direct FLAC", 0),
        DASH(MimeTypes.APPLICATION_MPD, "DASH FLAC", 1),
        HLS(MimeTypes.APPLICATION_M3U8, "HLS AAC", 2),
        OPUS(MimeTypes.AUDIO_OPUS, "Opus (WebM or Ogg)", 3);

        companion object {
            fun fromMime(mime: String?): Format? = when (mime) {
                "audio/x-flac" -> FLAC
                else -> entries.firstOrNull { it.mime == mime }
            }
        }
    }
    fun validHttps(value: String): Boolean {
        val parsed = runCatching { URI(value) }.getOrNull() ?: return false
        return parsed.scheme == "https" && !parsed.host.isNullOrBlank() &&
            parsed.userInfo == null && parsed.fragment == null &&
            (parsed.port == -1 || parsed.port in 1..65535)
    }

    fun mime(uri: String, declared: String?): String? {
        if (!validHttps(uri)) return null
        return Format.fromMime(declared)?.mime
    }
}
class Library(context: Context) {
    private val prefs = context.getSharedPreferences("library", Context.MODE_PRIVATE)
    fun load(): List<Song> = runCatching {
        val data = JSONArray(prefs.getString("songs", "[]"))
        (0 until data.length()).map { i -> data.getJSONObject(i).let {
            val uri = it.getString("uri")
            Song(uri, it.getString("title"), it.optString("artist"), it.optBoolean("liked"), it.optString("album"),
                DirectAudioSource.mime(uri, it.optString("mimeType")))
        } }
    }.getOrDefault(emptyList())
    fun save(songs: List<Song>) {
        val data = JSONArray()
        songs.forEach { s ->
            val entry = JSONObject().put("uri",s.uri).put("title",s.title)
                .put("artist",s.artist).put("liked",s.liked).put("album",s.album)
            DirectAudioSource.mime(s.uri,s.mimeType)?.let { entry.put("mimeType",it) }
            data.put(entry)
        }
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

    internal fun providerSource(key:ProviderSourceKey):String? =
        prefs.getString("provider-source:${key.value}",null)
    internal fun setProviderSource(key:ProviderSourceKey,uri:String?){
        val edit=prefs.edit()
        if(uri==null)edit.remove("provider-source:${key.value}")
        else edit.putString("provider-source:${key.value}",uri)
        edit.apply()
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
