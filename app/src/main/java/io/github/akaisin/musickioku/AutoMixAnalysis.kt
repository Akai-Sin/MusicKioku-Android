package io.github.akaisin.musickioku

import kotlin.math.*

data class MixAnalysis(val bpm: Float?, val fadeMs: Int, val windows: Int)

object AutoMixAnalysis {
    const val WINDOW_MS = 50
    const val MAX_WINDOWS = 400

    /** Desktop-inspired onset autocorrelation, using positive RMS differences.
     * Silence or weak periodicity produces no BPM instead of a guessed number. */
    fun analyze(raw: FloatArray): MixAnalysis {
        val rms = raw.takeLast(MAX_WINDOWS).map { if(it.isFinite()) it.coerceIn(0f,1f) else 0f }
        if(rms.size<80) return MixAnalysis(null,0,rms.size)
        val flux=FloatArray(rms.size-1){i->max(0f,rms[i+1]-rms[i])}
        val mean=flux.average().toFloat()
        val centered=FloatArray(flux.size){max(0f,flux[it]-mean)}
        val energy=centered.sumOf{(it*it).toDouble()}
        var best=0.0
        var lag=0
        if(energy>1e-9){
            for(k in 7..minOf(18,centered.size/2)){
                var dot=0.0
                for(i in 0 until centered.size-k) dot+=(centered[i]*centered[i+k]).toDouble()
                val score=dot/energy
                if(score>best){best=score;lag=k}
            }
        }
        val bpm=if(best>=0.14 && lag>0)(60000f/(lag*WINDOW_MS)).takeIf{it in 65f..180f}else null

        // A conservative recent decline estimate; not a prediction of unheard audio.
        // One-second RMS blocks reject brief quiet gaps between notes.
        val blocks=rms.chunked(20).filter{it.size==20}.map{sqrt(it.sumOf{v->(v*v).toDouble()}/20)}
        var fade=0
        if(blocks.size>=7){
            val recent=blocks.takeLast(7)
            val reference=recent.take(2).average()
            val end=recent.takeLast(2).average()
            val nonIncreasing=recent.zipWithNext().count{(a,b)->b<=a*1.12}
            if(reference>0.01 && end<reference*0.25 && nonIncreasing>=5) fade=5000
        }
        return MixAnalysis(bpm,fade,rms.size)
    }

    /** Kotlin fallback matches the existing desktop Rust duration policy. */
    fun transitionMs(baseMs: Int, naturalFadeMs: Int, bpm: Float?): Int {
        val target=baseMs.coerceIn(3500,9500)
        if(naturalFadeMs>=4200)return naturalFadeMs.coerceIn(3500,4800)
        if(bpm!=null && bpm.isFinite() && bpm in 65f..180f){
            val beatMs=60000f/bpm
            return listOf(4,8,12,16).map{it*beatMs}.filter{it in 3800f..9500f}
                .minByOrNull{abs(it-target)}?.roundToInt()?.coerceIn(3500,9500) ?: target
        }
        return target.coerceIn(4000,8000)
    }
}

/** Audio-thread-owned accumulator: 20 seconds of RMS only, no raw audio retention. */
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
