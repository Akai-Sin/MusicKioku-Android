package io.github.akaisin.musickioku

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URL
import java.util.Locale
import javax.net.ssl.HttpsURLConnection

/** Guest catalog and radio metadata over the existing YouTube Music client. */
class YouTubeCatalog {
    private companion object {
        // Guest configuration comes from the web player, which needs the pinned PC browser profile.
        const val WEB_USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
        const val APP_USER_AGENT = "MusicKioku-Android/0.4 (https://github.com/Akai-Sin/MusicKioku-Android)"
    }

    private data class Config(val version: String, val visitor: String, val expiresAt: Long)
    private var config: Config? = null
    private val origin = "https://music.youtube.com"

    @Synchronized
    fun search(query: String): List<CatalogTrack> {
        val q = query.trim()
        require(q.length in 1..200) { "Search must contain 1–200 characters." }
        val body = JSONObject().put("query", q)
            .put("params", "EgWKAQIIAWoQEAMQBBAJEAoQBRAREBAQFQ%3D%3D")
        return CatalogParser.parse(call("search", body))
    }

    @Synchronized
    internal fun home(params: String? = null, continuation: String? = null): CatalogParser.HomePage {
        require(params == null || continuation == null)
        val body = if (continuation != null) {
            require(CatalogParser.validBrowseParams(continuation))
            JSONObject().put("continuation", continuation)
        } else {
            JSONObject().put("browseId", "FEmusic_home").apply {
                if (params != null) {
                    require(CatalogParser.validBrowseParams(params))
                    put("params", params)
                }
            }
        }
        return CatalogParser.homePage(call("browse", body), continuation = continuation != null)
    }

    @Synchronized
    internal fun playlist(id: String, continuation: String? = null): CatalogParser.PlaylistPage {
        require(CatalogParser.validPlaylistId(id))
        val body = if (continuation != null) {
            require(CatalogParser.validBrowseParams(continuation))
            JSONObject().put("continuation", continuation)
        } else JSONObject().put("browseId", "VL$id")
        return CatalogParser.playlistPage(call("browse", body), continuation = continuation != null)
    }

    @Synchronized
    internal fun artist(artistId: String): CatalogParser.ArtistPool {
        require(CatalogParser.artistBrowseId.matches(artistId))
        return CatalogParser.artistPool(call("browse", JSONObject().put("browseId", artistId)))
    }

    @Synchronized
    internal fun album(albumId: String): List<CatalogTrack> {
        require(CatalogParser.albumBrowseId.matches(albumId))
        return CatalogParser.albumPool(call("browse", JSONObject().put("browseId", albumId)), albumId)
    }

    @Synchronized
    internal fun radio(seedId: String, artistMixId: String? = null): List<CatalogTrack> {
        require(ProviderMixPools.validId(MixProvider.YOUTUBE, seedId))
        fun body() = JSONObject().put("enablePersistentPlaylistPanel", true).put("isAudioOnly", true)
        val first = if (artistMixId == null) {
            body().put("playlistId", "RDAMVM$seedId").put("params", "wAEB8gECeAE%3D")
                .put("tunerSettingValue", "AUTOMIX_SETTING_NORMAL")
        } else {
            require(CatalogParser.artistRadioId.matches(artistMixId))
            body().put("playlistId", artistMixId).put("params", "wAEB")
        }
        var page = CatalogParser.radioPage(call("next", first), continuation = false)
        val items = page.items.toMutableList()
        val seen = HashSet<String>()
        repeat(3) {
            val token = page.continuation ?: return CatalogParser.radioTracks(items, seedId)
            if (CatalogParser.radioTracks(items, seedId).size == 50 || !seen.add(token)) {
                return CatalogParser.radioTracks(items, seedId)
            }
            page = CatalogParser.radioPage(call("next", body().put("continuation", token)), continuation = true)
            if (page.items.isEmpty()) return CatalogParser.radioTracks(items, seedId)
            items += page.items
        }
        return CatalogParser.radioTracks(items, seedId)
    }

    private fun call(method: String, body: JSONObject): JSONObject {
        val cfg = config?.takeIf { it.expiresAt > android.os.SystemClock.elapsedRealtime() } ?: getConfig()
        val locale = Locale.getDefault()
        val client = JSONObject().put("clientName", "WEB_REMIX").put("clientVersion", cfg.version)
            .put("hl", locale.language.ifBlank { "en" }).put("gl", locale.country.ifBlank { "US" })
        if (cfg.visitor.isNotBlank()) client.put("visitorData", cfg.visitor)
        body.put("context", JSONObject().put("client", client).put("request", JSONObject().put("useSsl", true)))
        val c = open("$origin/youtubei/v1/$method?prettyPrint=false")
        try {
            c.requestMethod = "POST"
            c.doOutput = true
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Origin", origin)
            c.setRequestProperty("X-YouTube-Client-Name", "67")
            c.setRequestProperty("X-YouTube-Client-Version", cfg.version)
            if (cfg.visitor.isNotBlank()) c.setRequestProperty("X-Goog-Visitor-Id", cfg.visitor)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            return JSONObject(read(c, 2_097_152))
        } finally { c.disconnect() }
    }

    private fun getConfig(): Config {
        val c = open(origin + "/", WEB_USER_AGENT)
        val html = try { read(c, 4_194_304) } finally { c.disconnect() }
        fun field(name: String): String = Regex("\"$name\"\\s*:\\s*\"([^\"\\\\]{1,512})\"")
            .find(html)?.groupValues?.get(1).orEmpty()
        val version = field("INNERTUBE_CLIENT_VERSION").ifBlank { field("INNERTUBE_CONTEXT_CLIENT_VERSION") }
        require(version.matches(Regex("[0-9.]{5,40}"))) { "YouTube Music metadata configuration unavailable. Try opening the official service." }
        val visitor = field("VISITOR_DATA").takeIf { it.matches(Regex("[A-Za-z0-9_=%+/-]{1,512}")) }.orEmpty()
        return Config(version, visitor, android.os.SystemClock.elapsedRealtime() + 3_600_000L).also { config = it }
    }

    private fun open(url: String, userAgent: String = APP_USER_AGENT): HttpsURLConnection = (URL(url).openConnection() as HttpsURLConnection).apply {
        connectTimeout = 8000
        readTimeout = 10000
        instanceFollowRedirects = false
        setRequestProperty("User-Agent", userAgent)
        setRequestProperty("Accept-Language", Locale.getDefault().toLanguageTag())
    }

    private fun read(c: HttpsURLConnection, limit: Int): String {
        val code = c.responseCode
        if (code !in 200..299) {
            if (code == 403 || code == 429) config = null
            error("YouTube Music metadata unavailable (HTTP $code). Use the official service.")
        }
        return c.inputStream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(8192)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                require(out.size() + n <= limit) { "Metadata response exceeds size limit." }
                out.write(buf, 0, n)
            }
            out.toByteArray().toString(Charsets.UTF_8)
        }
    }
}
