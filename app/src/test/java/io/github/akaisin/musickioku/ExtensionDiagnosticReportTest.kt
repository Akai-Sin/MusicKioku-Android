package io.github.akaisin.musickioku

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer

class ExtensionDiagnosticReportTest{
    private fun frame(flags:Int,payload:ByteArray=byteArrayOf(42))=
        ByteBuffer.allocate(4+payload.size).putInt(flags).put(payload).array()
    @Test fun decodeBoundedContentFreeReport(){
        val result=checkNotNull(ExtensionDiagnosticReport.decode(frame(0x10000+256),65536))
        assertEquals(256,result.report.logCalls)
        assertTrue(result.report.statusPresent)
        assertArrayEquals(byteArrayOf(42),result.payload)
        assertTrue(result.report.summary().contains("256+"))
        assertFalse(checkNotNull(ExtensionDiagnosticReport.decode(frame(0),65536)).report.statusPresent)
    }
    @Test fun rejectsInvalidFlagsAndLengths(){
        for(flags in listOf(-1,257,0x20000,0x10101)){
            assertNull(ExtensionDiagnosticReport.decode(frame(flags),65536))
        }
        assertNull(ExtensionDiagnosticReport.decode(ByteArray(4),65536))
        assertNull(ExtensionDiagnosticReport.decode(frame(0,ByteArray(9)),8))
        assertNull(ExtensionDiagnosticReport.decode(frame(0),Int.MAX_VALUE))
    }
}
