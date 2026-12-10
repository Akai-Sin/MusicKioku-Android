package io.github.akaisin.musickioku

object NativeCore {
    val available:Boolean=runCatching{System.loadLibrary("musickioku_core")}.isSuccess
    private external fun nativePitchRatio(semitones:Int):Float
    private external fun nativeTransitionMs(baseMs:Int,fadeMs:Int,bpm:Float):Int
    private external fun nativeEstimateBpm(rms:FloatArray):Float
    fun estimateBpm(rms:FloatArray):Float?=
        if(available)runCatching{nativeEstimateBpm(rms)}.getOrNull()?.takeIf{it.isFinite()&&it in 65f..180f}else null
    // On JNI failure use the selected fixed transition, not an alternate AutoMix policy.
    fun transitionMs(baseMs:Int,fadeMs:Int,bpm:Float?):Int {
        val base=baseMs.coerceIn(1000,12000)
        return if(available)runCatching{nativeTransitionMs(base,fadeMs.coerceAtLeast(0),bpm?:0f)}.getOrDefault(base)else base
    }
    fun pitchRatio(semitones:Int):Float=if(available)runCatching{nativePitchRatio(semitones)}.getOrDefault(1f)else 1f
}
