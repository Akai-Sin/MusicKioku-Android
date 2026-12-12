package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test

class ExtensionWorkerProtocolTest{
    private val nonce="a".repeat(32)
    private val session=ExtensionWorkerProtocol.Session(nonce)
    @Test fun checksVersionNonceAndBinderSender(){
        assertTrue(session.accepts(1,nonce,99001,99001,10123,3))
        assertFalse(session.accepts(2,nonce,99001,99001,10123,3))
        assertFalse(session.accepts(1,"b".repeat(32),99001,99001,10123,3))
        assertFalse(session.accepts(1,nonce,99002,99001,10123,3))
        assertFalse(session.accepts(1,nonce,10123,10123,10123,3))
        assertFalse(session.accepts(1,nonce,99001,99001,10123,1))
        assertFalse(ExtensionWorkerProtocol.valid(1,null))
        assertFalse(ExtensionWorkerProtocol.valid(1,"a".repeat(33)))
    }
    @Test fun onlyOneOutstandingJobAndNoStaleCompletion(){
        val gate=ExtensionWorkerProtocol.Gate()
        val next=ExtensionWorkerProtocol.Session("b".repeat(32))
        assertTrue(gate.begin(session))
        assertFalse(gate.begin(next))
        assertFalse(gate.finish(next))
        assertTrue(gate.cancel(session))
        assertFalse(gate.finish(session))
        assertTrue(gate.begin(next))
        assertFalse(gate.finish(session))
        assertTrue(gate.finish(next))
        assertFalse(gate.finish(next))
    }
}
