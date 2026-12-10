package io.github.akaisin.musickioku

fun main(){
    val c=HandoffClock(11,1000,2000,96)
    check(c.record(4800,1100))
    check(!c.begin(3,12,3000,4800,0))
    check(!c.begin(2,12,3000,4799,0))
    check(c.begin(2,12,3000,4800,0))
    check(!c.begin(3,13,3000,4800,0))
    check(c.record(4800,100))
    check(c.heard(4895).uid==11L)
    val h=c.heard(4896)
    check(h.uid==12L&&h.generation==2L&&h.positionMs==0L&&h.durationMs==3000L)
    check(c.heard(7296).positionMs==50L)
    check(c.heard(0).positionMs==50L)
    // Repeat-one uses the same queue UID but a new native generation.
    check(c.begin(3,12,3000,9600,0))
    check(c.record(4800,100))
    check(c.heard(9695).generation==2L)
    check(c.heard(9696).generation==3L)
    check(c.heard(12096).positionMs==50L)
    println("Handoff clock: generation, delayed metadata, repeat identity and bounds passed")
}
