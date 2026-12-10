package io.github.akaisin.musickioku
fun main(){
    fun windows(d:IntroSilenceDetector,n:Int,sample:Int,other:Int=sample){
        repeat(n*400){d.push(sample,other)}
    }
    val d=IntroSilenceDetector(8000,2)
    windows(d,20,0);windows(d,3,10000)
    check(d.finished && d.skipMs==900L)
    val no=IntroSilenceDetector(8000,2)
    windows(no,3,1200)
    check(no.finished && no.skipMs==0L)
    val short=IntroSilenceDetector(8000,1)
    windows(short,5,0);windows(short,3,1000)
    check(short.finished && short.skipMs==0L)
    val quiet=IntroSilenceDetector(8000,2)
    windows(quiet,60,0)
    check(quiet.finished && quiet.skipMs==0L)
    val transient=IntroSilenceDetector(8000,2)
    windows(transient,20,0)
    transient.push(1000,0);repeat(399){transient.push(0,0)}
    windows(transient,2,0)
    check(transient.finished && transient.skipMs==0L)
    val max=IntroSilenceDetector(8000,2)
    windows(max,52,0);windows(max,3,1000)
    check(max.finished && max.skipMs==2500L)
    val late=IntroSilenceDetector(8000,2)
    windows(late,53,0);windows(late,3,1000)
    check(late.finished && late.skipMs==0L)
    val antiphase=IntroSilenceDetector(8000,2)
    windows(antiphase,10,0);windows(antiphase,3,5000,-5000)
    check(antiphase.finished && antiphase.skipMs==400L)
    val pending=IntroSilenceDetector(8000,2)
    windows(pending,20,0);windows(pending,2,1000)
    check(!pending.finished && pending.skipMs==0L)
    check(runCatching{IntroSilenceDetector(0,2)}.isFailure)
    check(runCatching{IntroSilenceDetector(48000,6)}.isFailure)
    println("Intro silence: 11 checks passed")
}
