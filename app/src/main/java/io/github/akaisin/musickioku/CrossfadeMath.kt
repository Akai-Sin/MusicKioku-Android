package io.github.akaisin.musickioku

import kotlin.math.cos
import kotlin.math.sin

data class CrossfadeConfig(val enabled: Boolean = false, val seconds: Int = 6, val automix: Boolean = false, val introSkip: Boolean = false, val bassSwap: Boolean = false, val beatAlign: Boolean = false) {
    val durationMs: Long get() = seconds.coerceIn(1,12)*1000L
}
data class FadeWeights(val outgoing: Float, val incoming: Float)

object CrossfadeMath {
    /** Equal-power shape, normalized for conservative summed amplitude headroom. */
    fun weights(progress: Float): FadeWeights {
        val t=progress.takeIf{it.isFinite()}?.coerceIn(0f,1f) ?: 0f
        if(t==0f)return FadeWeights(1f,0f)
        if(t==1f)return FadeWeights(0f,1f)
        val a=cos(t*Math.PI/2).toFloat()
        val b=sin(t*Math.PI/2).toFloat()
        val norm=maxOf(1f,a+b)
        return FadeWeights(a/norm,b/norm)
    }
    fun eligible(remainingMs: Long, durationMs: Long, fadeMs: Long): Boolean =
        fadeMs in 1000L..12000L && durationMs>=fadeMs*2 && remainingMs in 1L..fadeMs+3000L
    fun progress(startRemainingMs: Long, remainingMs: Long): Float =
        if(startRemainingMs<=0)1f else (1f-remainingMs.toFloat()/startRemainingMs).coerceIn(0f,1f)
}
