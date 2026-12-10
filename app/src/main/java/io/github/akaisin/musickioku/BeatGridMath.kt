package io.github.akaisin.musickioku

import kotlin.math.*

data class BeatGrid(val periodMs: Double, val phaseMs: Double, val confidence: Double) {
    val bpm: Double get()=60000.0/periodMs
}

/** Conservative timestamped onset-grid estimator. No beat claim for ambiguous signals. */
object BeatGridMath {
    const val WINDOW_MS=25
    const val MAX_WINDOWS=400
    private fun mod(x:Double,y:Double)=((x%y)+y)%y

    fun estimate(raw:FloatArray, originMs:Long):BeatGrid?{
        if(raw.size !in 240..MAX_WINDOWS || originMs<0L)return null
        val rms=raw.map{if(it.isFinite())it.coerceIn(0f,1f)else 0f}
        val flux=DoubleArray(rms.size-1){i->max(0.0,(rms[i+1]-rms[i]).toDouble())}
        val mean=flux.average()
        for(i in flux.indices)flux[i]=max(0.0,flux[i]-mean)
        val energy=flux.sumOf{it*it}
        val sum=flux.sum()
        if(energy<1e-6 || sum<.1)return null
        fun score(lag:Int):Double{
            var dot=0.0
            for(i in 0 until flux.size-lag)dot+=flux[i]*flux[i+lag]
            return dot/energy
        }
        val lag=(14..36).maxByOrNull{score(it)} ?: return null
        val best=score(lag)
        if(best<.40)return null
        // Sub-window interpolation reduces coarse BPM quantization.
        val a=score(lag-1);val b=best;val c=score(lag+1)
        val den=a-2*b+c
        val shift=if(abs(den)>1e-9)(.5*(a-c)/den).coerceIn(-.5,.5)else 0.0
        val period=(lag+shift)*WINDOW_MS
        val bpm=60000.0/period
        if(bpm !in 65.0..180.0)return null
        var x=0.0;var y=0.0
        for(i in flux.indices){
            val t=(i+1)*WINDOW_MS.toDouble()+WINDOW_MS/2.0
            val angle=2*PI*t/period
            x+=flux[i]*cos(angle);y+=flux[i]*sin(angle)
        }
        val coherence=hypot(x,y)/sum
        if(coherence<.65)return null
        val phase=mod(originMs+atan2(y,x)*period/(2*PI),period)
        return BeatGrid(period,phase,minOf(best,coherence))
    }

    /** Adjust outgoing start, not incoming content or playback speed.
     * Returns original position if uncertain; never shifts >200 ms. */
    fun alignedStart(nominalMs:Long, incomingStartMs:Long, outgoing:BeatGrid?, incoming:BeatGrid?):Long{
        if(nominalMs<0 || incomingStartMs<0 || outgoing==null || incoming==null)return nominalMs
        fun valid(g:BeatGrid)=g.periodMs.isFinite()&&g.periodMs in (60000.0/180)..(60000.0/65)&&
            g.phaseMs.isFinite()&&g.confidence.isFinite()&&g.confidence>=.40
        if(!valid(outgoing)||!valid(incoming))return nominalMs
        if(abs(outgoing.periodMs-incoming.periodMs)/outgoing.periodMs>.025)return nominalMs
        val delay=mod(incoming.phaseMs-incomingStartMs,incoming.periodMs)
        val relative=nominalMs+delay-outgoing.phaseMs
        val aligned=outgoing.phaseMs+round(relative/outgoing.periodMs)*outgoing.periodMs-delay
        val offset=(aligned-nominalMs).roundToLong()
        return if(abs(offset)<=200L && nominalMs+offset>=0)nominalMs+offset else nominalMs
    }
}

/** Collect only fixed PCM RMS windows. Timestamp consistency is checked by the decoder. */
class BeatWindowCollector(sampleRate:Int,private val channels:Int){
    init{require(sampleRate in 8000..192000 && channels in 1..2)}
    private val rate=sampleRate
    // Rational boundaries avoid drift at 44.1 kHz (alternating 1102/1103 frames).
    private val data=FloatArray(BeatGridMath.MAX_WINDOWS)
    private var frames=0
    private var energy=0.0
    private var count=0
    var totalFrames=0L
        private set
    val full:Boolean get()=count==data.size
    fun push(l:Int,r:Int){
        if(full)return
        val a=l/32768.0;val b=r/32768.0
        energy+=if(channels==1)a*a else (a*a+b*b)*.5
        totalFrames++;frames++
        if(totalFrames>=((count+1L)*rate)/40L){
            data[count++]=sqrt(energy/frames).toFloat()
            energy=0.0;frames=0
        }
    }
    fun values()=data.copyOf(count)
}
