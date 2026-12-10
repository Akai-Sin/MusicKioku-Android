package io.github.akaisin.musickioku

fun main(){
    var calls=0
    val result=AutoMixAnalysis.analyze(FloatArray(700){.5f}){rms->
        calls++;check(rms.size==600 && rms.all{it==.5f});120f
    }
    check(result.bpm==120f && result.windows==600 && calls==1)
    check(AutoMixAnalysis.analyze(FloatArray(79)){error("short input")}.bpm==null)
    check(AutoMixAnalysis.analyze(FloatArray(80)){null}.bpm==null)
    check(AutoMixAnalysis.analyze(FloatArray(80)){Float.NaN}.bpm==null)
    check(AutoMixAnalysis.analyze(FloatArray(80)){300f}.bpm==null)
    val a=MixWindowAccumulator(1000)
    repeat(49){check(!a.push(16384,-16384))}
    check(a.push(16384,-16384))
    check(a.snapshot().contentEquals(floatArrayOf(.5f)))
    repeat(610*50){a.push(0,0)}
    check(a.snapshot().size==600 && a.snapshot().all{it==0f})
    println("AutoMix transport: bounded RMS and native estimator delegation checks passed")
}
