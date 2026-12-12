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

class ExtensionExecutionRequestTest{
    @get:Rule val temp=TemporaryFolder()
    private fun candidate(script:String="42",hooks:String="""["audio.source"]"""):ExtensionPackage.Prepared{
        val out=ByteArrayOutputStream()
        ZipOutputStream(out).use{zip->
            val manifest="""{"id":"audio.example","name":"Example","main":"src/main.js","provides":$hooks}"""
            for((name,value) in listOf("package/manifest.json" to manifest,"package/src/main.js" to script,"package/other.js" to "999")){
                zip.putNextEntry(ZipEntry(name));zip.write(value.toByteArray());zip.closeEntry()
            }
        }
        return ExtensionPackage.prepare(ByteArrayInputStream(out.toByteArray()))
    }

    @Test fun exactMainScriptAndImmutableSnapshot(){
        val store=ExtensionArchiveStore(temp.newFolder())
        val entry=store.install(candidate("throw new Error('never run')"))
        val request=ExtensionExecutionRequest.prepare(store,entry){true}
        assertEquals("audio.example",request.extensionId)
        assertEquals(entry.sha256,request.archiveSha256)
        assertEquals("audio.source",request.hook)
        assertEquals("throw new Error('never run')",request.scriptSnapshot().toString(Charsets.UTF_8))
        request.scriptSnapshot().fill(0)
        assertEquals(request.scriptSha256,ExtensionPackage.digest(request.scriptSnapshot()))
        assertTrue(request.stillApproved(store,entry){true})
        assertNotEquals(request.session,ExtensionExecutionRequest.prepare(store,entry){true}.session)
    }

    @Test fun deniedRevokedOrMissingCapability(){
        val store=ExtensionArchiveStore(temp.newFolder())
        val entry=store.install(candidate())
        assertTrue(runCatching{ExtensionExecutionRequest.prepare(store,entry){false}}.isFailure)
        val request=ExtensionExecutionRequest.prepare(store,entry){true}
        assertFalse(request.stillApproved(store,entry){false})
        var checks=0
        assertTrue(runCatching{ExtensionExecutionRequest.prepare(store,entry){++checks==1}}.isFailure)
        store.remove(entry.fileName)
        val legacy=store.install(candidate(hooks="[]"))
        assertTrue(runCatching{ExtensionExecutionRequest.prepare(store,legacy){true}}.isFailure)
    }

    @Test fun tamperingOrRemovalInvalidatesPreparedRequest(){
        val root=temp.newFolder()
        val store=ExtensionArchiveStore(root)
        val entry=store.install(candidate())
        val request=ExtensionExecutionRequest.prepare(store,entry){true}
        File(root,entry.fileName).writeBytes(candidate("99").snapshot())
        assertFalse(request.stillApproved(store,entry){true})
        assertTrue(runCatching{ExtensionExecutionRequest.prepare(store,entry){true}}.isFailure)
        store.remove(entry.fileName)
        assertFalse(request.stillApproved(store,entry){true})
    }

    @Test fun rejectsOversizedEntryBeforeTransport(){
        val store=ExtensionArchiveStore(temp.newFolder())
        val entry=store.install(candidate("x".repeat(ExtensionExecutionRequest.MAX_IPC_SCRIPT+1)))
        assertTrue(runCatching{ExtensionExecutionRequest.prepare(store,entry){true}}.isFailure)
    }
}
