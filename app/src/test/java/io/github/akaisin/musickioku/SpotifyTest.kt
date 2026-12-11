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
