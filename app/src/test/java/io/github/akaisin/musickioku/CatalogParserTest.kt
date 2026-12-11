package io.github.akaisin.musickioku

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class CatalogParserTest {
    private fun col(vararg runs: JSONObject) = JSONObject().put("musicResponsiveListItemFlexColumnRenderer",
        JSONObject().put("text",JSONObject().put("runs",JSONArray(runs.toList()))))
    private fun run(text: String, page: String? = null): JSONObject = JSONObject().put("text",text).apply {
        if(page!=null) put("navigationEndpoint",JSONObject().put("browseEndpoint",JSONObject()
            .put("browseEndpointContextSupportedConfigs",JSONObject().put("browseEndpointContextMusicConfig",JSONObject().put("pageType",page)))))
    }
    private fun row(id: String, title: String = "Song"): JSONObject = JSONObject().put("musicResponsiveListItemRenderer",
        JSONObject().put("playlistItemData",JSONObject().put("videoId",id)).put("flexColumns",JSONArray(listOf(
            col(run(title)),col(run("Artist","MUSIC_PAGE_TYPE_ARTIST"),run(" • "),run("Album","MUSIC_PAGE_TYPE_ALBUM"),run("3:00"))))))
    private fun root(vararg rows: JSONObject): JSONObject {
        val shelf=JSONObject().put("musicShelfRenderer",JSONObject().put("contents",JSONArray(rows.toList())))
        val sections=JSONObject().put("sectionListRenderer",JSONObject().put("contents",JSONArray(listOf(shelf))))
        val tab=JSONObject().put("tabRenderer",JSONObject().put("content",sections))
        return JSONObject().put("contents",JSONObject().put("tabbedSearchResultsRenderer",JSONObject().put("tabs",JSONArray(listOf(tab)))))
    }
    @Test fun parsesSong() {
        val result=CatalogParser.parse(root(row("abcdefghijk"))).single()
        assertEquals("Song",result.title); assertEquals("Artist",result.artist); assertEquals("Album",result.album)
        assertEquals("https://music.youtube.com/watch?v=abcdefghijk",result.officialUrl)
    }
    @Test fun ignoresInvalidDuplicateAndEmptyRows() {
        val result=CatalogParser.parse(root(row("abcdefghijk"),row("abcdefghijk"),row("https://evil"),row("12345678901",""),JSONObject()))
        assertEquals(listOf("abcdefghijk"),result.map{it.id})
    }
    @Test fun emptyShelf() { assertTrue(CatalogParser.parse(root()).isEmpty()) }
    @Test(expected=IllegalStateException::class) fun rejectsUnexpectedResponse() { CatalogParser.parse(JSONObject()) }

    @Test fun preservesValidatedArtistAndAlbumIds() {
        val artist = "UClYV6hHlupm_S_ObS1W-DYw"
        val album = "MPREb_91LK9pVGLhy"
        fun linked(name: String, kind: String, id: String): JSONObject = run(name, kind).apply {
            getJSONObject("navigationEndpoint").getJSONObject("browseEndpoint").put("browseId", id)
        }
        val valid = row("abcdefghijk").getJSONObject("musicResponsiveListItemRenderer")
        val columns = valid.getJSONArray("flexColumns")
        columns.put(1, col(linked("Artist", "MUSIC_PAGE_TYPE_ARTIST", artist)))
        columns.put(col(linked("Album", "MUSIC_PAGE_TYPE_ALBUM", album)))
        val result = CatalogParser.parse(root(JSONObject().put("musicResponsiveListItemRenderer", valid))).single()
        assertEquals(artist, result.artistId)
        assertEquals(album, result.albumId)
        columns.put(1, col(linked("Artist", "MUSIC_PAGE_TYPE_ARTIST", "http://untrusted")))
        assertNull(CatalogParser.parse(root(JSONObject().put("musicResponsiveListItemRenderer", valid))).single().artistId)
    }

    private fun sectionList(vararg sections: JSONObject) = JSONObject().put("sectionListRenderer",
        JSONObject().put("contents", JSONArray(sections.toList())))

    private fun browseTabs(content: JSONObject) = JSONArray(listOf(JSONObject()
        .put("tabRenderer", JSONObject().put("content", content))))

    @Test fun guestArtistReadsTopShelfAndStation() {
        val station = JSONObject().put("watchEndpoint", JSONObject().put("playlistId", "RDEMexample"))
        val header = JSONObject().put("startRadioButton", JSONObject().put("buttonRenderer",
            JSONObject().put("navigationEndpoint", station)))
        val shelf = JSONObject().put("musicShelfRenderer", JSONObject().put("contents",
            JSONArray(listOf(row("abcdefghijk"), row("abcdefghijk"), row("12345678901")))))
        val tabs = browseTabs(sectionList(JSONObject(), shelf))
        val root = JSONObject().put("header", JSONObject().put("musicImmersiveHeaderRenderer", header))
            .put("contents", JSONObject().put("singleColumnBrowseResultsRenderer", JSONObject().put("tabs", tabs)))
        val result = CatalogParser.artistPool(root)
        assertEquals("RDEMexample", result.radioId)
        assertEquals(listOf("abcdefghijk", "12345678901"), result.tracks.map { it.id })
    }

    @Test fun guestAlbumPreservesShelfOrderAndFillsMissingHeaderMetadata() {
        val artist = "UClYV6hHlupm_S_ObS1W-DYw"
        val artistRun = JSONObject().put("text", "Header artist").put("navigationEndpoint",
            JSONObject().put("browseEndpoint", JSONObject().put("browseId", artist)))
        val header = JSONObject().put("title", JSONObject().put("runs", JSONArray(listOf(run("Record")))))
            .put("straplineTextOne", JSONObject().put("runs", JSONArray(listOf(artistRun))))
        val first = row("abcdefghijk").apply {
            getJSONObject("musicResponsiveListItemRenderer").put("flexColumns", JSONArray(listOf(col(run("First")))))
        }
        val shelf = JSONObject().put("musicShelfRenderer", JSONObject().put("contents",
            JSONArray(listOf(first, row("12345678901")))))
        val page = JSONObject().put("tabs", browseTabs(sectionList(JSONObject().put("musicResponsiveHeaderRenderer", header))))
            .put("secondaryContents", sectionList(shelf))
        val root = JSONObject().put("contents", JSONObject().put("twoColumnBrowseResultsRenderer", page))
        val result = CatalogParser.albumPool(root, "MPREb_album")
        assertEquals(listOf("abcdefghijk", "12345678901"), result.map { it.id })
        assertEquals("Record", result[0].album)
        assertEquals("MPREb_album", result[0].albumId)
        assertEquals(listOf("Header artist"), result[0].artistNames)
        assertEquals(artist, result[0].artistId)
        assertEquals("Artist", result[1].artist)
    }

    @Test fun guestHomeKeepsSongAndPlaylistShelvesAndValidatesNavigation() {
        fun runsText(value: String) = JSONObject().put("runs", JSONArray(listOf(run(value))))
        fun shelf(title: String, vararg rows: JSONObject) = JSONObject().put("musicCarouselShelfRenderer", JSONObject()
            .put("header", JSONObject().put("musicCarouselShelfBasicHeaderRenderer", JSONObject().put("title", runsText(title))))
            .put("contents", JSONArray(rows.toList())))
        fun card(id: String): JSONObject {
            val nav = run("Playlist", "MUSIC_PAGE_TYPE_PLAYLIST").getJSONObject("navigationEndpoint")
            nav.getJSONObject("browseEndpoint").put("browseId", id)
            return JSONObject().put("musicTwoRowItemRenderer", JSONObject().put("title", runsText("Playlist"))
                .put("navigationEndpoint", nav))
        }
        fun chip(name: String, params: String) = JSONObject().put("chipCloudChipRenderer", JSONObject()
            .put("text", runsText(name)).put("navigationEndpoint", JSONObject().put("browseEndpoint", JSONObject().put("params", params))))
        val sections = sectionList(shelf("Quick picks", row("abcdefghijk")),
            shelf("Playlists", card("VLRDCLAKexample"), card("https://untrusted")))
        sections.getJSONObject("sectionListRenderer")
            .put("continuations", JSONArray(listOf(JSONObject().put("nextContinuationData", JSONObject().put("continuation", "cursor_123")))))
            .put("header", JSONObject().put("chipCloudRenderer", JSONObject()
                .put("chips", JSONArray(listOf(chip("Discover", "ggNCexample"), chip("Podcasts", "ggNCSgQIDBAD"))))))
        val root = JSONObject().put("contents", JSONObject().put("singleColumnBrowseResultsRenderer",
            JSONObject().put("tabs", browseTabs(sections))))
        val page = CatalogParser.homePage(root, continuation = false)
        assertEquals("cursor_123", page.continuation)
        assertEquals(listOf("Discover"), page.chips.map { it.title })
        assertEquals(listOf("Quick picks", "Playlists"), page.shelves.map { it.title })
        assertEquals("abcdefghijk", page.shelves[0].tracks.single().id)
        assertEquals("https://music.youtube.com/playlist?list=RDCLAKexample", page.shelves[1].cards.single().url)

        val next = JSONObject().put("continuationContents", JSONObject().put("sectionListContinuation", JSONObject()
            .put("contents", JSONArray(listOf(shelf("More tracks", row("12345678901")))))))
        val second = CatalogParser.homePage(next, continuation = true)
        assertTrue(second.chips.isEmpty())
        assertNull(second.continuation)
        assertEquals("12345678901", second.shelves.single().tracks.single().id)
    }

    @Test fun guestPlaylistPreservesRepeatedEntriesAndContinuationShapes(){
        val title=JSONObject().put("runs",JSONArray(listOf(run("Public playlist"))))
        val header=JSONObject().put("musicResponsiveHeaderRenderer",JSONObject().put("title",title))
        val cursor=JSONObject().put("continuationItemRenderer",JSONObject().put("continuationEndpoint",
            JSONObject().put("continuationCommand",JSONObject().put("token","cursor_123"))))
        val shelf=JSONObject().put("musicPlaylistShelfRenderer",JSONObject().put("contents",
            JSONArray(listOf(row("abcdefghijk"),row("abcdefghijk"),row("invalid"),cursor))))
        val page=JSONObject().put("tabs",browseTabs(sectionList(header))).put("secondaryContents",sectionList(shelf))
        val first=CatalogParser.playlistPage(JSONObject().put("contents",JSONObject()
            .put("twoColumnBrowseResultsRenderer",page)),false)
        assertEquals("Public playlist",first.title)
        assertEquals(listOf("abcdefghijk","abcdefghijk"),first.tracks.map{it.id})
        assertEquals("cursor_123",first.continuation)
        val more=JSONObject().put("onResponseReceivedActions",JSONArray(listOf(JSONObject()
            .put("appendContinuationItemsAction",JSONObject().put("continuationItems",JSONArray(listOf(row("12345678901"))))))))
        val appended=CatalogParser.playlistPage(more,true)
        assertNull(appended.title);assertNull(appended.continuation)
        assertEquals("12345678901",appended.tracks.single().id)
        val legacy=JSONObject().put("continuationContents",JSONObject().put("musicPlaylistShelfContinuation",
            JSONObject().put("contents",JSONArray(listOf(row("12345678902"))))
                .put("continuations",JSONArray(listOf(JSONObject().put("nextContinuationData",
                    JSONObject().put("continuation","https://untrusted")))))))
        assertNull(CatalogParser.playlistPage(legacy,true).continuation)
        assertEquals("12345678902",CatalogParser.playlistPage(legacy,true).tracks.single().id)
        assertTrue(CatalogParser.validGuestPlaylist("PLexample"))
        assertTrue(CatalogParser.validGuestPlaylist("RDCLAKexample"))
        assertFalse(CatalogParser.validGuestPlaylist("LM"))
        assertFalse(CatalogParser.validGuestPlaylist("https://untrusted"))
        assertFalse(CatalogParser.validGuestPlaylist("FEmusic_liked_videos"))
    }

    @Test(expected=IllegalStateException::class)
    fun guestPlaylistRejectsUnknownResponse(){CatalogParser.playlistPage(JSONObject(),false)}

    private fun radioRow(id: String, video: Boolean = false, wrap: Boolean = false): JSONObject {
        val track = JSONObject().put("videoId", id)
            .put("title", JSONObject().put("runs", JSONArray(listOf(run("Title $id")))))
            .put("longBylineText", JSONObject().put("runs", JSONArray(listOf(
                run("First", "MUSIC_PAGE_TYPE_ARTIST"), run(" · "),
                run("Second", "MUSIC_PAGE_TYPE_USER_CHANNEL"), run("Record", "MUSIC_PAGE_TYPE_ALBUM")
            ))))
        if (video) track.put("navigationEndpoint", JSONObject().put("watchEndpoint", JSONObject()
            .put("watchEndpointMusicSupportedConfigs", JSONObject().put("watchEndpointMusicConfig", JSONObject()
                .put("musicVideoType", "MUSIC_VIDEO_TYPE_OMV")))))
        val direct = JSONObject().put("playlistPanelVideoRenderer", track)
        return if (wrap) JSONObject().put("playlistPanelVideoWrapperRenderer", JSONObject().put("primaryRenderer", direct)) else direct
    }

    @Test fun guestRadioReadsBothPageShapesAndPrefersSongs() {
        val seed = "abcdefghijk"
        val video = "12345678901"
        val song = "12345678902"
        val panel = JSONObject().put("contents", JSONArray(listOf(radioRow(seed), radioRow(video, video = true))))
            .put("continuations", JSONArray(listOf(JSONObject().put("nextRadioContinuationData", JSONObject().put("continuation", "page-two")))))
        val queue = JSONObject().put("musicQueueRenderer", JSONObject().put("content", JSONObject().put("playlistPanelRenderer", panel)))
        val tabs = JSONArray(listOf(JSONObject().put("tabRenderer", JSONObject().put("content", queue))))
        val watchNext = JSONObject().put("watchNextTabbedResultsRenderer", JSONObject().put("tabs", tabs))
        val first = JSONObject().put("contents", JSONObject().put("singleColumnMusicWatchNextResultsRenderer", JSONObject().put("tabbedRenderer", watchNext)))
        val next = JSONObject().put("continuationContents", JSONObject().put("playlistPanelContinuation", JSONObject().put("contents",
            JSONArray(listOf(radioRow(song, wrap = true), radioRow(song), radioRow("invalid-id"))))))

        val page = CatalogParser.radioPage(first, continuation = false)
        assertEquals("page-two", page.continuation)
        assertEquals(listOf(video), CatalogParser.radioTracks(page.items, seed).map { it.id })
        val final = CatalogParser.radioPage(next, continuation = true)
        assertNull(final.continuation)
        val selected = CatalogParser.radioTracks(page.items + final.items, seed).single()
        assertEquals(song, selected.id)
        assertEquals(listOf("First", "Second"), selected.artistNames)
        assertEquals("Record", selected.album)
    }
}
