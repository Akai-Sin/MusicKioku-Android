package io.github.akaisin.musickioku

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.roundToInt

data class DspConfig(val limiter: Boolean = false, val preampDb: Float = 0f, val balance: Float = 0f) {
    fun safe() = DspConfig(limiter, preampDb.takeIf { it.isFinite() }?.coerceIn(-12f,if(limiter) 6f else 0f) ?: 0f,
        balance.takeIf { it.isFinite() }?.coerceIn(-1f,1f) ?: 0f)
    val bypass: Boolean get() = !limiter && preampDb == 0f && balance == 0f
}
data class StereoFrame(val left: Int, val right: Int)

/** Zero-lookahead, stereo-linked sample-peak limiter. Not the desktop lookahead limiter.
 * No allocations in the per-frame processing method; caller reads left/right. */
class StereoDsp(sampleRate: Int) {
    private val release = 1.0 - exp(-1.0 / (0.1 * sampleRate.coerceAtLeast(1)))
    private var gain = 1.0
    private var config = DspConfig()
    private var preamp = 1.0
    private var leftGain = 1.0
    private var rightGain = 1.0
    var left: Int = 0
        private set
    var right: Int = 0
        private set
    companion object { const val CEILING = 29203.0 } // approximately -1 dBFS, sample peak

    fun configure(value: DspConfig) {
        val next = value.safe()
        if (next == config) return
        if (!next.limiter || !config.limiter) gain = 1.0
        config = next
        preamp = 10.0.pow(config.preampDb / 20.0)
        leftGain = preamp * (1.0 - config.balance.coerceAtLeast(0f))
        rightGain = preamp * (1.0 + config.balance.coerceAtMost(0f))
    }
    fun reset() { gain = 1.0 }
    fun process(l: Int, r: Int) {
        if (config.bypass) { left=l; right=r; return }
        val a = l * leftGain
        val b = r * rightGain
        val peak = maxOf(abs(a),abs(b))
        val target = if (config.limiter && peak > CEILING) CEILING / peak else 1.0
        gain = if (target < gain) target else minOf(target,gain + (1.0-gain)*release)
        if (!config.limiter) gain=1.0
        left=(a*gain).roundToInt().coerceIn(-32768,32767)
        right=(b*gain).roundToInt().coerceIn(-32768,32767)
    }
}
