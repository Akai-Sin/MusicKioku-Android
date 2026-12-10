package io.github.akaisin.musickioku

import kotlin.math.log2
import kotlin.math.roundToInt

/** Ten desktop band centers and preset curves from MusicKioku src/audio/eq.rs (GPL-3.0). */
object EqualizerCurves {
    val frequencies = listOf(31.25, 62.5, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0)
    val presets = linkedMapOf(
        "Flat" to List(10) { 0f },
        "Bass boost" to listOf(6f,5f,4f,2f,0.5f,0f,0f,0f,0f,0f),
        "Treble boost" to listOf(0f,0f,0f,0f,0f,0.5f,2f,4f,5f,6f),
        "Vocal" to listOf(-2f,-2f,-1f,0f,2f,3f,3f,2f,0f,-1f),
        "Rock" to listOf(4f,3f,2f,0f,-1f,-1f,1f,2f,3f,4f),
        "Pop" to listOf(-1f,1f,2f,3f,2f,0f,-1f,-1f,1f,1f),
        "Electronic" to listOf(5f,4f,1f,0f,-2f,0f,1f,2f,4f,5f),
        "Acoustic" to listOf(3f,3f,2f,1f,1f,1f,2f,3f,2f,2f),
        "Classical" to listOf(3f,2f,1f,0f,0f,0f,-1f,1f,2f,3f),
        "Late night" to listOf(5f,4f,2f,0f,0f,0f,0f,1f,3f,4f))
    fun normalize(values: List<Float>): List<Float> = List(10) { i ->
        values.getOrNull(i)?.takeIf { it.isFinite() }?.coerceIn(-12f,12f) ?: 0f
    }
    fun decode(raw: String?): List<Float> =
        normalize(raw.orEmpty().split(',').map { it.toFloatOrNull() ?: 0f })
    fun presetName(values: List<Float>): String = presets.entries.firstOrNull { it.value == normalize(values) }?.key ?: "Custom"

    /** Interpolate on an octave/log-frequency scale. Endpoint values extend beyond the desktop range. */
    fun gainAt(values: List<Float>, frequencyHz: Double): Float {
        val gains = normalize(values)
        if (!frequencyHz.isFinite() || frequencyHz <= 0.0) return 0f
        val octave = log2(frequencyHz / frequencies.first()).coerceIn(0.0,9.0)
        val low = octave.toInt()
        val high = minOf(low+1,9)
        val fraction = (octave-low).toFloat()
        return gains[low] + (gains[high]-gains[low])*fraction
    }
    /** Cut-only mapping preserves relative curve where the device range permits.
     * It reduces boost-related overload risk, but is not a true peak limiter. */
    fun deviceLevels(values: List<Float>, centersHz: List<Double>, minMb: Int, maxMb: Int): List<Int> {
        require(minMb <= maxMb && minMb <= 0 && maxMb >= 0)
        val gains = normalize(values)
        val headroom = (gains.maxOrNull() ?: 0f).coerceAtLeast(0f)
        return centersHz.map { ((gainAt(gains,it)-headroom)*100f).roundToInt().coerceIn(minMb,maxMb) }
    }
}
data class EqConfig(val enabled: Boolean = false, val gains: List<Float> = List(10){0f}, val noClip:Boolean=true)
data class EqStatus(val text: String = "Waiting for playback session.", val active: Boolean = false, val bandCount: Int = 0)
