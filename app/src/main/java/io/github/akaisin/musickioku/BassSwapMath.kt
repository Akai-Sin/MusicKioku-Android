package io.github.akaisin.musickioku

import kotlin.math.*

/** Low-band ramps adapted from the desktop MusicKioku src/audio.rs (GPL-3.0).
 * Relative gains compensate for the broadband crossfade already applied by the player.
 * They never amplify a band. The global headroom normalization is preserved. */
object BassSwapMath {
    const val CUTOFF_HZ=140.0
    fun relativeGains(progress:Float):FadeWeights {
        val p=progress.takeIf{it.isFinite()}?.coerceIn(0f,1f) ?: 0f
        val angle=PI/2
        val outgoing=cos(p*angle)
        val incoming=sin(p*angle)
        val bassOut=cos((p*1.45).coerceIn(0.0,1.0)*angle)
        val bassIn=sin(((p-0.35)/0.65).coerceIn(0.0,1.0)*angle)
        return FadeWeights(
            if(p>=1f)0f else (bassOut/outgoing).coerceIn(0.0,1.0).toFloat(),
            if(p<=0f)0f else (bassIn/incoming).coerceIn(0.0,1.0).toFloat()
        )
    }
}

/** Complementary one-pole split, x = low + (x-low). Independent L/R state.
 * Smooths control changes over 15 ms; neutral output is bit-exact within this stage. */
class BassBandFilter(sampleRate:Int, initial:Float=1f) {
    private val rate=sampleRate.coerceIn(8000,384000)
    private val alpha=1.0-exp(-2.0*PI*BassSwapMath.CUTOFF_HZ/rate)
    private val glide=1.0-exp(-1.0/(0.015*rate))
    private var lowL=0.0
    private var lowR=0.0
    private var gain=safe(initial)
    private var target=gain
    var left=0
        private set
    var right=0
        private set
    private fun safe(v:Float)=if(v.isFinite())v.coerceIn(0f,1f).toDouble() else 1.0
    fun setTarget(v:Float){target=safe(v)}
    fun process(l:Int,r:Int){
        lowL+=alpha*(l-lowL);lowR+=alpha*(r-lowR)
        gain+=(target-gain)*glide
        if(abs(target-gain)<1e-6)gain=target
        if(gain==1.0){left=l;right=r;return}
        left=(l-(1.0-gain)*lowL).roundToInt().coerceIn(-32768,32767)
        right=(r-(1.0-gain)*lowR).roundToInt().coerceIn(-32768,32767)
    }
}
