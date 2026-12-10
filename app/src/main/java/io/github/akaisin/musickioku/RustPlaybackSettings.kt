package io.github.akaisin.musickioku

import kotlin.math.log2
import kotlin.math.roundToInt

/** Requested desktop Speed settings. The original Rust Tempo owns the actual
 * stretch/resample limits. Current Android controls use keepPitch=true. */
internal data class RustTempoRequest(val speed:Float=1f,val keepPitch:Boolean=true,val semitones:Int=0){
    companion object{
        fun from(speed:Float,pitch:Float):RustTempoRequest{
            val s=speed.takeIf{it.isFinite()}?.coerceIn(.5f,2f)?:1f
            val p=pitch.takeIf{it.isFinite()&&it>0f}?.coerceIn(.5f,2f)?:1f
            return RustTempoRequest((s*1000f).roundToInt()/1000f,true,
                (12.0*log2(p.toDouble())).roundToInt().coerceIn(-12,12))
        }
    }
}
internal data class RustEffects(val eq:EqConfig,val dsp:DesktopDspSettings)
