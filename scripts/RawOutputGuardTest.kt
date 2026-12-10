package io.github.akaisin.musickioku

fun main(){
    check(NativeOutputLease.acquire())
    check(!NativeOutputLease.acquire())
    NativeOutputLease.release()
    check(NativeOutputLease.acquire());NativeOutputLease.release()
    check(RawOutputGuard.eligible(7,listOf(7,8),listOf(7)))
    check(!RawOutputGuard.eligible(null,listOf(7),listOf(7)))
    check(!RawOutputGuard.eligible(7,listOf(8),listOf(7)))
    check(!RawOutputGuard.eligible(7,listOf(7,8),listOf(7,8)))
    check(RawOutputGuard.mayWrite(7,7,true,true))
    check(!RawOutputGuard.mayWrite(7,null,true,true))
    check(!RawOutputGuard.mayWrite(7,8,true,true))
    check(!RawOutputGuard.mayWrite(7,7,false,true))
    check(!RawOutputGuard.mayWrite(7,7,true,false))
    check(RawOutputGuard.playedPosition(1000,22050,44100,3000)==1500L)
    check(RawOutputGuard.playedPosition(1000,48000,48000,3000)==2000L)
    check(RawOutputGuard.playedPosition(1000,Long.MAX_VALUE,192000,3000)==3000L)
    check(RawOutputGuard.playedPosition(1000,-1,48000,3000)==1000L)
    println("Raw output: 16 exclusive ownership, route, profile and heard-position checks passed")
}
