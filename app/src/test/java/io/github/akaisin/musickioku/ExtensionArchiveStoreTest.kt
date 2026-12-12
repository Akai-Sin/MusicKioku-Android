package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionArchiveStoreTest{
    @get:Rule val temp=TemporaryFolder()
    private fun candidate(id:String="audio.example",script:String="42"):ExtensionPackage.Prepared{
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use{zip->
            for((name,value) in listOf("manifest.json" to """{"id":"$id","name":"Example"}""","main.js" to script)){
                zip.putNextEntry(ZipEntry(name));zip.write(value.toByteArray());zip.closeEntry()
            }
        }
        return ExtensionPackage.prepare(ByteArrayInputStream(out.toByteArray()))
    }
    @Test fun storesExactBytesWithoutExtraction(){
        val root=temp.newFolder()
        val store=ExtensionArchiveStore(root)
        val prepared=candidate()
        val saved=store.install(prepared)
        assertEquals(prepared.sha256,saved.sha256)
        assertArrayEquals(prepared.snapshot(),File(root,saved.fileName).readBytes())
        assertEquals(listOf(saved),ExtensionArchiveStore(root).list())
        assertEquals(listOf(saved.fileName),root.list()!!.toList())
        assertTrue(store.remove(saved.fileName))
        assertTrue(store.list().isEmpty())
    }
    @Test fun rejectsDuplicateIdentityAndDoesNotReplace(){
        val root=temp.newFolder()
        val store=ExtensionArchiveStore(root)
        val first=store.install(candidate())
        assertTrue(runCatching{store.install(candidate("Audio.Example","43"))}.isFailure)
        assertEquals(listOf(first),store.list())
    }
    @Test fun tamperedPackageIsUnavailableAndCanBeRemoved(){
        val root=temp.newFolder()
        val store=ExtensionArchiveStore(root)
        val first=store.install(candidate())
        File(root,first.fileName).writeBytes(candidate(script="99").snapshot())
        val damaged=store.list().single()
        assertNull(damaged.preview)
        assertTrue(store.remove(damaged.fileName))
        assertTrue(runCatching{store.remove("../outside.zip")}.isFailure)
    }
    @Test fun rejectsChangedCandidateAndCapsStorage(){
        val root=temp.newFolder()
        val store=ExtensionArchiveStore(root)
        val original=candidate()
        val forged=ExtensionPackage.Prepared(original.preview,original.sha256,candidate(script="99").snapshot())
        assertTrue(runCatching{store.install(forged)}.isFailure)
        repeat(16){store.install(candidate("audio.test$it"))}
        assertTrue(runCatching{store.install(candidate("audio.extra"))}.isFailure)
        assertEquals(16,store.list().size)
    }
}
