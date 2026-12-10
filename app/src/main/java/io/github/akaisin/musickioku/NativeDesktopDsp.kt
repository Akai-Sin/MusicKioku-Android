package io.github.akaisin.musickioku

/** Transport only. All effects run in the pinned desktop Rust implementation. */
object NativeDesktopDsp {
    external fun create(rate:Int):Long
    external fun destroy(id:Long)
    external fun configure(id:Long,eqOn:Boolean,gains:FloatArray,noClip:Boolean,limiter:Boolean,
        crossfeed:Int,mono:Boolean,balance:Int,reverb:Int,room:Int):Boolean
    external fun process(id:Long,samples:ShortArray,count:Int,drain:Boolean):Boolean
    external fun setSpectrum(id:Long,on:Boolean):Boolean
    external fun readSpectrum(id:Long,out:FloatArray):Boolean
}
