package io.github.akaisin.musickioku
import kotlin.math.abs
fun main(){
    fun pulses(period:Int,phase:Int)=FloatArray(400){i->if(i%period==phase)0.8f else .02f}
    val a=BeatGridMath.estimate(pulses(20,4),10000L)!!
    check(abs(a.bpm-120.0)<1.0)
    check(abs(a.phaseMs-112.5)<15.0)
    val b=BeatGridMath.estimate(pulses(20,8),0L)!!
    check(abs(b.phaseMs-212.5)<15.0)
    check(BeatGridMath.estimate(FloatArray(400),0L)==null)
    check(BeatGridMath.estimate(FloatArray(400){.5f},0L)==null)
    check(BeatGridMath.estimate(FloatArray(100){.2f},0L)==null)
    val o=BeatGrid(500.0,100.0,.8)
    val n=BeatGrid(500.0,200.0,.8)
    check(BeatGridMath.alignedStart(10000,0,o,n)==9900L)
    check(BeatGridMath.alignedStart(10000,200,o,n)==10100L)
    check(BeatGridMath.alignedStart(10150,0,o,n)==10150L)
    check(BeatGridMath.alignedStart(10000,0,o,BeatGrid(400.0,200.0,.8))==10000L)
    check(BeatGridMath.alignedStart(10000,0,o,null)==10000L)
    check(BeatGridMath.alignedStart(10000,0,o,n.copy(confidence=.1))==10000L)
    val collector=BeatWindowCollector(8000,2)
    repeat(200){collector.push(16384,-16384)}
    check(collector.values().contentEquals(floatArrayOf(.5f)))
    repeat(80000){collector.push(0,0)}
    check(collector.full && collector.values().size==400 && collector.totalFrames==80000L)
    val cd=BeatWindowCollector(44100,2)
    repeat(44100){cd.push(16384,16384)}
    check(cd.values().size==40 && cd.values().all{it==.5f})
    repeat(44100*9){cd.push(0,0)}
    check(cd.full && cd.totalFrames==441000L)
    println("Beat alignment: 16 checks passed")
}
