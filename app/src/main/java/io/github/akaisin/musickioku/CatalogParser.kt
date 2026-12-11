package io.github.akaisin.musickioku

import org.json.JSONArray
import org.json.JSONObject

data class CatalogTrack(val id: String, val title: String, val artist: String, val album: String, val artistNames:List<String> = emptyList()) {
    val officialUrl: String get() = "https://music.youtube.com/watch?v=$id"
}

/** First-page song metadata only. Inspired by the GPL-3.0 desktop ytm.rs parser. */
object CatalogParser {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private fun objects(a: JSONArray?): List<JSONObject> =
        if (a == null) emptyList() else (0 until minOf(a.length(), 500)).mapNotNull { a.optJSONObject(it) }
    private fun runs(column: JSONObject?): List<JSONObject> = objects(column
        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs"))
    private fun endpoint(run: JSONObject): JSONObject? = run.optJSONObject("navigationEndpoint")
    private fun pageType(run: JSONObject): String = endpoint(run)?.optJSONObject("browseEndpoint")
        ?.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")
        ?.optString("pageType").orEmpty()

    fun parse(root: JSONObject): List<CatalogTrack> {
        val tabs = root.optJSONObject("contents")?.optJSONObject("tabbedSearchResultsRenderer")?.optJSONArray("tabs")
        val sections = tabs?.optJSONObject(0)?.optJSONObject("tabRenderer")?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
            ?: error("Unexpected YouTube Music search response.")
        return objects(sections).flatMap { section ->
            objects(section.optJSONObject("musicShelfRenderer")?.optJSONArray("contents"))
        }.mapNotNull { row -> parseRow(row.optJSONObject("musicResponsiveListItemRenderer") ?: return@mapNotNull null) }
            .distinctBy { it.id }.take(50)
    }

    private fun parseRow(row: JSONObject): CatalogTrack? {
        val columns = row.optJSONArray("flexColumns") ?: return null
        val titleRuns = runs(columns.optJSONObject(0))
        val id = row.optJSONObject("playlistItemData")?.optString("videoId").orEmpty().ifBlank {
            titleRuns.firstNotNullOfOrNull { endpoint(it)?.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf(videoId::matches) }.orEmpty()
        }
        if (!videoId.matches(id)) return null
        val title = titleRuns.joinToString("") { it.optString("text") }.trim().take(500)
        if (title.isBlank()) return null
        val metadata = runs(columns.optJSONObject(1))
        val artists = metadata.filter { pageType(it) in setOf("MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL") }
            .map { it.optString("text").trim() }.filter { it.isNotBlank() }.distinct()
        // Without a structured artist endpoint, show no invented artist.
        val album = metadata.firstOrNull { pageType(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty()
        return CatalogTrack(id, title, artists.joinToString(", ").take(500), album.take(500), artists.map{it.take(500)})
    }
}
