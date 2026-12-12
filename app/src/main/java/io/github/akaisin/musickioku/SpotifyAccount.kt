package io.github.akaisin.musickioku

import android.content.Context
import android.net.Uri
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.io.ByteArrayOutputStream
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SpotifyStatus(val connected: Boolean = false, val pending: Boolean = false, val message: String = "")
internal class SpotifyRequestException(val statusCode: Int, message: String) : IllegalStateException(message)

class SpotifyAccount(context: Context) {
    private val vault = SpotifyVault(context.applicationContext)
    private val mutableStatus = MutableStateFlow(SpotifyStatus())
    val status = mutableStatus.asStateFlow()

    @Synchronized fun initialize() {
        try {
            val session = session()
            val pending = pending()?.let { validPending(it) } == true
            mutableStatus.value = SpotifyStatus(session != null, pending)
        } catch (_: Exception) {
            mutableStatus.value = SpotifyStatus(message = "Secure session unavailable. Sign out to reset local data.")
        }
    }

    @Synchronized fun begin(clientId: String): Uri {
        require(SpotifyPkce.validClientId(clientId)) { "Enter a valid Spotify Client ID." }
        check(session() == null) { "Sign out before changing accounts." }
        val verifier = SpotifyPkce.random()
        val state = SpotifyPkce.random()
        vault.write("pending", JSONObject().put("client", clientId).put("verifier", verifier)
            .put("state", state).put("created", System.currentTimeMillis()).toString())
        mutableStatus.value = SpotifyStatus(pending = true)
        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", SpotifyPkce.REDIRECT)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", SpotifyPkce.challenge(verifier))
            .appendQueryParameter("state", state)
            .appendQueryParameter("scope", "user-library-read playlist-read-private")
            .build()
    }

    @Synchronized fun callback(uri: Uri) {
        if (uri.scheme != "io.github.akaisin.musickioku.spotify" || uri.host != "callback" ||
            !uri.path.isNullOrEmpty() || uri.port != -1 || uri.userInfo != null || uri.fragment != null) return
        try {
            val p = pending() ?: return
            if (!validPending(p)) {
                vault.clear("pending")
                mutableStatus.value = SpotifyStatus(message = "Login expired. Start again.")
                return
            }
            val states = uri.getQueryParameters("state")
            if (states.size != 1 || !SpotifyPkce.stateMatches(p.getString("state"), states.single())) return
            vault.clear("pending") // Single-use callback; replay cannot exchange again.
            if (uri.getQueryParameter("error") != null) {
                mutableStatus.value = SpotifyStatus(message = "Spotify authorization cancelled or denied.")
                return
            }
            val codes = uri.getQueryParameters("code")
            require(codes.size == 1 && codes.single().length in 1..4096) { "Invalid callback." }
            val client = p.getString("client")
            val result = tokenRequest(mapOf("grant_type" to "authorization_code",
                "client_id" to client, "code" to codes.single(), "redirect_uri" to SpotifyPkce.REDIRECT,
                "code_verifier" to p.getString("verifier")))
            saveSession(client, result, null)
            mutableStatus.value = SpotifyStatus(connected = true)
        } catch (_: Exception) {
            mutableStatus.value = SpotifyStatus(message = "Spotify sign-in failed. Try again; check Client ID and redirect registration.")
        }
    }

    @Synchronized fun logout() {
        vault.clear("session", "pending")
        mutableStatus.value = SpotifyStatus(message = "Signed out locally.")
    }

    @Synchronized fun search(query: String): List<SpotifyTrack> {
        require(query.trim().length in 1..200) { "Search must contain 1–200 characters." }
        val url = Uri.parse("https://api.spotify.com/v1/search").buildUpon()
            .appendQueryParameter("q",query.trim()).appendQueryParameter("type","track").appendQueryParameter("limit","10").build()
        return SpotifyParser.search(api(url.toString()))
    }

    @Synchronized fun liked(): List<SpotifyTrack> =
        SpotifyParser.saved(api("https://api.spotify.com/v1/me/tracks?limit=20"))

    @Synchronized internal fun likedPage(offset:Int):SpotifyParser.Page<SpotifyTrack>{
        require(offset in 0..499)
        return SpotifyParser.savedTracksPage(api("https://api.spotify.com/v1/me/tracks?limit=20&offset=$offset"),offset)
    }

    @Synchronized internal fun savedAlbums(offset:Int):SpotifyParser.Page<SpotifyParser.AlbumRef>{
        require(offset in 0..499)
        return SpotifyParser.savedAlbumsPage(api("https://api.spotify.com/v1/me/albums?limit=20&offset=$offset"),offset)
    }

    @Synchronized internal fun albumPage(album:SpotifyParser.AlbumRef,offset:Int):SpotifyParser.Page<SpotifyTrack>{
        require(SpotifyParser.validId(album.id)&&offset in 0..499)
        return SpotifyParser.albumTracksPage(api("https://api.spotify.com/v1/albums/${album.id}/tracks?limit=20&offset=$offset"),album,offset)
    }

    @Synchronized internal fun playlists(offset:Int):SpotifyParser.Page<SpotifyParser.PlaylistRef>{
        require(offset in 0..499)
        return SpotifyParser.playlistPage(api("https://api.spotify.com/v1/me/playlists?limit=50&offset=$offset"),offset)
    }

    @Synchronized internal fun playlistItems(id:String,offset:Int):SpotifyParser.Page<SpotifyTrack>{
        require(SpotifyParser.validId(id)&&offset in 0..499)
        return SpotifyParser.playlistItemsPage(api("https://api.spotify.com/v1/playlists/$id/items?limit=50&offset=$offset"),offset)
    }

    @Synchronized internal fun latestArtistAlbum(artistId: String, excludedAlbumId: String? = null): SpotifyParser.AlbumRef? {
        require(SpotifyParser.validId(artistId))
        val url = "https://api.spotify.com/v1/artists/$artistId/albums?include_groups=album,single&limit=5"
        return SpotifyParser.artistAlbums(api(url)).firstOrNull { it.id != excludedAlbumId }
    }

    @Synchronized internal fun albumTracks(album: SpotifyParser.AlbumRef): List<SpotifyTrack> {
        require(SpotifyParser.validId(album.id))
        val tracks = LinkedHashMap<String, SpotifyTrack>()
        val pageSize = 50
        var offset = 0
        repeat(4) {
            val url = "https://api.spotify.com/v1/albums/${album.id}/tracks?limit=$pageSize&offset=$offset"
            val response = api(url)
            check(response.optInt("offset", -1) == offset) { "Unexpected Spotify album page offset." }
            SpotifyParser.albumTracks(response, album).forEach { tracks.putIfAbsent(it.id, it) }
            val size = response.getJSONArray("items").length()
            // Reconstruct the next request at Spotify's fixed origin, independent of response URLs.
            if (tracks.size >= 100 || response.isNull("next") || response.optString("next").isBlank() || size == 0) {
                return tracks.values.take(100)
            }
            offset += size.coerceAtMost(pageSize)
        }
        return tracks.values.take(100)
    }

    private fun pending(): JSONObject? = vault.read("pending")?.let { JSONObject(it) }
    private fun session(): JSONObject? = vault.read("session")?.let { JSONObject(it) }
    private fun validPending(p: JSONObject): Boolean =
        System.currentTimeMillis() - p.optLong("created", 0) in 0L..600_000L

    private fun saveSession(client: String, response: JSONObject, previousRefresh: String?) {
        val access = response.getString("access_token")
        val refresh = response.optString("refresh_token").ifBlank { previousRefresh.orEmpty() }
        require(access.isNotBlank() && refresh.isNotBlank() && access.length <= 8192 && refresh.length <= 8192)
        val expires = response.getLong("expires_in").coerceIn(1L, 86400L)
        vault.write("session", JSONObject().put("client",client).put("access",access).put("refresh",refresh)
            .put("expires", System.currentTimeMillis() + expires * 1000L).toString())
    }

    private fun token(force: Boolean = false): String {
        val s = session() ?: error("Connect Spotify first.")
        if (!force && s.getLong("expires") - System.currentTimeMillis() > 60_000L) return s.getString("access")
        val client = s.getString("client")
        val refresh = s.getString("refresh")
        val response = tokenRequest(mapOf("grant_type" to "refresh_token","refresh_token" to refresh,"client_id" to client))
        saveSession(client,response,refresh)
        return response.getString("access_token")
    }

    private fun tokenRequest(params: Map<String,String>): JSONObject {
        val c = connection("https://accounts.spotify.com/api/token")
        try {
            c.requestMethod = "POST"; c.doOutput = true
            c.setRequestProperty("Content-Type","application/x-www-form-urlencoded")
            val body = params.entries.joinToString("&") { (k,v) -> URLEncoder.encode(k,"UTF-8") + "=" + URLEncoder.encode(v,"UTF-8") }
            c.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            return read(c)
        } finally { c.disconnect() }
    }

    private fun api(url: String): JSONObject {
        repeat(2) { attempt ->
            val access = token(attempt == 1)
            val c = connection(url)
            try {
                c.setRequestProperty("Authorization", "Bearer $access")
                if (c.responseCode == 401 && attempt == 0) return@repeat
                return read(c)
            } finally { c.disconnect() }
        }
        error("Spotify authorization expired.")
    }

    private fun connection(url: String): HttpsURLConnection = (URL(url).openConnection() as HttpsURLConnection).apply {
        connectTimeout = 8000; readTimeout = 10000; instanceFollowRedirects = false
        setRequestProperty("Accept","application/json")
    }

    private fun read(c: HttpsURLConnection): JSONObject {
        val code = c.responseCode
        if (code !in 200..299) throw SpotifyRequestException(code, when(code) {
            401 -> "Spotify authorization expired. Reconnect if needed."
            403 -> "Spotify access denied. Check app tier, account eligibility and permissions."
            429 -> "Spotify rate limit reached. Try later."
            else -> "Spotify request failed (HTTP $code)."
        })
        val bytes = c.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf); if(n < 0) break
                require(out.size() + n <= 2_097_152) { "Spotify response too large." }
                out.write(buf,0,n)
            }
            out.toByteArray()
        }
        return JSONObject(bytes.toString(Charsets.UTF_8))
    }
}
