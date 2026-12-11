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
