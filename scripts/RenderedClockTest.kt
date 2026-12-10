package io.github.akaisin.musickioku

fun main(){
    val c=RenderedClock(1000,96)
    check(c.record(4800,1100))
    check(c.heard(96)==1000L)
    check(c.heard(2496)==1050L)
    check(c.record(4800,1300))
    check(c.heard(4896)==1100L)
    check(c.heard(7296)==1200L)
    check(c.record(4800,1350))
    check(c.heard(9696)==1300L)
    check(c.heard(12096)==1325L)
    check(c.heard(0)==1325L)
    check(c.record(96,1350))
    check(c.heard(14496)==1350L)
    check(!c.record(0,1350)&&!c.record(2,-1))
    val bounded=RenderedClock(0,0)
    repeat(511){check(bounded.record(1,it.toLong()))}
    check(!bounded.record(1,512))
    check(bounded.heard(511)==510L)
    check(bounded.record(1,512)&&bounded.heard(512)==512L)
    println("Rendered clock: seek origin, limiter delay, tempo changes, EOF and bounds passed")
}
