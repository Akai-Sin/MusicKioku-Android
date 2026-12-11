package io.github.akaisin.musickioku

import org.json.JSONArray
import org.json.JSONObject

data class CatalogTrack(val id: String, val title: String, val artist: String, val album: String,
    val artistNames: List<String> = emptyList(), val artistId: String? = null, val albumId: String? = null) {
    val officialUrl: String get() = "https://music.youtube.com/watch?v=$id"
}

/** Song metadata from search shelves and guest radio panels, adapted from desktop ytm.rs. */
object CatalogParser {
    private val videoId = Regex("[A-Za-z0-9_-]{11}")
    internal val artistBrowseId = Regex("UC[A-Za-z0-9_-]{22}")
    internal val albumBrowseId = Regex("MPREb[A-Za-z0-9_-]{1,100}")
    internal val artistRadioId = Regex("RD[A-Za-z0-9_-]{1,140}")
    private val artistPages = setOf("MUSIC_PAGE_TYPE_ARTIST", "MUSIC_PAGE_TYPE_USER_CHANNEL")
    private val videoTypes = setOf("MUSIC_VIDEO_TYPE_OMV", "MUSIC_VIDEO_TYPE_UGC", "MUSIC_VIDEO_TYPE_OFFICIAL_SOURCE_MUSIC")
    private fun objects(a: JSONArray?): List<JSONObject> =
        if (a == null) emptyList() else (0 until minOf(a.length(), 500)).mapNotNull { a.optJSONObject(it) }
    private fun runs(column: JSONObject?): List<JSONObject> = objects(column
        ?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")?.optJSONArray("runs"))
    private fun endpoint(run: JSONObject): JSONObject? = run.optJSONObject("navigationEndpoint")
    private fun browseId(run: JSONObject): String = endpoint(run)?.optJSONObject("browseEndpoint")?.optString("browseId").orEmpty()
    private fun text(value: JSONObject?): String = objects(value?.optJSONArray("runs"))
        .joinToString("") { it.optString("text") }.trim().take(500)
    private fun pageType(run: JSONObject): String = endpoint(run)?.optJSONObject("browseEndpoint")
        ?.optJSONObject("browseEndpointContextSupportedConfigs")?.optJSONObject("browseEndpointContextMusicConfig")
        ?.optString("pageType").orEmpty()

    fun parse(root: JSONObject): List<CatalogTrack> {
        val tabs = root.optJSONObject("contents")?.optJSONObject("tabbedSearchResultsRenderer")?.optJSONArray("tabs")
        val sections = tabs?.optJSONObject(0)?.optJSONObject("tabRenderer")?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
            ?: error("Unexpected YouTube Music search response.")
        return objects(sections).asSequence().flatMap { shelfTracks(it.optJSONObject("musicShelfRenderer")).asSequence() }
            .distinctBy { it.id }.take(50).toList()
    }

    private fun shelfTracks(shelf: JSONObject?): List<CatalogTrack> = objects(shelf?.optJSONArray("contents"))
        .mapNotNull { it.optJSONObject("musicResponsiveListItemRenderer")?.let(::parseRow) }

    internal data class ArtistPool(val tracks: List<CatalogTrack>, val radioId: String?)

    internal fun artistPool(root: JSONObject): ArtistPool {
        val header = root.optJSONObject("header")
        val artist = header?.optJSONObject("musicImmersiveHeaderRenderer") ?: header?.optJSONObject("musicVisualHeaderRenderer")
            ?: error("Unexpected YouTube Music artist response.")
        val sections = root.optJSONObject("contents")?.optJSONObject("singleColumnBrowseResultsRenderer")
            ?.optJSONArray("tabs")?.optJSONObject(0)?.optJSONObject("tabRenderer")?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
        val tracks = objects(sections).firstNotNullOfOrNull {
            shelfTracks(it.optJSONObject("musicShelfRenderer")).takeIf(List<CatalogTrack>::isNotEmpty)
        }.orEmpty().distinctBy { it.id }.take(50)
        val radio = artist.optJSONObject("startRadioButton")?.optJSONObject("buttonRenderer")?.let(::endpoint)
            ?.optJSONObject("watchEndpoint")?.optString("playlistId")?.takeIf(artistRadioId::matches)
        return ArtistPool(tracks, radio)
    }

    internal fun albumPool(root: JSONObject, albumId: String): List<CatalogTrack> {
        val page = root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")
            ?: error("Unexpected YouTube Music album response.")
        val contents = page.optJSONArray("tabs")?.optJSONObject(0)?.optJSONObject("tabRenderer")?.optJSONObject("content")
            ?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")?.optJSONObject(0)
        val header = contents?.optJSONObject("musicResponsiveHeaderRenderer")
            ?: contents?.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")?.optJSONObject("header")
                ?.optJSONObject("musicResponsiveHeaderRenderer")
            ?: error("Missing YouTube Music album header.")
        val title = text(header.optJSONObject("title"))
        val byline = objects(header.optJSONObject("straplineTextOne")?.optJSONArray("runs"))
        val names = byline.filter { browseId(it).isNotEmpty() }.map { it.optString("text").trim().take(500) }
            .filter(String::isNotBlank).distinct()
        val primaryArtist = byline.firstNotNullOfOrNull { browseId(it).takeIf(artistBrowseId::matches) }
        val sections = page.optJSONObject("secondaryContents")?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
        return objects(sections).asSequence().flatMap { shelfTracks(it.optJSONObject("musicShelfRenderer")).asSequence() }
            .distinctBy { it.id }.take(100).map { track ->
                val fromHeader = track.artistNames.isEmpty()
                track.copy(
                    artist = if (fromHeader) names.joinToString(", ").take(500) else track.artist,
                    artistNames = if (fromHeader) names else track.artistNames,
                    artistId = if (fromHeader) primaryArtist else track.artistId,
                    album = track.album.ifBlank { title },
                    albumId = track.albumId ?: albumId,
                )
            }.toList()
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
            val album = byline.firstOrNull { pageType(it) == "MUSIC_PAGE_TYPE_ALBUM" }
            val type = item.optJSONObject("navigationEndpoint")?.optJSONObject("watchEndpoint")
                ?.optJSONObject("watchEndpointMusicSupportedConfigs")?.optJSONObject("watchEndpointMusicConfig")
                ?.optString("musicVideoType")
            RadioRow(CatalogTrack(id, title, names.joinToString(", ").take(500), album?.optString("text").orEmpty().take(500),
                names, primaryArtistId(byline), album?.let(::browseId)?.takeIf(albumBrowseId::matches)), type in videoTypes)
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

    private fun primaryArtistId(metadata: List<JSONObject>): String? = metadata.firstOrNull {
        pageType(it) in artistPages && it.optString("text").isNotBlank()
    }?.let(::browseId)?.takeIf(artistBrowseId::matches)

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
        val album = (1 until columns.length().coerceAtMost(10)).asSequence().flatMap { runs(columns.optJSONObject(it)) }
            .firstOrNull { pageType(it) == "MUSIC_PAGE_TYPE_ALBUM" }
        return CatalogTrack(id, title, artists.joinToString(", ").take(500), album?.optString("text").orEmpty().take(500), artists,
            primaryArtistId(metadata), album?.let(::browseId)?.takeIf(albumBrowseId::matches))
    }
}
