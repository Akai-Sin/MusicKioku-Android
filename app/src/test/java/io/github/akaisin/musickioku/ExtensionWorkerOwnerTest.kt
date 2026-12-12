package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionWorkerOwnerTest{
    private val first=ExtensionWorkerOwner.Job(10123,"a".repeat(32),1L)
    private val next=ExtensionWorkerOwner.Job(10123,"b".repeat(32),2L)
    @Test fun cancelRequiresMatchingSenderAndSession(){
        val owner=ExtensionWorkerOwner()
        assertTrue(owner.begin(first))
        assertNull(owner.cancel(10124,first.nonce))
        assertNull(owner.cancel(first.uid,next.nonce))
        assertEquals(1L,owner.cancel(first.uid,first.nonce))
        assertTrue(owner.busy())
        assertFalse(owner.begin(next))
        assertFalse(owner.finish(first))
        assertFalse(owner.busy())
        assertTrue(owner.begin(next))
        assertNull(owner.cancel(first.uid,first.nonce))
        assertFalse(owner.finish(first))
        assertTrue(owner.finish(next))
    }
    @Test fun lifecycleCancelAndMalformedOwner(){
        val owner=ExtensionWorkerOwner()
        assertFalse(owner.begin(first.copy(uid=0)))
        assertFalse(owner.begin(first.copy(token=0L)))
        assertFalse(owner.begin(first.copy(nonce="bad")))
        assertNull(owner.cancelActive())
        assertTrue(owner.begin(first))
        assertEquals(1L,owner.cancelActive())
        assertFalse(owner.finish(first))
        assertTrue(owner.begin(next))
        assertTrue(owner.finish(next))
    }
}
