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
}
