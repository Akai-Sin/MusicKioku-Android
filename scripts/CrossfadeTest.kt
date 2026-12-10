package io.github.akaisin.musickioku
import kotlin.math.abs
fun main(){
    check(CrossfadeConfig().durationMs==6000L)
    check(CrossfadeConfig(true,0).durationMs==1000L)
    check(CrossfadeConfig(true,99).durationMs==12000L)
    check(CrossfadeMath.weights(0f)==FadeWeights(1f,0f))
    check(CrossfadeMath.weights(1f)==FadeWeights(0f,1f))
    check(CrossfadeMath.weights(Float.NaN)==FadeWeights(1f,0f))
    val middle=CrossfadeMath.weights(.5f)
    check(abs(middle.outgoing-.5f)<1e-6 && abs(middle.incoming-.5f)<1e-6)
    repeat(101){i->val w=CrossfadeMath.weights(i/100f);check(w.outgoing>=0f && w.incoming>=0f && w.outgoing+w.incoming<=1.000001f)}
    check(CrossfadeMath.eligible(9000,180000,6000))
    check(!CrossfadeMath.eligible(9001,180000,6000))
    check(!CrossfadeMath.eligible(5000,10000,6000))
    check(!CrossfadeMath.eligible(0,180000,6000))
    check(CrossfadeMath.progress(6000,3000)==.5f)
    check(CrossfadeMath.progress(6000,7000)==0f)
    check(CrossfadeMath.progress(6000,0)==1f)
    println("Crossfade math: duration, eligibility, progress and headroom checks passed")
}
