package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

class ExtensionPrivateStorageTest{
    @get:Rule val temp=TemporaryFolder()
    private val ns=ExtensionPrivateStorage.Namespace.of("audio.example","a".repeat(64))
    @Test fun storesJsonAndDistinguishesMissingFromNull(){
        val root=temp.newFolder()
        val store=ExtensionPrivateStorage(root)
        assertNull(store.get(ns,"missing"))
        store.set(ns,"null","null")
        store.set(ns,"object","""{"ok":true,"items":[1,2]}""")
        assertEquals("null",ExtensionPrivateStorage(root).get(ns,"null"))
        assertEquals("""{"ok":true,"items":[1,2]}""",store.get(ns,"object"))
        assertEquals(listOf("null","object"),store.keys(ns))
        store.remove(ns,"null")
        assertNull(store.get(ns,"null"))
        assertTrue(store.clear(ns))
        assertTrue(store.keys(ns).isEmpty())
    }
    @Test fun isolatesIdentityAndExactDigest(){
        val store=ExtensionPrivateStorage(temp.newFolder())
        val other=ExtensionPrivateStorage.Namespace.of("other","a".repeat(64))
        val update=ExtensionPrivateStorage.Namespace.of(ns.id,"b".repeat(64))
        store.set(ns,"key","1")
        store.set(other,"key","2")
        assertNull(store.get(update,"key"))
        assertEquals("1",store.get(ns,"key"))
        assertEquals("2",store.get(other,"key"))
        store.clear(other)
        assertEquals("1",store.get(ns,"key"))
        assertTrue(runCatching{ExtensionPrivateStorage.Namespace.of("../bad",ns.digest)}.isFailure)
    }
    @Test fun failedWritePreservesExistingValues(){
        val store=ExtensionPrivateStorage(temp.newFolder())
        store.set(ns,"old","123")
        assertTrue(runCatching{store.set(ns,"old","\""+"x".repeat(8192)+"\"")}.isFailure)
        assertEquals("123",store.get(ns,"old"))
        val value="\""+"x".repeat(8000)+"\""
        repeat(8){i->store.set(ns,"large$i",value)}
        assertTrue(runCatching{store.set(ns,"overflow",value)}.isFailure)
        assertEquals("123",store.get(ns,"old"))
        assertEquals(9,store.keys(ns).size)
    }
    @Test fun stagedCommitRejectsChangedOrClearedSnapshot(){
        val store=ExtensionPrivateStorage(temp.newFolder())
        store.set(ns,"key","1")
        val base=store.snapshot(ns)
        assertTrue(store.commit(ns,base,"""{"key":"2"}"""))
        assertEquals("2",store.get(ns,"key"))
        assertFalse(store.commit(ns,base,"""{"key":"3"}"""))
        val next=store.snapshot(ns)
        store.clear(ns)
        store.set(ns,"key","2")
        assertFalse(store.commit(ns,next,"""{"key":"4"}"""))
        assertEquals("2",store.get(ns,"key"))
    }
    @Test fun malformedStagedStateNeverOverwrites(){
        val store=ExtensionPrivateStorage(temp.newFolder())
        store.set(ns,"key","1")
        val base=store.snapshot(ns)
        assertTrue(runCatching{store.commit(ns,base,"""{"key":{}}""")}.isFailure)
        assertEquals("1",store.get(ns,"key"))
        val other=ExtensionPrivateStorage.Namespace.of("other",ns.digest)
        assertFalse(store.commit(other,base,"{}"))
    }
    @Test fun rejectsDepthAndCorruptFiles(){
        val root=temp.newFolder()
        val store=ExtensionPrivateStorage(root)
        assertTrue(runCatching{store.set(ns,"bad","[".repeat(17)+"0"+"]".repeat(17))}.isFailure)
        assertTrue(runCatching{store.set(ns,"bad","{}{}")}.isFailure)
        store.set(ns,"ok","true")
        File(root,ns.fileName).writeBytes(ByteArray(65537){65})
        assertTrue(runCatching{store.get(ns,"ok")}.isFailure)
        assertTrue(runCatching{store.set(ns,"ok","false")}.isFailure)
        assertTrue(store.clear(ns))
        assertNull(store.get(ns,"ok"))
    }
}
