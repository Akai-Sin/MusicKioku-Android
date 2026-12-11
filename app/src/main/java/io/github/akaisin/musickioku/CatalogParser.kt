package io.github.akaisin.musickioku

import org.json.JSONArray
import org.json.JSONObject

data class CatalogTrack(val id: String, val title: String, val artist: String, val album: String, val artistNames:List<String> = emptyList()) {
    val officialUrl: String get() = "https://music.youtube.com/watch?v=$id"
}

/** Song metadata from search shelves and guest radio panels, adapted from desktop ytm.rs. */
object CatalogParser {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    private val artistPages = setOf("MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL")
    private val videoTypes = setOf("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC", "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC")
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

    internal data class RadioRow(val track: CatalogTrack, val video: Boolean)
    internal data class RadioPage(val items: List<RadioRow>, val continuation: String?)

    internal fun radioPage(root: JSONObject, continuation: Boolean): RadioPage {
        val panel = if (continuation) {
            root.optJSONObject("continuationContents")?.optJSONObject("playlistPanelContinuation")
        } else {
            root.optJSONObject("contents")?.optJSONObject("singleColumnMusicWatchNextResultsRenderer")
                ?.optJSONObject("tabbedRenderer")?.optJSONObject("watchNextTabbedResultsRenderer")
                ?.optJSONArray("tabs")?.optJSONObject(0)?.optJSONObject("tabRenderer")?.optJSONObject("content")
                ?.optJSONObject("musicQueueRenderer")?.optJSONObject("content")?.optJSONObject("playlistPanelRenderer")
        }
        val rows = panel?.optJSONArray("contents") ?: error("Unexpected YouTube Music radio response.")
        val tracks = objects(rows).mapNotNull { row ->
            val wrapper = row.optJSONObject("playlistPanelVideoWrapperRenderer")?.optJSONObject("primaryRenderer")
            val item = (wrapper ?: row).optJSONObject("playlistPanelVideoRenderer") ?: return@mapNotNull null
            val id = item.optString("videoId").takeIf(videoId::matches) ?: return@mapNotNull null
            val title = objects(item.optJSONObject("title")?.optJSONArray("runs"))
                .joinToString("") { it.optString("text") }.trim().take(500)
            if (title.isBlank()) return@mapNotNull null
            val byline = objects(item.optJSONObject("longBylineText")?.optJSONArray("runs"))
            val names = artists(byline).ifEmpty { listOfNotNull(byline.firstOrNull()?.optString("text")
                ?.trim()?.take(500)?.takeIf(String::isNotBlank)) }
            val album = byline.firstOrNull { pageType(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty().take(500)
            val type = item.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")
                ?.optJSONObject("watchEndpointMusicSupportedConfigs")?.optJSONObject("watchEndpointMusicConfig")
                ?.optString("musicVideoType")
            RadioRow(CatalogTrack(id, title, names.joinToString(", ").take(500), album, names), type in videoTypes)
        }
        val token = panel.optJSONArray("continuations")?.optJSONObject(0)?.optJSONObject("nextRadioContinuationData")
            ?.optString("continuation")?.takeIf { it.isNotBlank() && it.length <= 4096 }
        return RadioPage(tracks, token)
    }

    internal fun radioTracks(rows: List<RadioRow>, seedId: String): List<CatalogTrack> {
        val candidates = rows.asSequence().filter { it.track.id != seedId }
        val hasSongs = candidates.any { !it.video }
        return candidates.filter { !hasSongs || !it.video }.map { it.track }.distinctBy { it.id }.take(50).toList()
    }

    private fun artists(metadata: List<JSONObject>): List<String> = metadata.filter { pageType(it) in artistPages }
        .map { it.optString("text").trim().take(500) }.filter(String::isNotBlank).distinct()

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
        val artists = artists(metadata)
        // Without a structured artist endpoint, show no invented artist.
        val album = metadata.firstOrNull { pageType(it) == "MUSIC_PAGE_TYPE_ALBUM" }?.optString("text").orEmpty()
        return CatalogTrack(id, title, artists.joinToString(", ").take(500), album.take(500), artists)
    }
}
