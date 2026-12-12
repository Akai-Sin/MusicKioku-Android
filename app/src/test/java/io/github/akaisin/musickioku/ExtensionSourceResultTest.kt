package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionSourceResultTest{
    private val hash="a".repeat(64)
    private val url="https://media.example.com/music.flac"
    private fun json(u:String=url,extra:String="",codec:String="flac",lossless:Boolean=true)=
        """{"provider":"Example","url":"$u","codec":"$codec","lossless":$lossless$extra}"""
    private fun parse(s:String)=ExtensionSourceResult.parse(s,"audio.example",hash)
    @Test fun validDirectSourceAndTypedMetadata(){
        val source=checkNotNull(parse(json(extra=""","bit_depth":24,"sample_rate":96000,"duration_ms":180000""")))
        assertEquals("audio/flac",source.mime)
        assertEquals(24,source.bitDepth)
        assertEquals(96000,source.sampleRate)
        assertEquals(180000L,source.durationMs)
        assertEquals(hash,source.archiveSha256)
        assertEquals("audio/opus",parse(json(codec="opus",lossless=false))?.mime)
    }
    @Test fun rejectsUnsafeOrAmbiguousUrls(){
        for(u in listOf("http://media.example.com/a","https://user@media.example.com/a",
            "https://media.example.com/a#x","https://127.0.0.1/a","https://[::1]/a",
            "https://localhost/a","https://host.local/a","https://host.internal/a",
            "https://media.example.com:8080/a","https://www.youtube.com/a",
            "https://x.googlevideo.com/a","https://open.spotify.com/a","file:///tmp/a")){
            assertNull(u,parse(json(u=u)))
        }
    }
    @Test fun rejectsUnsupportedTypesAndClaims(){
        for(s in listOf(json(extra=""","headers":{"Authorization":"secret"}"""),
            json(extra=""","mpd":"manifest""""),json(extra=""","sample_rate":192001"""),
            json(extra=""","bit_depth":"24""""),json(extra=""","expires_in_ms":0"""),
            json(codec="opus",lossless=true),json(codec="aac"),json()+"{}", "[]",
            json(extra=""","duration_ms":1.5"""),"x".repeat(65537))){
            assertNull(s.take(120),parse(s))
        }
        assertNull(ExtensionSourceResult.parse(json(),"audio.example","bad"))
    }
    @Test fun diagnosticTransportIsBoundedAndFailClosed(){
        fun accepted(bytes:ByteArray)=ExtensionSourceResult.diagnosticAccepted(bytes,"audio.example",hash)
        assertTrue(accepted("no-result".toByteArray()))
        assertTrue(accepted(json().toByteArray()))
        assertFalse(accepted(ByteArray(0)))
        assertFalse(accepted(byteArrayOf(0xc3.toByte(),0x28)))
        assertFalse(accepted(ByteArray(65537){65}))
        assertFalse(accepted("\"no-result\"".toByteArray()))
        assertFalse(accepted(json(extra=""","duration_ms":{"nested":1}""").toByteArray()))
        assertFalse(accepted(json(extra=""","duration_ms":[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[[0]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]]""").toByteArray()))
        assertFalse(accepted(json(u="https://127.0.0.1/a").toByteArray()))
        assertFalse(ExtensionSourceResult.diagnosticAccepted("no-result".toByteArray(),"audio.example","bad"))
    }
    @Test fun onlyMatchesExactConfirmedCurrentLibrarySource(){
        data class Item(val url:String,val mime:String)
        val source=checkNotNull(parse(json()))
        val match=Item(url,"audio/x-flac")
        val list=listOf(match,Item("https://media.example.com/other.flac","audio/flac"))
        assertEquals(match,ExtensionSourceResult.matchConfirmed(source,url,list,Item::url,Item::mime))
        assertNull(ExtensionSourceResult.matchConfirmed(source,null,list,Item::url,Item::mime))
        assertNull(ExtensionSourceResult.matchConfirmed(source,list.last().url,list,Item::url,Item::mime))
        assertNull(ExtensionSourceResult.matchConfirmed(source,url,listOf(Item(url,"audio/opus")),Item::url,Item::mime))
        assertNull(ExtensionSourceResult.matchConfirmed(source,url,emptyList<Item>(),Item::url,Item::mime))
    }
}
