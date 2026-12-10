package io.github.akaisin.musickioku

fun main(){
    val r=OutputRecovery()
    val lost=OutputRecovery.Cause.DEVICE_LOST
    val stall=OutputRecovery.Cause.STALLED
    val other=OutputRecovery.Cause.OTHER
    check(!r.tryRetry(1,0,1000,other))
    check(!r.tryRetry(1,1000,1000,lost))
    check(!r.tryRetry(1,-1,1000,lost))
    check(!r.tryRetry(1,0,0,lost))
    check(r.tryRetry(1,500,1000,lost))
    check(!r.tryRetry(1,500,1000,stall))
    check(r.tryRetry(2,100,1000,stall))
    check(!r.tryRetry(2,100,1000,lost))
    r.reset();check(r.tryRetry(2,100,1000,lost))
    check(OutputRecovery.removed(7,intArrayOf(4,7)))
    check(!OutputRecovery.removed(7,intArrayOf(4,8)))
    check(!OutputRecovery.removed(null,intArrayOf(7)))
    check(!OutputRecovery.removed(0,intArrayOf(0)))
    println("Output recovery: bounded retry, source failure, position bounds and route removal passed")
}
