package io.github.akaisin.musickioku

import java.nio.ByteBuffer

/** Content-free, invocation-local telemetry. Never decode a log message,
 * status string or credentials from the worker. */
internal data class ExtensionDiagnosticReport(val logCalls:Int,val statusPresent:Boolean){
    init{require(logCalls in 0..256)}
    fun summary():String{
        val count=if(logCalls==256)"256+" else logCalls.toString()
        return " Log calls: "+count+". Status: "+(if(statusPresent)"set." else "empty.")
    }
    companion object{
        data class Decoded(val report:ExtensionDiagnosticReport,val payload:ByteArray)
        fun decode(bytes:ByteArray,maxPayload:Int):Decoded?{
            if(maxPayload !in 1..(4+2*64*1024)||bytes.size !in 5..(4+maxPayload))return null
            val flags=ByteBuffer.wrap(bytes).int
            val count=flags and 0xffff
            if(flags and 0x1ffff.inv()!=0||count>256)return null
            return Decoded(ExtensionDiagnosticReport(count,flags and 0x10000!=0),bytes.copyOfRange(4,bytes.size))
        }
    }
}
