package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ProviderSourceResolverTest {
    private data class Entry(val uri:String,val mime:String?)
    @Test fun providerIdentityIsNotAPlaybackUrl(){
        assertEquals("yt:abcdefghijk",ProviderSourceKey.of("YouTube","abcdefghijk")?.value)
        assertEquals("sp:abcdefghijklmnopqrstuv",ProviderSourceKey.of("Spotify","abcdefghijklmnopqrstuv")?.value)
        assertNull(ProviderSourceKey.of("YouTube","https://example.org"))
        assertNull(ProviderSourceKey.of("Spotify","abcdefghijk"))
        assertNull(ProviderSourceKey.of("Local","abcdefghijk"))
    }
    @Test fun admitsOnlyLocalOrDeclaredHttpsAudio(){
        assertTrue(ProviderSourceResolver.eligible("content://media/external/audio/media/42",null))
        assertTrue(ProviderSourceResolver.eligible("https://example.org/audio","audio/flac"))
        assertTrue(ProviderSourceResolver.eligible("https://example.org/manifest","application/x-mpegURL"))
        assertFalse(ProviderSourceResolver.eligible("https://example.org/audio",null))
        for(uri in listOf("http://example.org/a","https://user:pass@example.org/a",
            "https://example.org/a#frag","https://music.youtube.com/watch?v=abcdefghijk",
            "https://open.spotify.com/track/abcdefghijklmnopqrstuv","https://x.googlevideo.com/a",
            "https://youtube.com./a","file:///storage/audio.flac","content:/no-authority")){
            assertFalse(uri,ProviderSourceResolver.eligible(uri,"audio/flac"))
        }
    }
    @Test fun exactBindingAndCurrentEligibilityAreRequired(){
        val local=Entry("content://media/audio/42",null)
        val direct=Entry("https://example.org/file","audio/opus")
        val list=listOf(local,direct)
        fun resolve(bound:String?,entries:List<Entry>)=ProviderSourceResolver.resolve(bound,entries,Entry::uri,Entry::mime)
        assertNull(resolve(null,list))
        assertNull(resolve("content://media/audio/43",list))
        assertEquals(local,resolve(local.uri,list))
        assertEquals(direct,resolve(direct.uri,list))
        assertNull(resolve(direct.uri,listOf(direct.copy(mime=null))))
        assertNull(resolve(local.uri,listOf(direct)))
    }
}
