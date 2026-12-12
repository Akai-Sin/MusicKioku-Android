package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class ExtensionPackageTest{
    private fun archive(vararg entries:Pair<String,String>):ByteArrayInputStream{
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use{zip->
            for((name,value) in entries){
                zip.putNextEntry(ZipEntry(name));zip.write(value.toByteArray());zip.closeEntry()
            }
        }
        return ByteArrayInputStream(out.toByteArray())
    }
    private val manifest="""{"id":"audio.example","name":"Example","provides":["audio.resolve"],"actions":[{"name":"audio-resolve"}],"settings":[{"key":"quality","type":"select","label":"Quality"}]}"""
    @Test fun readsDesktopManifestAndDefaultMain(){
        val result=ExtensionPackage.inspect(archive("manifest.json" to manifest,"main.js" to "throw new Error('not executed');"))
        assertEquals("audio.example",result.id)
        assertEquals("main.js",result.main)
        assertEquals(listOf("audio.resolve","audio-resolve"),result.hooks)
        assertEquals(1,result.settingsCount)
        assertFalse(result.legacyHooks)
    }
    @Test fun supportsSingleWrapperAndLegacyManifest(){
        val result=ExtensionPackage.inspect(archive("package/manifest.json" to """{"id":"example","name":"Example","main":"src/start.js"}""","package/src/start.js" to "42"))
        assertEquals("src/start.js",result.main)
        assertTrue(result.legacyHooks)
    }
    @Test fun rejectsTraversalAmbiguityAndMissingScript(){
        for(bad in listOf("../main.js","/main.js","a/../main.js","a\\main.js","a//main.js","a:main.js")){
            assertTrue(bad,runCatching{ExtensionPackage.inspect(archive("manifest.json" to manifest,"main.js" to "42",bad to "x"))}.isFailure)
        }
        assertTrue(runCatching{ExtensionPackage.inspect(archive("manifest.json" to manifest,"MAIN.JS" to "1","main.js" to "2"))}.isFailure)
        assertTrue(runCatching{ExtensionPackage.inspect(archive("manifest.json" to manifest,"other/manifest.json" to manifest,"main.js" to "42"))}.isFailure)
        assertTrue(runCatching{ExtensionPackage.inspect(archive("manifest.json" to manifest))}.isFailure)
        assertTrue(runCatching{ExtensionPackage.inspect(archive("manifest.json" to """{"id":"..","name":"Bad"}""","main.js" to "42"))}.isFailure)
        assertTrue(runCatching{ExtensionPackage.inspect(archive("manifest.json" to """{"id":"test","name":"Bad","main":"../main.js"}""","main.js" to "42"))}.isFailure)
    }
    @Test fun rejectsExpandedEntryAndManifestOverLimits(){
        assertTrue(runCatching{ExtensionPackage.inspect(archive("manifest.json" to manifest,"main.js" to "x".repeat(4*1024*1024+1)))}.isFailure)
        assertTrue(runCatching{ExtensionPackage.inspect(archive("manifest.json" to "x".repeat(128*1024+1),"main.js" to "42"))}.isFailure)
    }
}
