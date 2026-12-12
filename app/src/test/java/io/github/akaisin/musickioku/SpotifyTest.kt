package io.github.akaisin.musickioku

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class SpotifyTest {
    @Test fun rfc7636Vector() {
        assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM",SpotifyPkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    }
    @Test fun verifierAndState() {
        val a=SpotifyPkce.random(); val b=SpotifyPkce.random()
        assertTrue(a.matches(Regex("[A-Za-z0-9_-]{43}")))
        assertNotEquals(a,b)
        assertTrue(SpotifyPkce.stateMatches(a,a))
        assertFalse(SpotifyPkce.stateMatches(a,b))
        assertFalse(SpotifyPkce.stateMatches(a,null))
        assertFalse(SpotifyPkce.stateMatches("",""))
    }
    @Test fun clientValidation() {
        assertTrue(SpotifyPkce.validClientId("0123456789abcdef0123456789abcdef"))
        assertFalse(SpotifyPkce.validClientId("secret"))
    }
    @Test fun searchFixture() {
        val json=JSONObject("""{"tracks":{"items":[{"id":"abcdefghijklmnopqrstuv","name":"Song","artists":[{"name":"Artist"}],"album":{"name":"Album"}},{"id":"bad","name":"Invalid"}]}}""")
        val track=SpotifyParser.search(json).single()
        assertEquals("Song",track.title);assertEquals("Artist",track.artists);assertEquals("Album",track.album)
        assertEquals("https://open.spotify.com/track/abcdefghijklmnopqrstuv",track.url)
    }
    @Test fun savedFixture() {
        val json=JSONObject("""{"items":[{"track":{"id":"abcdefghijklmnopqrstuv","name":"Song"}},{"track":null},{"track":{"id":"abcdefghijklmnopqrstuv","name":"Song"}},{"track":{"id":"1234567890123456789012","name":"Local","is_local":true}}]}""")
        assertEquals(1,SpotifyParser.saved(json).size)
    }
    @Test fun retainsLinkedArtistAndAlbumIds() {
        val root = JSONObject("""{"tracks":{"items":[{"id":"abcdefghijklmnopqrstuv","name":"Song","artists":[{"name":"Artist","id":"1111111111111111111111"},{"name":"Guest","id":"2222222222222222222222"}],"album":{"name":"Record","id":"3333333333333333333333"}}]}}""")
        val song = SpotifyParser.search(root).single()
        assertEquals("1111111111111111111111", song.artistId)
        assertEquals("3333333333333333333333", song.albumId)
        assertEquals(listOf("Artist", "Guest"), song.artistNames)
    }

    @Test fun playlistPagesPreserveDuplicateTracksAndAdvanceByRawSlots(){
        val playlist=SpotifyParser.playlistPage(JSONObject("""{"offset":0,"next":"untrusted","items":[{"id":"1111111111111111111111","name":"My playlist","owner":{"display_name":"Owner"}},{"id":"bad","name":"Invalid"}]}"""),0)
        assertEquals(2,playlist.nextOffset)
        assertEquals("https://open.spotify.com/playlist/1111111111111111111111",playlist.rows.single().url)
        val items=SpotifyParser.playlistItemsPage(JSONObject("""{"offset":2,"next":"untrusted","items":[{"item":{"id":"abcdefghijklmnopqrstuv","name":"Song","type":"track"}},{"item":null},{"track":{"id":"abcdefghijklmnopqrstuv","name":"Song","type":"track"}},{"item":{"id":"2222222222222222222222","name":"Episode","type":"episode"}},{"is_local":true,"item":{"id":"3333333333333333333333","name":"Local","type":"track"}}]}"""),2)
        assertEquals(7,items.nextOffset)
        assertEquals(listOf("abcdefghijklmnopqrstuv","abcdefghijklmnopqrstuv"),items.rows.map{it.id})
        val empty=SpotifyParser.playlistItemsPage(JSONObject("""{"offset":7,"next":null,"items":[]}"""),7)
        assertNull(empty.nextOffset)
        assertTrue(empty.rows.isEmpty())
        val cap=SpotifyParser.playlistPage(JSONObject("""{"offset":499,"next":"more","items":[{"id":"1111111111111111111111","name":"Last"},{"id":"2222222222222222222222","name":"Over cap"}]}"""),499)
        assertNull(cap.nextOffset);assertEquals(1,cap.rows.size)
    }
    @Test(expected=IllegalStateException::class) fun rejectsWrongPlaylistOffset(){
        SpotifyParser.playlistPage(JSONObject("""{"offset":0,"items":[]}"""),50)
    }

    @Test fun savedLibraryPagesUseRawOffsetsAndValidatedAlbumMetadata(){
        val liked=SpotifyParser.savedTracksPage(JSONObject("""{"offset":20,"next":"https://untrusted","items":[{"track":null},{"track":{"id":"abcdefghijklmnopqrstuv","name":"Saved","type":"track"}},{"track":{"id":"2222222222222222222222","name":"Unavailable","is_playable":false}},{"item":{"id":"3333333333333333333333","name":"Other","type":"track"}}]}"""),20)
        assertEquals(24,liked.nextOffset)
        assertEquals(listOf("Saved","Other"),liked.rows.map{it.title})
        val albums=SpotifyParser.savedAlbumsPage(JSONObject("""{"offset":0,"next":null,"items":[{"album":{"id":"1111111111111111111111","name":"Record","artists":[{"name":"Artist"}]}},{"album":null},{"album":{"id":"bad","name":"Invalid"}}]}"""),0)
        assertNull(albums.nextOffset)
        val album=albums.rows.single()
        assertEquals("Artist",album.artist)
        assertEquals("https://open.spotify.com/album/1111111111111111111111",album.url)
        val tracks=SpotifyParser.albumTracksPage(JSONObject("""{"offset":0,"next":null,"items":[{"id":"abcdefghijklmnopqrstuv","name":"First","type":"track"},{"id":"2222222222222222222222","name":"Unavailable","is_playable":false}]}"""),album,0)
        assertEquals("Record",tracks.rows.single().album)
        assertEquals(album.id,tracks.rows.single().albumId)
        assertNull(tracks.nextOffset)
    }
    @Test fun savedLibraryStopsAtCap(){
        val last=SpotifyParser.savedTracksPage(JSONObject("""{"offset":499,"next":"more","items":[{"track":{"id":"abcdefghijklmnopqrstuv","name":"Last"}},{"track":{"id":"2222222222222222222222","name":"Beyond"}}]}"""),499)
        assertNull(last.nextOffset);assertEquals("Last",last.rows.single().title)
    }

    @Test fun parsesAlbumPageAndDropsUnavailableAndDuplicateTracks() {
        val pages = JSONObject("""{"items":[{"id":"bad","name":"Broken"},{"id":"3333333333333333333333","name":"Record"}] }""")
        val album = SpotifyParser.artistAlbums(pages).single()
        val tracks = JSONObject("""{"items":[{"id":"abcdefghijklmnopqrstuv","name":"First","artists":[{"name":"Artist","id":"1111111111111111111111"}]},{"id":"2222222222222222222222","name":"Unavailable","is_playable":false},{"id":"4444444444444444444444","name":"Third"},{"id":"abcdefghijklmnopqrstuv","name":"Duplicate"}]}""")
        val result = SpotifyParser.albumTracks(tracks, album)
        assertEquals(listOf("First", "Third"), result.map { it.title })
        assertTrue(result.all { it.album == "Record" && it.albumId == album.id })
        assertEquals("1111111111111111111111", result.first().artistId)
    }
}
