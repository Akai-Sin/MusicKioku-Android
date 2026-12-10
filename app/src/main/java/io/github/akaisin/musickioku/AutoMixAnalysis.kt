package io.github.akaisin.musickioku

import kotlin.math.sqrt

data class MixAnalysis(val bpm:Float?,val windows:Int)

object AutoMixAnalysis {
    const val WINDOW_MS=50
    const val MAX_WINDOWS=600 // desktop tail analysis window: 30 seconds

    /** Transport only: no Kotlin beat or outro algorithm. Live decoded PCM is
     * not a complete tail scan; natural fade remains unknown until that is ported. */
    fun analyze(raw:FloatArray,estimate:(FloatArray)->Float?):MixAnalysis {
        val rms=if(raw.size<=MAX_WINDOWS)raw else raw.copyOfRange(raw.size-MAX_WINDOWS,raw.size)
        if(rms.size<80)return MixAnalysis(null,rms.size)
        return MixAnalysis(estimate(rms)?.takeIf{it.isFinite()&&it in 65f..180f},rms.size)
    }
}

/** Audio-thread-owned accumulator: 30 seconds of RMS only, no raw audio retention. */
class MixWindowAccumulator(sampleRate: Int) {
    private val framesPerWindow=maxOf(1,sampleRate.coerceIn(1,384000)/20)
    private val ring=FloatArray(AutoMixAnalysis.MAX_WINDOWS)
    private var count=0
    private var write=0
    private var frames=0
    private var energy=0.0
    var completed=0L
        private set

    fun push(left: Int,right: Int): Boolean {
        val l=left/32768.0; val r=right/32768.0
        energy+=(l*l+r*r)*0.5
        frames++
        if(frames<framesPerWindow)return false
        ring[write]=sqrt(energy/frames).toFloat()
        write=(write+1)%ring.size
        count=minOf(count+1,ring.size)
        frames=0;energy=0.0;completed++
        return true
    }
    fun snapshot()=FloatArray(count){i->ring[(write-count+i+ring.size)%ring.size]}
}
