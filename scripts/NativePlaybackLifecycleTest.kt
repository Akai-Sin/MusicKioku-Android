package io.github.akaisin.musickioku

fun main(){
    val p=NativePlaybackLifecycle
    check(p.canProbe(false,false,22000,-1))
    check(!p.canProbe(false,true,0,60000))
    check(!p.canProbe(true,false,0,60000))
    check(p.canProbe(true,true,0,60000))
    check(p.canProbe(true,true,5000,30000))
    check(!p.canProbe(true,true,5001,60000))
    check(!p.canProbe(true,true,0,29999))
    check(!p.canProbe(true,true,0,-1))
    check(!p.canProbe(false,false,-1,60000))
    check(p.positionKey(true,100)==p.positionKey(true,4000))
    check(p.positionKey(false,100)!=p.positionKey(false,4000))
    check(p.keepCpu(true,true,true,false,false))
    check(!p.keepCpu(false,true,true,false,false))
    check(!p.keepCpu(true,false,true,false,false))
    check(!p.keepCpu(true,true,false,false,false))
    check(!p.keepCpu(true,true,true,true,false))
    check(!p.keepCpu(true,true,true,false,true))
    println("Native playback lifecycle: startup bounds, stable position key and wake ownership passed")
}
