package io.github.akaisin.musickioku

import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class YouTubeAccountLibraryTest {
    private val api=YouTubeAccountLibrary
    @Test fun usesOnlyFixedReadEndpoints(){
        assertEquals("https://youtube.googleapis.com/youtube/v3/playlists?part=snippet&maxResults=50&mine=true",
            api.requestUrl(YouTubeAccountLibrary.Kind.PLAYLISTS))
        assertTrue(api.requestUrl(YouTubeAccountLibrary.Kind.LIKED).endsWith("myRating=like"))
        assertTrue(api.requestUrl(YouTubeAccountLibrary.Kind.ITEMS,"PLexample","a+b=").endsWith("playlistId=PLexample&pageToken=a%2Bb%3D"))
        assertTrue(runCatching{api.requestUrl(YouTubeAccountLibrary.Kind.ITEMS,"https://evil")}.isFailure)
        assertTrue(runCatching{api.requestUrl(YouTubeAccountLibrary.Kind.PLAYLISTS,page="x&mine=false")}.isFailure)
        assertTrue(runCatching{api.requestUrl(YouTubeAccountLibrary.Kind.LIKED,"PLexample")}.isFailure)
    }
    @Test fun parsesAccountPlaylistsAndValidatedCursor(){
        val page=api.playlistsPage(JSONObject("""{"nextPageToken":"cursor_1","items":[{"id":"PLexample","snippet":{"title":"My list","channelTitle":"Owner"}},{"id":"bad/url","snippet":{"title":"Invalid"}}]}"""))
        assertEquals("cursor_1",page.next)
        assertEquals("My list",page.rows.single().title)
        assertEquals("https://www.youtube.com/playlist?list=PLexample",page.rows.single().url)
    }
    @Test fun likesAndPlaylistItemsAreVideosNotInventedMusicTracks(){
        val liked=api.videosPage(JSONObject("""{"items":[{"id":"abcdefghijk","snippet":{"title":"Liked","channelTitle":"Channel"}},{"id":"12345678901","snippet":{"title":"Deleted video"}}]}"""),false)
        assertEquals("Channel",liked.rows.single().channel)
        assertNull(liked.next)
        val playlist=api.videosPage(JSONObject("""{"nextPageToken":"x&bad","items":[{"id":"entry1","snippet":{"title":"Song","videoOwnerChannelTitle":"Creator","resourceId":{"videoId":"abcdefghijk"}}},{"id":"entry2","snippet":{"title":"Song","resourceId":{"videoId":"abcdefghijk"}}}]}"""),true)
        assertEquals(listOf("abcdefghijk","abcdefghijk"),playlist.rows.map{it.id})
        assertEquals("Creator",playlist.rows.first().channel)
        assertNull(playlist.next)
    }
    @Test fun rejectsOversizedPage(){
        val root=JSONObject().put("items",JSONArray((1..51).map{JSONObject()}))
        assertTrue(runCatching{api.playlistsPage(root)}.isFailure)
    }
}
