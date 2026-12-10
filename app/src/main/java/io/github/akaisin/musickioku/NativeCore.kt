package io.github.akaisin.musickioku

object NativeCore {
    val available: Boolean = runCatching { System.loadLibrary("musickioku_core") }.isSuccess
    private external fun nativePitchRatio(semitones: Int): Float
    fun pitchRatio(semitones: Int): Float = if (available) nativePitchRatio(semitones) else
        Math.pow(2.0, semitones.coerceIn(-12, 12) / 12.0).toFloat()
}
