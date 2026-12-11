package io.github.akaisin.musickioku

/** Internal producer registry; native FLAC decoder obtains its Arc by handle. */
internal object NativeRangeTransport {
    external fun create(total:Long,head:Boolean):Long
    external fun createSegments(count:Int,head:Boolean):Long
    external fun claim(handle:Long,out:LongArray):Int
    external fun publish(handle:Long,index:Long,start:Long,end:Long,token:Long,data:ByteArray):Boolean
    external fun publishSegment(handle:Long,index:Long,token:Long,data:ByteArray,mpegTs:Boolean):Boolean
    external fun parseManifest(format:Int,base:String,text:String):Array<String>?
    external fun alive(handle:Long):Boolean
    external fun promote(handle:Long):Boolean
    external fun headReady(handle:Long):Boolean
    external fun isComplete(handle:Long):Boolean
    external fun warmHead(handle:Long,waitMs:Long):Boolean
    external fun fail(handle:Long)
    external fun close(handle:Long)
}
