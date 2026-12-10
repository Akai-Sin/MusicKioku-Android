package io.github.akaisin.musickioku

import android.net.Uri
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/** User-initiated, cached-only lyrics lookup; never sends file paths or session data. */
object OnlineLyrics {
    fun fetch(title: String, artist: String, album: String, durationMs: Long): String {
        require(title.isNotBlank() && artist.isNotBlank() && durationMs > 0) {
            "Track title, artist and duration are required."
        }
        val uri = Uri.parse("https://lrclib.net/api/get-cached").buildUpon()
            .appendQueryParameter("track_name", title.take(500))
            .appendQueryParameter("artist_name", artist.take(500))
            .appendQueryParameter("duration", ((durationMs + 500) / 1000).toString())
        if (album.isNotBlank()) uri.appendQueryParameter("album_name", album.take(500))
        val connection = URL(uri.build().toString()).openConnection() as HttpsURLConnection
        try {
            connection.connectTimeout = 8000
            connection.readTimeout = 8000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept", "application/json")
            connection.setRequestProperty("User-Agent", "MusicKioku-Android/0.1 (https://github.com/Akai-Sin/MusicKioku-Android)")
            when (connection.responseCode) {
                200 -> Unit
                404 -> error("No cached synced lyrics found.")
                else -> error("Lyrics service unavailable (HTTP ${connection.responseCode}).")
            }
            val text = connection.inputStream.use { stream ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(8192)
                while (true) {
                    val n = stream.read(buf)
                    if (n == -1) break
                    require(out.size() + n <= 1_048_576) { "Lyrics response too large." }
                    out.write(buf, 0, n)
                }
                out.toByteArray().toString(Charsets.UTF_8)
            }
            val json = JSONObject(text)
            val lrc = if (json.isNull("syncedLyrics")) "" else json.optString("syncedLyrics")
            require(Lyrics.parse(lrc).isNotEmpty()) { "No synced lyrics available." }
            return lrc
        } finally {
            connection.disconnect()
        }
    }
}
