package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionConsentEpochTest{
    @Test fun revokeAndReapproveNeverRevivesOldLease(){
        val epochs=ExtensionConsentEpoch()
        var approved=true
        val lease=checkNotNull(epochs.lease("a"){approved})
        assertEquals(7,epochs.ifCurrent(lease,{approved}){7})
        epochs.invalidate("a"){approved=false}
        assertNull(epochs.ifCurrent(lease,{approved}){7})
        assertNull(epochs.lease("a"){approved})
        epochs.invalidate("a"){approved=true}
        assertNull(epochs.ifCurrent(lease,{approved}){7})
        val next=checkNotNull(epochs.lease("a"){approved})
        assertEquals(7,epochs.ifCurrent(next,{approved}){7})
    }
    @Test fun unrelatedIdentityAndDeniedConsent(){
        val epochs=ExtensionConsentEpoch()
        val lease=checkNotNull(epochs.lease("a"){true})
        epochs.invalidate("b"){}
        assertEquals(true,epochs.ifCurrent(lease,{true}){true})
        var called=false
        assertNull(epochs.ifCurrent(lease,{false}){called=true})
        assertFalse(called)
    }
}
