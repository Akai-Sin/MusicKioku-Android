package io.github.akaisin.musickioku

import kotlin.math.abs
fun main(){
    check(AutoMixAnalysis.analyze(FloatArray(400)).bpm==null)
    check(AutoMixAnalysis.analyze(FloatArray(79){0.3f}).bpm==null)
    check(AutoMixAnalysis.analyze(FloatArray(400){0.3f}).bpm==null)
    val pulse=FloatArray(400){if(it%10==0)0.8f else 0.05f}
    check(abs(AutoMixAnalysis.analyze(pulse).bpm!!-120f)<0.1f)
    check(AutoMixAnalysis.analyze(pulse).fadeMs==0)
    val fade=FloatArray(140){i->0.8f*(1f-i/140f)*(1f-i/140f)}
    check(AutoMixAnalysis.analyze(fade).fadeMs==5000)
    check(AutoMixAnalysis.analyze(FloatArray(500){Float.NaN}).windows==400)
    check(AutoMixAnalysis.transitionMs(6000,0,120f)==6000)
    check(AutoMixAnalysis.transitionMs(12000,5000,120f)==4800)
    check(AutoMixAnalysis.transitionMs(1000,0,null)==4000)
    check(AutoMixAnalysis.transitionMs(12000,0,Float.NaN)==8000)
    val a=MixWindowAccumulator(1000)
    repeat(49){check(!a.push(16384,-16384))}
    check(a.push(16384,-16384))
    check(a.snapshot().contentEquals(floatArrayOf(.5f)))
    repeat(410*50){a.push(0,0)}
    check(a.snapshot().size==400 && a.snapshot().all{it==0f})
    println("AutoMix analysis: BPM, quiet signal, decay, duration and bounded RMS checks passed")
}
