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
    private val playlistId = Regex("[A-Za-z0-9_-]{2,150}")
    private val browseParams = Regex("[A-Za-z0-9_=%+/-]{1,4096}")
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

    internal data class HomeChip(val title: String, val params: String?, val selected: Boolean)
    internal data class HomeCard(val title: String, val subtitle: String, val url: String,
        val track: CatalogTrack? = null, val guestPlaylistId: String? = null)
    internal data class HomeShelf(val title: String, val tracks: List<CatalogTrack>, val cards: List<HomeCard>)
    internal data class HomePage(val chips: List<HomeChip>, val shelves: List<HomeShelf>, val continuation: String?)

    internal fun validBrowseParams(value: String): Boolean = browseParams.matches(value)

    internal fun homePage(root: JSONObject, continuation: Boolean): HomePage {
        val section = if (continuation) {
            root.optJSONObject("continuationContents")?.optJSONObject("sectionListContinuation")
        } else {
            root.optJSONObject("contents")?.optJSONObject("singleColumnBrowseResultsRenderer")
                ?.optJSONArray("tabs")?.optJSONObject(0)?.optJSONObject("tabRenderer")?.optJSONObject("content")
                ?.optJSONObject("sectionListRenderer")
        } ?: error("Unexpected YouTube Music home response.")
        val chips = objects(section.optJSONObject("header")?.optJSONObject("chipCloudRenderer")?.optJSONArray("chips"))
            .take(24).mapNotNull { row ->
                val chip = row.optJSONObject("chipCloudChipRenderer") ?: return@mapNotNull null
                val title = text(chip.optJSONObject("text")).takeIf(String::isNotBlank) ?: return@mapNotNull null
                val selected = chip.optBoolean("isSelected")
                val params = endpoint(chip)?.optJSONObject("browseEndpoint")?.optString("params").orEmpty()
                if (title.equals("Podcasts", true) ||
                    (params.startsWith("ggNC") && "SgQIDBAD" in params.removePrefix("ggNC").chunked(8))) return@mapNotNull null
                val command = if (selected) chip.optJSONObject("onDeselectedCommand") else endpoint(chip)
                val requested = command?.optJSONObject("browseEndpoint")?.optString("params")?.takeIf(::validBrowseParams)
                if (!selected && requested == null) return@mapNotNull null
                HomeChip(title, requested, selected)
            }
        val shelves = objects(section.optJSONArray("contents")).asSequence().mapNotNull { row ->
            val shelf = row.optJSONObject("musicCarouselShelfRenderer") ?: return@mapNotNull null
            val header = shelf.optJSONObject("header")?.optJSONObject("musicCarouselShelfBasicHeaderRenderer")
            val title = text(header?.optJSONObject("title")).takeIf(String::isNotBlank) ?: return@mapNotNull null
            val items = objects(shelf.optJSONArray("contents")).take(80)
            val tracks = items.mapNotNull { item ->
                val track = item.optJSONObject("musicResponsiveListItemRenderer") ?: return@mapNotNull null
                val trackType = runs(track.optJSONArray("flexColumns")?.optJSONObject(0)).firstNotNullOfOrNull { videoType(endpoint(it)) }
                if (trackType in videoTypes || videoType(endpoint(track)) in videoTypes) null else parseRow(track)
            }.distinctBy(CatalogTrack::id).take(40)
            val cards = if (tracks.isNotEmpty()) emptyList() else items.mapNotNull {
                it.optJSONObject("musicTwoRowItemRenderer")?.let(::homeCard)
            }.distinctBy(HomeCard::url).take(40)
            if (tracks.isEmpty() && cards.isEmpty()) null else HomeShelf(title, tracks, cards)
        }.take(16).toList()
        val token = section.optJSONArray("continuations")?.optJSONObject(0)?.optJSONObject("nextContinuationData")
            ?.optString("continuation")?.takeIf(::validBrowseParams)
        return HomePage(chips, shelves, token)
    }

    private fun homeCard(card: JSONObject): HomeCard? {
        val title = text(card.optJSONObject("title")).takeIf(String::isNotBlank) ?: return null
        val subtitle = card.optJSONObject("subtitle")
        val nav = endpoint(card) ?: return null
        val video = nav.optJSONObject("watchEndpoint")?.optString("videoId")?.takeIf(videoId::matches)
        if (video != null) {
            if (videoType(nav) in videoTypes) return null
            val byline = objects(subtitle?.optJSONArray("runs"))
            val names = artists(byline)
            val track = CatalogTrack(video, title, names.joinToString(", ").take(500), "", names, primaryArtistId(byline))
            return HomeCard(title, text(subtitle), track.officialUrl, track)
        }
        val playlist = nav.optJSONObject("watchPlaylistEndpoint")?.optString("playlistId")?.takeIf(playlistId::matches)
        val id = browseId(card)
        val url = when {
            playlist != null -> "https://music.youtube.com/playlist?list=$playlist"
            pageType(card) == "MUSIC_PAGE_TYPE_PLAYLIST" && playlistId.matches(id.removePrefix("VL")) ->
                "https://music.youtube.com/playlist?list=${id.removePrefix("VL")}"
            pageType(card) == "MUSIC_PAGE_TYPE_ALBUM" && albumBrowseId.matches(id) -> "https://music.youtube.com/browse/$id"
            pageType(card) in artistPages && artistBrowseId.matches(id) -> "https://music.youtube.com/browse/$id"
            else -> return null
        }
        val publicList=(playlist ?: id.removePrefix("VL").takeIf {
            pageType(card)=="MUSIC_PAGE_TYPE_PLAYLIST"
        })?.takeIf(::validGuestPlaylist)
        return HomeCard(title, text(subtitle), url, guestPlaylistId=publicList)
    }

    // Only public playlist identifiers from guest metadata. Account lists
    // such as LM and private library browse endpoints are not guest inputs.
    internal fun validGuestPlaylist(id:String):Boolean =
        id.length in 3..150 && playlistId.matches(id) &&
            listOf("PL","RD","OLAK5uy_","UU").any{ id.startsWith(it) && id.length>it.length }

    internal data class PlaylistPage(val title:String?,val tracks:List<CatalogTrack>,val continuation:String?)

    internal fun playlistPage(root:JSONObject,continuation:Boolean):PlaylistPage {
        var title:String?=null
        var shelf:JSONObject?=null
        val rows=if(!continuation){
            val page=root.optJSONObject("contents")?.optJSONObject("twoColumnBrowseResultsRenderer")
                ?:error("Unexpected YouTube Music playlist response.")
            val headers=page.optJSONArray("tabs")?.optJSONObject(0)?.optJSONObject("tabRenderer")
                ?.optJSONObject("content")?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
            val header=objects(headers).firstNotNullOfOrNull{entry->
                entry.optJSONObject("musicResponsiveHeaderRenderer") ?:
                    entry.optJSONObject("musicEditablePlaylistDetailHeaderRenderer")?.optJSONObject("header")
                        ?.optJSONObject("musicResponsiveHeaderRenderer")
            }?:error("Missing YouTube Music playlist header.")
            title=text(header.optJSONObject("title")).takeIf(String::isNotBlank)
                ?:error("Missing playlist title.")
            val sections=page.optJSONObject("secondaryContents")?.optJSONObject("sectionListRenderer")?.optJSONArray("contents")
            shelf=objects(sections).firstNotNullOfOrNull{
                it.optJSONObject("musicPlaylistShelfRenderer")?:it.optJSONObject("musicShelfRenderer")
            }?:error("Missing YouTube Music playlist shelf.")
            shelf?.optJSONArray("contents")
        }else{
            val appended=objects(root.optJSONArray("onResponseReceivedActions")).firstNotNullOfOrNull{
                it.optJSONObject("appendContinuationItemsAction")?.optJSONArray("continuationItems")
            }
            if(appended!=null)appended else{
                val cont=root.optJSONObject("continuationContents")
                shelf=cont?.optJSONObject("musicPlaylistShelfContinuation")?:cont?.optJSONObject("musicShelfContinuation")
                shelf?.optJSONArray("contents")
            }
        }?:error("Unexpected YouTube Music playlist rows.")
        val items=objects(rows)
        // Preserve repeated playlist entries and source order. These are
        // metadata rows, not a recommendation pool or a deduplicated queue.
        val tracks=items.mapNotNull{
            it.optJSONObject("musicResponsiveListItemRenderer")?.let(::parseRow)
        }.take(500)
        val token=items.firstNotNullOfOrNull{
            it.optJSONObject("continuationItemRenderer")?.optJSONObject("continuationEndpoint")
                ?.optJSONObject("continuationCommand")?.optString("token")?.takeIf(::validBrowseParams)
        }?:shelf?.optJSONArray("continuations")?.optJSONObject(0)?.optJSONObject("nextContinuationData")
            ?.optString("continuation")?.takeIf(::validBrowseParams)
        return PlaylistPage(title,tracks,token)
    }

    private fun videoType(nav: JSONObject?): String? = nav?.optJSONObject("watchEndpoint")
        ?.optJSONObject("watchEndpointMusicSupportedConfigs")?.optJSONObject("watchEndpointMusicConfig")
        ?.optString("musicVideoType")?.takeIf(String::isNotBlank)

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
            val type = videoType(endpoint(item))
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
