package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionHttpPermissionTest{
    private fun entry(hash:String="a".repeat(64)):ExtensionArchiveStore.Entry{
        val preview=ExtensionPackage.Preview("audio.example","Example","","","","main.js",
            listOf("audio.source"),0,2,false)
        return ExtensionArchiveStore.Entry("audio.example.$hash.zip","audio.example",hash,preview)
    }
    private fun base(e:ExtensionArchiveStore.Entry)=checkNotNull(
        ExtensionCapabilityPolicy.key(e,ExtensionCapabilityPolicy.AUDIO_SOURCE))
    private fun key(e:ExtensionArchiveStore.Entry,host:String)=checkNotNull(ExtensionHttpPolicy.consentKey(e,host))

    @Test fun grantsRequireAudioApprovalAndExactDigestAndHostname(){
        val e=entry()
        val host="api.example.com"
        val records=mutableMapOf<String,Any>(key(e,host) to true)
        assertFalse(ExtensionHttpPolicy.approved(e,host,records))
        assertFalse(ExtensionHttpPolicy.canGrant(e,host,records))
        records[base(e)]=true
        assertTrue(ExtensionHttpPolicy.approved(e,"API.EXAMPLE.COM",records))
        assertFalse(ExtensionHttpPolicy.approved(e,"sub.api.example.com",records))
        assertFalse(ExtensionHttpPolicy.approved(e,"example.com",records))
        assertFalse(ExtensionHttpPolicy.approved(entry("b".repeat(64)),host,records))
        assertFalse(ExtensionHttpPolicy.approved(e.copy(preview=null),host,records))
        assertFalse(ExtensionHttpPolicy.canGrant(e,"*.example.com",records))
        assertEquals(listOf(host),ExtensionHttpPolicy.approvedHosts(e,records))
    }
    @Test fun boundedGrantsAndMalformedRecordsFailClosed(){
        val e=entry()
        val records=mutableMapOf<String,Any>(base(e) to true)
        for(i in 1..8){
            val host="api$i.example.com"
            assertTrue(ExtensionHttpPolicy.canGrant(e,host,records))
            records[key(e,host)]=true
        }
        assertFalse(ExtensionHttpPolicy.canGrant(e,"api9.example.com",records))
        assertTrue(ExtensionHttpPolicy.canGrant(e,"api1.example.com",records))
        assertEquals(8,ExtensionHttpPolicy.approvedHosts(e,records).size)
        records[key(e,"api9.example.com")]=true
        assertTrue(ExtensionHttpPolicy.approvedHosts(e,records).isEmpty())
        assertFalse(ExtensionHttpPolicy.approved(e,"api1.example.com",records))
        records.remove(key(e,"api9.example.com"))
        records[key(e,"api1.example.com")]="true"
        assertFalse(ExtensionHttpPolicy.approved(e,"api1.example.com",records))
    }
    @Test fun hostRevocationAndReapprovalCannotReviveOriginalLease(){
        val e=entry()
        val host="api.example.com"
        val records=mutableMapOf<String,Any>(base(e) to true,key(e,host) to true)
        val epochs=ExtensionConsentEpoch()
        val approved={ExtensionHttpPolicy.approved(e,host,records)}
        val original=checkNotNull(epochs.lease(e.id){true})
        assertEquals(true,epochs.ifCurrent(original,approved){true})
        epochs.invalidate(e.id){records.remove(key(e,host))}
        assertFalse(approved())
        assertNull(epochs.ifCurrent(original,approved){true})
        epochs.invalidate(e.id){records[key(e,host)]=true}
        assertNull(epochs.ifCurrent(original,approved){true})
        val fresh=checkNotNull(epochs.lease(e.id){true})
        assertEquals(true,epochs.ifCurrent(fresh,approved){true})
        records.remove(base(e))
        assertNull(epochs.ifCurrent(fresh,approved){true})
    }
}
