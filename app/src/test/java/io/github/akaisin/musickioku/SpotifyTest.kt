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
}
