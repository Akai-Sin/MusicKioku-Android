package io.github.akaisin.musickioku

object NativeCore {
    val available: Boolean = runCatching { System.loadLibrary("musickioku_core") }.isSuccess
    private external fun nativePitchRatio(semitones: Int): Float
    private external fun nativeTransitionMs(baseMs:Int,fadeMs:Int,bpm:Float):Int
    fun transitionMs(baseMs:Int,fadeMs:Int,bpm:Float?):Int = if(available) {
        try { nativeTransitionMs(baseMs.coerceIn(1000,12000),fadeMs.coerceAtLeast(0),bpm ?: 0f) }
        catch(_:UnsatisfiedLinkError){ AutoMixAnalysis.transitionMs(baseMs,fadeMs,bpm) }
    } else AutoMixAnalysis.transitionMs(baseMs,fadeMs,bpm)
    fun pitchRatio(semitones: Int): Float = if (available) nativePitchRatio(semitones) else
        Math.pow(2.0, semitones.coerceIn(-12, 12) / 12.0).toFloat()
}
