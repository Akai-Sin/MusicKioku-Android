package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionIsolationPolicyTest{
    @Test fun requiresDifferentPositiveUidAndExactChecks(){
        assertTrue(ExtensionIsolationPolicy.verified(10123,99001,3))
        assertFalse(ExtensionIsolationPolicy.verified(10123,10123,3))
        assertFalse(ExtensionIsolationPolicy.verified(10123,0,3))
        assertFalse(ExtensionIsolationPolicy.verified(0,99001,3))
        for(flags in listOf(0,1,2,4,7,-1)){
            assertFalse(ExtensionIsolationPolicy.verified(10123,99001,flags))
        }
    }
}
