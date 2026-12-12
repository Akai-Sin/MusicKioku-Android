package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionCapabilityPolicyTest{
    private val sha="a".repeat(64)
    private fun entry(hooks:List<String> = listOf("audio.source"),hash:String=sha,
        valid:Boolean=true):ExtensionArchiveStore.Entry{
        val preview=ExtensionPackage.Preview("audio.example","Example","","","","main.js",hooks,0,2,hooks.isEmpty())
        return ExtensionArchiveStore.Entry("audio.example.$hash.zip","audio.example",hash,if(valid)preview else null)
    }
    @Test fun denyByDefaultAndAllowOnlyExplicitSupportedHook(){
        val e=entry()
        assertFalse(ExtensionCapabilityPolicy.approved(e,"audio.source"){false})
        assertTrue(ExtensionCapabilityPolicy.approved(e,"audio.source"){true})
        assertNull(ExtensionCapabilityPolicy.key(e,"network"))
        assertNull(ExtensionCapabilityPolicy.key(entry(emptyList()),"audio.source"))
        assertNull(ExtensionCapabilityPolicy.key(entry(listOf("lyrics.source")),"audio.source"))
        assertNotNull(ExtensionCapabilityPolicy.key(entry(listOf("audio-source")),"audio.source"))
    }
    @Test fun approvalBindsExactHashAndIdentity(){
        val e=entry()
        val key=ExtensionCapabilityPolicy.key(e,"audio.source")
        assertNotNull(key)
        assertTrue(ExtensionCapabilityPolicy.approved(e,"audio.source"){it==key})
        assertFalse(ExtensionCapabilityPolicy.approved(entry(hash="b".repeat(64)),"audio.source"){it==key})
        assertNull(ExtensionCapabilityPolicy.key(e.copy(id="other"),"audio.source"))
        assertNull(ExtensionCapabilityPolicy.key(e.copy(fileName="other.zip"),"audio.source"))
    }
    @Test fun corruptedOrInvalidDigestNeverGrants(){
        assertFalse(ExtensionCapabilityPolicy.approved(entry(valid=false),"audio.source"){true})
        assertNull(ExtensionCapabilityPolicy.key(entry(hash="bad"),"audio.source"))
    }
}
